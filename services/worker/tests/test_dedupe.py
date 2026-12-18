from portraitcoach_api.schemas import Rights

from portraitcoach_worker.dedupe import candidate_rank, dedupe_groups, normalize_source_url
from portraitcoach_worker.models import FoundCandidate


def rights(*, derivation=True):
    return Rights(
        status="verified",
        link_allowed=True,
        preview_allowed=True,
        download_allowed=True,
        derivation_allowed=derivation,
        cloud_processing_allowed=False,
        license_code="CC-BY-4.0",
    )


def candidate(external_id, *, sha1=None, match="similar_scene", source_url=None, width=1000, height=1500):
    return FoundCandidate(
        provider_id="wikimedia_commons",
        external_id=external_id,
        title=f"candidate {external_id}",
        source_url=source_url or f"https://commons.wikimedia.org/wiki/File:{external_id}",
        thumbnail_url=f"https://thumb.wikimedia.org/{external_id}.jpg",
        author="author",
        rights=rights(),
        location_match=match,
        location_evidence=None,
        content_sha1=sha1,
        original_width=width,
        original_height=height,
        media_url=f"https://thumb.wikimedia.org/{external_id}.jpg",
    )


def test_same_provider_identity_is_kept_in_strongest_group():
    groups = [
        ("day1_xizha", [candidate("x", match="similar_scene")]),
        ("day2_dongzha", [candidate("x", match="matched")]),
    ]
    result = dedupe_groups(groups)
    assert result[0][1] == []
    assert [item.external_id for item in result[1][1]] == ["x"]


def test_same_content_sha1_across_different_ids_is_removed():
    groups = [
        ("a", [candidate("x", sha1="same-hash")]),
        ("b", [candidate("y", sha1="same-hash")]),
    ]
    result = dedupe_groups(groups)
    assert sum(len(items) for _, items in result) == 1


def test_url_identity_normalization():
    groups = [
        ("a", [candidate("x", source_url="https://COMMONS.wikimedia.org/wiki/File:X/")]),
        ("b", [candidate("y", source_url="https://commons.wikimedia.org/wiki/File:X")]),
    ]
    assert sum(len(items) for _, items in dedupe_groups(groups)) == 1
    assert normalize_source_url("https://Example.org/a/?utm=x#f") == "https://example.org/a"


def test_matched_is_ranked_before_similar_scene():
    assert candidate_rank(candidate("a", match="matched")) > candidate_rank(candidate("a", match="similar_scene"))
