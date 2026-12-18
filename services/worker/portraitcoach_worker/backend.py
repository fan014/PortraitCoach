"""SearchBackend implementation for the pilot business API."""
from __future__ import annotations

import os
import time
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

from .dedupe import dedupe_groups
from .itinerary import PlannedGroup, parse_itinerary
from .models import FoundCandidate, SourceItem, SourceSearchResult
from .relevance import combine_evidence, is_off_topic, metadata_has_person, query_has_person
from .rights import classify_license
from .sources.wikimedia import WikimediaCommonsSource
from .sources.wikimedia_html import WikimediaCommonsHtmlSource
from .textutil import find_alias_matches

DEFAULT_MAX_GROUPS = 8
DEFAULT_MAX_ITEMS_PER_GROUP = 10
DEFAULT_MAX_MEDIA_PER_GROUP = 4
DEFAULT_PORTRAIT_FILTER = "auto"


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


def _attribution(item: SourceItem, code: str | None) -> str | None:
    parts: list[str] = []
    if item.author:
        parts.append(item.author)
    if item.title:
        parts.append(f"《{item.title}》")
    parts.append("Wikimedia Commons")
    if code:
        parts.append(code)
    return " | ".join(parts)[:500] if parts else None


def _location(
    group: PlannedGroup,
    item: SourceItem,
) -> tuple[str, str | None]:
    evidence_text = " ".join(
        part for part in (item.title, item.description or "", *item.categories) if part
    )
    if group.place is not None and group.place_aliases:
        matches = find_alias_matches(
            evidence_text,
            [(alias, alias) for alias in group.place_aliases],
        )
        if matches:
            return "matched", f"来源元数据提及「{matches[0].alias}」"
    if group.city_aliases:
        matches = find_alias_matches(
            evidence_text,
            [(alias, alias) for alias in group.city_aliases],
        )
        if matches:
            return "similar_scene", f"仅匹配到城市「{matches[0].alias}」，未确认具体地点"
    if group.place is None and group.scene is None:
        return "unknown", None
    return "similar_scene", None


