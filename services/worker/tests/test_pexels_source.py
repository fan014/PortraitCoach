import struct

from portraitcoach_worker.http_client import HttpFetchError
from portraitcoach_worker.sources.pexels import PexelsSource


def png_bytes(width=800, height=1200):
    return (
        b"\x89PNG\r\n\x1a\n"
        + b"\x00\x00\x00\x0d"
        + b"IHDR"
        + struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    )


class FakeHttp:
    def __init__(self, response=None, error=None, media=None):
        self.response = response
        self.error = error
        self.media = media
        self.get_json_calls = []
        self.get_bytes_calls = []

    def get_json(self, url, *, deadline, params=None, headers=None, max_bytes=0):
        self.get_json_calls.append((url, dict(params or {}), dict(headers or {}), max_bytes))
        if self.error:
            raise self.error
        return self.response

    def get_bytes(self, url, *, deadline, max_bytes, accept="*/*", headers=None):
        self.get_bytes_calls.append((url, headers, max_bytes, accept))
        if self.media is None:
            raise HttpFetchError("http", "not configured")
        return self.media, "image/png", url


def payload():
    photo = {
        "id": 123,
        "width": 4000,
        "height": 6000,
        "url": "https://www.pexels.com/photo/woman-in-wuzhen-123/",
        "photographer": "Jane Doe",
        "photographer_url": "https://www.pexels.com/@jane",
        "alt": "Woman in Wuzhen Xizha",
        "src": {
            "original": "https://images.pexels.com/photos/123/pexels-photo-123.jpeg",
            "large2x": "https://images.pexels.com/photos/123/pexels-photo-123.jpeg?auto=compress&w=1880",
            "large": "https://images.pexels.com/photos/123/pexels-photo-123.jpeg?auto=compress&w=940",
            "medium": "https://images.pexels.com/photos/123/pexels-photo-123.jpeg?auto=compress&w=350",
        },
    }
    return {"total_results": 1, "page": 1, "per_page": 10, "photos": [photo]}


def source(media_dir, fake, key="pexels-key"):
    return PexelsSource(
        key,
        media_dir,
        http=fake,
        media_http=fake,
        request_interval=0,
        now=lambda: 0.0,
    )


def test_missing_key_disables_without_request(tmp_path):
    fake = FakeHttp(payload())
    adapter = source(tmp_path, fake, key="")
    cap = adapter.capabilities()[0]
    assert cap.provider_id == "pexels"
    assert cap.status == "disabled"
    assert cap.derivation_allowed is True
    result = adapter.search(["Wuzhen people"], deadline=100)
    assert result.status == "disabled"
    assert result.reason_code == "PEXELS_KEY_MISSING"
    assert fake.get_json_calls == []


def test_search_maps_photo_fields_and_sends_auth_header(tmp_path):
    fake = FakeHttp(payload())
    adapter = source(tmp_path, fake)
    result = adapter.search(["Wuzhen people"], deadline=100, per_page=10)
    assert result.status == "ok"
    assert len(result.photos) == 1
    photo = result.photos[0]
    assert photo.photo_id == "123"
    assert photo.title == "Woman in Wuzhen Xizha"
    assert photo.author == "Jane Doe"
    assert photo.source_url == "https://www.pexels.com/photo/woman-in-wuzhen-123/"
    assert photo.thumbnail_url.endswith("w=940")
    assert photo.media_urls[0].endswith("w=1880")
    assert photo.width == 4000 and photo.height == 6000
    call = fake.get_json_calls[0]
    assert call[0] == "https://api.pexels.com/v1/search"
    assert call[1]["query"] == "Wuzhen people"
    assert call[2] == {"Authorization": "pexels-key"}


def test_unauthorized_and_rate_limits_are_reported(tmp_path):
    result = source(
        tmp_path, FakeHttp(error=HttpFetchError("http", status=401))
    ).search(["Wuzhen people"], deadline=100)
    assert result.status == "disabled"
    assert result.reason_code == "PEXELS_UNAUTHORIZED"
    result = source(
        tmp_path, FakeHttp(error=HttpFetchError("rate_limited", status=429))
    ).search(["Wuzhen people"], deadline=100)
    assert result.status == "rate_limited"
    assert result.reason_code == "PROVIDER_RATE_LIMITED"


def test_empty_and_media_download(tmp_path):
    result = source(tmp_path, FakeHttp({"photos": []})).search(["Wuzhen people"], deadline=100)
    assert result.status == "empty"
    fake = FakeHttp(payload(), media=png_bytes())
    adapter = source(tmp_path, fake)
    result = adapter.search(["Wuzhen people"], deadline=100)
    key = adapter.fetch_media(result.photos[0], deadline=100)
    assert key is not None and key.endswith(".png")
    assert (tmp_path / key).read_bytes() == png_bytes()
    assert fake.get_bytes_calls
