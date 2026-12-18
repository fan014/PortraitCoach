"""Pexels official image API adapter.

Pexels is an international stock-photo service.  It is included as an optional
portrait source because its license is substantially clearer than scraped
social content; API access still requires a Pexels API key and availability in
mainland China must be verified independently by each team member.

Only the documented API is used:
  GET https://api.pexels.com/v1/search
  Authorization: <API key>
"""
from __future__ import annotations

import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from portraitcoach_api.schemas import ProviderCapability

from ..http_client import HttpFetchError, SafeHttpClient
from ..media import MAX_MEDIA_BYTES, MediaError, save_media
from ..models import SourceStatus
from ..rights import normalize_https_url
from ..textutil import clean_text

PEXELS_API_HOST = "api.pexels.com"
PEXELS_SEARCH_URL = "https://api.pexels.com/v1/search"
PEXELS_MEDIA_HOSTS = frozenset({"images.pexels.com"})
PEXELS_LICENSE_URL = "https://www.pexels.com/license/"
DEFAULT_USER_AGENT = "PortraitCoach/0.1 (Pexels API source; internal pilot)"


@dataclass(frozen=True)
class PexelsPhoto:
    photo_id: str
    title: str
    source_url: str
    thumbnail_url: str
    media_urls: tuple[str, ...]
    author: str | None
    author_url: str | None
    width: int | None
    height: int | None
    query: str | None = None


@dataclass(frozen=True)
class PexelsSearchResult:
    status: SourceStatus
    photos: tuple[PexelsPhoto, ...]
    reason_code: str | None = None


