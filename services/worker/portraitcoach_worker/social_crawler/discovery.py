"""Discovery adapters: 360 public image index, Xiaohongshu note pages, URL rules."""
from __future__ import annotations

import hashlib
import html as html_lib
import json
import re
import urllib.parse
from dataclasses import dataclass
from typing import Any, Iterable

from ..http_client import HttpFetchError
from ..textutil import clean_text
from .http import PublicHttpClient
from .queries import PLATFORM_DOMAINS

IMAGE_INDEX_URL = "https://image.so.com/j"
INDEX_ALLOWED_HOSTS = ("image.so.com",)
XHS_ALLOWED_HOSTS = ("xiaohongshu.com",)
PREVIEW_ALLOWED_HOSTS = ("qhimgs1.com", "qhimgs.com", "xhscdn.com")

_XHS_NOTE_RE = re.compile(r"/(?:explore|discovery/item)/([0-9a-fA-F]{24})(?:/|$)")
_DOUYIN_POST_RE = re.compile(r"/(video|note)/(\d{8,})(?:/|$)")
_INSTAGRAM_POST_RE = re.compile(r"/(p|reel|tv)/([A-Za-z0-9_-]+)(?:/|$)")
_WEIBO_POST_RE = re.compile(r"/(?:detail|status)/([A-Za-z0-9]+)(?:/|$)")
_HASHTAG_RE = re.compile(r"#([^#\s@]{1,30})")
_TRACKING_PARAMS = frozenset({
    "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
    "spm", "from", "share_from", "source", "share_token",
})


def normalize_http_url(value: object, *, prefer_https: bool = True) -> str | None:
    if value is None:
        return None
    text = clean_text(value).strip()
    if not text:
        return None
    if text.startswith("//"):
        text = "https:" + text
    parts = urllib.parse.urlsplit(text)
    if parts.scheme.lower() not in {"http", "https"} or not parts.hostname:
        return None
    scheme = "https" if prefer_https else parts.scheme.lower()
    host = parts.hostname.lower().rstrip(".")
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    port = parts.port
    netloc = host if port in (None, 80, 443) else f"{host}:{port}"
    path = parts.path or "/"
    return urllib.parse.urlunsplit((scheme, netloc, path, parts.query, ""))


def _canonical_web_url(url: str) -> str:
    parts = urllib.parse.urlsplit(url)
    pairs = urllib.parse.parse_qsl(parts.query, keep_blank_values=True)
    filtered = [(key, value) for key, value in pairs if key.lower() not in _TRACKING_PARAMS]
    return urllib.parse.urlunsplit(("https", parts.netloc, parts.path or "/", urllib.parse.urlencode(filtered), ""))


def platform_for_host(hostname: str | None) -> str:
    host = (hostname or "").lower().rstrip(".")
    for platform in ("xiaohongshu", "douyin", "instagram", "weibo"):
        domain = PLATFORM_DOMAINS[platform]
        if domain and (host == domain or host.endswith("." + domain)):
            return platform
    return "web"


def canonical_source_link(link: object) -> tuple[str, str, str, str] | None:
    """Return (platform, canonical_url, post_id, content_type) or None."""
    url = normalize_http_url(link)
    if not url:
        return None
    parts = urllib.parse.urlsplit(url)
    host = (parts.hostname or "").lower()
    native = platform_for_host(host)

    if native == "xiaohongshu":
        match = _XHS_NOTE_RE.search(parts.path)
        if not match:
            return None
        post_id = match.group(1).lower()
        return native, f"https://www.xiaohongshu.com/explore/{post_id}", post_id, "image_post"

    if native == "douyin":
        match = _DOUYIN_POST_RE.search(parts.path)
        if not match:
            return None
        kind, post_id = match.group(1), match.group(2)
        content_type = "image_post" if kind == "note" else "video_post"
        return native, f"https://www.douyin.com/{kind}/{post_id}", post_id, content_type

    if native == "instagram":
        match = _INSTAGRAM_POST_RE.search(parts.path)
        if not match:
            return None
        kind, shortcode = match.group(1).lower(), match.group(2)
        content_type = "image_post" if kind == "p" else "video_post"
        return native, f"https://www.instagram.com/{kind}/{shortcode}/", shortcode, content_type

    if native == "weibo":
        clean = _canonical_web_url(url)
        match = _WEIBO_POST_RE.search(parts.path)
        post_id = match.group(1) if match else hashlib.sha1(clean.encode("utf-8")).hexdigest()[:16]
        return native, clean, post_id, "unknown"

    clean = _canonical_web_url(url)
    post_id = hashlib.sha1(clean.encode("utf-8")).hexdigest()[:16]
    return "web", clean, post_id, "unknown"


