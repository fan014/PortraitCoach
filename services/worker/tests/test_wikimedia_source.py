import struct

from portraitcoach_worker.http_client import HttpFetchError
from portraitcoach_worker.sources.wikimedia import WikimediaCommonsSource


def png_bytes(width=800, height=600):
    return (
        b"\x89PNG\r\n\x1a\n"
        + b"\x00\x00\x00\x0d"
        + b"IHDR"
        + struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    )


class FakeHttp:
    def __init__(self, *, pages=None, imageinfo_pages=None, search_error=None, imageinfo_error=None, media=None):
        self.pages = pages if pages is not None else []
        self.imageinfo_pages = imageinfo_pages if imageinfo_pages is not None else []
        self.search_error = search_error
        self.imageinfo_error = imageinfo_error
        self.media = media
        self.calls = []

    def get_json(self, url, *, deadline, params=None, max_bytes=0):
        self.calls.append((url, dict(params or {}), max_bytes))
        if "rest.php" in url:
            if self.search_error:
                raise self.search_error
            return {"pages": self.pages}
        if (params or {}).get("action") == "query":
            if self.imageinfo_error:
                raise self.imageinfo_error
            return {"query": {"pages": self.imageinfo_pages}}
        raise AssertionError(f"unexpected URL {url}")

    def get_bytes(self, url, *, deadline, max_bytes, accept="*/*"):
        self.calls.append((url, {"accept": accept}, max_bytes))
        if self.media is None:
            raise HttpFetchError("http", "not configured")
        return self.media, "image/png", url


def search_page(title, mimetype="image/jpeg"):
    return {
        "id": 1,
        "key": title,
        "title": title,
        "thumbnail": {"mimetype": mimetype, "width": 60, "height": 45},
    }


def imageinfo_page(title, *, pageid=1, license_name="CC BY-SA 4.0", mime="image/jpeg"):
    return {
        "pageid": pageid,
        "title": title,
        "imageinfo": [{
            "url": "https://upload.wikimedia.org/wikipedia/commons/a/aa/example.jpg",
            "thumburl": "https://thumb.wikimedia.org/wikipedia/commons/thumb/a/aa/example.jpg/1280px-example.jpg",
            "thumbwidth": 1280,
            "thumbheight": 960,
            "thumbmime": mime,
            "descriptionurl": "https://commons.wikimedia.org/wiki/File:Wuzhen_Xizha_portrait.jpg",
            "mime": mime,
            "width": 1600,
            "height": 1200,
            "sha1": "abc123",
            "extmetadata": {
                "LicenseShortName": {"value": license_name},
                "LicenseUrl": {"value": "http://creativecommons.org/licenses/by-sa/4.0/"},
                "Artist": {"value": "<a href='x'>Alice</a>"},
                "ImageDescription": {"value": "Wuzhen Xizha waterside portrait"},
                "Categories": {"value": "Wuzhen Xizha|People"},
            },
        }],
    }


def source(scratch_dir, fake):
    return WikimediaCommonsSource(
        scratch_dir,
        http=fake,
        media_http=fake,
        request_interval=0,
        now=lambda: 0.0,
    )


def test_search_normalizes_commons_results_and_filters_non_bitmaps(scratch_dir):
    fake = FakeHttp(
        pages=[
            search_page("File:Wuzhen Xizha portrait.jpg"),
            search_page("File:Wuzhen map.pdf", "application/pdf"),
        ],
        imageinfo_pages=[imageinfo_page("File:Wuzhen Xizha portrait.jpg", pageid=7)],
    )
    adapter = source(scratch_dir, fake)
    result = adapter.search(["Wuzhen Xizha"], deadline=100)
    assert result.status == "ok"
    assert len(result.items) == 1
    item = result.items[0]
    assert item.external_id == "7"
    assert item.title == "Wuzhen Xizha portrait"
    assert item.source_url == "https://commons.wikimedia.org/wiki/File:Wuzhen_Xizha_portrait.jpg"
    assert item.license_short_name == "CC BY-SA 4.0"
    assert item.author == "Alice"
    assert item.content_sha1 == "abc123"
    assert (item.width, item.height) == (1600, 1200)
    assert item.query == "Wuzhen Xizha"
    search_calls = [call for call in fake.calls if "rest.php" in call[0]]
    assert search_calls[0][1]["q"] == "Wuzhen Xizha filetype:bitmap"
    assert search_calls[0][1]["limit"] == 20


def test_search_status_when_source_is_rate_limited(scratch_dir):
    fake = FakeHttp(search_error=HttpFetchError("rate_limited", status=429))
    result = source(scratch_dir, fake).search(["Wuzhen"], deadline=100)
    assert result.status == "rate_limited"
    assert result.reason_code == "PROVIDER_RATE_LIMITED"
    assert result.items == ()


def test_search_status_when_imageinfo_times_out(scratch_dir):
    fake = FakeHttp(
        pages=[search_page("File:Wuzhen Xizha portrait.jpg")],
        imageinfo_error=HttpFetchError("timeout"),
    )
    result = source(scratch_dir, fake).search(["Wuzhen"], deadline=100)
    assert result.status == "timeout"
    assert result.reason_code == "PROVIDER_TIMEOUT"


def test_search_status_empty_when_no_pages(scratch_dir):
    result = source(scratch_dir, FakeHttp()).search(["Wuzhen"], deadline=100)
    assert result.status == "empty"


def test_media_is_validated_and_saved_under_content_addressed_key(scratch_dir):
    fake = FakeHttp(media=png_bytes())
    adapter = source(scratch_dir, fake)
    key = adapter.fetch_media_url("https://thumb.wikimedia.org/x.png", deadline=100)
    assert key is not None and key.endswith(".png")
    assert (scratch_dir / key).read_bytes() == png_bytes()


def test_media_download_errors_do_not_raise(scratch_dir):
    adapter = source(scratch_dir, FakeHttp(media=None))
    assert adapter.fetch_media_url("https://thumb.wikimedia.org/x.png", deadline=100) is None