class PexelsSource:
    provider_id = "pexels"
    name = "Pexels"

    def __init__(
        self,
        api_key: str | None,
        media_dir: Path,
        *,
        enabled: bool = True,
        fetch_media: bool = True,
        max_queries: int = 2,
        request_interval: float = 0.5,
        user_agent: str | None = None,
        http: object | None = None,
        media_http: object | None = None,
        now: Callable[[], float] = time.time,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        self.api_key = (api_key or "").strip()
        self.enabled = bool(enabled and self.api_key)
        self.fetch_media_enabled = fetch_media
        self.media_dir = Path(media_dir)
        self.max_queries = max(1, max_queries)
        self.request_interval = max(0.0, request_interval)
        self._now = now
        self._sleep = sleep
        self._last_request: float | None = None
        ua = user_agent or DEFAULT_USER_AGENT
        self.http = http or SafeHttpClient({PEXELS_API_HOST}, ua, now=now, sleep=sleep)
        self.media_http = media_http or http or SafeHttpClient(
            PEXELS_MEDIA_HOSTS, ua, now=now, sleep=sleep
        )

    def capabilities(self) -> list[ProviderCapability]:
        if not self.api_key:
            reason = "缺少 Pexels API Key；未发起任何图片请求"
        elif not self.enabled:
            reason = "Pexels 来源已被配置关闭"
        else:
            reason = (
                "Pexels License；国际来源，中国大陆可达性需各成员自行验证；"
                "云端处理未开启"
            )
        return [
            ProviderCapability(
                provider_id=self.provider_id,
                name=self.name,
                status="enabled" if self.enabled else "disabled",
                keyword_search=True,
                link_resolve=True,
                media_fetch=self.fetch_media_enabled,
                display_allowed=True,
                derivation_allowed=True,
                cloud_processing_allowed=False,
                engagement_read=False,
                reason=reason,
            )
        ]

    def _throttle(self, deadline: float) -> None:
        if self._last_request is not None and self.request_interval:
            wait = self._last_request + self.request_interval - self._now()
            if wait > 0:
                if self._now() + wait >= deadline:
                    raise HttpFetchError("timeout", "Pexels rate pacing exceeds the deadline")
                self._sleep(wait)
        self._last_request = self._now()

    @staticmethod
    def _url(value: object) -> str | None:
        return normalize_https_url(value if isinstance(value, str) else None)

    @staticmethod
    def _int(value: object) -> int | None:
        return value if isinstance(value, int) and not isinstance(value, bool) else None

    def _parse_photo(self, raw: dict, query: str) -> PexelsPhoto | None:
        photo_id = raw.get("id")
        if photo_id is None:
            return None
        source_url = self._url(raw.get("url"))
        if not source_url:
            return None
        src = raw.get("src")
        if not isinstance(src, dict):
            return None
        preview = self._url(
            src.get("large") or src.get("large2x") or src.get("medium") or src.get("original")
        )
        if not preview:
            return None
        media_urls: list[str] = []
        for key in ("large2x", "large", "original"):
            url = self._url(src.get(key))
            if url and url not in media_urls:
                media_urls.append(url)
        if not media_urls:
            return None
        alt = clean_text(raw.get("alt")) if raw.get("alt") is not None else ""
        return PexelsPhoto(
            photo_id=str(photo_id),
            title=(alt or "Pexels 人像照片")[:300],
            source_url=source_url,
            thumbnail_url=preview,
            media_urls=tuple(media_urls),
            author=clean_text(raw.get("photographer")) or None,
            author_url=self._url(raw.get("photographer_url")),
            width=self._int(raw.get("width")),
            height=self._int(raw.get("height")),
            query=query,
        )

    def search(
        self,
        queries: list[str] | tuple[str, ...],
        *,
        deadline: float,
        per_page: int = 15,
    ) -> PexelsSearchResult:
        if not self.enabled:
            return PexelsSearchResult("disabled", (), "PEXELS_KEY_MISSING")
        query_list = list(dict.fromkeys(
            query.strip() for query in queries if query and query.strip()
        ))[: self.max_queries]
        if not query_list:
            return PexelsSearchResult("empty", ())

        photos_by_id: dict[str, PexelsPhoto] = {}
        successes = 0
        failure: HttpFetchError | None = None
        for query in query_list:
            if self._now() >= deadline:
                failure = HttpFetchError("timeout", "deadline exceeded")
                break
            try:
                self._throttle(deadline)
                payload = self.http.get_json(
                    PEXELS_SEARCH_URL,
                    deadline=deadline,
                    params={
                        "query": query,
                        "per_page": max(1, min(int(per_page), 80)),
                        "page": 1,
                    },
                    headers={"Authorization": self.api_key},
                    max_bytes=2_000_000,
                )
            except HttpFetchError as exc:
                failure = exc
                break
            raw_photos = payload.get("photos")
            if not isinstance(raw_photos, list):
                failure = HttpFetchError("decode", "Pexels returned unexpected photos")
                break
            successes += 1
            for raw in raw_photos:
                if not isinstance(raw, dict):
                    continue
                parsed = self._parse_photo(raw, query)
                if parsed and parsed.photo_id not in photos_by_id:
                    photos_by_id[parsed.photo_id] = parsed

        photos = tuple(photos_by_id.values())
        if photos:
            if failure is not None:
                return PexelsSearchResult("partial", photos, self._error_reason(failure))
            return PexelsSearchResult("ok", photos)
        if successes == 0 and failure is not None:
            return PexelsSearchResult(self._error_status(failure), (), self._error_reason(failure))
        if failure is not None:
            return PexelsSearchResult("partial", (), self._error_reason(failure))
        return PexelsSearchResult("empty", ())

    @staticmethod
    def _error_status(exc: HttpFetchError) -> SourceStatus:
        if exc.kind == "timeout":
            return "timeout"
        if exc.kind == "rate_limited":
            return "rate_limited"
        if exc.kind == "http" and exc.status == 401:
            return "disabled"
        return "error"

    @staticmethod
    def _error_reason(exc: HttpFetchError) -> str:
        if exc.kind == "http" and exc.status == 401:
            return "PEXELS_UNAUTHORIZED"
        return {
            "timeout": "PROVIDER_TIMEOUT",
            "rate_limited": "PROVIDER_RATE_LIMITED",
            "http": "PROVIDER_HTTP_ERROR",
            "network": "PROVIDER_NETWORK_ERROR",
            "decode": "PROVIDER_RESPONSE_INVALID",
            "too_large": "PROVIDER_RESPONSE_TOO_LARGE",
            "disallowed": "PROVIDER_URL_DISALLOWED",
        }.get(exc.kind, "PROVIDER_ERROR")

    def fetch_media(self, photo: PexelsPhoto, *, deadline: float) -> str | None:
        if not self.enabled or not self.fetch_media_enabled:
            return None
        for url in photo.media_urls:
            try:
                self._throttle(deadline)
                data, _, _ = self.media_http.get_bytes(
                    url,
                    deadline=deadline,
                    max_bytes=MAX_MEDIA_BYTES,
                    accept="image/jpeg,image/png",
                )
                return save_media(self.media_dir, data)
            except (HttpFetchError, MediaError):
                continue
        return None
