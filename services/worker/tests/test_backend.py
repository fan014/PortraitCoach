import time

import pytest
from portraitcoach_api.schemas import ProviderCapability, SearchRequest
from portraitcoach_api.search import SearchUnavailable

from portraitcoach_worker.backend import PortraitCoachSearchBackend
from portraitcoach_worker.models import SourceItem, SourceSearchResult


GOLDEN = "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。"
ONE_GROUP = "乌镇两日。第一天西栅河边拍全身。"


def make_item(
    external_id,
    *,
    description="Wuzhen Xizha",
    license_name="CC BY 4.0",
    mime="image/jpeg",
    width=1600,
    height=1200,
):
    return SourceItem(
        provider_id="wikimedia_commons",
        external_id=external_id,
        title=f"photo {external_id}",
        source_url=f"https://commons.wikimedia.org/wiki/File:{external_id}",
        thumbnail_url=f"https://thumb.wikimedia.org/{external_id}.jpg",
        author="Alice",
        license_short_name=license_name,
        license_url="https://creativecommons.org/licenses/by/4.0/",
        description=description,
        categories=("Wuzhen",),
        content_sha1=f"sha1-{external_id}",
        width=width,
        height=height,
        mime=mime,
        media_url=f"https://thumb.wikimedia.org/{external_id}.jpg",
        media_width=1280,
        media_height=960,
        media_mime=mime,
        query="test",
    )


class FakeSource:
    provider_id = "wikimedia_commons"
    enabled = True

    def __init__(self, results):
        self.results = results
        self.search_calls = []
        self.media_calls = []

    def capabilities(self):
        return [ProviderCapability(
            provider_id=self.provider_id,
            name="Fake Commons",
            status="enabled",
            keyword_search=True,
            link_resolve=True,
            media_fetch=True,
            display_allowed=True,
            derivation_allowed=True,
            engagement_read=False,
        )]

    def search(self, queries, *, deadline, limit_per_query=20):
        queries = tuple(queries)
        self.search_calls.append(queries)
        if queries and queries[0] in self.results:
            return self.results[queries[0]]
        return SourceSearchResult((), "empty")

    def fetch_media_url(self, media_url, *, deadline):
        self.media_calls.append(media_url)
        return "fake-media.png"


def make_backend(results, **kwargs):
    return PortraitCoachSearchBackend(FakeSource(results), **kwargs)


def request(text, **kwargs):
    return SearchRequest(itinerary_text=text, **kwargs)


def deadline():
    return int(time.time()) + 300


def test_full_search_returns_groups_media_and_source_report():
    results = {
        "Wuzhen Xizha people": SourceSearchResult(
            (make_item("x1"), make_item("x2", description="Wuzhen")),
            "ok",
        ),
        "Wuzhen Dongzha people": SourceSearchResult(
            (make_item("d1", description="Wuzhen Dongzha"), make_item("d2", description="Wuzhen Dongzha")),
            "ok",
        ),
    }
    batch = make_backend(results).search(request(GOLDEN, preferences={"styles": ["自然"]}), deadline=deadline())
    assert batch.outcome == "full"
    assert len(batch.groups) == 2
    assert [group.group_id for group in batch.groups] == ["day1_xizha_waterside", "day2_dongzha_alley"]
    assert batch.groups[0].items[0].media_key == "fake-media.png"
    assert batch.groups[0].items[1].location_match == "similar_scene"
    assert batch.sources[0].status == "ok"
    assert batch.sources[0].result_count == 4


def test_license_and_location_filtering_are_applied_before_results():
    items = (
        make_item("by"),
        make_item("nd", license_name="CC BY-ND 4.0"),
        make_item("nc", license_name="CC BY-NC 4.0"),
        make_item("unknown", license_name="GFDL"),
        make_item("city", description="Wuzhen", license_name="CC0"),
    )
    fake = FakeSource({"Wuzhen Xizha people": SourceSearchResult(items, "ok")})
    batch = PortraitCoachSearchBackend(fake).search(request(ONE_GROUP), deadline=deadline())
    returned = {item.title: item for item in batch.groups[0].items}
    assert "photo unknown" not in returned
    assert len(returned) == 4
    assert returned["photo by"].rights.derivation_allowed is True
    assert returned["photo by"].media_key is not None
    assert returned["photo nd"].rights.derivation_allowed is False
    assert returned["photo nd"].media_key is None
    assert returned["photo nc"].rights.derivation_allowed is False
    assert returned["photo city"].location_match == "similar_scene"
    assert "Wuzhen" in (returned["photo city"].location_evidence or "")
    assert set(fake.media_calls) == {
        "https://thumb.wikimedia.org/by.jpg",
        "https://thumb.wikimedia.org/city.jpg",
    }


