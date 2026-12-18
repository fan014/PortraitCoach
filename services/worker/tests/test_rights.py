import pytest

from portraitcoach_worker.rights import classify_license, normalize_https_url


@pytest.mark.parametrize(
    ("name", "code", "download", "derivation", "attribution"),
    [
        ("CC0", "CC0-1.0", True, True, False),
        ("Public domain", "PD", True, True, False),
        ("CC BY 4.0", "CC-BY-4.0", True, True, True),
        ("CC BY-SA 3.0", "CC-BY-SA-3.0", True, True, True),
        ("CC BY-SA 2.0 de", "CC-BY-SA-2.0", True, True, True),
        ("CC BY-ND 4.0", "CC-BY-ND-4.0", True, False, True),
        ("CC BY-NC-SA 4.0", "CC-BY-NC-SA-4.0", False, False, True),
        ("CC BY-NC-ND 4.0", "CC-BY-NC-ND-4.0", False, False, True),
    ],
)
def test_license_mapping(name, code, download, derivation, attribution):
    decision = classify_license(name)
    assert decision.recognized is True
    assert decision.code == code
    assert decision.preview_allowed is True
    assert decision.download_allowed is download
    assert decision.derivation_allowed is derivation
    assert decision.attribution_required is attribution


@pytest.mark.parametrize("name", [None, "", "GFDL", "All rights reserved", "unknown terms"])
def test_unknown_license_is_link_only(name):
    decision = classify_license(name)
    assert decision.recognized is False
    assert decision.link_allowed is True
    assert decision.preview_allowed is False
    assert decision.download_allowed is False
    assert decision.derivation_allowed is False


def test_license_url_is_upgraded_to_https():
    decision = classify_license("CC BY 4.0", "http://creativecommons.org/licenses/by/4.0/")
    assert decision.url == "https://creativecommons.org/licenses/by/4.0/"


def test_standard_license_url_is_used_when_metadata_url_is_missing():
    assert classify_license("CC BY-SA 4.0").url == "https://creativecommons.org/licenses/by-sa/4.0/"
    assert classify_license("CC0").url == "https://creativecommons.org/publicdomain/zero/1.0/"


def test_normalize_https_url_rejects_other_schemes():
    assert normalize_https_url("ftp://example.org/a") is None
    assert normalize_https_url("//example.org/a") == "https://example.org/a"
    assert normalize_https_url("https://example.org/a") == "https://example.org/a"
