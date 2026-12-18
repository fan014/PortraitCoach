"""AMap (高德地图) POI 2.0 official text search source adapter.

Only the documented Web Service API is used:
https://restapi.amap.com/v5/place/text with ``show_fields=photos``.  The source
returns POI photos for scene/destination reference.  It is *not* a general web
image search and the returned photo URLs are deliberately treated as display/
link-only: no downloading, caching or derivative use is enabled here.

A Web Service Key is required (not a JS API Key).  Without a key the source is
reported as disabled and never fabricates photos.
"""
from __future__ import annotations

import time
from dataclasses import dataclass
from typing import Callable
from urllib.parse import quote

from portraitcoach_api.schemas import ProviderCapability

from ..http_client import HttpFetchError, SafeHttpClient
from ..models import SourceStatus
from ..rights import normalize_https_url
from ..textutil import clean_text

AMAP_API_HOST = "restapi.amap.com"
AMAP_PLACE_TEXT_URL = "https://restapi.amap.com/v5/place/text"
DEFAULT_USER_AGENT = "PortraitCoach/0.1 (AMap POI source; internal pilot)"

_RATE_LIMIT_INFOCODES = {"10003", "10004", "10010", "10014", "10021"}
_DISABLED_INFOCODES = {"10001", "10005", "10006", "10007", "10008", "10009", "10012", "10013"}
_TIMEOUT_INFOCODES = {"10015"}


def _api_text(value: object) -> str:
    """AMap sometimes uses [] for empty fields; only strings are useful here."""
    if isinstance(value, str):
        return clean_text(value)
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        return str(value)
    return ""


@dataclass(frozen=True)
class AmapPhoto:
    poi_id: str
    poi_name: str
    title: str
    photo_url: str
    source_url: str
    address: str
    pname: str
    cityname: str
    adname: str
    location: str


@dataclass(frozen=True)
class AmapSearchResult:
    status: SourceStatus
    photos: tuple[AmapPhoto, ...]
    reason_code: str | None = None


