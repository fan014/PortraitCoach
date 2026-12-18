"""SearchBackend implementation backed by the official Pexels API.

Pexels is an optional international portrait source.  It is deliberately a
separate backend rather than being merged with the Commons backend: API access
and mainland-China reachability must be enabled/verified per deployment.  The
Pexels License permits free use and modification; provider-level license terms
are recorded on each candidate, and the app's cloud-processing flag remains
off.
"""
from __future__ import annotations

import os
from pathlib import Path

from portraitcoach_api.schemas import (
    CandidateGroup,
    CandidateInput,
    ProviderCapability,
    Rights,
    SearchBatch,
    SearchRequest,
    SourceReport,
)
from portraitcoach_api.search import SearchUnavailable

from .itinerary import PlannedGroup, parse_itinerary
from .relevance import query_has_person
from .sources.pexels import PEXELS_LICENSE_URL, PexelsPhoto, PexelsSearchResult, PexelsSource
from .textutil import find_alias_matches

DEFAULT_MAX_GROUPS = 8
DEFAULT_MAX_ITEMS_PER_GROUP = 6
DEFAULT_MAX_MEDIA_PER_GROUP = 4


def _env_bool(name: str, default: bool) -> bool:
    value = os.environ.get(name)
    if value is None:
        return default
    return value.strip().lower() not in {"0", "false", "no", "off", ""}


def _env_int(name: str, default: int) -> int:
    try:
        return int(os.environ.get(name, str(default)))
    except ValueError:
        return default


def _env_float(name: str, default: float) -> float:
    try:
        return float(os.environ.get(name, str(default)))
    except ValueError:
        return default


def _rights(photo: PexelsPhoto) -> Rights:
    attribution = " | ".join(part for part in (photo.author, "Pexels") if part)
    return Rights(
        status="verified",
        link_allowed=True,
        preview_allowed=True,
        download_allowed=True,
        derivation_allowed=True,
        cloud_processing_allowed=False,
        license_code="PEXELS",
        license_url=PEXELS_LICENSE_URL,
        attribution=attribution or None,
        expires_at=None,
    )


def _location(group: PlannedGroup, photo: PexelsPhoto) -> tuple[str, str | None]:
    # Pexels does not provide a structured location field.  Only explicit text
    # in the alt/title or photo page URL can ever justify ``matched``.
    evidence = " ".join(part for part in (photo.title, photo.source_url) if part)
    if group.place is not None and group.place_aliases:
        matches = find_alias_matches(
            evidence,
            [(alias, alias) for alias in group.place_aliases],
        )
        if matches:
            return "matched", f"Pexels 图片说明/链接提及「{matches[0].alias}」"
    if group.city_aliases:
        matches = find_alias_matches(
            evidence,
            [(alias, alias) for alias in group.city_aliases],
        )
        if matches:
            return "similar_scene", f"Pexels 仅匹配到城市「{matches[0].alias}」"
    if group.place is None and group.scene is None:
        return "unknown", None
    return "similar_scene", None


