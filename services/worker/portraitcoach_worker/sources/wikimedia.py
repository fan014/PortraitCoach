"""Wikimedia Commons source adapter (first real source for the pilot).

Discovery uses the public MediaWiki REST search endpoint because the
``list=search`` action returned ``cirrussearch-too-busy-error`` from the pilot
network.  License, author, source page, original dimensions and a bounded
thumbnail are then read from the imageinfo API.  The adapter deliberately keeps
query volume low and reports rate limiting instead of retrying aggressively.
"""
from __future__ import annotations

import logging
import time
from pathlib import Path
from typing import Callable, Iterable

from portraitcoach_api.schemas import ProviderCapability

from ..http_client import HttpFetchError, SafeHttpClient
from ..media import MAX_MEDIA_BYTES, MediaError, save_media
from ..models import SourceItem, SourceSearchResult, SourceStatus
from ..rights import normalize_https_url
from ..textutil import clean_text

API_HOST = "commons.wikimedia.org"
SEARCH_URL = "https://commons.wikimedia.org/w/rest.php/v1/search/page"
IMAGEINFO_URL = "https://commons.wikimedia.org/w/api.php"
MEDIA_HOSTS = frozenset({"upload.wikimedia.org", "thumb.wikimedia.org"})
SUPPORTED_MIME = frozenset({"image/jpeg", "image/png"})
DEFAULT_USER_AGENT = (
    "PortraitCoach/0.1 (internal pilot; https://github.com/fan014/PortraitCoach)"
)
logger = logging.getLogger(__name__)


def _failure_status(exc: HttpFetchError) -> SourceStatus:
    if exc.kind == "rate_limited":
        return "rate_limited"
    if exc.kind == "timeout":
        return "timeout"
    if exc.kind == "disallowed":
        return "error"
    return "error"


def _reason_code(exc: HttpFetchError) -> str:
    return {
        "rate_limited": "PROVIDER_RATE_LIMITED",
        "timeout": "PROVIDER_TIMEOUT",
        "http": "PROVIDER_HTTP_ERROR",
        "network": "PROVIDER_NETWORK_ERROR",
        "decode": "PROVIDER_RESPONSE_INVALID",
        "too_large": "PROVIDER_RESPONSE_TOO_LARGE",
        "disallowed": "PROVIDER_URL_DISALLOWED",
    }.get(exc.kind, "PROVIDER_ERROR")


def _display_title(title: str) -> str:
    text = title.strip()
    if text.startswith("File:"):
        text = text[5:]
    stem, dot, extension = text.rpartition(".")
    if dot and extension.lower() in {"jpg", "jpeg", "png"}:
        text = stem
    return text[:300]


def _normalized_title(title: str) -> str:
    return title.strip().replace("_", " ")


def _metadata_value(metadata: dict, key: str) -> str:
    value = metadata.get(key)
    if isinstance(value, dict):
        value = value.get("value")
    return clean_text(value)


