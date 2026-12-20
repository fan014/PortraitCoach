"""Explainable filtering and scoring for social reference candidates."""
from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass, field
from typing import Any

from ..relevance import is_off_topic, metadata_has_person
from ..textutil import find_alias_matches
from .config import CrawlConfig, TargetSpec
from .discovery import RawImage
from .queries import (
    location_match_details,
    pose_groups,
    scene_match_details,
    shot_match_details,
    style_aliases,
)

_SOCIAL_PORTRAIT_CJK = (
    "拍照", "旅拍", "写真", "姿势", "穿搭", "出片", "打卡", "街拍", "游客照",
    "人像", "氛围感", "拍照姿势", "构图", "机位",
)
_SOCIAL_PORTRAIT_LATIN_RE = re.compile(
    r"\b(?:pose|poses|posing|photoshoot|ootd|outfit|portrait|photo\s+ideas?|photography)\b",
    re.IGNORECASE,
)

_NOISE_CJK = (
    "头像", "壁纸", "表情包", "二维码", "宣传单", "海报", "易拉宝", "展板",
    "菜单", "价目表", "招聘", "招生", "水印", "广告图", "封面设计",
)
_NOISE_LATIN_RE = re.compile(
    r"\b(?:logo|watermark|poster|banner|template|coupon|discount|ppt|wallpaper|avatar|qrcode)\b",
    re.IGNORECASE,
)
_COMMERCIAL_CJK = (
    "套餐", "团购", "优惠", "预约", "预订", "定金", "价格", "多少钱", "妆发",
    "跟拍", "约拍", "摄影师推荐", "含服装", "包妆造", "低价", "咨询",
    "租借", "化妆", "造型", "免费旅拍", "免费客片", "客片", "送旅拍",
    "旅拍一小时", "到店", "汉服体验", "妆造", "摄影师",
)
_COMMERCIAL_LATIN_RE = re.compile(
    r"\b(?:booking|coupon|discount|package|promo)\b",
    re.IGNORECASE,
)

PLATFORM_PRIORITY = 5


@dataclass
class Evaluation:
    candidate_id: str
    score: int
    passed: bool
    reject_reasons: list[str]
    components: list[dict[str, Any]]
    location_match: str
    location_evidence: str | None
    scene_match: str
    scene_evidence: str | None
    shot_match: str
    shot_evidence: str | None
    pose_matches: list[dict[str, Any]] = field(default_factory=list)
    style_matches: list[str] = field(default_factory=list)
    portrait_cue: bool = False
    commercial_signal: bool = False
    noise_signal: bool = False

    def component_map(self) -> dict[str, int]:
        return {str(item["key"]): int(item["points"]) for item in self.components}


def _contains_any_cjk(text: str, terms: tuple[str, ...]) -> str | None:
    for term in terms:
        if term in text:
            return term
    return None


def has_social_portrait_cue(text: str) -> bool:
    if metadata_has_person(text):
        return True
    if _contains_any_cjk(text, _SOCIAL_PORTRAIT_CJK):
        return True
    return bool(_SOCIAL_PORTRAIT_LATIN_RE.search(text or ""))


def commercial_signal(text: str) -> str | None:
    found = _contains_any_cjk(text, _COMMERCIAL_CJK)
    if found:
        return found
    match = _COMMERCIAL_LATIN_RE.search(text or "")
    return match.group(0) if match else None


def noise_signal(text: str) -> str | None:
    if is_off_topic(text):
        return "off_topic_or_safety"
    found = _contains_any_cjk(text, _NOISE_CJK)
    if found:
        return found
    match = _NOISE_LATIN_RE.search(text or "")
    return match.group(0) if match else None


def candidate_id_for(target_id: str, image: RawImage) -> str:
    raw = f"{target_id}|{image.media_key}".encode("utf-8")
    return hashlib.sha1(raw).hexdigest()[:16]


def _component(key: str, label: str, points: int, max_points: int, reason: str) -> dict[str, Any]:
    return {
        "key": key,
        "label": label,
        "points": points,
        "max_points": max_points,
        "reason": reason,
    }


