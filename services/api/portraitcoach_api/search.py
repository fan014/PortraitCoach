from importlib import import_module
from typing import Protocol

from .config import Settings
from .schemas import CandidateGroup, CandidateInput, ProviderCapability, Rights, SearchBatch, SearchRequest, SourceReport

DEMO_MEDIA_KEY = "portraitcoach-demo-pixel-v1.png"


class SearchUnavailable(Exception):
    """Backend had no usable sources and produced no fallback."""


class SearchBackend(Protocol):
    def capabilities(self) -> list[ProviderCapability]: ...

    def search(self, query: SearchRequest, *, deadline: int) -> SearchBatch: ...


class UnconfiguredSearch:
    def capabilities(self) -> list[ProviderCapability]:
        return []

    def search(self, query: SearchRequest, *, deadline: int) -> SearchBatch:
        raise SearchUnavailable


class DemoSearch:
    def capabilities(self) -> list[ProviderCapability]:
        return [
            ProviderCapability(
                provider_id="demo_catalog", name="模拟授权图库", status="enabled",
                keyword_search=True, media_fetch=True, display_allowed=True, derivation_allowed=True,
                reason="固定联调样例，无联网检索",
            ),
            ProviderCapability(
                provider_id="demo_secondary", name="模拟第二图源", status="degraded",
                keyword_search=True, reason="用于演示部分来源超时",
            ),
        ]

    def search(self, query: SearchRequest, *, deadline: int) -> SearchBatch:
        selected = set(query.providers or ["demo_catalog", "demo_secondary"])
        if query.itinerary_text.startswith("联调:来源失败") or not selected.intersection(
            {"demo_catalog", "demo_secondary"}
        ):
            raise SearchUnavailable
        if query.itinerary_text.startswith("联调:无结果") or "demo_catalog" not in selected:
            return SearchBatch(
                outcome="empty", groups=[],
                sources=[SourceReport(provider_id=source, status="empty", result_count=0) for source in sorted(selected)],
            )
        rights = Rights(
            status="verified", link_allowed=True, preview_allowed=False, download_allowed=True,
            derivation_allowed=True, cloud_processing_allowed=False, license_code="project-demo",
        )
        groups = [
            CandidateGroup(
                group_id=f"demo_day{day}", day=day, place=place, scene=scene,
                items=[CandidateInput(
                    provider_id="demo_catalog", title=f"模拟参考图 · {scene}",
                    source_url=f"https://example.invalid/demo/{day}", location_match="similar_scene",
                    rights=rights, media_key=DEMO_MEDIA_KEY,
                )],
            )
            for day, place, scene in [(1, "西栅", "临水栏杆"), (2, "东栅", "水乡巷道")]
        ]
        sources = [SourceReport(provider_id="demo_catalog", status="ok", result_count=2)]
        partial = query.itinerary_text.startswith("联调:部分成功") and "demo_secondary" in selected
        if partial:
            sources.append(SourceReport(provider_id="demo_secondary", status="timeout",
                                        result_count=0, reason_code="PROVIDER_TIMEOUT"))
        elif "demo_secondary" in selected:
            sources.append(SourceReport(provider_id="demo_secondary", status="empty", result_count=0))
        sources.extend(
            SourceReport(provider_id=source, status="disabled", result_count=0, reason_code="UNSUPPORTED_SOURCE")
            for source in sorted(selected.difference({"demo_catalog", "demo_secondary"}))
        )
        return SearchBatch(outcome="partial" if partial else "full", groups=groups, sources=sources)


def load_backend(settings: Settings) -> SearchBackend:
    if settings.demo:
        return DemoSearch()
    if not settings.backend_spec:
        return UnconfiguredSearch()
    module, sep, factory = settings.backend_spec.partition(":")
    if not sep or not module or not factory:
        raise ValueError("PORTRAITCOACH_SEARCH_BACKEND must be module:factory")
    return getattr(import_module(module), factory)(settings)
