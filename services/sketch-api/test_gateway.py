import base64
import os
from unittest.mock import patch

from fastapi.testclient import TestClient

import gateway
import server
from test_server import clean_drawing, png


def test_offline_sketch_and_budget(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("ARK_API_KEY", "test-fixture")
    monkeypatch.setenv("SKETCH_DAILY_LIMIT", "1")
    fixture = png(clean_drawing())
    payload = {"version": 1, "image_base64": base64.b64encode(fixture).decode()}
    with TestClient(gateway.app) as client, patch.object(server, "generate", return_value=fixture) as model:
        assert client.post("/v1/sketch", json=payload).status_code == 401
        with patch.object(gateway, "authenticate"):
            assert client.post("/v1/sketch", json={}).status_code == 422
            model.assert_not_called()
            result = client.post("/v1/sketch", json=payload)
            assert result.status_code == 200 and result.json()["person_lines"]
            assert client.post("/v1/sketch", json=payload).status_code == 429
            model.assert_called_once()
