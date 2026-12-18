from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from pathlib import Path
from time import monotonic, sleep
from urllib.parse import urlsplit

import pytest
import yaml
from fastapi.testclient import TestClient
from jsonschema import Draft202012Validator, FormatChecker

from portraitcoach_api.app import create_app
from portraitcoach_api.config import Settings
from portraitcoach_api.db import JobRow, now_epoch
from portraitcoach_api.schemas import SearchRequest
from portraitcoach_api.search import DemoSearch

PILOT_ONE = "one-local-fixture-" * 3
PILOT_TWO = "two-local-fixture-" * 3


@pytest.fixture
def settings(tmp_path):
    return Settings(
        database_url=f"sqlite:///{(tmp_path / 'test.db').as_posix()}",
        pilot_keys={"one": PILOT_ONE, "two": PILOT_TWO},
        signing_key=b"this key is only a local test fixture",
        media_dir=tmp_path / "media",
        demo=True,
        inline_worker=False,
    )


@pytest.fixture
def api(settings):
    app = create_app(settings)
    with TestClient(app) as client:
        yield client, app.state.store, app.state.worker


def pilot_login(client, pilot_key=PILOT_ONE):
    response = client.post("/v1/sessions", headers={"Authorization": f"Bearer {pilot_key}"})
    assert response.status_code == 201
    return {"Authorization": f"Bearer {response.json()['access_token']}"}


def submit(client, headers, key="search-1", text="乌镇两日。西栅和东栅。"):
    return client.post("/v1/search-jobs", headers={**headers, "Idempotency-Key": key},
                       json={"itinerary_text": text})


def result_path(job_id):
    return f"/v1/search-jobs/{job_id}/results"


def validate_schema(body, name):
    spec = Path(__file__).resolve().parents[3] / "contracts/portraitcoach.v1.openapi.yaml"
    components = yaml.safe_load(spec.read_text(encoding="utf-8"))["components"]
    Draft202012Validator(
        {"$ref": f"#/components/schemas/{name}", "components": components},
        format_checker=FormatChecker(),
    ).validate(body)


def test_search_idempotency_owner_isolation_and_pagination(api):
    client, store, worker = api
    assert client.get("/v1/providers/capabilities").status_code == 401
    headers = pilot_login(client)
    other = pilot_login(client, PILOT_TWO)
    first = submit(client, headers)
    assert first.status_code == 202
    accepted = first.json()
    validate_schema(accepted, "JobAccepted")
    assert first.headers["Location"] == accepted["status_url"]
    assert submit(client, headers).json() == accepted
    conflict = submit(client, headers, text="厦门两日。")
    assert (conflict.status_code, conflict.json()["code"]) == (409, "IDEMPOTENCY_CONFLICT")
    validate_schema(conflict.json(), "Error")
    assert client.get(accepted["status_url"], headers=other).status_code == 404
    path = result_path(accepted["job_id"])
    assert client.get(path, headers=headers).json()["code"] == "JOB_NOT_READY"
    assert worker.run_once()
    status = client.get(accepted["status_url"], headers=pilot_login(client)).json()
    assert status["status"] == "succeeded"
    assert status["result_url"] == path
    validate_schema(status, "Job")
    assert client.get(path, headers=other).status_code == 404
    page = client.get(path, params={"limit": 1}, headers=headers).json()
    validate_schema(page, "SearchResults")
    assert page["groups"][0]["day"] == 1
    assert page["outcome"] == "full"
    assert "media_key" not in page["groups"][0]["items"][0]
    after = client.get(path, params={"limit": 1, "cursor": page["next_cursor"]}, headers=headers).json()
    assert after["groups"][0]["day"] == 2
    assert after["next_cursor"] is None
    bad_cursor = client.get(path, params={"cursor": "not-signed"}, headers=headers)
    assert (bad_cursor.status_code, bad_cursor.json()["code"]) == (400, "INVALID_CURSOR")
    with store.transaction() as db:
        assert db.get(JobRow, accepted["job_id"]).input is None