def parse_hashtags(text: str) -> tuple[str, ...]:
    tags: list[str] = []
    for match in _HASHTAG_RE.finditer(text or ""):
        tag = match.group(1).strip().strip(".,;:!?，。；：！？")
        if tag and tag not in tags:
            tags.append(tag)
    return tuple(tags)


def _int_or_none(value: object) -> int | None:
    if value is None or value == "":
        return None
    try:
        parsed = int(float(str(value).replace(",", "")))
    except (TypeError, ValueError):
        return None
    return parsed if parsed > 0 else None


def parse_count(value: object) -> int | None:
    """Parse Xiaohongshu-style counts such as ``2694`` or ``1.2万``."""
    if value is None:
        return None
    text = str(value).strip().replace(",", "")
    if not text:
        return None
    multiplier = 1.0
    if text.lower().endswith("w"):
        text, multiplier = text[:-1], 10_000.0
    elif text.endswith("万"):
        text, multiplier = text[:-1], 10_000.0
    elif text.lower().endswith("k"):
        text, multiplier = text[:-1], 1_000.0
    try:
        parsed = int(float(text) * multiplier)
    except ValueError:
        return None
    return parsed if parsed > 0 else None


def _mime_from_item(value: object, media_url: str | None) -> str | None:
    label = str(value or "").strip().lower()
    mapping = {
        "jpeg": "image/jpeg", "jpg": "image/jpeg", "png": "image/png",
        "webp": "image/webp", "gif": "image/gif",
    }
    if label in mapping:
        return mapping[label]
    path = urllib.parse.urlsplit(media_url or "").path.lower()
    for suffix, mime in ((".jpg", "image/jpeg"), (".jpeg", "image/jpeg"), (".png", "image/png"),
                         (".webp", "image/webp"), (".gif", "image/gif")):
        if path.endswith(suffix):
            return mime
    return None


@dataclass(frozen=True)
class RawImage:
    discovery_id: str
    platform: str
    source_url: str
    post_id: str
    content_type: str
    title: str
    description: str
    tags: tuple[str, ...]
    author: str | None
    preview_url: str | None
    media_url: str | None
    media_id: str
    width: int | None
    height: int | None
    mime: str | None
    query: str
    target_id: str
    published_at: str | None = None
    liked_count: int | None = None
    collected_count: int | None = None
    comment_count: int | None = None
    share_count: int | None = None
    expanded_from_note: bool = False
    fetched_via: str = "360_image_index"

    @property
    def media_key(self) -> str:
        identity = self.media_id or hashlib.sha1((self.media_url or self.preview_url or "").encode("utf-8")).hexdigest()
        return f"{self.platform}:{self.post_id}:{identity}"

    @property
    def evidence_text(self) -> str:
        return " ".join(
            part for part in (self.title, self.description, *self.tags) if part
        ).strip()


def parse_360_response(
    payload: object,
    *,
    requested_platform: str,
    query: str,
    target_id: str,
    limit: int | None = None,
) -> list[RawImage]:
    if not isinstance(payload, dict):
        raise ValueError("360 image index response was not an object")
    items = payload.get("list")
    if not isinstance(items, list):
        raise ValueError("360 image index response has no list")

    results: list[RawImage] = []
    for item in items:
        if not isinstance(item, dict):
            continue
        canonical = canonical_source_link(item.get("link"))
        if canonical is None:
            continue
        platform, source_url, post_id, content_type = canonical
        if requested_platform != "web" and platform != requested_platform:
            continue
        if requested_platform == "web" and platform != "web":
            # Social posts found by an unrestricted web query are picked up by
            # their own platform query instead of being counted twice here.
            continue

        media_url = normalize_http_url(item.get("img") or item.get("imgurl"))
        preview_url = normalize_http_url(item.get("_thumb") or item.get("thumb") or item.get("thumb_bak"))
        if not media_url and not preview_url:
            continue
        title = clean_text(item.get("title") or item.get("litetitle") or "")
        description = clean_text(item.get("litetitle") or "")
        tags = parse_hashtags(f"{title} {description}")
        media_id = str(item.get("id") or "").strip()
        if not media_id:
            media_id = hashlib.sha1(
                f"{source_url}|{media_url or preview_url}".encode("utf-8")
            ).hexdigest()[:24]
        results.append(RawImage(
            discovery_id=media_id,
            platform=platform,
            source_url=source_url,
            post_id=post_id,
            content_type=content_type,
            title=title or "未命名公开图片",
            description=description,
            tags=tags,
            author=None,
            preview_url=preview_url,
            media_url=media_url,
            media_id=media_id,
            width=_int_or_none(item.get("width")),
            height=_int_or_none(item.get("height")),
            mime=_mime_from_item(item.get("imgtype"), media_url),
            query=query,
            target_id=target_id,
        ))
        if limit is not None and len(results) >= limit:
            break
    return results


