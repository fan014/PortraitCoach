"""Internal source/candidate models shared by adapters, dedupe and backend."""
from __future__ import annotations

from dataclasses import dataclass
from typing import Literal

from portraitcoach_api.schemas import Rights

SourceStatus = Literal["ok", "partial", "empty", "disabled", "timeout", "rate_limited", "error"]
LocationMatch = Literal["matched", "similar_scene", "unknown"]


@dataclass(frozen=True)
class SourceItem:
    """One normalized hit before group-specific location/rights decisions."""

    provider_id: str
    external_id: str
    title: str
    source_url: str
    thumbnail_url: str | None
    author: str | None
    license_short_name: str | None
    license_url: str | None
    description: str | None
    categories: tuple[str, ...]
    content_sha1: str | None
    width: int | None
    height: int | None
    mime: str | None
    media_url: str | None
    media_width: int | None
    media_height: int | None
    media_mime: str | None
    query: str | None = None


@dataclass(frozen=True)
class SourceSearchResult:
    items: tuple[SourceItem, ...]
    status: SourceStatus
    reason_code: str | None = None


@dataclass
class FoundCandidate:
    provider_id: str
    external_id: str
    title: str
    source_url: str
    thumbnail_url: str | None
    author: str | None
    rights: Rights
    location_match: LocationMatch
    location_evidence: str | None
    content_sha1: str | None
    original_width: int | None
    original_height: int | None
    media_url: str | None
    media_key: str | None = None
    query: str | None = None
    portrait_cue: bool = False
    portrait_query: bool = False
