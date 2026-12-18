"""Rule-based Chinese itinerary parsing and query planning.

The first-week scope deliberately keeps this deterministic and testable: split
days, find known places/scenes, recognize shot and style preferences, and emit
source queries.  Unknown place names become scene-only/unknown groups rather
than being guessed.  The parser never sends the raw itinerary to a provider;
only the generated place/scene queries leave the service.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Iterable, Literal

from .catalog import (
    CITY_BY_NAME,
    PLACE_BY_NAME,
    PLACES,
    SCENES,
    SHOT_CHINESE,
    SHOT_ENGLISH,
    STYLE_ENGLISH,
    PlaceDef,
    SceneDef,
)
from .textutil import AliasMatch, find_alias_matches, mask_spans

Shot = Literal["any", "half_body", "full_body"]


@dataclass(frozen=True)
class PlannedGroup:
    group_id: str
    day: int | None
    place: str | None
    scene: str | None
    city: str | None
    place_aliases: tuple[str, ...]
    city_aliases: tuple[str, ...]
    queries: tuple[str, ...]
    fallback_queries: tuple[str, ...]
    shot: Shot
    styles: tuple[str, ...]
    confidence: Literal["high", "medium", "low"]


@dataclass(frozen=True)
class ItineraryPlan:
    groups: tuple[PlannedGroup, ...]
    destination: str | None


_DAY_MARKER_RE = re.compile(
    r"(?P<zh>第\s*(?P<zhnum>[一二三四五六七八九十两零〇\d]+)\s*[天日])"
    r"|(?P<en>(?<![A-Za-z0-9])(?i:day)\s*(?P<ennum>\d{1,2})(?![0-9]))"
    r"|(?P<d>(?<![A-Za-z0-9])[Dd](?P<dnum>\d{1,2})(?![A-Za-z0-9]))"
)

_ZH_DIGITS = {
    "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
    "五": 5, "六": 6, "七": 7, "八": 8, "九": 9,
}

_CITY_PAIRS = [
    (alias, place)
    for place in PLACES
    if place.kind == "city"
    for alias in place.all_aliases
]
_ALL_PLACE_PAIRS = [
    (alias, place)
    for place in PLACES
    for alias in place.all_aliases
]
_SCENE_PAIRS = [
    (alias, scene)
    for scene in SCENES
    for alias in scene.all_aliases
]
_SHOT_PAIRS = [
    (alias, shot)
    for shot, aliases in (
        ("full_body", ("拍全身", "全身照", "全身像", "全身")),
        ("half_body", ("拍半身", "半身照", "半身像", "半身")),
    )
    for alias in aliases
]


def _zh_number(value: str) -> int:
    value = value.strip()
    if value.isdigit():
        return int(value)
    if "十" in value:
        left, right = value.split("十", 1)
        tens = _ZH_DIGITS.get(left, 1) if left else 1
        ones = _ZH_DIGITS.get(right, 0) if right else 0
        return tens * 10 + ones
    if len(value) == 1 and value in _ZH_DIGITS:
        return _ZH_DIGITS[value]
    raise ValueError(f"Unsupported Chinese day number: {value!r}")


def _marker_day(match: re.Match[str]) -> int | None:
    if match.group("zhnum") is not None:
        day = _zh_number(match.group("zhnum"))
    elif match.group("ennum") is not None:
        day = int(match.group("ennum"))
    elif match.group("dnum") is not None:
        day = int(match.group("dnum"))
    else:
        return None
    return day if day >= 1 else None


def _split_segments(text: str) -> tuple[str, list[tuple[int | None, str]]]:
    markers = list(_DAY_MARKER_RE.finditer(text))
    if not markers:
        cleaned = text.strip()
        return "", [(None, cleaned)] if cleaned else []
    preamble = text[: markers[0].start()]
    segments: list[tuple[int | None, str]] = []
    for index, marker in enumerate(markers):
        end = markers[index + 1].start() if index + 1 < len(markers) else len(text)
        content = text[marker.end():end].strip(" \t\r\n:：,，;；-—、")
        day = _marker_day(marker)
        if content:
            segments.append((day, content))
    return preamble, segments


def _city_matches(text: str) -> list[AliasMatch[PlaceDef]]:
    return find_alias_matches(text, _CITY_PAIRS)


def _first_city(text: str) -> PlaceDef | None:
    matches = _city_matches(text)
    return matches[0].item if matches else None


def _unique_by_name(matches: Iterable[AliasMatch[PlaceDef]]) -> list[tuple[PlaceDef, AliasMatch[PlaceDef]]]:
    seen: set[str] = set()
    result: list[tuple[PlaceDef, AliasMatch[PlaceDef]]] = []
    for match in sorted(matches, key=lambda item: item.start):
        if match.item.name not in seen:
            seen.add(match.item.name)
            result.append((match.item, match))
    return result


def _nearest(matches: list[AliasMatch[object]], position: int) -> AliasMatch[object] | None:
    if not matches:
        return None
    return min(matches, key=lambda item: (abs(item.start - position), item.start))


def _join_unique(*parts: object) -> str:
    seen: set[str] = set()
    tokens: list[str] = []
    for part in parts:
        if not part:
            continue
        for token in str(part).split():
            if token and token not in seen:
                seen.add(token)
                tokens.append(token)
    return " ".join(tokens)


def _target(place: PlaceDef | None, city: PlaceDef | None) -> tuple[str, str]:
    """Return (Chinese, English) place focus including city context."""
    if place is not None:
        if place.kind == "city":
            return place.name, place.english[0]
        city_def = CITY_BY_NAME.get(place.city or "") or city
        zh = _join_unique(city_def.name if city_def else "", place.name)
        en = _join_unique(city_def.english[0] if city_def else "", place.english[0])
        return zh, en
    if city is not None:
        return city.name, city.english[0]
    return "", ""


def _queries(
    place: PlaceDef | None,
    city: PlaceDef | None,
    scenes: list[tuple[SceneDef, str]],
    shot: Shot,
    styles: tuple[str, ...],
) -> tuple[tuple[str, ...], tuple[str, ...]]:
    target_zh, target_en = _target(place, city)
    if place is None and city is not None and scenes:
        # No confirmed attraction: keep the city as context, but scene-only
        # results are still labelled "similar_scene" by the backend.
        target_zh = _join_unique(target_zh, scenes[0][1])
        target_en = _join_unique(target_en, scenes[0][0].english[0])
    if not target_zh and scenes:
        target_zh = _join_unique(*(term for _, term in scenes))
        target_en = _join_unique(*(scene.english[0] for scene, _ in scenes))

    scene_en = _join_unique(*(scene.english[0] for scene, _ in scenes))
    scene_zh = _join_unique(*(term for _, term in scenes))
    shot_en = SHOT_ENGLISH.get(shot, "")
    shot_zh = SHOT_CHINESE.get(shot, "")
    style_en = _join_unique(*(STYLE_ENGLISH.get(style, "") for style in styles[:2]))
    style_zh = _join_unique(*styles[:2])

    focus_en = target_en or scene_en or "travel"
    focus_zh = target_zh or scene_zh or "旅行"
    city_en = city.english[0] if city is not None else ""
    city_people = _join_unique(city_en, "people") if city_en else ""
    city_group = place is not None and place.kind == "city"

    # Week 2 prioritises person-bearing queries.  A generic city-level
    # "people" query is only used when the itinerary itself named the city;
    # otherwise it would inject the same town-wide images into every
    # attraction group and cross-group dedupe would starve later groups.
    specific_people_focus = focus_en
    if city_group and scene_en:
        specific_people_focus = _join_unique(focus_en, scene_en)
    queries: list[str] = [_join_unique(specific_people_focus, "people")]
    if city_group and scene_en and city_people:
        queries.append(city_people)
    elif scenes and not city_group:
        queries.append(_join_unique(focus_en, scene_en, "people"))

    if shot_en or style_en:
        queries.append(_join_unique(focus_en, shot_en, style_en, "portrait"))
    elif scene_en:
        queries.append(_join_unique(focus_en, scene_en, "portrait"))
    else:
        queries.append(_join_unique(focus_en, "portrait"))

    # Chinese query retains the extracted Chinese scene/shot/style terms.  A
    # source may choose to stop after the person-focused English queries.
    queries.append(_join_unique(focus_zh, scene_zh, shot_zh, style_zh, "人像"))

    deduped: list[str] = []
    for query in queries:
        if query and query not in deduped:
            deduped.append(query)

    # If person-focused queries produce too little, try the broad location
    # query, a city+scene query, and a country-level scene query before
    # falling back to a worldwide scene.  The backend labels these hits as
    # similar_scene; the city/country terms keep the inspiration relevant
    # instead of returning an arbitrary alley anywhere in the world.
    fallback: list[str] = []
    if focus_en:
        fallback.append(focus_en)
    if scenes:
        scene_en_one = scenes[0][0].english[0]
        if city_en:
            fallback.append(_join_unique(city_en, scene_en_one))
            fallback.append(_join_unique(city_en, scene_en_one, "people"))
        fallback.append(_join_unique("China", scene_en_one, "people"))
        fallback.append(_join_unique(scene_en_one, "people"))
        fallback.append(_join_unique(scenes[0][1], "人像"))
        fallback.append(_join_unique(scene_en_one, "portrait"))
    if not fallback:
        fallback = ["travel people", "旅行 人像"]

    fallback_deduped: list[str] = []
    for query in fallback:
        if query and query not in deduped and query not in fallback_deduped:
            fallback_deduped.append(query)

    return tuple(deduped[:4]), tuple(fallback_deduped[:4])


def parse_itinerary(
    text: str,
    *,
    styles: Iterable[str] = (),
    shot: str = "any",
    locale: str = "zh-CN",
) -> ItineraryPlan:
    del locale  # Reserved for future locale-specific rules.
    if shot not in ("any", "half_body", "full_body"):
        shot = "any"
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    preamble, segments = _split_segments(text)
    destination = _first_city(preamble) or _first_city(text)

    preferred_styles = [str(style).strip() for style in styles if str(style).strip()]
    text_styles = [style for style in sorted(STYLE_ENGLISH, key=len, reverse=True) if style in text]
    all_styles = tuple(dict.fromkeys([*preferred_styles, *text_styles]))

    current_city = _first_city(preamble) or destination
    groups: list[PlannedGroup] = []
    used_group_ids: set[str] = set()

    def add_group(
        *,
        day: int | None,
        place: PlaceDef | None,
        city: PlaceDef | None,
        scenes: list[tuple[SceneDef, str]],
        anchor: int,
        shot_matches: list[AliasMatch[str]],
        confidence: Literal["high", "medium", "low"],
    ) -> None:
        scene_matches_for_anchor = [
            (scene, term) for scene, term in scenes
        ]
        label = "·".join(dict.fromkeys(scene.label for scene, _ in scene_matches_for_anchor)) or None
        if shot_matches:
            nearest_shot = _nearest(shot_matches, anchor)
            group_shot: Shot = nearest_shot.item if nearest_shot else shot
        else:
            group_shot = shot  # type: ignore[assignment]
        queries, fallback = _queries(place, city, scene_matches_for_anchor, group_shot, all_styles)

        place_slug = place.slug if place is not None else city.slug if city is not None else "travel"
        scene_slug = "-".join(scene.slug for scene, _ in scene_matches_for_anchor) or "any"
        base_id = f"day{day if day is not None else 0}_{place_slug}_{scene_slug}"
        group_id = base_id
        suffix = 2
        while group_id in used_group_ids:
            group_id = f"{base_id}_{suffix}"
            suffix += 1
        used_group_ids.add(group_id)

        groups.append(PlannedGroup(
            group_id=group_id,
            day=day,
            place=place.name if place is not None else None,
            scene=label,
            city=city.name if city is not None else None,
            place_aliases=place.all_aliases if place is not None else (),
            city_aliases=city.all_aliases if city is not None else (),
            queries=queries,
            fallback_queries=fallback,
            shot=group_shot,
            styles=all_styles,
            confidence=confidence,
        ))

    for day, segment in segments:
        if not segment:
            continue
        place_matches = find_alias_matches(segment, _ALL_PLACE_PAIRS)
        city_matches = [match for match in place_matches if match.item.kind == "city"]
        attraction_matches = [match for match in place_matches if match.item.kind == "attraction"]

        if city_matches:
            current_city = city_matches[-1].item
        segment_city_matches = city_matches or _city_matches(segment)

        # A more specific child attraction wins over its parent (for example
        # 断桥 wins over 西湖) to avoid returning two groups for one spot.
        child_parents = {
            match.item.parent for match in attraction_matches if match.item.parent
        }
        kept_attractions = [
            match for match in attraction_matches if match.item.name not in child_parents
        ]
        kept_place_matches = [
            match for match in place_matches
            if (match.item.kind == "city" or match in kept_attractions)
        ]

        masked = mask_spans(segment, [(match.start, match.end) for match in place_matches])
        scene_matches = find_alias_matches(masked, _SCENE_PAIRS)
        shot_matches = find_alias_matches(masked, _SHOT_PAIRS)

        entries: list[tuple[PlaceDef, AliasMatch[PlaceDef], Literal["high", "medium", "low"]]] = []
        if kept_attractions:
            for place, match in _unique_by_name(kept_attractions):
                entries.append((place, match, "high"))
        elif segment_city_matches:
            for city, match in _unique_by_name(segment_city_matches):
                entries.append((city, match, "medium"))

        if entries:
            # Assign each scene to its nearest place occurrence.  The anchor is
            # the first occurrence of a place within this day segment.
            scenes_by_place: dict[int, list[tuple[SceneDef, str, AliasMatch[SceneDef]]]] = {
                index: [] for index in range(len(entries))
            }
            for scene_match in scene_matches:
                nearest_index = min(
                    range(len(entries)),
                    key=lambda index: (
                        abs(scene_match.start - entries[index][1].start),
                        entries[index][1].start,
                    ),
                )
                scenes_by_place[nearest_index].append(
                    (scene_match.item, scene_match.alias, scene_match)
                )
            for index, (place, match, confidence) in enumerate(entries):
                assigned = scenes_by_place[index]
                scene_defs: list[tuple[SceneDef, str]] = []
                seen_scene_labels: set[str] = set()
                for scene, term, _ in sorted(assigned, key=lambda item: item[2].start):
                    if scene.label not in seen_scene_labels:
                        seen_scene_labels.add(scene.label)
                        scene_defs.append((scene, term))
                city = CITY_BY_NAME.get(place.city or "") if place.kind == "attraction" else place
                if place.kind == "city":
                    city = place
                add_group(
                    day=day,
                    place=place,
                    city=city,
                    scenes=scene_defs,
                    anchor=match.start,
                    shot_matches=shot_matches,
                    confidence=confidence,
                )
        else:
            # No recognized place in this day.  Group by scene when possible;
            # otherwise keep one low-confidence "travel" group so the backend
            # can still explicitly report an empty/near-empty search.
            if scene_matches:
                grouped: dict[str, list[AliasMatch[SceneDef]]] = {}
                order: list[str] = []
                for scene_match in scene_matches:
                    label = scene_match.item.label
                    if label not in grouped:
                        grouped[label] = []
                        order.append(label)
                    grouped[label].append(scene_match)
                for label in order:
                    label_matches = grouped[label]
                    anchor = label_matches[0].start
                    scene_defs = [(label_matches[0].item, label_matches[0].alias)]
                    add_group(
                        day=day,
                        place=None,
                        city=current_city,
                        scenes=scene_defs,
                        anchor=anchor,
                        shot_matches=shot_matches,
                        confidence="low",
                    )
            else:
                add_group(
                    day=day,
                    place=None,
                    city=current_city,
                    scenes=[],
                    anchor=0,
                    shot_matches=shot_matches,
                    confidence="low",
                )

        # Keep city context for a later scene-only day.  A city mentioned in a
        # day wins; otherwise the city of a recognized attraction is a safe hint.
        if city_matches:
            current_city = city_matches[-1].item
        elif kept_attractions:
            attraction_city = kept_attractions[-1].item.city
            if attraction_city:
                current_city = CITY_BY_NAME.get(attraction_city) or current_city

    if not groups:
        groups = [PlannedGroup(
            group_id="day0_travel_any",
            day=None,
            place=None,
            scene=None,
            city=None,
            place_aliases=(),
            city_aliases=(),
            queries=("travel people", "travel portrait", "旅行 人像"),
            fallback_queries=(),
            shot=shot,  # type: ignore[arg-type]
            styles=all_styles,
            confidence="low",
        )]

    return ItineraryPlan(groups=tuple(groups), destination=destination.name if destination else None)