def fetch_360_page(
    client: PublicHttpClient,
    *,
    query: str,
    requested_platform: str,
    target_id: str,
    page: int,
    page_size: int,
    deadline: float,
) -> list[RawImage]:
    params = urllib.parse.urlencode({
        "q": query,
        "src": "srp",
        "sn": max(0, page),
        "pn": max(5, page_size),
    })
    response = client.get(
        f"{IMAGE_INDEX_URL}?{params}",
        allowed_suffixes=INDEX_ALLOWED_HOSTS,
        deadline=deadline,
        max_bytes=2_000_000,
        accept="application/json, application/javascript;q=0.9, */*;q=0.1",
        extra_headers={"Referer": "https://image.so.com/"},
    )
    try:
        payload = json.loads(response.data.decode("utf-8-sig", errors="replace"))
    except (ValueError, UnicodeDecodeError) as exc:
        raise HttpFetchError("decode", "360 image index returned invalid JSON") from exc
    try:
        return parse_360_response(
            payload,
            requested_platform=requested_platform,
            query=query,
            target_id=target_id,
            limit=page_size,
        )
    except ValueError as exc:
        raise HttpFetchError("decode", str(exc)) from exc


@dataclass(frozen=True)
class XhsImage:
    file_id: str
    preview_url: str | None
    media_url: str | None
    width: int | None
    height: int | None


@dataclass(frozen=True)
class XhsNote:
    note_id: str
    title: str
    description: str
    author: str | None
    tags: tuple[str, ...]
    images: tuple[XhsImage, ...]
    published_at: str | None
    liked_count: int | None
    collected_count: int | None
    comment_count: int | None
    share_count: int | None


def _html_unescape(value: str) -> str:
    return html_lib.unescape(value)


def extract_xhs_state(html_text: str) -> dict[str, Any]:
    marker = re.search(r"window\.__INITIAL_STATE__\s*=\s*", html_text)
    if not marker:
        raise ValueError("Xiaohongshu page did not contain __INITIAL_STATE__")
    raw = html_text[marker.end():]
    end = raw.find("</script>")
    if end >= 0:
        raw = raw[:end]
    raw = raw.strip().rstrip(";")
    raw = re.sub(r"new\s+(?:Set|Map)\s*\([^()]*\)", "[]", raw)
    raw = re.sub(r"new\s+Date\s*\([^()]*\)", "null", raw)
    raw = re.sub(r"(?<=[:\[,])\s*undefined(?=\s*[,}\]])", " null", raw)
    raw = re.sub(r":\s*void\s+0(?=\s*[,}\]])", ": null", raw)
    try:
        state = json.loads(raw)
    except (ValueError, TypeError) as exc:
        raise ValueError("Xiaohongshu __INITIAL_STATE__ was not parseable") from exc
    if not isinstance(state, dict):
        raise ValueError("Xiaohongshu state was not an object")
    return state


def parse_xhs_note(html_text: str, expected_id: str) -> XhsNote | None:
    state = extract_xhs_state(html_text)
    note_state = state.get("note") if isinstance(state.get("note"), dict) else {}
    detail_map = note_state.get("noteDetailMap") if isinstance(note_state.get("noteDetailMap"), dict) else {}
    entry = detail_map.get(expected_id)
    if not isinstance(entry, dict):
        for candidate in detail_map.values():
            if isinstance(candidate, dict) and isinstance(candidate.get("note"), dict):
                if str(candidate["note"].get("noteId") or "").lower() == expected_id.lower():
                    entry = candidate
                    break
    if not isinstance(entry, dict) or not isinstance(entry.get("note"), dict):
        return None
    note = entry["note"]
    note_id = str(note.get("noteId") or expected_id).lower()

    images: list[XhsImage] = []
    raw_images = note.get("imageList")
    if isinstance(raw_images, list):
        for position, image in enumerate(raw_images):
            if not isinstance(image, dict):
                continue
            scenes: dict[str, str | None] = {}
            info_list = image.get("infoList")
            if isinstance(info_list, list):
                for entry_info in info_list:
                    if not isinstance(entry_info, dict):
                        continue
                    scene = str(entry_info.get("imageScene") or "")
                    url = normalize_http_url(entry_info.get("url"))
                    if scene and url and scene not in scenes:
                        scenes[scene] = url
            preview = (
                scenes.get("WB_PRV")
                or normalize_http_url(image.get("urlPre"))
                or normalize_http_url(image.get("urlDefault"))
            )
            media = (
                scenes.get("WB_DFT")
                or normalize_http_url(image.get("urlDefault"))
                or preview
            )
            if not preview and not media:
                continue
            file_id = str(image.get("fileId") or f"image-{position}")
            images.append(XhsImage(
                file_id=file_id,
                preview_url=preview,
                media_url=media,
                width=_int_or_none(image.get("width")),
                height=_int_or_none(image.get("height")),
            ))

    raw_tags = note.get("tagList")
    tags: list[str] = []
    if isinstance(raw_tags, list):
        for tag in raw_tags:
            if isinstance(tag, dict):
                name = clean_text(tag.get("name") or tag.get("title") or "")
            else:
                name = clean_text(tag)
            if name and name not in tags:
                tags.append(name)

    author = None
    if isinstance(note.get("user"), dict):
        author = clean_text(note["user"].get("nickname") or note["user"].get("name") or "") or None
    interaction = note.get("interactInfo") if isinstance(note.get("interactInfo"), dict) else {}
    published_at = None
    timestamp = _int_or_none(note.get("time"))
    if timestamp:
        try:
            from datetime import datetime, timezone
            moment = timestamp / 1000 if timestamp > 10_000_000_000 else timestamp
            published_at = datetime.fromtimestamp(moment, tz=timezone.utc).isoformat()
        except (OverflowError, OSError, ValueError):
            published_at = None

    title = clean_text(note.get("title") or "")
    description = clean_text(note.get("desc") or "")
    return XhsNote(
        note_id=note_id,
        title=title,
        description=description,
        author=author,
        tags=tuple(tags),
        images=tuple(images),
        published_at=published_at,
        liked_count=parse_count(interaction.get("likedCount")),
        collected_count=parse_count(interaction.get("collectedCount")),
        comment_count=parse_count(interaction.get("commentCount")),
        share_count=parse_count(interaction.get("shareCount")),
    )