class WikimediaCommonsSource:
    provider_id = "wikimedia_commons"
    name = "Wikimedia Commons"

    def __init__(
        self,
        media_dir: Path,
        *,
        enabled: bool = True,
        fetch_media: bool = True,
        max_queries: int = 3,
        request_interval: float = 1.0,
        user_agent: str | None = None,
        http: object | None = None,
        media_http: object | None = None,
        now: Callable[[], float] = time.time,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        self.media_dir = Path(media_dir)
        self.enabled = enabled
        self.fetch_media_enabled = fetch_media
        self.max_queries = max(1, max_queries)
        self.request_interval = max(0.0, request_interval)
        self._now = now
        self._sleep = sleep
        self._last_request: float | None = None
        ua = user_agent or DEFAULT_USER_AGENT
        self.http = http or SafeHttpClient({API_HOST}, ua, now=now, sleep=sleep)
        self.media_http = media_http or http or SafeHttpClient(MEDIA_HOSTS, ua, now=now, sleep=sleep)

    def capabilities(self) -> list[ProviderCapability]:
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
                reason=(
                    "公开 REST 搜索与文件许可元数据；没有互动数据，NC/ND 许可不作为可衍生内容"
                    if self.enabled
                    else "来源已被配置关闭"
                ),
            )
        ]

    def _throttle(self, deadline: float) -> None:
        if self._last_request is not None and self.request_interval:
            wait = self._last_request + self.request_interval - self._now()
            if wait > 0:
                if self._now() + wait >= deadline:
                    raise HttpFetchError("timeout", "source rate pacing exceeds the deadline")
                self._sleep(wait)
        self._last_request = self._now()

    def _get_json(
        self,
        url: str,
        *,
        params: dict[str, object],
        deadline: float,
        max_bytes: int = 2_000_000,
    ) -> dict:
        self._throttle(deadline)
        return self.http.get_json(url, params=params, deadline=deadline, max_bytes=max_bytes)

    def _search_titles(self, query: str, deadline: float, limit: int) -> list[dict]:
        payload = self._get_json(
            SEARCH_URL,
            params={"q": f"{query} filetype:bitmap", "limit": limit},
            deadline=deadline,
        )
        if payload.get("error"):
            raise HttpFetchError("http", "Commons search returned an error")
        pages = payload.get("pages", [])
        if not isinstance(pages, list):
            raise HttpFetchError("decode", "Commons search returned unexpected pages")
        return [page for page in pages if isinstance(page, dict)]

    def _imageinfo_batch(self, titles: list[str], deadline: float) -> list[dict]:
        payload = self._get_json(
            IMAGEINFO_URL,
            params={
                "action": "query",
                "titles": "|".join(titles),
                "prop": "imageinfo",
                "iiprop": "url|size|mime|extmetadata|sha1",
                "iiurlwidth": "1280",
                "format": "json",
                "formatversion": "2",
            },
            deadline=deadline,
            max_bytes=4_000_000,
        )
        if payload.get("error"):
            raise HttpFetchError("http", "Commons imageinfo returned an error")
        pages = payload.get("query", {}).get("pages", [])
        if not isinstance(pages, list):
            raise HttpFetchError("decode", "Commons imageinfo returned unexpected pages")
        return [page for page in pages if isinstance(page, dict)]

    def search(
        self,
        queries: Iterable[str],
        *,
        deadline: float,
        limit_per_query: int = 20,
    ) -> SourceSearchResult:
        if not self.enabled:
            return SourceSearchResult((), "disabled", "SOURCE_DISABLED")
        query_list = list(dict.fromkeys(
            query.strip() for query in queries if query and query.strip()
        ))[: self.max_queries]
        if not query_list:
            return SourceSearchResult((), "empty")

        title_to_query: dict[str, str] = {}
        query_successes = 0
        first_query_failure: HttpFetchError | None = None
        for query in query_list:
            if self._now() >= deadline:
                first_query_failure = HttpFetchError("timeout", "deadline exceeded")
                break
            try:
                pages = self._search_titles(query, deadline, limit_per_query)
            except HttpFetchError as exc:
                logger.warning(
                    "commons search failed kind=%s status=%s retry_after=%s",
                    exc.kind, exc.status, exc.retry_after,
                )
                first_query_failure = exc
                # Rate limiting and deadlines are shared by the rest of the
                # source; stop rather than hammering the API.
                break
            query_successes += 1
            for page in pages:
                title = page.get("title")
                if not isinstance(title, str) or not title.startswith("File:"):
                    continue
                thumbnail = page.get("thumbnail")
                if not isinstance(thumbnail, dict):
                    continue
                if str(thumbnail.get("mimetype", "")).lower() not in SUPPORTED_MIME:
                    continue
                if title not in title_to_query:
                    title_to_query[title] = query

        if not title_to_query:
            if query_successes == 0 and first_query_failure is not None:
                return SourceSearchResult(
                    (), _failure_status(first_query_failure), _reason_code(first_query_failure)
                )
            if first_query_failure is not None:
                return SourceSearchResult(
                    (), "partial", _reason_code(first_query_failure)
                )
            return SourceSearchResult((), "empty")

        info_failure: HttpFetchError | None = None
        info_successes = 0
        titles = list(title_to_query)
        items_by_id: dict[str, SourceItem] = {}
        for start in range(0, len(titles), 20):
            batch = titles[start:start + 20]
            if self._now() >= deadline:
                info_failure = HttpFetchError("timeout", "deadline exceeded")
                break
            try:
                pages = self._imageinfo_batch(batch, deadline)
            except HttpFetchError as exc:
                logger.warning(
                    "commons imageinfo failed kind=%s status=%s retry_after=%s",
                    exc.kind, exc.status, exc.retry_after,
                )
                info_failure = exc
                break
            info_successes += 1
            for page in pages:
                title = page.get("title")
                if not isinstance(title, str):
                    continue
                query = title_to_query.get(title) or title_to_query.get(_normalized_title(title))
                if query is None:
                    continue
                imageinfo = page.get("imageinfo")
                if not isinstance(imageinfo, list) or not imageinfo:
                    continue
                info = imageinfo[0]
                if not isinstance(info, dict):
                    continue
                mime = str(info.get("mime", "")).lower()
                if mime not in SUPPORTED_MIME:
                    continue
                thumbnail_url = normalize_https_url(info.get("thumburl"))
                source_url = normalize_https_url(info.get("descriptionurl"))
                if not thumbnail_url or not source_url:
                    continue
                metadata = info.get("extmetadata")
                if not isinstance(metadata, dict):
                    metadata = {}
                license_name = _metadata_value(metadata, "LicenseShortName") or None
                license_url = _metadata_value(metadata, "LicenseUrl") or None
                author = _metadata_value(metadata, "Artist") or None
                description = _metadata_value(metadata, "ImageDescription") or None
                categories_raw = _metadata_value(metadata, "Categories")
                categories = tuple(
                    part for part in (clean_text(part) for part in categories_raw.split("|")) if part
                )
                external_id = str(
                    page.get("pageid") or info.get("sha1") or title
                )
                if external_id in items_by_id:
                    continue
                width = info.get("width")
                height = info.get("height")
                item = SourceItem(
                    provider_id=self.provider_id,
                    external_id=external_id,
                    title=_display_title(title),
                    source_url=source_url,
                    thumbnail_url=thumbnail_url,
                    author=author,
                    license_short_name=license_name,
                    license_url=license_url,
                    description=description,
                    categories=categories,
                    content_sha1=info.get("sha1") or None,
                    width=width if isinstance(width, int) else None,
                    height=height if isinstance(height, int) else None,
                    mime=mime,
                    media_url=thumbnail_url,
                    media_width=info.get("thumbwidth") if isinstance(info.get("thumbwidth"), int) else None,
                    media_height=info.get("thumbheight") if isinstance(info.get("thumbheight"), int) else None,
                    media_mime=str(info.get("thumbmime") or mime).lower(),
                    query=query,
                )
                items_by_id[external_id] = item

        items = tuple(items_by_id.values())
        if items:
            if first_query_failure is not None or info_failure is not None:
                failure = first_query_failure or info_failure
                return SourceSearchResult(
                    items,
                    "partial",
                    _reason_code(failure) if failure is not None else None,
                )
            return SourceSearchResult(items, "ok")

        # No usable items after imageinfo filtering.
        if info_successes == 0 and info_failure is not None:
            return SourceSearchResult((), _failure_status(info_failure), _reason_code(info_failure))
        if first_query_failure is not None:
            return SourceSearchResult((), "partial", _reason_code(first_query_failure))
        if info_failure is not None:
            return SourceSearchResult((), "partial", _reason_code(info_failure))
        return SourceSearchResult((), "empty")

    def fetch_media_url(self, media_url: str, *, deadline: float) -> str | None:
        if not self.enabled or not self.fetch_media_enabled or not media_url:
            return None
        try:
            self._throttle(deadline)
            data, _, _ = self.media_http.get_bytes(
                media_url,
                deadline=deadline,
                max_bytes=MAX_MEDIA_BYTES,
                accept="image/jpeg,image/png",
            )
            return save_media(self.media_dir, data)
        except (HttpFetchError, MediaError):
            return None

    def fetch_media(self, item: SourceItem, *, deadline: float) -> str | None:
        return self.fetch_media_url(item.media_url, deadline=deadline) if item.media_url else None
