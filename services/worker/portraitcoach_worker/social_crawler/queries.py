"""Target resolution and public-search query generation."""
from __future__ import annotations

import re
from dataclasses import dataclass

from ..catalog import PLACES, SCENES, SHOT_CHINESE, STYLE_ENGLISH, PlaceDef, SceneDef
from ..textutil import find_alias_matches
from .config import PLATFORM_LABELS, SUPPORTED_PLATFORMS, CrawlConfig, TargetSpec

PLATFORM_DOMAINS = {
    "xiaohongshu": "xiaohongshu.com",
    "douyin": "douyin.com",
    "instagram": "instagram.com",
    "weibo": "weibo.com",
    "web": None,
}

_POSE_TERMS: dict[str, tuple[str, ...]] = {
    "站立": ("站立", "站着", "站姿", "站拍", "站立拍照", "站立照"),
    "站姿": ("站立", "站着", "站姿", "站拍", "站立拍照", "站立照"),
    "坐姿": ("坐姿", "坐着", "坐拍", "坐下", "坐地上", "坐在", "坐在台阶"),
    "行走": ("走路", "行走", "走拍", "走动", "漫步", "抓拍", "walking", "walk"),
    "走路": ("走路", "行走", "走拍", "走动", "漫步", "抓拍", "walking", "walk"),
    "回眸": ("回眸", "回头", "回眸一笑", "转身", "look back", "looking back"),
    "侧身": ("侧身", "侧面", "侧颜", "45度", "四十五度", "侧拍"),
    "背影": ("背影", "背身", "背面", "背对镜头", "back view"),
    "正面": ("正面", "正对镜头", "看向镜头", "看镜头"),
    "看远方": ("看远方", "望向远方", "望向远处", "看看远处", "看风景", "looking away"),
    "摸帽子": ("摸帽子", "扶帽", "帽子", "鸭舌帽"),
    "提裙摆": ("提裙摆", "裙摆", "提裙", "拎裙子"),
    "撑伞": ("油纸伞", "撑伞", "打伞", "汉服伞", "伞下"),
    "道具": ("道具", "互动", "扇子", "饮品", "奶茶", "咖啡", "花束", "鲜花", "相机", "书本"),
    "倚靠": ("倚靠", "靠着", "靠在", "倚着", "扶着栏杆", "扶栏", "栏杆"),
    "撩发": ("撩发", "拨发", "摸头发", "整理头发", "头发"),
    "蹲姿": ("蹲姿", "蹲下", "蹲着", "蹲拍"),
    "比耶": ("比耶", "剪刀手", "v字", "耶", "peace sign"),
    "举手": ("举手", "张开双臂", "抬手", "伸手", "比心"),
    "低头": ("低头", "垂眸", "不看镜头"),
    "大笑": ("大笑", "笑容", "微笑", "笑着"),
}

_SHOT_EVIDENCE = {
    "full_body": ("全身", "全身照", "全身像", "full body", "full-body", "fullbody"),
    "half_body": ("半身", "半身照", "半身像", "上半身", "half body", "half-body", "halfbody"),
}


@dataclass(frozen=True)
class PoseGroup:
    requested: str
    aliases: tuple[str, ...]


def _fold(value: str) -> str:
    return value.strip().casefold()


def resolve_place_def(name: str | None) -> PlaceDef | None:
    if not name:
        return None
    needle = _fold(name)
    for place in PLACES:
        if needle == _fold(place.name) or any(needle == _fold(alias) for alias in place.all_aliases):
            return place
    return None


def place_aliases(name: str | None) -> tuple[str, ...]:
    if not name:
        return ()
    place = resolve_place_def(name)
    if place is None:
        return (name.strip(),)
    return tuple(dict.fromkeys((name.strip(), *place.all_aliases)))


def resolve_scene(scene: str | None) -> tuple[str, tuple[str, ...]]:
    if not scene:
        return "", ()
    needle = _fold(scene)
    for definition in SCENES:
        if needle == _fold(definition.label) or any(needle == _fold(alias) for alias in definition.all_aliases):
            return definition.label, tuple(dict.fromkeys((scene.strip(), *definition.all_aliases)))
    return scene.strip(), (scene.strip(),)


def location_match_details(target: TargetSpec, text: str) -> tuple[str, str | None]:
    """Return (matched|similar_scene|unknown, evidence) from source text only."""
    haystack = text or ""
    spot_aliases = place_aliases(target.spot)
    place_aliases_ = place_aliases(target.place)
    if target.spot:
        if spot_aliases:
            matches = find_alias_matches(haystack, [(alias, alias) for alias in spot_aliases])
            if matches:
                return "matched", f"文本提及具体地点「{matches[0].alias}」"
        if place_aliases_:
            matches = find_alias_matches(haystack, [(alias, alias) for alias in place_aliases_])
            if matches:
                return "similar_scene", f"仅提及「{matches[0].alias}」，未确认具体地点「{target.spot}」"
        return "unknown", None
    if place_aliases_:
        matches = find_alias_matches(haystack, [(alias, alias) for alias in place_aliases_])
        if matches:
            return "matched", f"文本提及地点「{matches[0].alias}」"
    return "unknown", None