def fetch_xhs_note(
    client: PublicHttpClient,
    *,
    post_id: str,
    deadline: float,
    max_bytes: int = 1_500_000,
) -> tuple[XhsNote | None, str | None]:
    url = f"https://www.xiaohongshu.com/explore/{post_id}"
    try:
        response = client.get(
            url,
            allowed_suffixes=XHS_ALLOWED_HOSTS,
            deadline=deadline,
            max_bytes=max_bytes,
            accept="text/html,application/xhtml+xml;q=0.9,*/*;q=0.1",
        )
    except HttpFetchError as exc:
        return None, f"http_{exc.kind}"
    path = urllib.parse.urlsplit(response.final_url).path
    if "/login" in path:
        return None, "login_required"
    if "/404" in path or "error_code=" in response.final_url:
        return None, "unavailable"
    if "html" not in (response.content_type or "").lower():
        return None, "unexpected_content_type"
    try:
        note = parse_xhs_note(response.data.decode("utf-8", errors="replace"), post_id)
    except ValueError:
        return None, "parse_error"
    if note is None:
        return None, "unavailable"
    return note, None


def xhs_note_to_raw_images(
    note: XhsNote,
    index_hits: Iterable[RawImage],
    *,
    max_images: int = 9,
) -> list[RawImage]:
    """Expand a public note into one RawImage per photo, preserving index evidence."""
    hits = list(index_hits)
    if not hits or not note.images:
        return []
    seed = hits[0]
    merged_title = note.title or seed.title
    title = merged_title or seed.title or "未命名小红书笔记"
    description_parts: list[str] = []
    for part in (seed.title, seed.description, note.title, note.description):
        cleaned = clean_text(part or "")
        if cleaned and cleaned not in description_parts:
            description_parts.append(cleaned)
    description = " ".join(description_parts)
    tags = tuple(dict.fromkeys((*note.tags, *seed.tags)))
    source_url = f"https://www.xiaohongshu.com/explore/{note.note_id}"
    images = list(note.images[:max_images])
    results: list[RawImage] = []
    for position, image in enumerate(images):
        preview_url = image.preview_url
        if not preview_url and len(images) == 1:
            preview_url = seed.preview_url
        results.append(RawImage(
            discovery_id=f"xhs-note:{note.note_id}:{image.file_id}",
            platform="xiaohongshu",
            source_url=source_url,
            post_id=note.note_id,
            content_type="image_post",
            title=title,
            description=description,
            tags=tags,
            author=note.author or seed.author,
            preview_url=preview_url,
            media_url=image.media_url or preview_url,
            media_id=image.file_id,
            width=image.width or (seed.width if position == 0 else None),
            height=image.height or (seed.height if position == 0 else None),
            mime="image/jpeg",
            query=seed.query,
            target_id=seed.target_id,
            published_at=note.published_at,
            liked_count=note.liked_count,
            collected_count=note.collected_count,
            comment_count=note.comment_count,
            share_count=note.share_count,
            expanded_from_note=True,
            fetched_via="xiaohongshu_public_note",
        ))
    return results
