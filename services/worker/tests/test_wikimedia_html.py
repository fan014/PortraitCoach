import json

import pytest

from portraitcoach_worker.backend import create_backend
from portraitcoach_worker.http_client import HttpFetchError
from portraitcoach_worker.sources.wikimedia import WikimediaCommonsSource
from portraitcoach_worker.sources.wikimedia_html import (
    MEDIA_SEARCH_URL,
    WikimediaCommonsHtmlSource,
    parse_file_page,
    parse_media_search_page,
)


def page(pageid, title, index=1, width=2816, height=2112, thumb_small="250px", mime="image/jpeg"):
    slug = title.removeprefix("File:").replace(" ", "_")
    thumb = f"https://thumb.wikimedia.org/wikipedia/commons/thumb/a/aa/{slug}/{thumb_small}-{slug}"
    return {
        "pageid": pageid,
        "index": index,
        "title": title,
        "snippet": '<span class="searchmatch">Wuzhen</span> &quot;people&quot; in a street',
        "imageinfo": [{
            "mime": mime,
            "width": width,
            "height": height,
            "thumburl": thumb,
            "responsiveUrls": {"2": thumb.replace(f"{thumb_small}-", "500px-")},
            "url": f"https://upload.wikimedia.org/wikipedia/commons/a/aa/{slug}",
            "descriptionurl": f"https://commons.wikimedia.org/wiki/{title.replace(' ', '_')}",
        }],
    }


def media_search_html(pages, *, has_api_error=False, message=""):
    config = {
        "sdmsInitialSearchResults": {
            "hasApiError": has_api_error,
            "apiErrorMsgHtml": message,
            "results": {str(item["pageid"]): item for item in pages},
        }
    }
    return "<html><script>RLCONF=" + json.dumps(config, ensure_ascii=False) + ";</script></html>"


def file_page_html(
    *,
    license_short="CC BY-SA 4.0",
    license_url="https://creativecommons.org/licenses/by-sa/4.0",
    author="Jane",
    category="Wuzhen",
):
    return f"""
    <html><body>
    <table>
      <tr><td id="fileinfotpl&#95;src">Source</td><td>Own work</td></tr>
      <tr><td id="fileinfotpl&#95;aut">Author</td><td><a href="/wiki/User:{author.replace(' ', '_')}">{author}</a></td></tr>
    </table>
    <div id="Licensing">
      <span class="licensetpl&#95;link" style="display:none">{license_url}</span>
      <span class="licensetpl&#95;short" style="display:none">{license_short} </span>
    </div>
    <div id="catlinks"><a href="/wiki/Category:{category.replace(' ', '_')}">{category}</a></div>
    </body></html>
    """


class FakeHttp:
    def __init__(self, search_html, file_pages, *, file_error=None):
        self.search_html = search_html
        self.file_pages = file_pages
        self.file_error = file_error
        self.urls = []

    def get_bytes(self, url, *, deadline, max_bytes, accept="*/*", headers=None):
        self.urls.append(url)
        if "Special:MediaSearch" in url:
            return self.search_html.encode("utf-8"), "text/html; charset=UTF-8", url
        if self.file_error:
            raise self.file_error
        if url in self.file_pages:
            return self.file_pages[url].encode("utf-8"), "text/html; charset=UTF-8", url
        raise HttpFetchError("http", status=404)


def source(tmp_path, fake):
    return WikimediaCommonsHtmlSource(
        tmp_path,
        http=fake,
        max_queries=1,
        max_file_pages=2,
        request_interval=0,
        now=lambda: 0.0,
    )


def test_parse_media_search_uses_embedded_results_and_target_widths():
    html = media_search_html([
        page(2, "File:Small.jpg", index=2, width=1024, height=768),
        page(1, "File:Large.jpg", index=1, width=2816, height=2112),
    ])
    hits = parse_media_search_page(html)
    assert [hit.title for hit in hits] == ["File:Large.jpg", "File:Small.jpg"]
    large, small = hits
    assert large.thumbnail_url.endswith("/500px-Large.jpg")
    assert large.media_url.endswith("/1280px-Large.jpg")
    assert large.media_width == 1280
    assert small.media_url.startswith("https://upload.wikimedia.org/")
    assert small.media_width == 1024
    assert small.snippet == "Wuzhen \"people\" in a street"