@pytest.mark.parametrize(("query", "outcome"), [
    ("联调:无结果", "empty"),
    ("联调:部分成功", "partial"),
    ("联调:来源失败", "failed"),
])
def test_search_scenarios(api, query, outcome):
    client, _, worker = api
    headers = pilot_login(client)
    job = submit(client, headers, text=query).json()
    worker.run_once()
    if outcome == "failed":
        body = client.get(job["status_url"], headers=headers).json()
        assert body["status"] == "failed"
        assert body["error"]["code"] == "SOURCE_UNAVAILABLE"
        assert body["result_url"] is None
    else:
        body = client.get(result_path(job["job_id"]), headers=headers).json()
        assert body["outcome"] == outcome
        assert bool(body["groups"]) == (outcome == "partial")


def test_worker_lease_recovery_cancellation_and_single_claim(api):
    client, store, _ = api
    headers = pilot_login(client)
    accepted = submit(client, headers).json()
    now = now_epoch()
    with ThreadPoolExecutor(max_workers=2) as pool:
        scheduled = list(pool.map(store.claim, [now, now]))
    [initial] = [lease for lease in scheduled if lease is not None]
    recovered = store.claim(initial.deadline)
    assert recovered.job_id == initial.job_id and recovered.lease_id != initial.lease_id
    batch = DemoSearch().search(SearchRequest(itinerary_text="乌镇"), deadline=recovered.deadline)
    assert store.complete(initial, initial.deadline, batch=batch) is False
    assert client.delete(accepted["status_url"], headers=headers).json()["status"] == "cancelled"
    assert store.complete(recovered, initial.deadline + 1, batch=batch) is False
    assert client.delete(accepted["status_url"], headers=headers).status_code == 200
    assert client.get(result_path(initial.job_id), headers=headers).status_code == 409


def test_reference_signed_media_delete_and_replay(api):
    client, _, worker = api
    headers = pilot_login(client)
    other = pilot_login(client, PILOT_TWO)
    job_id = submit(client, headers).json()["job_id"]
    worker.run_once()
    image_id = client.get(result_path(job_id), headers=headers).json()["groups"][0]["items"][0]["image_id"]
    create_headers = {**headers, "Idempotency-Key": "ref-1"}
    payload = {"source_type": "candidate", "image_id": image_id}
    response = client.post("/v1/references", headers=create_headers, json=payload)
    assert response.status_code == 201
    ref = response.json()
    validate_schema(ref, "Reference")
    assert client.post("/v1/references", headers=create_headers, json=payload).json()["reference_id"] == ref["reference_id"]
    assert client.post("/v1/references", headers={**other, "Idempotency-Key": "ref-1"}, json=payload).status_code == 404
    path = f"/v1/references/{ref['reference_id']}"
    assert client.get(path, headers=other).status_code == 404
    download = urlsplit(ref["media"]["url"])
    signed_path = download.path + "?" + download.query
    photo = client.get(signed_path)
    assert photo.status_code == 200
    assert photo.headers["Content-Type"] == "image/png"
    assert photo.headers["Cache-Control"] == "no-store"
    assert photo.content.startswith(b"\x89PNG\r\n\x1a\n")
    assert client.get(signed_path + "x").status_code == 404
    delete_headers = {**headers, "Idempotency-Key": "delete-1"}
    cleanup = client.delete(path, headers=delete_headers).json()
    assert client.get(signed_path).status_code == 410
    assert client.delete(cleanup["status_url"], headers=headers).status_code == 409
    assert worker.run_once()
    assert client.get(cleanup["status_url"], headers=headers).json()["status"] == "succeeded"
    assert client.delete(path, headers=delete_headers).json()["job_id"] == cleanup["job_id"]
    assert client.get(signed_path).status_code == 404