class PortraitCoachSearchBackend:
    def __init__(
        self,
        source: WikimediaCommonsSource,
        *,
        max_groups: int = DEFAULT_MAX_GROUPS,
        max_items_per_group: int = DEFAULT_MAX_ITEMS_PER_GROUP,
        max_media_per_group: int = DEFAULT_MAX_MEDIA_PER_GROUP,
        min_fallback_results: int = 2,
        portrait_filter: str = DEFAULT_PORTRAIT_FILTER,
    ) -> None:
        self.source = source
        self.max_groups = max_groups
        self.max_items_per_group = max_items_per_group
        self.max_media_per_group = max_media_per_group
        self.min_fallback_results = min_fallback_results
        self.portrait_filter = portrait_filter if portrait_filter in {"auto", "strict", "off"} else "auto"

    def capabilities(self) -> list[ProviderCapability]:
        return self.source.capabilities()

    def _convert(
        self,
        group: PlannedGroup,
        source_result: SourceSearchResult,
    ) -> list[FoundCandidate]:
        converted: list[FoundCandidate] = []
        for item in source_result.items:
            decision = classify_license(item.license_short_name, item.license_url)
            if not decision.recognized or not decision.preview_allowed:
                continue
            evidence = combine_evidence(item)
            if is_off_topic(evidence):
                continue
            location_match, location_evidence = _location(group, item)
            rights = Rights(
                status="verified",
                link_allowed=decision.link_allowed,
                preview_allowed=decision.preview_allowed,
                download_allowed=decision.download_allowed,
                derivation_allowed=decision.derivation_allowed,
                cloud_processing_allowed=False,
                license_code=decision.code,
                license_url=decision.url,
                attribution=_attribution(item, decision.code),
                expires_at=None,
            )
            converted.append(FoundCandidate(
                provider_id=item.provider_id,
                external_id=item.external_id,
                title=(item.title or "未命名参考图")[:300],
                source_url=item.source_url,
                thumbnail_url=item.thumbnail_url if decision.preview_allowed else None,
                author=item.author,
                rights=rights,
                location_match=location_match,
                location_evidence=location_evidence,
                content_sha1=item.content_sha1,
                original_width=item.width,
                original_height=item.height,
                media_url=item.media_url,
                query=item.query,
                portrait_cue=metadata_has_person(evidence),
                portrait_query=query_has_person(item.query),
            ))
        return converted

    def _filter_portrait(self, candidates: list[FoundCandidate]) -> list[FoundCandidate]:
        if self.portrait_filter == "off" or not candidates:
            return candidates
        with_cue = [candidate for candidate in candidates if candidate.portrait_cue]
        if self.portrait_filter == "strict":
            return with_cue
        # auto: prefer person-cue hits when any exist, but do not turn a
        # missing metadata cue into an empty group.
        return with_cue if with_cue else candidates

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
        now = time.time

        raw_groups: list[tuple[PlannedGroup, list[FoundCandidate]]] = []
        source_results: list[SourceSearchResult] = []
        had_failure = False
        any_success = False
        first_failure: SourceSearchResult | None = None

        def note(result: SourceSearchResult) -> None:
            nonlocal had_failure, any_success, first_failure
            source_results.append(result)
            if result.status in {"ok", "empty", "partial"}:
                any_success = True
            if result.status in {"partial", "timeout", "rate_limited", "error", "disabled"}:
                had_failure = True
                if first_failure is None or first_failure.status == "partial":
                    first_failure = result

        for group in groups_plan:
            if now() >= deadline:
                had_failure = True
                first_failure = first_failure or SourceSearchResult((), "timeout", "PROVIDER_TIMEOUT")
                raw_groups.append((group, []))
                continue
            base_result = self.source.search(group.queries, deadline=deadline)
            note(base_result)
            base_converted = self._convert(group, base_result)
            converted = self._filter_portrait(base_converted)
            combined_items = list(base_result.items)
            needs_people = (
                self.portrait_filter != "off"
                and not any(candidate.portrait_cue for candidate in base_converted)
            )

            should_fallback = (
                (len(converted) < self.min_fallback_results or needs_people)
                and group.fallback_queries
                and base_result.status in {"ok", "empty"}
                and now() < deadline
            )
            if should_fallback:
                fallback_result = self.source.search(group.fallback_queries, deadline=deadline)
                note(fallback_result)
                combined_items.extend(fallback_result.items)
                combined = SourceSearchResult(
                    tuple(combined_items),
                    "ok" if not had_failure else "partial",
                )
                converted = self._filter_portrait(self._convert(group, combined))
            raw_groups.append((group, converted))

        deduped = dedupe_groups([(group.group_id, candidates) for group, candidates in raw_groups])
        deduped_by_id = {group_id: candidates for group_id, candidates in deduped}
        final_groups: list[tuple[PlannedGroup, list[FoundCandidate]]] = []
        for group, _ in raw_groups:
            candidates = deduped_by_id.get(group.group_id, [])[: self.max_items_per_group]
            final_groups.append((group, candidates))

        # Only fetch media for candidates that are actually returned and whose
        # license permits a derivative.  Media failures leave a displayable
        # candidate without a media_key; the business API can still return it.
        for _, candidates in final_groups:
            fetched = 0
            for candidate in candidates:
                if not (candidate.rights.derivation_allowed and candidate.rights.download_allowed):
                    continue
                if fetched >= self.max_media_per_group or now() >= deadline:
                    break
                if not candidate.media_url:
                    continue
                media_key = self.source.fetch_media_url(candidate.media_url, deadline=deadline)
                if media_key:
                    candidate.media_key = media_key
                    fetched += 1

        result_groups: list[CandidateGroup] = []
        kept_count = 0
        for group, candidates in final_groups:
            if not candidates:
                continue
            items = [
                CandidateInput(
                    provider_id=candidate.provider_id,
                    title=candidate.title,
                    source_url=candidate.source_url,
                    thumbnail_url=candidate.thumbnail_url,
                    author=candidate.author,
                    location_match=candidate.location_match,
                    location_evidence=candidate.location_evidence,
                    rights=candidate.rights,
                    media_key=candidate.media_key,
                )
                for candidate in candidates
            ]
            kept_count += len(items)
            result_groups.append(CandidateGroup(
                group_id=group.group_id,
                day=group.day,
                place=group.place,
                scene=group.scene,
                items=items,
            ))

        if kept_count == 0 and not any_success:
            raise SearchUnavailable

        # Source status reflects retained candidates after license/availability
        # filtering, not raw upstream hit counts.
        if kept_count > 0:
            status = "partial" if had_failure else "ok"
        elif any_success and not had_failure:
            status = "empty"
        elif any_success:
            status = "partial"
        else:
            status = first_failure.status if first_failure is not None else "error"
        reason = first_failure.reason_code if first_failure is not None and status in {
            "partial", "timeout", "rate_limited", "error"
        } else None
        if kept_count == 0 and status == "error" and first_failure is None:
            reason = "NO_CANDIDATES"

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
        if len(sources) > 32:
            sources = sources[:32]

        # A batch's outcome follows the number of returned candidates.  A
        # partial upstream source can still produce a complete-looking set of
        # candidates; the source report carries that distinction to the client.
        outcome = "empty" if kept_count == 0 else ("partial" if had_failure else "full")
        return SearchBatch(
            outcome=outcome,
            groups=result_groups,
            sources=sources,
        )


def create_backend(settings: object) -> PortraitCoachSearchBackend:
    media_dir = Path(getattr(settings, "media_dir", ".data/media"))
    mode = os.environ.get("PORTRAITCOACH_COMMONS_MODE", "html").strip().lower()
    common = dict(
        enabled=_env_bool("PORTRAITCOACH_SOURCE_WIKIMEDIA", True),
        fetch_media=_env_bool("PORTRAITCOACH_FETCH_MEDIA", True),
        max_queries=_env_int("PORTRAITCOACH_COMMONS_MAX_QUERIES", 3),
        request_interval=_env_float("PORTRAITCOACH_COMMONS_REQUEST_INTERVAL", 1.0),
        user_agent=os.environ.get("PORTRAITCOACH_WIKIMEDIA_USER_AGENT") or None,
    )
    if mode == "html":
        source = WikimediaCommonsHtmlSource(
            media_dir,
            max_file_pages=_env_int("PORTRAITCOACH_COMMONS_HTML_MAX_FILE_PAGES", 8),
            **common,
        )
    else:
        source = WikimediaCommonsSource(media_dir, **common)
    return PortraitCoachSearchBackend(
        source,
        portrait_filter=os.environ.get(
            "PORTRAITCOACH_PORTRAIT_FILTER", DEFAULT_PORTRAIT_FILTER
        ).strip().lower(),
    )
