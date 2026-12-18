import pytest

from portraitcoach_worker.http_client import HttpFetchError, SafeHttpClient


def test_url_allowlist_and_https_are_enforced():
    client = SafeHttpClient({"commons.wikimedia.org"}, "test-agent")
    for url in (
        "http://commons.wikimedia.org/w/api.php",
        "https://evil.example/image.jpg",
        "https://commons.wikimedia.org:8443/w/api.php",
        "https://user:pass@commons.wikimedia.org/w/api.php",
    ):
        with pytest.raises(HttpFetchError) as excinfo:
            client._validate_url(url)
        assert excinfo.value.kind == "disallowed"
    client._validate_url("https://commons.wikimedia.org/w/api.php")


def test_extra_headers_are_passed_to_request(monkeypatch):
    captured = {}

    class Response:
        headers = {"Content-Type": "application/json"}

        def __init__(self):
            self.data = b"{}"
            self.done = False

        def read(self, size):
            if self.done:
                return b""
            self.done = True
            return self.data

        def close(self):
            pass

    def fake_open(url, *, deadline, headers):
        captured.update(headers)
        return Response(), url

    client = SafeHttpClient({"allowed.example"}, "test-agent")
    monkeypatch.setattr(client, "_open", fake_open)
    assert client.get_json(
        "https://allowed.example/x",
        deadline=10**18,
        headers={"Authorization": "secret-key"},
    ) == {}
    assert captured["Authorization"] == "secret-key"
    assert captured["User-Agent"] == "test-agent"
