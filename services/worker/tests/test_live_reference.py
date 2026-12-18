import os
import secrets

import pytest
from fastapi.testclient import TestClient

from portraitcoach_api.app import create_app
from portraitcoach_api.config import Settings


@pytest.mark.skipif(os.getenv("PC_LIVE_TEST") != "1", reason="requires Wikimedia Commons")
@pytest.mark.parametrize("plan", [
    "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。",
    "杭州两日。第一天西湖断桥拍全身，第二天灵隐寺拍半身。",
], ids=["wuzhen", "hangzhou"])
def test_real_itinerary_to_reference(tmp_path, plan):
    pilot = secrets.token_urlsafe(32)
    settings = Settings(
        database_url=f"sqlite:///{tmp_path.as_posix()}/live.db",
        pilot_keys={"pilot": pilot}, signing_key=secrets.token_bytes(32),
        media_dir=tmp_path / "media", inline_worker=False,
        backend_spec="portraitcoach_worker.backend:create_backend",
    )
    app = create_app(settings)
    with TestClient(app) as client:
        login = client.post("/v1/sessions", headers={"Authorization": f"Bearer {pilot}"})
        auth = {"Authorization": "Bearer " + login.json()["access_token"]}
        response = client.post("/v1/search-jobs", headers={**auth, "Idempotency-Key": "live-search"},
                               json={"itinerary_text": plan,
                                     "locale": "zh-CN", "preferences": {"styles": ["自然"], "shot": "any"}})
        assert response.status_code == 202, response.text
        job = response.json()["job_id"]
        assert app.state.worker.run_once()
        status = client.get(f"/v1/jobs/{job}", headers=auth).json()
        assert status["status"] == "succeeded", status
        page = client.get(f"/v1/search-jobs/{job}/results", headers=auth).json()
        items = [item for group in page["groups"] for item in group["items"]]
        print(page["outcome"], len(page["groups"]), len(items))
        eligible = [i for i in items if i["rights"]["status"] == "verified"
                    and i["rights"]["download_allowed"] and i["rights"]["derivation_allowed"]]
        assert eligible, "no usable candidate on first page"
        ref = client.post("/v1/references", headers={**auth, "Idempotency-Key": "live-ref"},
                          json={"source_type": "candidate", "image_id": eligible[0]["image_id"]})
        assert ref.status_code == 201, ref.text
        response = client.get("/v1/references/" + ref.json()["reference_id"], headers=auth)
        media = client.get(response.json()["media"]["url"])
        assert media.status_code == 200 and media.headers["content-type"].startswith("image/")
        assert media.content
