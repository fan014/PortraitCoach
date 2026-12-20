from portraitcoach_worker.http_client import HttpFetchError
from portraitcoach_worker.sources.amap import AmapPoiSource


class FakeHttp:
    def __init__(self, response=None, error=None):
        self.response = response
        self.error = error
        self.calls = []

    def get_json(self, url, *, deadline, params=None, max_bytes=0):
        self.calls.append((url, dict(params or {}), max_bytes))
        if self.error:
            raise self.error
        return self.response


def source(fake, key="test-key"):
    return AmapPoiSource(key, http=fake, request_interval=0, now=lambda: 0.0)


def success_payload():
    return {
        "status": "1",
        "info": "ok",
        "infocode": "10000",
        "count": "1",
        "pois": [{
            "id": "B001",
            "name": "乌镇西栅景区",
            "address": "浙江省嘉兴市桐乡市",
            "pname": "浙江省",
            "cityname": "嘉兴市",
            "adname": "桐乡市",
            "location": "120.48,30.74",
            "photos": [
                {"title": "西栅夜景", "url": "http://store.is.autonavi.com/a.jpg"},
                {"title": "", "url": "https://store.is.autonavi.com/b.jpg"},
            ],
        }],
    }


def test_missing_key_disables_source_without_network():
    fake = FakeHttp(success_payload())
    adapter = source(fake, key="")
    cap = adapter.capabilities()[0]
    assert cap.provider_id == "amap_poi"
    assert cap.status == "disabled"
    assert cap.keyword_search is True
    assert cap.media_fetch is False
    assert cap.derivation_allowed is False
    result = adapter.search("乌镇 西栅", deadline=100)
    assert result.status == "disabled"
    assert fake.calls == []


def test_success_maps_poi_photos_and_https_urls():
    fake = FakeHttp(success_payload())
    adapter = source(fake)
    result = adapter.search("乌镇 西栅", deadline=100)
    assert result.status == "ok"
    assert len(result.photos) == 2
    first, second = result.photos
    assert first.title == "西栅夜景"
    assert first.photo_url == "https://store.is.autonavi.com/a.jpg"
    assert first.poi_id == "B001"
    assert first.poi_name == "乌镇西栅景区"
    assert first.source_url == "https://www.amap.com/ssr/place?id=B001"
    assert second.title == "乌镇西栅景区"
    call_url, params, _ = fake.calls[0]
    assert call_url == "https://restapi.amap.com/v5/place/text"
    assert params["key"] == "test-key"
    assert params["keywords"] == "乌镇 西栅"
    assert params["show_fields"] == "photos"
    assert params["page_size"] == 5
    assert params["page_num"] == 1


def test_nested_photo_shape_is_tolerated():
    payload = success_payload()
    payload["pois"][0].pop("photos")
    payload["pois"][0]["business"] = {"photos": [{"title": "内嵌", "url": "https://x.example/a.jpg"}]}
    result = source(FakeHttp(payload)).search("乌镇 西栅", deadline=100)
    assert result.status == "ok"
    assert result.photos[0].title == "内嵌"


def test_invalid_key_is_reported_disabled_with_reason():
    payload = {"status": "0", "info": "INVALID_USER_KEY", "infocode": "10001"}
    result = source(FakeHttp(payload)).search("乌镇", deadline=100)
    assert result.status == "disabled"
    assert result.reason_code == "AMAP_10001"
    assert result.photos == ()


def test_http_timeout_and_rate_limit_are_mapped():
    result = source(FakeHttp(error=HttpFetchError("timeout"))).search("乌镇", deadline=100)
    assert result.status == "timeout"
    assert result.reason_code == "PROVIDER_TIMEOUT"
    result = source(FakeHttp(error=HttpFetchError("rate_limited", status=429))).search("乌镇", deadline=100)
    assert result.status == "rate_limited"
    assert result.reason_code == "PROVIDER_RATE_LIMITED"


def test_amap_rate_limit_infocode_is_mapped():
    payload = {"status": "0", "info": "ACCESS_TOO_FREQUENT", "infocode": "10004"}
    result = source(FakeHttp(payload)).search("乌镇", deadline=100)
    assert result.status == "rate_limited"
    assert result.reason_code == "AMAP_10004"


def test_no_photos_is_empty_not_fabricated():
    payload = success_payload()
    payload["pois"][0]["photos"] = []
    result = source(FakeHttp(payload)).search("乌镇", deadline=100)
    assert result.status == "empty"
    assert result.photos == ()