def evaluate_image(image: RawImage, target: TargetSpec, config: CrawlConfig) -> Evaluation:
    evidence = image.evidence_text
    reasons: list[str] = []

    location_match, location_evidence = location_match_details(target, evidence)
    scene_match, scene_evidence = scene_match_details(target.scene, evidence)
    shot_match, shot_evidence = shot_match_details(target.shot, evidence)

    groups = pose_groups(target.poses)
    pose_matches: list[dict[str, Any]] = []
    for group in groups:
        matches = find_alias_matches(evidence, [(alias, alias) for alias in group.aliases])
        pose_matches.append({
            "pose": group.requested,
            "matched": bool(matches),
            "evidence": matches[0].alias if matches else None,
        })
    matched_pose_count = sum(1 for item in pose_matches if item["matched"])

    style_matches: list[str] = []
    for style, aliases in style_aliases(target.styles):
        matches = find_alias_matches(evidence, [(alias, style) for alias in aliases])
        if matches and style not in style_matches:
            style_matches.append(style)

    portrait_cue = has_social_portrait_cue(evidence)
    commercial = commercial_signal(evidence)
    noise = noise_signal(evidence)

    if noise:
        reasons.append("off_topic_or_safety" if noise == "off_topic_or_safety" else "noise_keyword")
    for keyword in target.exclude_keywords:
        if keyword and keyword.casefold() in evidence.casefold():
            reasons.append("excluded_keyword")
            break
    if config.exclude_commercial and commercial:
        reasons.append("commercial_content")

    if config.require_location:
        if location_match == "matched":
            pass
        elif location_match == "similar_scene" and config.allow_similar_location:
            pass
        else:
            reasons.append("location_mismatch")
    if config.require_scene and target.scene and scene_match != "matched":
        reasons.append("scene_mismatch")
    if config.require_pose and groups and matched_pose_count == 0:
        reasons.append("pose_mismatch")
    if config.require_person and not portrait_cue:
        reasons.append("person_cue_missing")

    low_resolution = False
    if image.width and image.height:
        if image.width < config.min_width or image.height < config.min_height:
            low_resolution = True
            reasons.append("low_resolution")
        if config.portrait_only and image.width > image.height:
            reasons.append("landscape")

    components: list[dict[str, Any]] = []
    location_points = 30 if location_match == "matched" else 10 if location_match == "similar_scene" else 0
    components.append(_component(
        "location", "地点", location_points, 30,
        location_evidence or "标题/正文未提供可核实的地点文字",
    ))

    if target.scene:
        scene_points = 15 if scene_match == "matched" else 0
        components.append(_component(
            "scene", "场景", scene_points, 15,
            scene_evidence or f"未在文本中确认场景「{target.scene}」",
        ))
    if groups:
        pose_points = round(15 * matched_pose_count / len(groups)) if groups else 0
        hit_names = [item["pose"] for item in pose_matches if item["matched"]]
        reason = f"命中 {matched_pose_count}/{len(groups)} 个姿势词：{'、'.join(hit_names)}" if hit_names else "未在文本中命中指定姿势词（图片本身仍需人工判断）"
        components.append(_component("pose", "姿势", pose_points, 15, reason))

    if shot_match == "not_requested":
        shot_points = 0
        shot_reason = "未指定景别"
    else:
        shot_points = {"matched": 10, "unknown": 4, "mismatch": 0}.get(shot_match, 0)
        shot_reason = shot_evidence or "文本未写明景别，仅按竖图候选保留"
        components.append(_component("shot", "景别", shot_points, 10, shot_reason))

    person_points = 10 if portrait_cue else 0
    components.append(_component(
        "portrait", "人像线索", person_points, 10,
        "标题/正文/标签含人物或拍照意图" if portrait_cue else "未发现人物或人像拍摄线索",
    ))

    min_side = min(image.width or 0, image.height or 0)
    pixels = (image.width or 0) * (image.height or 0)
    if not image.width or not image.height:
        quality_points, quality_reason = 2, "索引未提供尺寸"
    elif min_side >= 1000 and pixels >= 1_200_000:
        quality_points, quality_reason = 10, f"{image.width}×{image.height}，高分辨率"
    elif min_side >= 800 and pixels >= 700_000:
        quality_points, quality_reason = 8, f"{image.width}×{image.height}，分辨率良好"
    elif not low_resolution:
        quality_points, quality_reason = 5, f"{image.width}×{image.height}，达到最低尺寸"
    else:
        quality_points, quality_reason = 0, f"{image.width}×{image.height}，低于最低尺寸"
    components.append(_component("quality", "画质", quality_points, 10, quality_reason))

    source_points = PLATFORM_PRIORITY if image.platform in {"xiaohongshu", "douyin", "instagram", "weibo"} else 3
    components.append(_component(
        "source", "来源", source_points, 5,
        "优先社交平台" if source_points == PLATFORM_PRIORITY else "公开网页索引",
    ))

    if target.styles:
        style_points = 5 if style_matches else 0
        components.append(_component(
            "style", "风格", style_points, 5,
            f"文本提及风格：{'、'.join(style_matches)}" if style_matches else "文本未提及指定风格（视觉风格需人工判断）",
        ))

    if commercial:
        components.append(_component(
            "commercial", "商业信号", -8, 0,
            f"出现商业词「{commercial}」；不是质量否决项，可在配置中开启排除",
        ))

    score = max(0, min(100, sum(int(item["points"]) for item in components)))
    if score < config.min_score:
        reasons.append("low_score")

    # Stable reason order for easier diffing.
    reasons = list(dict.fromkeys(reasons))
    return Evaluation(
        candidate_id=candidate_id_for(target.id, image),
        score=score,
        passed=not reasons,
        reject_reasons=reasons,
        components=components,
        location_match=location_match,
        location_evidence=location_evidence,
        scene_match=scene_match,
        scene_evidence=scene_evidence,
        shot_match=shot_match,
        shot_evidence=shot_evidence,
        pose_matches=pose_matches,
        style_matches=style_matches,
        portrait_cue=portrait_cue,
        commercial_signal=bool(commercial),
        noise_signal=bool(noise),
    )


def link_only_rights(author: str | None, platform: str) -> dict[str, Any]:
    """Conservative rights record for every social-index candidate."""
    return {
        "status": "link_only",
        "link_allowed": True,
        "preview_allowed": False,
        "download_allowed": False,
        "derivation_allowed": False,
        "cloud_processing_allowed": False,
        "training_allowed": False,
        "license_code": None,
        "license_url": None,
        "attribution": author or f"{platform} 原作者见原帖（公开索引未提供作者字段）",
        "review_preview_allowed": True,
        "reason": "公开索引命中不等于授权；缩略图仅用于内部人工筛选，完整原图和训练用途需另行取得授权",
    }
