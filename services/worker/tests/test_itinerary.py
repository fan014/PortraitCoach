from portraitcoach_worker.itinerary import parse_itinerary


GOLDEN = "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。"


def test_golden_itinerary_is_grouped_by_day_and_place():
    plan = parse_itinerary(GOLDEN, styles=["自然"])
    assert len(plan.groups) == 2
    first, second = plan.groups
    assert (first.day, first.place, first.scene, first.city, first.shot) == (
        1, "西栅", "临水", "乌镇", "full_body",
    )
    assert (second.day, second.place, second.scene, second.city, second.shot) == (
        2, "东栅", "巷道", "乌镇", "half_body",
    )
    assert first.queries[0] == "Wuzhen Xizha people"
    assert first.queries[1] == "Wuzhen Xizha waterside people"
    assert "Wuzhen Xizha full body natural portrait" in first.queries
    assert any("人像" in query for query in first.queries)
    assert first.fallback_queries == (
        "Wuzhen Xizha", "Wuzhen waterside", "Wuzhen waterside people", "China waterside people",
    )
    assert second.fallback_queries == (
        "Wuzhen Dongzha", "Wuzhen alley", "Wuzhen alley people", "China alley people",
    )


def test_child_attraction_wins_over_parent_and_shot_is_per_day():
    plan = parse_itinerary("杭州两日。第一天西湖断桥拍照，第二天灵隐寺门口拍半身。")
    assert [group.place for group in plan.groups] == ["断桥", "灵隐寺"]
    assert all(group.city == "杭州" for group in plan.groups)
    assert plan.groups[0].scene is None
    assert plan.groups[1].scene == "门前"
    assert [group.shot for group in plan.groups] == ["any", "half_body"]


def test_english_and_short_day_markers():
    plan = parse_itinerary("Day 1: 西栅河边。\nD2: 东栅巷道。")
    assert [group.day for group in plan.groups] == [1, 2]


def test_no_day_marker_keeps_day_unknown():
    plan = parse_itinerary("西栅河边拍全身")
    assert len(plan.groups) == 1
    group = plan.groups[0]
    assert group.day is None
    assert group.place == "西栅"
    assert group.shot == "full_body"


def test_scene_only_day_uses_destination_context_without_claiming_a_place():
    plan = parse_itinerary("乌镇两日。第一天河边拍照，第二天东栅巷道拍半身。")
    first = plan.groups[0]
    assert first.day == 1
    assert first.place is None
    assert first.city == "乌镇"
    assert first.scene == "临水"
    assert first.queries[0] == "Wuzhen waterside people"
    assert "Wuzhen waterside portrait" in first.queries
    assert "Wuzhen people" not in first.queries
    assert first.fallback_queries[0] == "Wuzhen waterside"


def test_unknown_text_still_produces_one_low_confidence_group():
    plan = parse_itinerary("随便逛逛，拍点人像。", shot="half_body")
    assert len(plan.groups) == 1
    group = plan.groups[0]
    assert group.place is None and group.scene is None
    assert group.confidence == "low"
    assert group.shot == "half_body"
    assert group.queries == (
        "travel people", "travel half body portrait", "旅行 半身 人像",
    )


def test_preferences_are_used_and_text_shot_overrides_default():
    fallback = parse_itinerary("西栅河边", shot="full_body").groups[0]
    assert fallback.shot == "full_body"
    overridden = parse_itinerary("西栅河边拍半身", shot="full_body").groups[0]
    assert overridden.shot == "half_body"


def test_style_words_are_extracted_from_text():
    plan = parse_itinerary("乌镇两日。第一天西栅河边，想拍得自然温柔一点。")
    group = plan.groups[0]
    assert group.styles[:2] == ("自然", "温柔")
    assert any("natural" in query for query in group.queries)


def test_generated_queries_do_not_contain_the_whole_itinerary():
    itinerary = GOLDEN + "住某某酒店。"
    plan = parse_itinerary(itinerary)
    for group in plan.groups:
        for query in (*group.queries, *group.fallback_queries):
            assert itinerary not in query
            assert "酒店" not in query


def test_attraction_groups_do_not_share_a_generic_city_people_query():
    plan = parse_itinerary(GOLDEN)
    for group in plan.groups:
        assert "Wuzhen people" not in group.queries
    city_group = parse_itinerary("乌镇两日。第一天乌镇河边拍照，第二天东栅巷道拍半身。").groups[0]
    assert city_group.place == "乌镇"
    assert "Wuzhen people" in city_group.queries
