"""Server-side relay for public social inspiration discovery.

The Android app no longer talks to the third-party image index directly.  This
service owns retries, short cooldowns, short-lived result caching, query
variants and review-thumbnail proxying.  It still only reads public index
results and public thumbnails; no login, cookies, proxy rotation or access
control bypass is involved.
"""
from __future__ import annotations

import logging
import os
import threading
import time
from collections import OrderedDict
from dataclasses import dataclass

from portraitcoach_worker.http_client import HttpFetchError
from portraitcoach_worker.social_crawler.discovery import (
    PREVIEW_ALLOWED_HOSTS,
    RawImage,
    fetch_360_page,
)
from portraitcoach_worker.social_crawler.http import PublicHttpClient

logger = logging.getLogger(__name__)

PLATFORM_LABELS = {"xiaohongshu": "小红书", "douyin": "抖音"}
PLATFORM_DOMAINS = {"xiaohongshu": "xiaohongshu.com", "douyin": "douyin.com"}
SUPPORTED_PLATFORMS = ("xiaohongshu", "douyin")


@dataclass(frozen=True)
class PlatformOutcome:
    platform: str
    status: str
    items: tuple[RawImage, ...]
    reason_code: str | None = None
    cached: bool = False


@dataclass(frozen=True)
class InspirationOutcome:
    items: tuple[RawImage, ...]
    sources: tuple[PlatformOutcome, ...]
    outcome: str
    notice: str | None = None


def _status_for_error(exc: HttpFetchError) -> tuple[str, str]:
    if exc.kind == "rate_limited":
        return "rate_limited", "PROVIDER_RATE_LIMITED"
    if exc.kind == "timeout":
        return "timeout", "PROVIDER_TIMEOUT"
    if exc.kind == "blocked":
        return "error", "PROVIDER_ACCESS_REFUSED"
    if exc.kind == "decode":
        return "error", "PROVIDER_DECODE_ERROR"
    if exc.kind == "network":
        return "error", "PROVIDER_NETWORK_ERROR"
    if exc.kind == "too_large":
        return "error", "PROVIDER_RESPONSE_TOO_LARGE"
    if exc.kind == "disallowed":
        return "error", "PROVIDER_URL_DISALLOWED"
    if exc.kind == "http":
        return "error", "PROVIDER_HTTP_ERROR"
    return "error", "PROVIDER_ERROR"


def _retryable(exc: HttpFetchError) -> bool:
    if exc.kind in {"timeout", "network", "rate_limited"}:
        return True
    return exc.kind == "http" and (exc.status is None or exc.status >= 500)