class PexelsBackend:
    def __init__(
        self,
        source: PexelsSource,
        *,
        max_groups: int = DEFAULT_MAX_GROUPS,
        max_items_per_group: int = DEFAULT_MAX_ITEMS_PER_GROUP,
        max_media_per_group: int = DEFAULT_MAX_MEDIA_PER_GROUP,
        min_fallback_results: int = 2,
    ) -> None:
        self.source = source
        self.max_groups = max_groups
        self.max_items_per_group = max_items_per_group
        self.max_media_per_group = max_media_per_group
        self.min_fallback_results = min_fallback_results

    def capabilities(self) -> list[ProviderCapability]:
        return self.source.capabilities()

    def search(self, query: SearchRequest, *, deadline: int) -> SearchBatch:
        if not self.source.enabled:
            raise SearchUnavailable
        provider_id = self.source.provider_id
        requested = list(query.providers) if query.providers is not None else None
        if requested is not None and provider_id not in requested:
            raise SearchUnavailable

        plan = parse_itinerary(
            query.itinerary_text,
            styles=query.preferences.styles,
            shot=query.preferences.shot,
        )
        groups_plan = list(plan.groups[: self.max_groups])
        planned: list[tuple[PlannedGroup, list[tuple[PexelsPhoto, CandidateInput]]]] = []
        results: list[PexelsSearchResult] = []
        had_failure = False
        any_success = False
        first_failure: PexelsSearchResult | None = None

        def note(result: PexelsSearchResult) -> None:
            nonlocal had_failure, any_success, first_failure
            results.append(result)
            if result.status in {"ok", "empty", "partial"}:
                any_success = True
            if result.status in {"partial", "timeout", "rate_limited", "disabled", "error"}:
                had_failure = True
                if first_failure is None:
                    first_failure = result

        for group in groups_plan:
            base_result = self.source.search(group.queries, deadline=deadline)
            note(base_result)
            photos = list(base_result.photos)
            if (
                len(photos) < self.min_fallback_results
                and group.fallback_queries
                and base_result.status in {"ok", "empty"}
            ):
                # Pexels is a portrait source; do not spend requests on
                # fallback variants that remove the person intent.
                fallback_queries = [
                    candidate for candidate in group.fallback_queries
                    if query_has_person(candidate)
                ]
                if fallback_queries:
                    fallback_result = self.source.search(fallback_queries, deadline=deadline)
                    note(fallback_result)
                    photos.extend(fallback_result.photos)

            deduped_photos: list[PexelsPhoto] = []
            seen_photo_ids: set[str] = set()
            for photo in photos:
                if photo.photo_id in seen_photo_ids:
                    continue
                seen_photo_ids.add(photo.photo_id)
                deduped_photos.append(photo)
            converted = []
            for photo in deduped_photos:
                match, evidence = _location(group, photo)
                converted.append((photo, CandidateInput(
                    provider_id=provider_id,
                    title=photo.title[:300],
                    source_url=photo.source_url,
                    thumbnail_url=photo.thumbnail_url,
                    author=photo.author,
                    location_match=match,
                    location_evidence=evidence,
                    rights=_rights(photo),
                    media_key=None,
                )))
            planned.append((group, converted))

        seen_photo_ids_all: set[str] = set()
        final_groups: list[tuple[PlannedGroup, list[tuple[PexelsPhoto, CandidateInput]]]] = []
        for group, converted in planned:
            selected: list[tuple[PexelsPhoto, CandidateInput]] = []
            for photo, item in converted:
                if photo.photo_id in seen_photo_ids_all:
                    continue
                seen_photo_ids_all.add(photo.photo_id)
                selected.append((photo, item))
                if len(selected) >= max(1, self.max_items_per_group):
                    break
            if selected:
                final_groups.append((group, selected))

        # Fetch a bounded number of high-resolution media files for outline
        # use.  The source tries large2x, then large, then original and only
        # stores files that pass the project's validation.
        for _, selected in final_groups:
            fetched = 0
            for photo, item in selected:
                if fetched >= self.max_media_per_group:
                    break
                media_key = self.source.fetch_media(photo, deadline=deadline)
                if media_key:
                    item.media_key = media_key
                    fetched += 1

        kept_count = sum(len(selected) for _, selected in final_groups)
        if kept_count == 0 and not any_success:
            raise SearchUnavailable

        if kept_count > 0:
            status = "partial" if had_failure else "ok"
        elif not had_failure:
            status = "empty"
        else:
            status = "partial"
        reason = None
        if status in {"partial", "timeout", "rate_limited", "disabled", "error"} and first_failure is not None:
            reason = first_failure.reason_code

        sources = [
            SourceReport(
                provider_id=provider_id,
                status=status,
                result_count=kept_count,
                reason_code=reason,
            )
        ]
        if requested is not None:
            for requested_id in requested:
                if requested_id != provider_id:
                    sources.append(SourceReport(
                        provider_id=requested_id,
                        status="disabled",
                        result_count=0,
                        reason_code="UNSUPPORTED_SOURCE",
                    ))

        result_groups = [
            CandidateGroup(
                group_id=group.group_id,
                day=group.day,
                place=group.place,
                scene=group.scene,
                items=[item for _, item in selected],
            )
            for group, selected in final_groups
        ]
        outcome = "empty" if kept_count == 0 else ("partial" if had_failure else "full")
        return SearchBatch(outcome=outcome, groups=result_groups, sources=sources[:32])


def create_backend(settings: object) -> PexelsBackend:
    media_dir = Path(getattr(settings, "media_dir", ".data/pexels-media"))
    api_key = (
        os.environ.get("PORTRAITCOACH_PEXELS_KEY")
        or os.environ.get("PEXELS_API_KEY")
        or ""
    )
    source = PexelsSource(
        api_key,
        media_dir,
        enabled=_env_bool("PORTRAITCOACH_SOURCE_PEXELS", True),
        fetch_media=_env_bool("PORTRAITCOACH_FETCH_MEDIA", True),
        max_queries=_env_int("PORTRAITCOACH_PEXELS_MAX_QUERIES", 2),
        request_interval=_env_float("PORTRAITCOACH_PEXELS_REQUEST_INTERVAL", 0.5),
    )
    return PexelsBackend(
        source,
        max_groups=_env_int("PORTRAITCOACH_PEXELS_MAX_GROUPS", DEFAULT_MAX_GROUPS),
        max_items_per_group=_env_int(
            "PORTRAITCOACH_PEXELS_MAX_ITEMS", DEFAULT_MAX_ITEMS_PER_GROUP
        ),
        max_media_per_group=_env_int(
            "PORTRAITCOACH_PEXELS_MAX_MEDIA", DEFAULT_MAX_MEDIA_PER_GROUP
        ),
    )