def scene_match_details(scene: str | None, text: str) -> tuple[str, str | None]:
    if not scene:
        return "not_requested", None
    _, aliases = resolve_scene(scene)
    matches = find_alias_matches(text or "", [(alias, alias) for alias in aliases])
    if matches:
        return "matched", f"文本提及场景「{matches[0].alias}」"
    return "unknown", None


def shot_match_details(shot: str, text: str) -> tuple[str, str | None]:
    if shot == "any":
        return "not_requested", None
    aliases = _SHOT_EVIDENCE.get(shot, ())
    matches = find_alias_matches(text or "", [(alias, alias) for alias in aliases])
    if matches:
        return "matched", f"文本提及景别「{matches[0].alias}」"
    other = "half_body" if shot == "full_body" else "full_body"
    other_matches = find_alias_matches(text or "", [(alias, alias) for alias in _SHOT_EVIDENCE[other]])
    if other_matches:
        return "mismatch", f"文本提及的是另一景别「{other_matches[0].alias}」"
    return "unknown", None


def pose_groups(poses: tuple[str, ...]) -> tuple[PoseGroup, ...]:
    groups: list[PoseGroup] = []
    for requested in poses:
        key = _fold(requested)
        aliases: tuple[str, ...] | None = None
        for name, values in _POSE_TERMS.items():
            if key == _fold(name):
                aliases = values
                break
        groups.append(PoseGroup(requested=requested, aliases=aliases or (requested,)))
    return tuple(groups)


def style_aliases(styles: tuple[str, ...]) -> tuple[tuple[str, tuple[str, ...]], ...]:
    groups: list[tuple[str, tuple[str, ...]]] = []
    for style in styles:
        english = STYLE_ENGLISH.get(style)
        aliases = (style, english) if english else (style,)
        groups.append((style, tuple(dict.fromkeys(alias for alias in aliases if alias))))
    return tuple(groups)


def _dedupe_terms(terms: list[str]) -> list[str]:
    result: list[str] = []
    seen: set[str] = set()
    for term in terms:
        cleaned = re.sub(r"\s+", " ", term or "").strip()
        key = cleaned.casefold()
        if cleaned and key not in seen:
            seen.add(key)
            result.append(cleaned)
    return result


def _site_prefix(platform: str) -> str:
    domain = PLATFORM_DOMAINS.get(platform)
    return f"site:{domain}" if domain else ""


def _with_site(platform: str, terms: list[str] | str) -> str:
    prefix = _site_prefix(platform)
    body = " ".join(_dedupe_terms(terms)) if isinstance(terms, list) else terms.strip()
    return f"{prefix} {body}".strip()


def build_queries(target: TargetSpec, platform: str, limit: int = 3) -> list[str]:
    """Build a small, purposefully bounded set of public search queries."""
    if platform not in SUPPORTED_PLATFORMS:
        raise ValueError(f"不支持的平台：{platform}")
    location = [target.place]
    if target.spot and target.spot not in target.place:
        location.append(target.spot)
    place_only = [target.place]
    shot = SHOT_CHINESE.get(target.shot, "")
    candidates: list[list[str] | str] = []
    # The public image index's site: filter degrades sharply when a query gets
    # long or contains words that are rare in titles (站立/侧身/河边/自然).
    # Keep discovery queries short and put the detailed pose constraints in the
    # explainable filter/score instead.
    candidates.append(_with_site(platform, [*location, "拍照", shot]))
    for extra in target.extra_queries:
        if extra.lower().startswith(("site:", "http://", "https://")):
            candidates.append(extra.strip())
        else:
            candidates.append(_with_site(platform, [*location, extra.strip()]))
    # Broader variant without the spot: still checked against the target's
    # location evidence later, so it cannot smuggle in a city-only result when
    # require_location is on.
    candidates.append(_with_site(platform, [*place_only, "拍照姿势", shot]))
    # Split wording variant: some titles say "拍照" and "姿势" separately.
    candidates.append(_with_site(platform, [*location, "拍照", "姿势", shot]))
    queries: list[str] = []
    seen: set[str] = set()
    for candidate in candidates:
        query = re.sub(r"\s+", " ", candidate).strip()
        key = query.casefold()
        if query and key not in seen:
            seen.add(key)
            queries.append(query)
        if len(queries) >= max(1, limit):
            break
    return queries


def describe_target(target: TargetSpec) -> str:
    return f"{target.label}（{target.id}）"


def platform_label(platform: str) -> str:
    return PLATFORM_LABELS.get(platform, platform)
