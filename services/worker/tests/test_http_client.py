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
