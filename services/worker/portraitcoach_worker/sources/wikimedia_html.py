"""HTML crawling mode for Wikimedia Commons.

The normal Commons adapter uses the public MediaWiki APIs.  This module is the
explicitly requested HTML fallback: it fetches public Special:MediaSearch pages
and file description pages, parses the embedded search data and the rendered
license templates, and never calls ``api.php``/``rest.php``.

It still follows the project's courtesy rules: project User-Agent, one request
at a time, configurable request interval, bounded page counts, and no login,
cookie or anti-bot bypass.
"""
from __future__ import annotations

import html as html_lib
import json
import logging
import re
from dataclasses import dataclass
from html.parser import HTMLParser
from typing import Iterable
from urllib.parse import unquote, urlencode

from portraitcoach_api.schemas import ProviderCapability

from ..http_client import HttpFetchError
from ..models import SourceItem, SourceSearchResult
from ..rights import normalize_https_url
from ..textutil import clean_text
from .wikimedia import (
    SUPPORTED_MIME,
    WikimediaCommonsSource,
    _display_title,
    _failure_status,
    _reason_code,
)

MEDIA_SEARCH_URL = "https://commons.wikimedia.org/wiki/Special:MediaSearch"
logger = logging.getLogger(__name__)

_SUPPORTED_MEDIA_MIMES = frozenset(SUPPORTED_MIME)
_VOID_TAGS = frozenset({
    "area", "base", "br", "col", "embed", "hr", "img", "input",
    "link", "meta", "param", "source", "track", "wbr",
})
_THUMB_WIDTH_RE = re.compile(r"/\d+px-")


class MediaSearchError(ValueError):
    """Raised when the MediaSearch HTML reports a search failure."""

    def __init__(self, message: str, *, busy: bool = False) -> None:
        super().__init__(message)
        self.busy = busy


@dataclass(frozen=True)
class MediaSearchHit:
    title: str
    page_id: str
    source_url: str
    thumbnail_url: str | None
    media_url: str | None
    media_width: int | None
    media_height: int | None
    width: int | None
    height: int | None
    mime: str | None
    snippet: str | None
    index: int | None = None


@dataclass(frozen=True)
class FilePageMetadata:
    license_short_name: str | None
    license_url: str | None
    author: str | None
    source_text: str | None
    categories: tuple[str, ...]


