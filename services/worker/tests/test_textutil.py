from portraitcoach_worker.textutil import find_alias_matches


def test_model_designation_is_not_the_destination_alias():
    assert find_alias_matches("WuZhen-5, Chinese Aviation Museum", [("Wuzhen", "wuzhen")]) == []
    assert find_alias_matches("Wuzhen_5 model", [("Wuzhen", "wuzhen")]) == []
    matches = find_alias_matches("Wuzhen Xizha", [("Wuzhen", "wuzhen")])
    assert [match.alias for match in matches] == ["Wuzhen"]
