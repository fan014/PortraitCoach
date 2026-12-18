from portraitcoach_worker.relevance import (
    combine_evidence,
    is_off_topic,
    metadata_has_person,
    query_has_person,
)
from portraitcoach_worker.models import SourceItem


def test_person_cues_in_metadata_and_chinese():
    assert metadata_has_person("People posing at Wuzhen Xizha")
    assert metadata_has_person("自拍，乌镇旅行")
    assert metadata_has_person("Grandma Vi's Adventures China")
    assert not metadata_has_person("Wuzhen Xizha night view")
    assert not metadata_has_person("WuZhen-5, Chinese Aviation Museum")


def test_query_intent_does_not_require_a_person_word():
    assert query_has_person("Wuzhen Xizha people")
    assert query_has_person("乌镇 西栅 人像")
    assert not query_has_person("Wuzhen Xizha")
    assert not query_has_person(None)


def test_off_topic_terms_are_filtered_but_travel_portraits_are_not():
    assert is_off_topic("Chinese Aviation Museum unmanned aerial vehicle")
    assert is_off_topic("Wuzhen map diagram")
    assert is_off_topic("Buddha statue at Lingyin Temple")
    assert is_off_topic("Lovely (topless woman in alley in Los Angeles, California)")
    assert is_off_topic("nude beach travel photo")
    assert not is_off_topic("People walking at Wuzhen Xizha")
    assert not is_off_topic("Lingyin Temple doorway travel portrait")


def test_combine_evidence_includes_title_description_categories():
    item = SourceItem(
        provider_id="wikimedia_commons",
        external_id="1",
        title="Wuzhen portrait",
        source_url="https://commons.wikimedia.org/wiki/File:X",
        thumbnail_url="https://thumb.wikimedia.org/X.jpg",
        author="A",
        license_short_name="CC BY 4.0",
        license_url="https://creativecommons.org/licenses/by/4.0/",
        description="People in Wuzhen",
        categories=("Wuzhen", "Portrait photographs"),
        content_sha1="x",
        width=1000,
        height=1500,
        mime="image/jpeg",
        media_url="https://thumb.wikimedia.org/X.jpg",
        media_width=1000,
        media_height=1500,
        media_mime="image/jpeg",
    )
    evidence = combine_evidence(item)
    assert "Wuzhen portrait" in evidence
    assert "People in Wuzhen" in evidence
    assert "Portrait photographs" in evidence
