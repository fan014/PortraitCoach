"""SearchBackend implementation backed by the official AMap POI 2.0 API.

This backend is intentionally separate from the Wikimedia backend.  AMap is a
domestic, official scene/destination-photo fallback, not a general image search
or a source of licensed portrait templates.  Its photos are returned as
link/preview-only candidates; they cannot be used to create an outline
reference unless the team separately confirms the required permission.
"""
from __future__ import annotations

import os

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
from .sources.amap import AmapPhoto, AmapSearchResult, AmapPoiSource
from .textutil import find_alias_matches

DEFAULT_MAX_GROUPS = 8
DEFAULT_MAX_PHOTOS_PER_GROUP = 3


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


def _keyword_for_group(group: PlannedGroup) -> str | None:
    if group.place and group.city and group.place != group.city:
        return f"{group.city} {group.place}"
    if group.place:
        return group.place
    if group.city:
        return group.city
    return None


def _location(group: PlannedGroup, photo: AmapPhoto) -> tuple[str, str | None]:
    evidence = " ".join(
        part for part in (
            photo.poi_name,
            photo.address,
            photo.pname,
            photo.cityname,
            photo.adname,
        ) if part
    )
    if group.place is not None and group.place_aliases:
        matches = find_alias_matches(
            evidence,
            [(alias, alias) for alias in group.place_aliases],
        )
        if matches:
            return "matched", f"高德 POI 提及「{matches[0].alias}」"
    if group.city_aliases:
        matches = find_alias_matches(
            evidence,
            [(alias, alias) for alias in group.city_aliases],
        )
        if matches:
            return "similar_scene", f"高德 POI 仅匹配到城市「{matches[0].alias}」"
    if group.place is None and group.scene is None:
        return "unknown", None
    return "similar_scene", None


def _rights() -> Rights:
    # No downloaded copy is made and no derivative permission is asserted.
    return Rights(
        status="link_only",
        link_allowed=True,
        preview_allowed=True,
        download_allowed=False,
        derivation_allowed=False,
        cloud_processing_allowed=False,
        license_code=None,
        license_url=None,
        attribution="高德地图 POI 照片；使用范围待核实",
        expires_at=None,
    )


class AmapPoiBackend:
    def __init__(
        self,
        source: AmapPoiSource,
        *,
        max_groups: int = DEFAULT_MAX_GROUPS,
        max_photos_per_group: int = DEFAULT_MAX_PHOTOS_PER_GROUP,
    ) -> None:
        self.source = source
        self.max_groups = max_groups
        self.max_photos_per_group = max_photos_per_group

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
        planned_results: list[tuple[PlannedGroup, list[tuple[AmapPhoto, str, str | None]]]] = []
        results: list[AmapSearchResult] = []
        had_failure = False
        any_success = False
        first_failure: AmapSearchResult | None = None

        def note(result: AmapSearchResult) -> None:
            nonlocal had_failure, any_success, first_failure
            results.append(result)
            if result.status in {"ok", "empty"}:
                any_success = True
            else:
                had_failure = True
                if first_failure is None:
                    first_failure = result

        for group in groups_plan:
            keyword = _keyword_for_group(group)
            if not keyword:
                planned_results.append((group, []))
                continue
            result = self.source.search(keyword, deadline=deadline)
            note(result)
            converted: list[tuple[AmapPhoto, str, str | None]] = []
            for photo in result.photos:
                match, evidence = _location(group, photo)
                converted.append((photo, match, evidence))
            planned_results.append((group, converted))

        seen_photos: set[str] = set()
        final_groups: list[tuple[PlannedGroup, list[CandidateInput]]] = []
        for group, converted in planned_results:
            items: list[CandidateInput] = []
            for photo, match, evidence in converted:
                if photo.photo_url in seen_photos:
                    continue
                seen_photos.add(photo.photo_url)
                items.append(CandidateInput(
                    provider_id=provider_id,
                    title=photo.title[:300],
                    source_url=photo.source_url,
                    thumbnail_url=photo.photo_url,
                    author=None,
                    location_match=match,
                    location_evidence=evidence,
                    rights=_rights(),
                    media_key=None,
                ))
                if len(items) >= max(1, self.max_photos_per_group):
                    break
            if items:
                final_groups.append((group, items))

        kept_count = sum(len(items) for _, items in final_groups)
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
                items=items,
            )
            for group, items in final_groups
        ]
        outcome = "empty" if kept_count == 0 else ("partial" if had_failure else "full")
        return SearchBatch(outcome=outcome, groups=result_groups, sources=sources[:32])


def create_backend(settings: object) -> AmapPoiBackend:
    del settings  # AMap is link-only; there is no worker-side media storage.
    api_key = (
        os.environ.get("PORTRAITCOACH_AMAP_KEY")
        or os.environ.get("AMAP_KEY")
        or ""
    )
    source = AmapPoiSource(
        api_key,
        enabled=_env_bool("PORTRAITCOACH_SOURCE_AMAP", True),
        request_interval=_env_float("PORTRAITCOACH_AMAP_REQUEST_INTERVAL", 0.2),
    )
    return AmapPoiBackend(
        source,
        max_groups=_env_int("PORTRAITCOACH_AMAP_MAX_GROUPS", DEFAULT_MAX_GROUPS),
        max_photos_per_group=_env_int(
            "PORTRAITCOACH_AMAP_MAX_PHOTOS", DEFAULT_MAX_PHOTOS_PER_GROUP
        ),
    )
