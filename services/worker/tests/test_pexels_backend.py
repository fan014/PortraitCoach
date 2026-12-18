import pytest
from portraitcoach_api.schemas import ProviderCapability, SearchRequest
from portraitcoach_api.search import SearchUnavailable

from portraitcoach_worker.pexels_backend import PexelsBackend, create_backend
from portraitcoach_worker.sources.pexels import PexelsPhoto, PexelsSearchResult


GOLDEN = "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。"


def photo(photo_id="1", title="Woman in Wuzhen Xizha", url="https://www.pexels.com/photo/1/"):
    return PexelsPhoto(
        photo_id=photo_id,
        title=title,
        source_url=url,
        thumbnail_url=f"https://images.pexels.com/photos/{photo_id}.jpeg?w=940",
        media_urls=(f"https://images.pexels.com/photos/{photo_id}.jpeg",),
        author="Jane",
        author_url="https://www.pexels.com/@jane",
        width=4000,
        height=6000,
    )


class FakeSource:
    provider_id = "pexels"

    def __init__(self, results=None, enabled=True, fetch_media_enabled=True):
        self.results = results or {}
        self.enabled = enabled
        self.fetch_media_enabled = fetch_media_enabled
        self.search_calls = []
        self.media_calls = []

    def capabilities(self):
        return [ProviderCapability(
            provider_id=self.provider_id,
            name="Pexels",
            status="enabled" if self.enabled else "disabled",
            keyword_search=True,
            link_resolve=True,
            media_fetch=self.fetch_media_enabled,
            display_allowed=True,
            derivation_allowed=True,
            engagement_read=False,
            reason=None,
        )]

    def search(self, queries, *, deadline, per_page=15):
        queries = tuple(queries)
        self.search_calls.append(queries)
        if queries and queries[0] in self.results:
            return self.results[queries[0]]
        return PexelsSearchResult("empty", ())

    def fetch_media(self, photo, *, deadline):
        self.media_calls.append(photo.photo_id)
        return f"media-{photo.photo_id}.jpg"


def request(text, **kwargs):
    return SearchRequest(itinerary_text=text, **kwargs)


def test_backend_returns_verified_pexels_items_and_media():
    fake = FakeSource({
        "Wuzhen Xizha people": PexelsSearchResult("ok", (
            photo("1", "Woman in Wuzhen Xizha"),
            photo("2", "Woman in Wuzhen", "https://www.pexels.com/photo/2/"),
        )),
        "Wuzhen Dongzha people": PexelsSearchResult("ok", (
            photo("3", "Woman in Wuzhen Dongzha", "https://www.pexels.com/photo/3/"),
            photo("4", "Woman in Wuzhen", "https://www.pexels.com/photo/4/"),
        )),
    })
    batch = PexelsBackend(fake).search(request(GOLDEN), deadline=1_000_000)
    assert batch.outcome == "full"
    assert len(batch.groups) == 2
    first = batch.groups[0]
    assert first.items[0].location_match == "matched"
    assert first.items[1].location_match == "similar_scene"
    for item in first.items:
        assert item.rights.status == "verified"
        assert item.rights.derivation_allowed is True
        assert item.rights.download_allowed is True
        assert item.rights.license_code == "PEXELS"
        assert item.media_key is not None
    assert batch.sources[0].provider_id == "pexels"
    assert batch.sources[0].result_count == 4


def test_missing_key_or_disabled_source_raises_unavailable():
    backend = PexelsBackend(FakeSource(enabled=False))
    assert backend.capabilities()[0].status == "disabled"
    with pytest.raises(SearchUnavailable):
        backend.search(request(GOLDEN), deadline=1_000_000)


def test_partial_failure_and_fallback_retains_person_queries_only():
    fake = FakeSource({
        "Wuzhen Xizha people": PexelsSearchResult("empty", ()),
        "Wuzhen waterside people": PexelsSearchResult("ok", (photo("5"),)),
        "Wuzhen Dongzha people": PexelsSearchResult("rate_limited", (), "PEXELS_RATE_LIMITED"),
    })
    batch = PexelsBackend(fake).search(request(GOLDEN), deadline=1_000_000)
    assert batch.outcome == "partial"
    assert len(batch.groups) == 1
    assert batch.groups[0].items[0].title == "Woman in Wuzhen Xizha"
    assert all(
        "Wuzhen Xizha" not in queries[0] or queries[0].endswith("people")
        for queries in fake.search_calls
    )
    assert any(queries[0] == "Wuzhen waterside people" for queries in fake.search_calls)


def test_duplicate_photo_across_groups_is_returned_once():
    shared = photo("same")
    fake = FakeSource({
        "Wuzhen Xizha people": PexelsSearchResult("ok", (shared,)),
        "Wuzhen Dongzha people": PexelsSearchResult("ok", (shared,)),
    })
    batch = PexelsBackend(fake).search(request(GOLDEN), deadline=1_000_000)
    assert sum(len(group.items) for group in batch.groups) == 1


def test_provider_selection_and_create_backend_env(monkeypatch, scratch_dir):
    backend = PexelsBackend(FakeSource())
    with pytest.raises(SearchUnavailable):
        backend.search(request(GOLDEN, providers=["other"]), deadline=1_000_000)

    monkeypatch.setenv("PORTRAITCOACH_PEXELS_KEY", "key-from-env")
    monkeypatch.setenv("PORTRAITCOACH_SOURCE_PEXELS", "1")
    env_backend = create_backend(type("S", (), {"media_dir": scratch_dir})())
    assert env_backend.capabilities()[0].provider_id == "pexels"
    assert env_backend.capabilities()[0].status == "enabled"

    monkeypatch.delenv("PORTRAITCOACH_PEXELS_KEY", raising=False)
    monkeypatch.delenv("PEXELS_API_KEY", raising=False)
    disabled = create_backend(type("S", (), {"media_dir": scratch_dir})())
    assert disabled.capabilities()[0].status == "disabled"