class AmapPoiSource:
    provider_id = "amap_poi"
    name = "高德地图 POI 照片"

    def __init__(
        self,
        api_key: str | None,
        *,
        enabled: bool = True,
        http: object | None = None,
        user_agent: str | None = None,
        request_interval: float = 0.2,
        now: Callable[[], float] = time.time,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        self.api_key = (api_key or "").strip()
        self.enabled = bool(enabled and self.api_key)
        self.request_interval = max(0.0, request_interval)
        self._now = now
        self._sleep = sleep
        self._last_request: float | None = None
        self.http = http or SafeHttpClient(
            {AMAP_API_HOST},
            user_agent or DEFAULT_USER_AGENT,
            now=now,
            sleep=sleep,
        )

    def capabilities(self) -> list[ProviderCapability]:
        if not self.api_key:
            reason = "缺少高德 Web 服务 API Key；未发起任何图片请求"
        elif not self.enabled:
            reason = "高德 POI 来源已被配置关闭"
        else:
            reason = "仅提供官方 POI 照片与来源链接；下载/衍生权限未核实，不作为轮廓模板来源"
        return [
            ProviderCapability(
                provider_id=self.provider_id,
                name=self.name,
                status="enabled" if self.enabled else "disabled",
                keyword_search=True,
                link_resolve=True,
                media_fetch=False,
                display_allowed=True,
                derivation_allowed=False,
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
                    raise HttpFetchError("timeout", "AMap rate pacing exceeds the deadline")
                self._sleep(wait)
        self._last_request = self._now()

    @staticmethod
    def _photos_for_poi(poi: dict) -> list[dict]:
        """Collect photo objects from the documented and defensive locations.

        The public docs describe POI-level ``photos``; some SDK/API payloads in
        the wild have placed the same field under business/navi metadata.  We
        accept both shapes, but do not scan arbitrary deeply nested objects.
        """
        containers: list[dict] = [poi]
        business = poi.get("business")
        if isinstance(business, dict):
            containers.append(business)
            navi = business.get("navi")
            if isinstance(navi, dict):
                containers.append(navi)
        photos: list[dict] = []
        seen: set[str] = set()
        for container in containers:
            value = container.get("photos")
            if isinstance(value, dict):
                value = [value]
            if not isinstance(value, list):
                continue
            for entry in value:
                if not isinstance(entry, dict):
                    continue
                url = normalize_https_url(_api_text(entry.get("url") or ""))
                if not url or url in seen:
                    continue
                seen.add(url)
                photos.append({**entry, "url": url})
        return photos

    @staticmethod
    def _source_url(poi_id: str, poi_name: str) -> str:
        if poi_id:
            return f"https://www.amap.com/ssr/place?id={quote(poi_id, safe='')}"
        return f"https://www.amap.com/search?query={quote(poi_name, safe='')}"

    def search(
        self,
        keyword: str,
        *,
        deadline: float,
        page_size: int = 5,
    ) -> AmapSearchResult:
        keyword = (keyword or "").strip()
        if not self.enabled:
            return AmapSearchResult("disabled", (), "AMAP_KEY_MISSING")
        if not keyword:
            return AmapSearchResult("empty", ())
        try:
            self._throttle(deadline)
            payload = self.http.get_json(
                AMAP_PLACE_TEXT_URL,
                deadline=deadline,
                params={
                    "key": self.api_key,
                    "keywords": keyword,
                    "show_fields": "photos",
                    "page_size": max(1, min(int(page_size), 25)),
                    "page_num": 1,
                },
                max_bytes=2_000_000,
            )
        except HttpFetchError as exc:
            status: SourceStatus = {
                "timeout": "timeout",
                "rate_limited": "rate_limited",
            }.get(exc.kind, "error")
            reason = {
                "timeout": "PROVIDER_TIMEOUT",
                "rate_limited": "PROVIDER_RATE_LIMITED",
                "http": "PROVIDER_HTTP_ERROR",
                "network": "PROVIDER_NETWORK_ERROR",
                "decode": "PROVIDER_RESPONSE_INVALID",
                "too_large": "PROVIDER_RESPONSE_TOO_LARGE",
                "disallowed": "PROVIDER_URL_DISALLOWED",
            }.get(exc.kind, "PROVIDER_ERROR")
            return AmapSearchResult(status, (), reason)

        if str(payload.get("status", "")) != "1":
            infocode = str(payload.get("infocode", "")).strip()
            if infocode in _RATE_LIMIT_INFOCODES:
                status = "rate_limited"
            elif infocode in _DISABLED_INFOCODES:
                status = "disabled"
            elif infocode in _TIMEOUT_INFOCODES:
                status = "timeout"
            else:
                status = "error"
            reason = f"AMAP_{infocode}" if infocode else "AMAP_API_ERROR"
            return AmapSearchResult(status, (), reason)

        raw_pois = payload.get("pois", [])
        if isinstance(raw_pois, dict):
            raw_pois = [raw_pois]
        if not isinstance(raw_pois, list):
            return AmapSearchResult("error", (), "AMAP_RESPONSE_INVALID")

        photos: list[AmapPhoto] = []
        for poi in raw_pois:
            if not isinstance(poi, dict):
                continue
            poi_name = _api_text(poi.get("name"))
            poi_id = _api_text(poi.get("id"))
            if not poi_name and not poi_id:
                continue
            poi_photos = self._photos_for_poi(poi)
            if not poi_photos:
                continue
            source_url = self._source_url(poi_id, poi_name)
            for entry in poi_photos:
                url = _api_text(entry.get("url"))
                if not url:
                    continue
                title = _api_text(entry.get("title")) or poi_name or "高德地图 POI 照片"
                photos.append(AmapPhoto(
                    poi_id=poi_id,
                    poi_name=poi_name,
                    title=title[:300],
                    photo_url=url,
                    source_url=source_url,
                    address=_api_text(poi.get("address")),
                    pname=_api_text(poi.get("pname")),
                    cityname=_api_text(poi.get("cityname")),
                    adname=_api_text(poi.get("adname")),
                    location=_api_text(poi.get("location")),
                ))

        if photos:
            return AmapSearchResult("ok", tuple(photos))
        return AmapSearchResult("empty", ())