def test_parse_file_page_reads_license_author_and_categories():
    meta = parse_file_page(file_page_html())
    assert meta.license_short_name == "CC BY-SA 4.0"
    assert meta.license_url == "https://creativecommons.org/licenses/by-sa/4.0"
    assert meta.author == "Jane"
    assert meta.source_text == "Own work"
    assert meta.categories == ("Wuzhen",)


def test_html_source_crawls_search_and_file_pages_without_api(tmp_path):
    first = page(1, "File:Wuzhen street.jpg")
    second = page(2, "File:Wuzhen alley.jpg", index=2)
    search_html = media_search_html([second, first])
    files = {
        first["imageinfo"][0]["descriptionurl"]: file_page_html(author="First Author"),
        second["imageinfo"][0]["descriptionurl"]: file_page_html(
            license_short="CC0", license_url="https://creativecommons.org/publicdomain/zero/1.0/",
            author="Second Author", category="Wuzhen alleys",
        ),
    }
    fake = FakeHttp(search_html, files)
    result = source(tmp_path, fake).search(["Wuzhen people"], deadline=100)
    assert result.status == "ok"
    assert len(result.items) == 2
    assert result.items[0].license_short_name == "CC BY-SA 4.0"
    assert result.items[0].author == "First Author"
    assert result.items[0].media_url.endswith("/1280px-Wuzhen_street.jpg")
    assert result.items[0].thumbnail_url.endswith("/500px-Wuzhen_street.jpg")
    assert result.items[1].license_short_name == "CC0"
    assert fake.urls[0].startswith(MEDIA_SEARCH_URL)
    assert all("api.php" not in url and "rest.php" not in url for url in fake.urls)


def test_media_search_busy_error_is_reported_as_rate_limited(tmp_path):
    fake = FakeHttp(
        media_search_html([], has_api_error=True, message="Search is currently too busy."),
        {},
    )
    result = source(tmp_path, fake).search(["Wuzhen people"], deadline=100)
    assert result.status == "rate_limited"
    assert result.reason_code == "PROVIDER_RATE_LIMITED"
    assert result.items == ()


def test_file_page_failure_is_reported(tmp_path):
    hit = page(1, "File:Wuzhen street.jpg")
    fake = FakeHttp(media_search_html([hit]), {}, file_error=HttpFetchError("http", status=404))
    result = source(tmp_path, fake).search(["Wuzhen people"], deadline=100)
    assert result.status == "error"
    assert result.reason_code == "PROVIDER_HTTP_ERROR"


def test_empty_media_search_is_empty(tmp_path):
    fake = FakeHttp(media_search_html([]), {})
    result = source(tmp_path, fake).search(["Wuzhen people"], deadline=100)
    assert result.status == "empty"
    assert result.items == ()


def test_factory_chooses_html_mode_by_environment(tmp_path, monkeypatch):
    monkeypatch.delenv("PORTRAITCOACH_COMMONS_MODE", raising=False)
    monkeypatch.delenv("PORTRAITCOACH_FETCH_MEDIA", raising=False)
    default_backend = create_backend(type("Settings", (), {"media_dir": tmp_path})())
    assert isinstance(default_backend.source, WikimediaCommonsHtmlSource)

    monkeypatch.setenv("PORTRAITCOACH_COMMONS_MODE", "api")
    api_backend = create_backend(type("Settings", (), {"media_dir": tmp_path})())
    assert isinstance(api_backend.source, WikimediaCommonsSource)
    assert not isinstance(api_backend.source, WikimediaCommonsHtmlSource)

    monkeypatch.setenv("PORTRAITCOACH_COMMONS_MODE", "html")
    html_backend = create_backend(type("Settings", (), {"media_dir": tmp_path})())
    assert isinstance(html_backend.source, WikimediaCommonsHtmlSource)