def test_references_require_derivation_permission(settings):
    class LinkOnly(DemoSearch):
        def search(self, query, *, deadline):
            batch = super().search(query, deadline=deadline)
            for group in batch.groups:
                for item in group.items:
                    item.rights.status = "link_only"
                    # Simulate a provider returning inconsistent flags for a public post.
                    item.rights.preview_allowed = True
                    item.rights.cloud_processing_allowed = True
                    item.thumbnail_url = "https://example.invalid/post.jpg"
            return batch

    app = create_app(settings, LinkOnly())
    with TestClient(app) as client:
        headers = pilot_login(client)
        job_id = submit(client, headers).json()["job_id"]
        app.state.worker.run_once()
        item = client.get(result_path(job_id), headers=headers).json()["groups"][0]["items"][0]
        assert item["rights"]["link_allowed"] and item["source_url"]
        assert item["thumbnail_url"] is None
        assert item["rights"]["preview_allowed"] is False
        assert item["rights"]["derivation_allowed"] is False
        assert item["rights"]["cloud_processing_allowed"] is False
        assert item["rights"]["download_allowed"] is False
        refused = client.post("/v1/references", headers={**headers, "Idempotency-Key": "ref"},
                             json={"source_type": "candidate", "image_id": item["image_id"]})
        assert (refused.status_code, refused.json()["code"]) == (403, "SOURCE_PERMISSION_REQUIRED")


def test_job_persists_after_restart_and_rotated_key_invalidates_old_session(settings):
    with TestClient(create_app(settings)) as client:
        headers = pilot_login(client)
        job = submit(client, headers).json()
    changed = replace(settings, pilot_keys={"one": "rotated-fixture-" * 3})
    app = create_app(changed)
    with TestClient(app) as client:
        assert client.get(job["status_url"], headers=headers).status_code == 401
        fresh = pilot_login(client, changed.pilot_keys["one"])
        assert client.get(job["status_url"], headers=fresh).json()["status"] == "queued"
        assert app.state.worker.run_once()
        assert client.get(job["status_url"], headers=fresh).json()["status"] == "succeeded"


def test_inline_worker_completes_search_without_manual_polling(settings):
    with TestClient(create_app(replace(settings, inline_worker=True))) as client:
        headers = pilot_login(client)
        job = submit(client, headers).json()
        deadline = monotonic() + 5
        while monotonic() < deadline:
            status = client.get(job["status_url"], headers=headers).json()
            if status["status"] in {"failed", "succeeded"}:
                break
            sleep(0.05)
        assert status["status"] == "succeeded"


def test_missing_source_file_is_not_offered_for_line_extraction(api, settings):
    from portraitcoach_api.search import DEMO_MEDIA_KEY

    client, _, worker = api
    (settings.media_dir / DEMO_MEDIA_KEY).unlink()
    headers = pilot_login(client)
    job_id = submit(client, headers).json()["job_id"]
    worker.run_once()
    item = client.get(result_path(job_id), headers=headers).json()["groups"][0]["items"][0]
    assert not item["rights"]["download_allowed"]
    assert not item["rights"]["derivation_allowed"]


def test_guest_sessions_are_opt_in_stable_and_isolated(settings):
    first, second = "guest_" + "a" * 64, "guest_" + "b" * 64
    enabled = replace(settings, guest_sessions=True)
    with TestClient(create_app(enabled)) as client:
        for key in ("guest_", first[:-1], first + "1", "guest_" + "z" * 64):
            assert client.post("/v1/sessions", headers={"Authorization": f"Bearer {key}"}).status_code == 401
        auth = pilot_login(client, first)
        accepted = submit(client, auth).json()
        path = accepted["status_url"]
        assert client.get(path, headers=pilot_login(client, second)).status_code == 404
        assert client.get(path, headers=pilot_login(client)).status_code == 404
    with TestClient(create_app(enabled)) as client:
        assert submit(client, pilot_login(client, first)).json() == accepted
        assert client.get(path, headers=auth).status_code == 200
    with TestClient(create_app(settings)) as client:
        assert client.get(path, headers=auth).status_code == 401
        assert client.post("/v1/sessions", headers={"Authorization": f"Bearer {first}"}).status_code == 401


def test_guest_queue_limit_preserves_replay_and_recovers(settings):
    with TestClient(create_app(replace(settings, guest_sessions=True))) as client:
        auth = pilot_login(client, "guest_" + "c" * 64)
        other = pilot_login(client, "guest_" + "d" * 64)
        jobs = [submit(client, auth, key=f"task-{i}").json() for i in range(8)]
        assert submit(client, other).status_code == 429
        assert submit(client, auth, key="task-0").json() == jobs[0]
        assert client.delete(jobs[0]["status_url"], headers=auth).status_code == 200
        assert submit(client, other).status_code == 202