class InspirationService:
    """Public-index relay with bounded retries and an in-process cache."""

    def __init__(self) -> None:
        self.user_agent = os.environ.get(
            "PORTRAITCOACH_INSPIRATION_USER_AGENT",
            "PortraitCoach/0.18 (server inspiration relay; public index; no login)",
        )
        self.request_timeout = self._env_float("PORTRAITCOACH_INSPIRATION_TIMEOUT", 7.0, 2.0, 30.0)
        self.request_interval = self._env_float("PORTRAITCOACH_INSPIRATION_INTERVAL", 0.6, 0.0, 10.0)
        self.cache_ttl = self._env_float("PORTRAITCOACH_INSPIRATION_CACHE_TTL", 600.0, 30.0, 3600.0)
        self.total_budget = self._env_float("PORTRAITCOACH_INSPIRATION_BUDGET", 14.0, 4.0, 40.0)
        self.stale_ttl = self._env_float("PORTRAITCOACH_INSPIRATION_STALE_TTL", 3600.0, 60.0, 21600.0)
        self._client = PublicHttpClient(
            self.user_agent,
            request_interval=self.request_interval,
            request_timeout=self.request_timeout,
        )
        self._request_lock = threading.Lock()
        self._cache_lock = threading.Lock()
        self._cache: "OrderedDict[tuple[str, str], tuple[float, PlatformOutcome]]" = OrderedDict()
        self._last_good: dict[tuple[str, str], tuple[float, tuple[RawImage, ...]]] = {}
        self._max_cache = 256

    @staticmethod
    def _env_float(name: str, default: float, minimum: float, maximum: float) -> float:
        try:
            value = float(os.environ.get(name, str(default)))
        except ValueError:
            value = default
        return max(minimum, min(maximum, value))

    @staticmethod
    def _normalize_keyword(keyword: str) -> str:
        return " ".join(str(keyword or "").split())[:60]

    @staticmethod
    def _queries(keyword: str, platform: str) -> tuple[str, ...]:
        domain = PLATFORM_DOMAINS[platform]
        return tuple(dict.fromkeys((
            f"site:{domain} {keyword} 拍照",
            f"site:{domain} {keyword} 拍照姿势",
        )))

    def _cache_get(self, key: tuple[str, str]) -> PlatformOutcome | None:
        now = time.monotonic()
        with self._cache_lock:
            row = self._cache.get(key)
            if row is None:
                return None
            expires, outcome = row
            if expires <= now:
                self._cache.pop(key, None)
                return None
            self._cache.move_to_end(key)
            return PlatformOutcome(
                outcome.platform, outcome.status, outcome.items,
                outcome.reason_code, cached=True,
            )

    def _cache_put(self, key: tuple[str, str], outcome: PlatformOutcome, ttl: float) -> None:
        with self._cache_lock:
            self._cache[key] = (time.monotonic() + ttl, outcome)
            self._cache.move_to_end(key)
            while len(self._cache) > self._max_cache:
                self._cache.popitem(last=False)

    def _stale(self, key: tuple[str, str]) -> tuple[RawImage, ...] | None:
        with self._cache_lock:
            row = self._last_good.get(key)
        if row is None:
            return None
        stored_at, items = row
        return items if time.monotonic() - stored_at <= self.stale_ttl else None

    def _remember_good(self, key: tuple[str, str], items: tuple[RawImage, ...]) -> None:
        with self._cache_lock:
            self._last_good[key] = (time.monotonic(), items)

    def _fetch_platform(self, keyword: str, platform: str, deadline: float) -> PlatformOutcome:
        key = (platform, keyword.casefold())
        cached = self._cache_get(key)
        if cached is not None:
            return cached

        last_status, last_reason = "empty", None
        saw_empty = False
        stopped = False
        for query in self._queries(keyword, platform):
            for attempt in range(2):
                if time.monotonic() >= deadline:
                    last_status, last_reason = "timeout", "PROVIDER_TIMEOUT"
                    stopped = True
                    break
                try:
                    with self._request_lock:
                        images = fetch_360_page(
                            self._client,
                            query=query,
                            requested_platform=platform,
                            target_id="inspiration",
                            page=0,
                            page_size=30,
                            deadline=min(deadline, time.monotonic() + self.request_timeout + 1.0),
                        )
                except HttpFetchError as exc:
                    last_status, last_reason = _status_for_error(exc)
                    logger.info(
                        "inspiration fetch failed platform=%s status=%s code=%s http=%s retry_after=%s",
                        platform, last_status, last_reason, exc.status, exc.retry_after,
                    )
                    if _retryable(exc) and attempt == 0:
                        wait = exc.retry_after if exc.retry_after is not None else 0.7
                        time.sleep(max(0.3, min(2.5, wait)))
                        continue
                    if exc.kind == "blocked":
                        stopped = True
                    break
                if images:
                    items = tuple(images)
                    outcome = PlatformOutcome(platform, "ok", items)
                    self._remember_good(key, items)
                    self._cache_put(key, outcome, self.cache_ttl)
                    return outcome
                saw_empty = True
                last_status, last_reason = "empty", None
                break
            if stopped:
                break

        stale = self._stale(key)
        if stale:
            outcome = PlatformOutcome(platform, "partial", stale, "STALE_CACHE")
            self._cache_put(key, outcome, 30.0)
            return outcome
        if saw_empty and last_status == "empty":
            outcome = PlatformOutcome(platform, "empty", (), None)
            self._cache_put(key, outcome, min(180.0, self.cache_ttl))
            return outcome
        outcome = PlatformOutcome(platform, last_status, (), last_reason)
        self._cache_put(key, outcome, 25.0)
        return outcome

    def search(self, keyword: str, platforms: list[str] | tuple[str, ...] | None = None) -> InspirationOutcome:
        normalized = self._normalize_keyword(keyword)
        if not normalized:
            raise ValueError("keyword must not be blank")
        requested = [platform for platform in (platforms or SUPPORTED_PLATFORMS) if platform in SUPPORTED_PLATFORMS]
        requested = list(dict.fromkeys(requested))
        if not requested:
            raise ValueError("no supported platform requested")
        deadline = time.monotonic() + self.total_budget
        outcomes: list[PlatformOutcome] = []
        for platform in requested:
            outcomes.append(self._fetch_platform(normalized, platform, deadline))

        seen_ids: set[str] = set()
        items: list[RawImage] = []
        for outcome in outcomes:
            for item in outcome.items:
                if item.discovery_id in seen_ids:
                    continue
                seen_ids.add(item.discovery_id)
                items.append(item)
        statuses = [outcome.status for outcome in outcomes]
        if items:
            overall = "full" if all(status == "ok" for status in statuses) else "partial"
        elif all(status == "empty" for status in statuses):
            overall = "empty"
        elif any(status == "empty" for status in statuses):
            overall = "partial"
        else:
            overall = "failed"
        failed = [PLATFORM_LABELS.get(outcome.platform, outcome.platform) for outcome in outcomes if outcome.status not in {"ok", "empty"}]
        notice = None if not failed else f"{'、'.join(failed)}暂未取到结果，可稍后重试。"
        return InspirationOutcome(tuple(items), tuple(outcomes), overall, notice)

    def fetch_preview(self, preview_url: str) -> tuple[bytes, str]:
        """Fetch one already-validated review thumbnail for the signed preview proxy."""
        client = PublicHttpClient(
            self.user_agent,
            request_interval=0.0,
            request_timeout=8.0,
        )
        response = client.get(
            preview_url,
            allowed_suffixes=PREVIEW_ALLOWED_HOSTS,
            deadline=time.monotonic() + 9.0,
            max_bytes=650_000,
            accept="image/webp,image/png,image/jpeg,image/*;q=0.8",
            extra_headers={"Referer": "https://image.so.com/"},
        )
        mime = (response.content_type or "").split(";", 1)[0].strip().lower()
        if mime not in {"image/jpeg", "image/png", "image/webp", "image/gif"}:
            raise HttpFetchError("decode", "preview response was not an image")
        return response.data, mime