def test_partial_source_failure_still_returns_other_groups():
    results = {
        "Wuzhen Xizha people": SourceSearchResult((make_item("x1"), make_item("x2")), "ok"),
        "Wuzhen Dongzha people": SourceSearchResult((), "rate_limited", "PROVIDER_RATE_LIMITED"),
    }
    batch = make_backend(results).search(request(GOLDEN), deadline=deadline())
    assert batch.outcome == "partial"
    assert len(batch.groups) == 1
    assert batch.sources[0].status == "partial"
    assert batch.sources[0].result_count == 2
    assert batch.sources[0].reason_code == "PROVIDER_RATE_LIMITED"


def test_all_sources_failing_raises_unavailable():
    batch = make_backend({"Wuzhen Xizha people": SourceSearchResult((), "rate_limited", "PROVIDER_RATE_LIMITED")})
    with pytest.raises(SearchUnavailable):
        batch.search(request(ONE_GROUP), deadline=deadline())


def test_empty_search_is_structured():
    batch = make_backend({}).search(request(ONE_GROUP), deadline=deadline())
    assert batch.outcome == "empty"
    assert batch.groups == []
    assert batch.sources[0].status == "empty"
    assert batch.sources[0].result_count == 0


def test_provider_selection_is_respected():
    backend = make_backend({"Wuzhen Xizha people": SourceSearchResult((make_item("x1"),), "ok")})
    with pytest.raises(SearchUnavailable):
        backend.search(request(ONE_GROUP, providers=["other"]), deadline=deadline())
    selected = backend.search(request(ONE_GROUP, providers=["wikimedia_commons", "other"]), deadline=deadline())
    assert selected.sources[0].provider_id == "wikimedia_commons"
    assert selected.sources[1].status == "disabled"
    assert selected.sources[1].reason_code == "UNSUPPORTED_SOURCE"


def test_duplicate_image_across_groups_is_returned_once():
    results = {
        "Wuzhen Xizha people": SourceSearchResult((make_item("same"), make_item("same2")), "ok"),
        "Wuzhen Dongzha people": SourceSearchResult((make_item("same"), make_item("same2")), "ok"),
    }
    batch = make_backend(results).search(request(GOLDEN), deadline=deadline())
    assert len(batch.groups) == 1
    assert batch.groups[0].group_id == "day1_xizha_waterside"
    assert {item.title for item in batch.groups[0].items} == {"photo same", "photo same2"}


def test_person_cue_items_are_preferred_when_available():
    results = {
        "Wuzhen Xizha people": SourceSearchResult((
            make_item("scenery", description="Wuzhen Xizha night view"),
            make_item("people", description="People posing in Wuzhen Xizha"),
        ), "ok"),
    }
    batch = make_backend(results).search(request(ONE_GROUP), deadline=deadline())
    assert [item.title for item in batch.groups[0].items] == ["photo people"]


def test_scenery_is_kept_when_no_person_cue_exists():
    results = {
        "Wuzhen Xizha people": SourceSearchResult((
            make_item("scenery", description="Wuzhen Xizha night view"),
            make_item("scenery2", description="Wuzhen Xizha water town"),
        ), "ok"),
    }
    batch = make_backend(results).search(request(ONE_GROUP), deadline=deadline())
    assert {item.title for item in batch.groups[0].items} == {"photo scenery", "photo scenery2"}


def test_off_topic_aircraft_is_removed():
    results = {
        "Wuzhen Xizha people": SourceSearchResult((
            make_item("aircraft", description="Wuzhen-5 Chinese Aviation Museum aircraft"),
            make_item("people", description="People posing in Wuzhen Xizha"),
        ), "ok"),
    }
    batch = make_backend(results).search(request(ONE_GROUP), deadline=deadline())
    assert [item.title for item in batch.groups[0].items] == ["photo people"]


def test_strict_filter_can_make_a_group_empty_instead_of_returning_scenery():
    results = {
        "Wuzhen Xizha people": SourceSearchResult((
            make_item("scenery", description="Wuzhen Xizha night view"),
        ), "ok"),
    }
    batch = make_backend(results, portrait_filter="strict").search(request(ONE_GROUP), deadline=deadline())
    assert batch.outcome == "empty"
    assert batch.groups == []


def test_fallback_can_add_person_items_when_base_has_only_scenery():
    results = {
        "Wuzhen Xizha people": SourceSearchResult((
            make_item("scenery", description="Wuzhen Xizha night view"),
            make_item("scenery2", description="Wuzhen Xizha water town"),
        ), "ok"),
        "Wuzhen Xizha": SourceSearchResult((
            make_item("people", description="People posing in Wuzhen Xizha"),
        ), "ok"),
    }
    batch = make_backend(results).search(request(ONE_GROUP), deadline=deadline())
    assert [item.title for item in batch.groups[0].items] == ["photo people"]
