import pytest
from portraitcoach_api.schemas import ProviderCapability, SearchRequest
from portraitcoach_api.search import SearchUnavailable

from portraitcoach_worker.amap_backend import AmapPoiBackend, create_backend
from portraitcoach_worker.sources.amap import AmapPhoto, AmapSearchResult


GOLDEN = "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。"


def photo(poi_id="B001", poi_name="乌镇西栅景区", title="西栅照片", url="https://img.example/a.jpg"):
    return AmapPhoto(
        poi_id=poi_id,
        poi_name=poi_name,
        title=title,
        photo_url=url,
        source_url=f"https://www.amap.com/ssr/place?id={poi_id}",
        address="浙江省嘉兴市桐乡市",
        pname="浙江省",
        cityname="嘉兴市",
        adname="桐乡市",
        location="120.48,30.74",
    )


class FakeSource:
    provider_id = "amap_poi"

    def __init__(self, results=None, enabled=True):
        self.results = results or {}
        self.enabled = enabled
        self.calls = []

    def capabilities(self):
        return [ProviderCapability(
            provider_id=self.provider_id,
            name="高德地图 POI 照片",
            status="enabled" if self.enabled else "disabled",
            keyword_search=True,
            link_resolve=True,
            media_fetch=False,
            display_allowed=True,
            derivation_allowed=False,
            engagement_read=False,
            reason=None,
        )]

    def search(self, keyword, *, deadline, page_size=5):
        self.calls.append(keyword)
        return self.results.get(keyword, AmapSearchResult("empty", ()))


def request(text, **kwargs):
    return SearchRequest(itinerary_text=text, **kwargs)


def test_backend_returns_groups_and_link_only_rights():
    fake = FakeSource({
        "乌镇 西栅": AmapSearchResult("ok", (
            photo("B001", "乌镇西栅景区", "西栅夜景", "https://img.example/xizha.jpg"),
            photo("B002", "乌镇", "乌镇街景", "https://img.example/wuzhen.jpg"),
        )),
        "乌镇 东栅": AmapSearchResult("ok", (
            photo("B003", "乌镇东栅景区", "东栅街景", "https://img.example/dongzha.jpg"),
        )),
    })
    batch = AmapPoiBackend(fake).search(request(GOLDEN), deadline=1_000_000)
    assert batch.outcome == "full"
    assert len(batch.groups) == 2
    first = batch.groups[0]
    assert first.place == "西栅"
    assert first.items[0].location_match == "matched"
    assert first.items[1].location_match == "similar_scene"
    for item in first.items:
        assert item.rights.status == "link_only"
        assert item.rights.preview_allowed is True
        assert item.rights.download_allowed is False
        assert item.rights.derivation_allowed is False
        assert item.media_key is None
    assert batch.sources[0].provider_id == "amap_poi"
    assert batch.sources[0].status == "ok"
    assert batch.sources[0].result_count == 3


def test_missing_key_or_disabled_source_raises_unavailable():
    backend = AmapPoiBackend(FakeSource(enabled=False))
    assert backend.capabilities()[0].status == "disabled"
    with pytest.raises(SearchUnavailable):
        backend.search(request(GOLDEN), deadline=1_000_000)


def test_partial_source_failure_keeps_other_group():
    fake = FakeSource({
        "乌镇 西栅": AmapSearchResult("ok", (photo(),)),
        "乌镇 东栅": AmapSearchResult("rate_limited", (), "AMAP_10004"),
    })
    batch = AmapPoiBackend(fake).search(request(GOLDEN), deadline=1_000_000)
    assert batch.outcome == "partial"
    assert len(batch.groups) == 1
    assert batch.sources[0].status == "partial"
    assert batch.sources[0].reason_code == "AMAP_10004"


def test_duplicate_photo_across_groups_is_returned_once():
    shared = photo("B001", "乌镇西栅景区", "共享", "https://img.example/shared.jpg")
    fake = FakeSource({
        "乌镇 西栅": AmapSearchResult("ok", (shared,)),
        "乌镇 东栅": AmapSearchResult("ok", (shared,)),
    })
    batch = AmapPoiBackend(fake).search(request(GOLDEN), deadline=1_000_000)
    assert sum(len(group.items) for group in batch.groups) == 1


def test_provider_selection_and_create_backend_with_env_key(monkeypatch):
    backend = AmapPoiBackend(FakeSource())
    with pytest.raises(SearchUnavailable):
        backend.search(request(GOLDEN, providers=["other"]), deadline=1_000_000)

    monkeypatch.setenv("PORTRAITCOACH_AMAP_KEY", "key-from-env")
    monkeypatch.setenv("PORTRAITCOACH_SOURCE_AMAP", "1")
    env_backend = create_backend(None)
    assert env_backend.capabilities()[0].provider_id == "amap_poi"
    assert env_backend.capabilities()[0].status == "enabled"

    monkeypatch.delenv("PORTRAITCOACH_AMAP_KEY", raising=False)
    monkeypatch.delenv("AMAP_KEY", raising=False)
    disabled = create_backend(None)
    assert disabled.capabilities()[0].status == "disabled"