class _ScriptCollector(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.scripts: list[str] = []
        self._current: list[str] | None = None

    def handle_starttag(self, tag: str, attrs) -> None:
        if tag == "script":
            self._current = []

    def handle_data(self, data: str) -> None:
        if self._current is not None:
            self._current.append(data)

    def handle_endtag(self, tag: str) -> None:
        if tag == "script" and self._current is not None:
            self.scripts.append("".join(self._current))
            self._current = None


def _strip_html(value: str) -> str:
    parts: list[str] = []

    class _Text(HTMLParser):
        def handle_data(self, data: str) -> None:
            parts.append(data)

    parser = _Text(convert_charrefs=True)
    try:
        parser.feed(value)
        parser.close()
    except Exception:
        return clean_text(html_lib.unescape(value))
    return clean_text(" ".join(parts))


def _result_config(html_text: str) -> dict:
    collector = _ScriptCollector()
    collector.feed(html_text)
    for script in collector.scripts:
        marker = script.find("RLCONF=")
        if marker < 0:
            continue
        start = marker + len("RLCONF=")
        try:
            obj, _ = json.JSONDecoder().raw_decode(script[start:])
        except (json.JSONDecodeError, ValueError) as exc:
            raise ValueError("Commons MediaSearch RLCONF was not valid JSON") from exc
        if isinstance(obj, dict):
            return obj
    raise ValueError("Commons MediaSearch page did not contain RLCONF")


def _thumbnail_at_width(thumb_url: str | None, target_width: int) -> str | None:
    if not thumb_url:
        return None
    target = max(1, min(target_width, 1280))
    rewritten = _THUMB_WIDTH_RE.sub(f"/{target}px-", thumb_url, count=1)
    return normalize_https_url(rewritten)


def parse_media_search_page(html_text: str) -> tuple[MediaSearchHit, ...]:
    """Parse the server-rendered MediaSearch HTML and its embedded data."""
    obj = _result_config(html_text)
    data = obj.get("sdmsInitialSearchResults")
    if not isinstance(data, dict):
        raise ValueError("Commons MediaSearch page has no initial search data")
    if data.get("hasApiError"):
        message = _strip_html(data.get("apiErrorMsgHtml") or "") or "Commons MediaSearch reported an API error"
        raise MediaSearchError(message, busy="too busy" in message.lower())
    raw_results = data.get("results")
    if isinstance(raw_results, dict):
        pages = list(raw_results.values())
    elif isinstance(raw_results, list):
        pages = raw_results
    else:
        pages = []
    pages = [page for page in pages if isinstance(page, dict)]
    pages.sort(key=lambda page: (
        page.get("index") if isinstance(page.get("index"), int) else 10**9
    ))

    hits: list[MediaSearchHit] = []
    for page in pages:
        title = page.get("title")
        if not isinstance(title, str) or not title.startswith("File:"):
            continue
        imageinfo = page.get("imageinfo")
        if not isinstance(imageinfo, list) or not imageinfo or not isinstance(imageinfo[0], dict):
            continue
        info = imageinfo[0]
        mime = str(info.get("mime") or "").lower() or None
        width = info.get("width") if isinstance(info.get("width"), int) else None
        height = info.get("height") if isinstance(info.get("height"), int) else None
        thumb_url = normalize_https_url(info.get("thumburl"))
        original_url = normalize_https_url(info.get("url"))
        if not thumb_url and not original_url:
            continue
        responsive = info.get("responsiveUrls")
        preview_target = min(500, width) if width else 500
        # Wikimedia rejects thumbnail requests at or above the original width.
        # Small originals are therefore used directly, which also avoids
        # requesting an upscaled thumbnail.
        if width and width <= 500 and original_url:
            preview = original_url
        else:
            preview = thumb_url
            if isinstance(responsive, dict):
                preview = normalize_https_url(responsive.get("2")) or preview
        target = min(1280, width) if width else 1280
        if width and width <= 1280 and original_url:
            media_url = original_url
        else:
            media_url = _thumbnail_at_width(thumb_url, target)
        if not media_url:
            media_url = original_url or _thumbnail_at_width(thumb_url, preview_target)
        if not preview:
            preview = _thumbnail_at_width(thumb_url, preview_target)
        source_url = normalize_https_url(info.get("descriptionurl") or page.get("fullurl"))
        if not source_url:
            continue
        snippet = page.get("snippet")
        snippet_text = _strip_html(snippet) if isinstance(snippet, str) else None
        page_id = page.get("pageid") or title
        index = page.get("index") if isinstance(page.get("index"), int) else None
        hits.append(MediaSearchHit(
            title=title,
            page_id=str(page_id),
            source_url=source_url,
            thumbnail_url=preview,
            media_url=media_url,
            media_width=target if media_url else None,
            media_height=(
                round(height * target / width)
                if width and height and target and media_url else None
            ),
            width=width,
            height=height,
            mime=mime,
            snippet=snippet_text or None,
            index=index,
        ))
    return tuple(hits)


class _FilePageParser(HTMLParser):
    _FIELD_IDS = {
        "fileinfotpl_aut": "author",
        "fileinfotpl_src": "source",
    }
    _LICENSE_SHORT_CLASS = "licensetpl_short"
    _LICENSE_URL_CLASS = "licensetpl_link"

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.license_short_name: str | None = None
        self.license_url: str | None = None
        self.author: str | None = None
        self.source_text: str | None = None
        self.categories: list[str] = []
        self._pending_field: str | None = None
        self._capture_kind: str | None = None
        self._capture_tag: str | None = None
        self._capture_depth = 0
        self._buffer: list[str] = []
        self._category_href: str | None = None

    def _begin_capture(self, kind: str, tag: str, *, category_href: str | None = None) -> None:
        self._capture_kind = kind
        self._capture_tag = tag
        self._capture_depth = 1
        self._buffer = []
        self._category_href = category_href

    def _finish_capture(self) -> None:
        text = clean_text(" ".join(self._buffer))
        kind = self._capture_kind
        if kind == "license_short" and self.license_short_name is None and text:
            self.license_short_name = text
        elif kind == "license_url" and self.license_url is None and text:
            self.license_url = normalize_https_url(text)
        elif kind == "author" and self.author is None and text:
            self.author = text[:300]
        elif kind == "source" and self.source_text is None and text:
            self.source_text = text[:300]
        elif kind == "category" and self._category_href:
            # Use the canonical title from the link target; the visible text
            # can be localised or truncated.
            slug = unquote(self._category_href.split("/wiki/Category:", 1)[1])
            self.categories.append(slug.replace("_", " ")[:200])
        self._capture_kind = None
        self._capture_tag = None
        self._capture_depth = 0
        self._buffer = []
        self._category_href = None

    def handle_starttag(self, tag: str, attrs) -> None:
        attr = dict(attrs)
        if self._capture_kind is not None:
            if tag not in _VOID_TAGS:
                self._capture_depth += 1
            return
        if tag == "td":
            field = self._FIELD_IDS.get(attr.get("id", ""))
            if field is not None:
                self._pending_field = field
                return
            if self._pending_field is not None:
                self._begin_capture(self._pending_field, tag)
                self._pending_field = None
                return
        if tag == "span":
            classes = set((attr.get("class") or "").split())
            if self._LICENSE_SHORT_CLASS in classes and self.license_short_name is None:
                self._begin_capture("license_short", tag)
                return
            if self._LICENSE_URL_CLASS in classes and self.license_url is None:
                self._begin_capture("license_url", tag)
                return
        if tag == "a":
            href = attr.get("href", "")
            if href.startswith("/wiki/Category:"):
                self._begin_capture("category", tag, category_href=href)

    def handle_data(self, data: str) -> None:
        if self._capture_kind is not None:
            self._buffer.append(data)

    def handle_endtag(self, tag: str) -> None:
        if self._capture_kind is None:
            return
        if tag in _VOID_TAGS:
            return
        self._capture_depth -= 1
        if self._capture_depth <= 0:
            self._finish_capture()


def parse_file_page(html_text: str) -> FilePageMetadata:
    """Extract the rendered license/author fields from a Commons file page."""
    parser = _FilePageParser()
    parser.feed(html_text)
    parser.close()
    # Preserve first-seen category order while dropping duplicates.
    categories = tuple(dict.fromkeys(parser.categories))
    return FilePageMetadata(
        license_short_name=parser.license_short_name,
        license_url=parser.license_url,
        author=parser.author,
        source_text=parser.source_text,
        categories=categories,
    )


class WikimediaCommonsHtmlSource(WikimediaCommonsSource):
    """Commons source that crawls public HTML pages instead of using the API."""

    def __init__(
        self,
        media_dir,
        *,
        max_file_pages: int = 8,
        **kwargs,
    ) -> None:
        super().__init__(media_dir, **kwargs)
        self.max_file_pages = max(1, max_file_pages)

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
                    "公开 MediaSearch 与文件页 HTML 解析；不调用 api.php；"
                    "NC/ND 许可不作为可衍生内容"
                    if self.enabled
                    else "来源已被配置关闭"
                ),
            )
        ]

    def _get_html(self, url: str, *, deadline: float, max_bytes: int = 2_000_000) -> str:
        self._throttle(deadline)
        data, content_type, _ = self.http.get_bytes(
            url,
            deadline=deadline,
            max_bytes=max_bytes,
            accept="text/html",
        )
        if "html" not in (content_type or "").lower():
            raise HttpFetchError("decode", "Commons HTML page had unexpected content type")
        return data.decode("utf-8", errors="replace")

    def _search_page(self, query: str, *, deadline: float) -> tuple[MediaSearchHit, ...]:
        query_string = urlencode({"search": query, "type": "image"})
        url = f"{MEDIA_SEARCH_URL}?{query_string}"
        try:
            page_html = self._get_html(url, deadline=deadline)
            return parse_media_search_page(page_html)
        except MediaSearchError as exc:
            if exc.busy:
                raise HttpFetchError("rate_limited", str(exc)) from exc
            raise HttpFetchError("decode", str(exc)) from exc
        except ValueError as exc:
            raise HttpFetchError("decode", "Commons MediaSearch HTML was not parseable") from exc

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

        hits_by_query: list[tuple[str, list[MediaSearchHit]]] = []
        query_successes = 0
        first_query_failure: HttpFetchError | None = None
        seen_titles: set[str] = set()
        for query in query_list:
            if self._now() >= deadline:
                first_query_failure = HttpFetchError("timeout", "deadline exceeded")
                break
            try:
                hits = self._search_page(query, deadline=deadline)
            except HttpFetchError as exc:
                logger.warning(
                    "commons html search failed kind=%s status=%s retry_after=%s",
                    exc.kind, exc.status, exc.retry_after,
                )
                first_query_failure = exc
                break
            query_successes += 1
            filtered: list[MediaSearchHit] = []
            for hit in hits:
                if hit.title in seen_titles:
                    continue
                if (hit.mime or "").lower() not in _SUPPORTED_MEDIA_MIMES:
                    continue
                seen_titles.add(hit.title)
                filtered.append(hit)
                if len(filtered) >= max(1, limit_per_query):
                    break
            hits_by_query.append((query, filtered))

        if not any(hits for _, hits in hits_by_query):
            if query_successes == 0 and first_query_failure is not None:
                return SourceSearchResult(
                    (), _failure_status(first_query_failure), _reason_code(first_query_failure)
                )
            if first_query_failure is not None:
                return SourceSearchResult((), "partial", _reason_code(first_query_failure))
            return SourceSearchResult((), "empty")

        # Interleave query results: each query gets representation while the
        # total number of file-page fetches remains bounded.
        selected: list[tuple[str, MediaSearchHit]] = []
        seen_selected: set[str] = set()
        index = 0
        while len(selected) < self.max_file_pages:
            added = False
            for query, hits in hits_by_query:
                if index >= len(hits):
                    continue
                hit = hits[index]
                if hit.title in seen_selected:
                    continue
                seen_selected.add(hit.title)
                selected.append((query, hit))
                added = True
                if len(selected) >= self.max_file_pages:
                    break
            if not added:
                break
            index += 1

        items_by_id: dict[str, SourceItem] = {}
        page_failures = 0
        first_page_failure: HttpFetchError | None = None
        for query, hit in selected:
            if self._now() >= deadline:
                first_page_failure = first_page_failure or HttpFetchError("timeout", "deadline exceeded")
                break
            try:
                page_html = self._get_html(hit.source_url, deadline=deadline)
                meta = parse_file_page(page_html)
            except HttpFetchError as exc:
                logger.warning(
                    "commons html file page failed kind=%s status=%s retry_after=%s",
                    exc.kind, exc.status, exc.retry_after,
                )
                page_failures += 1
                first_page_failure = first_page_failure or exc
                if exc.kind in {"rate_limited", "timeout"}:
                    break
                continue
            except ValueError as exc:
                page_failures += 1
                first_page_failure = first_page_failure or HttpFetchError(
                    "decode",
                    "Commons file page HTML was not parseable",
                )
                logger.warning("commons html file page parse failed: %s", exc)
                continue

            if (hit.mime or "").lower() not in _SUPPORTED_MEDIA_MIMES:
                continue
            if not hit.source_url or not hit.media_url or not hit.thumbnail_url:
                continue
            external_id = hit.page_id or hit.title
            if external_id in items_by_id:
                continue
            items_by_id[external_id] = SourceItem(
                provider_id=self.provider_id,
                external_id=external_id,
                title=_display_title(hit.title),
                source_url=hit.source_url,
                thumbnail_url=hit.thumbnail_url,
                author=meta.author,
                license_short_name=meta.license_short_name,
                license_url=meta.license_url,
                description=hit.snippet,
                categories=meta.categories,
                content_sha1=None,
                width=hit.width,
                height=hit.height,
                mime=hit.mime,
                media_url=hit.media_url,
                media_width=hit.media_width,
                media_height=hit.media_height,
                media_mime=hit.mime,
                query=query,
            )

        items = tuple(items_by_id.values())
        failure = first_query_failure or first_page_failure
        if items:
            if failure is not None:
                return SourceSearchResult(items, "partial", _reason_code(failure))
            return SourceSearchResult(items, "ok")
        if page_failures and query_successes > 0 and first_page_failure is not None:
            if page_failures >= len(selected):
                return SourceSearchResult(
                    (), _failure_status(first_page_failure), _reason_code(first_page_failure)
                )
            return SourceSearchResult((), "partial", _reason_code(first_page_failure))
        if first_query_failure is not None:
            return SourceSearchResult((), "partial", _reason_code(first_query_failure))
        if first_page_failure is not None:
            return SourceSearchResult((), "partial", _reason_code(first_page_failure))
        return SourceSearchResult((), "empty")
