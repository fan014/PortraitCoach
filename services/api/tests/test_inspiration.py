import io
from dataclasses import dataclass

import pytest
import yaml
from fastapi.testclient import TestClient
from jsonschema import Draft202012Validator, FormatChecker

from portraitcoach_api import inspiration as inspiration_module
from portraitcoach_api.app import create_app
from portraitcoach_api.config import Settings
from portraitcoach_api.inspiration import (
    InspirationOutcome,
    InspirationService,
    PlatformOutcome,
)
from portraitcoach_worker.http_client import HttpFetchError
from portraitcoach_worker.social_crawler.discovery import RawImage

PILOT_KEY = "one-local-fixture-" * 3


def photo(discovery_id="x1", platform="xiaohongshu", *, preview=True):
    return RawImage(
        discovery_id=discovery_id,
        platform=platform,
        source_url="https://www.xiaohongshu.com/explore/63b12814000000001f0010ca",
        post_id="63b12814000000001f0010ca",
        content_type="image_post",
        title="乌镇西栅 拍照姿势",
        description="",
        tags=("拍照姿势",),
        author=None,
        preview_url="https://p0.ssl.qhimgs1.com/t.jpg" if preview else None,
        media_url="https://img.example/photo.jpg",
        media_id=discovery_id,
        width=720,
        height=960,
        mime="image/jpeg",
        query="site:xiaohongshu.com 乌镇西栅 拍照",
        target_id="inspiration",
    )


@dataclass
class FakeInspiration:
    fail_preview: bool = False

    def search(self, keyword, platforms=None):
        item = photo()
        return InspirationOutcome(
            items=(item,),
            sources=(PlatformOutcome("xiaohongshu", "ok", (item,), None, True),),
            outcome="full",
            notice=None,
        )

    def fetch_preview(self, url):
        if self.fail_preview:
            raise HttpFetchError("http", status=503)
        return b"\xff\xd8\xff\xe0preview", "image/jpeg"


@pytest.fixture
def settings(tmp_path):
    return Settings(
        database_url=f"sqlite:///{(tmp_path / 'inspiration.db').as_posix()}",
        pilot_keys={"one": PILOT_KEY},
        signing_key=b"this key is only a local test fixture",
        media_dir=tmp_path / "media",
        demo=True,
        inline_worker=False,
        public_base_url="http://127.0.0.1:8000",
    )


def validate_schema(body, name):
    spec = yaml.safe_load(open("contracts/portraitcoach.v1.openapi.yaml", encoding="utf-8"))
    Draft202012Validator(
        {"$ref": f"#/components/schemas/{name}", "components": spec["components"]},
        format_checker=FormatChecker(),
    ).validate(body)


def login(client):
    response = client.post("/v1/sessions", headers={"Authorization": f"Bearer {PILOT_KEY}"})
    assert response.status_code == 201
    return {"Authorization": f"Bearer {response.json()['access_token']}"}


def test_inspiration_endpoint_requires_session_and_proxies_signed_preview(settings):
    with TestClient(create_app(settings, inspiration=FakeInspiration())) as client:
        headers = login(client)
        anonymous = client.post("/v1/inspiration/search", json={"keyword": "乌镇西栅"})
        assert anonymous.status_code == 401
        response = client.post("/v1/inspiration/search", headers=headers, json={"keyword": "乌镇西栅 全身"})
        assert response.status_code == 200
        body = response.json()
        validate_schema(body, "InspirationSearchResponse")
        assert body["outcome"] == "full"
        assert body["sources"][0]["cached"] is True
        item = body["items"][0]
        assert item["platform_label"] == "小红书"
        assert item["author_display"] == "见原帖"
        assert item["source_url"] == "https://www.xiaohongshu.com/explore/63b12814000000001f0010ca"
        assert item["review_only"] is True and item["training_allowed"] is False
        assert "/v1/inspiration/preview?ticket=" in item["preview_url"]

        preview = client.get(item["preview_url"])
        assert preview.status_code == 200
        assert preview.headers["content-type"] == "image/jpeg"
        assert preview.headers["x-content-type-options"] == "nosniff"
        assert preview.content.startswith(b"\xff\xd8\xff")

        tampered = client.get("/v1/inspiration/preview", params={"ticket": "not-a-ticket"})
        assert tampered.status_code == 404


def test_preview_proxy_failure_is_reported_as_retryable_502(settings):
    with TestClient(create_app(settings, inspiration=FakeInspiration(fail_preview=True))) as client:
        headers = login(client)
        item = client.post("/v1/inspiration/search", headers=headers, json={"keyword": "乌镇"}).json()["items"][0]
        failed = client.get(item["preview_url"])
        assert failed.status_code == 502
        assert failed.json()["code"] == "INSPIRATION_PREVIEW_UNAVAILABLE"


def test_service_retries_timeout_tries_next_variant_then_caches(monkeypatch):
    service = InspirationService()
    calls = []
    second_photo = photo("x2")

    def fake_fetch(client, *, query, requested_platform, target_id, page, page_size, deadline):
        calls.append(query)
        if len(calls) == 1:
            raise HttpFetchError("timeout", "timed out")
        if len(calls) == 2:
            return []
        return [second_photo]

    monkeypatch.setattr(inspiration_module, "fetch_360_page", fake_fetch)
    monkeypatch.setattr(inspiration_module.time, "sleep", lambda _: None)
    first = service.search("乌镇西栅 全身", ["xiaohongshu"])
    assert first.outcome == "full"
    assert first.items[0].discovery_id == "x2"
    assert first.sources[0].cached is False
    assert calls == [
        "site:xiaohongshu.com 乌镇西栅 全身 拍照",
        "site:xiaohongshu.com 乌镇西栅 全身 拍照",
        "site:xiaohongshu.com 乌镇西栅 全身 拍照姿势",
    ]
    calls.clear()
    second = service.search("乌镇西栅 全身", ["xiaohongshu"])
    assert second.sources[0].cached is True
    assert second.items[0].discovery_id == "x2"
    assert calls == []


def test_service_returns_last_good_result_when_public_index_temporarily_fails(monkeypatch):
    service = InspirationService()
    calls = {"count": 0}

    def fake_fetch(client, **kwargs):
        calls["count"] += 1
        if calls["count"] == 1:
            return [photo("fresh")]
        raise HttpFetchError("timeout", "timed out")

    monkeypatch.setattr(inspiration_module, "fetch_360_page", fake_fetch)
    monkeypatch.setattr(inspiration_module.time, "sleep", lambda _: None)
    first = service.search("乌镇", ["xiaohongshu"])
    assert first.outcome == "full"
    with service._cache_lock:
        service._cache.clear()
    stale = service.search("乌镇", ["xiaohongshu"])
    assert stale.outcome == "partial"
    assert stale.items[0].discovery_id == "fresh"
    assert stale.sources[0].status == "partial"
    assert stale.sources[0].reason_code == "STALE_CACHE"


def test_service_does_not_retry_blocked_access(monkeypatch):
    service = InspirationService()
    calls = []

    def fake_fetch(client, **kwargs):
        calls.append(kwargs["query"])
        raise HttpFetchError("blocked", "forbidden", status=403)

    monkeypatch.setattr(inspiration_module, "fetch_360_page", fake_fetch)
    outcome = service.search("乌镇", ["xiaohongshu"])
    assert outcome.outcome == "failed"
    assert outcome.sources[0].status == "error"
    assert outcome.sources[0].reason_code == "PROVIDER_ACCESS_REFUSED"
    assert len(calls) == 1
