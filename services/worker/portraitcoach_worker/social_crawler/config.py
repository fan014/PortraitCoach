"""Configuration and input parsing for the social reference crawler."""
from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Any

SUPPORTED_PLATFORMS = ("xiaohongshu", "douyin", "instagram", "weibo", "web")
PLATFORM_LABELS = {
    "xiaohongshu": "小红书",
    "douyin": "抖音",
    "instagram": "Instagram",
    "weibo": "微博",
    "web": "公开网页",
}
DEFAULT_PERSON_DETECTION = "auto"
SHOT_ALIASES = {
    "any": "any",
    "不限": "any",
    "full_body": "full_body",
    "full body": "full_body",
    "fullbody": "full_body",
    "全身": "full_body",
    "全身照": "full_body",
    "half_body": "half_body",
    "half body": "half_body",
    "halfbody": "half_body",
    "半身": "half_body",
    "半身照": "half_body",
}


def normalize_shot(value: object) -> str:
    key = str(value or "any").strip().lower()
    if key not in SHOT_ALIASES:
        raise ValueError(f"不支持的景别 {value!r}，可用 any / full_body / half_body 或 全身 / 半身")
    return SHOT_ALIASES[key]


def _string_tuple(value: object) -> tuple[str, ...]:
    if value is None:
        return ()
    if isinstance(value, str):
        parts = re.split(r"[,，、]", value)
    elif isinstance(value, (list, tuple)):
        parts = [str(part) for part in value]
    else:
        raise ValueError("列表字段必须是数组或逗号分隔字符串")
    return tuple(dict.fromkeys(part.strip() for part in parts if part and part.strip()))


def _slug(value: str, fallback: str) -> str:
    slug = re.sub(r"[^a-zA-Z0-9_-]+", "-", value.strip()).strip("-")[:48]
    return slug or fallback


def _bool(value: object, default: bool) -> bool:
    if value is None:
        return default
    if isinstance(value, bool):
        return value
    return str(value).strip().lower() not in {"0", "false", "no", "off", ""}


def _int(value: object, default: int, *, minimum: int = 0, maximum: int = 100000) -> int:
    if value is None:
        return default
    try:
        parsed = int(value)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"无法解析整数：{value!r}") from exc
    return max(minimum, min(maximum, parsed))


def _float(value: object, default: float, *, minimum: float = 0.0, maximum: float = 600.0) -> float:
    if value is None:
        return default
    try:
        parsed = float(value)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"无法解析数字：{value!r}") from exc
    return max(minimum, min(maximum, parsed))


@dataclass(frozen=True)
class TargetSpec:
    """One reference-photo intent, for example "乌镇·西栅·河边·全身". """

    id: str
    place: str
    spot: str | None = None
    scene: str | None = None
    shot: str = "any"
    poses: tuple[str, ...] = ()
    styles: tuple[str, ...] = ()
    exclude_keywords: tuple[str, ...] = ()
    extra_queries: tuple[str, ...] = ()
    day: int | None = None

    @property
    def label(self) -> str:
        parts = [self.place]
        if self.spot and self.spot != self.place:
            parts.append(self.spot)
        if self.scene:
            parts.append(self.scene)
        if self.shot != "any":
            parts.append("全身" if self.shot == "full_body" else "半身")
        return "·".join(parts)

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "day": self.day,
            "place": self.place,
            "spot": self.spot,
            "scene": self.scene,
            "shot": self.shot,
            "poses": list(self.poses),
            "styles": list(self.styles),
            "exclude_keywords": list(self.exclude_keywords),
            "extra_queries": list(self.extra_queries),
            "label": self.label,
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any], index: int = 0) -> "TargetSpec":
        place = str(data.get("place") or "").strip()
        if not place:
            raise ValueError(f"targets[{index}] 缺少 place")
        spot = str(data.get("spot") or "").strip() or None
        scene = str(data.get("scene") or "").strip() or None
        target_id = _slug(str(data.get("id") or ""), f"target-{index + 1}")
        return cls(
            id=target_id,
            day=_int(data.get("day"), 0, minimum=0, maximum=365) or None,
            place=place,
            spot=spot,
            scene=scene,
            shot=normalize_shot(data.get("shot", "any")),
            poses=_string_tuple(data.get("poses")),
            styles=_string_tuple(data.get("styles")),
            exclude_keywords=_string_tuple(data.get("exclude_keywords")),
            extra_queries=_string_tuple(data.get("extra_queries")),
        )


@dataclass
class CrawlConfig:
    """All knobs for one crawl run."""

    targets: list[TargetSpec]
    name: str = "social-reference"
    platforms: tuple[str, ...] = ("xiaohongshu", "douyin")
    queries_per_platform: int = 3
    max_pages: int = 1
    page_size: int = 30
    max_results_per_target: int = 20
    min_width: int = 640
    min_height: int = 640
    portrait_only: bool = True
    min_score: int = 45
    require_location: bool = True
    allow_similar_location: bool = False
    require_person: bool = True
    require_scene: bool = False
    require_pose: bool = False
    exclude_commercial: bool = False
    noise_filter: bool = True
    enrich_notes: bool = True
    max_note_images: int = 9
    download_previews: bool = True
    person_detection: str = DEFAULT_PERSON_DETECTION
    preview_max_bytes: int = 600_000
    request_interval: float = 1.2
    request_timeout: float = 20.0
    max_seconds: float = 180.0
    user_agent: str = "PortraitCoach/0.18 (public reference screening; no login)"

    def __post_init__(self) -> None:
        if not self.targets:
            raise ValueError("至少需要一个 target")
        if len(self.targets) > 24:
            raise ValueError("一次最多 24 个 target")
        ids = [target.id for target in self.targets]
        if len(ids) != len(set(ids)):
            raise ValueError("target.id 不能重复")
        unknown = [platform for platform in self.platforms if platform not in SUPPORTED_PLATFORMS]
        if unknown:
            raise ValueError(f"不支持的平台：{', '.join(unknown)}")
        self.person_detection = str(
            self.person_detection or DEFAULT_PERSON_DETECTION
        ).strip().lower()
        if self.person_detection not in {"off", "auto", "required"}:
            raise ValueError("person_detection 只能是 off / auto / required")
        if self.person_detection != "off" and not self.download_previews:
            if self.person_detection == "auto":
                # Visual detection needs review thumbnails.  When previews are
                # deliberately disabled, the automatic default degrades to
                # metadata-only rather than rejecting an otherwise valid config.
                self.person_detection = "off"
            else:
                raise ValueError("开启 person_detection 需要 download_previews=true，因为检测在审核缩略图上运行")
        self.platforms = tuple(dict.fromkeys(self.platforms))

    def to_dict(self) -> dict[str, Any]:
        data = dict(self.__dict__)
        data["platforms"] = list(self.platforms)
        data["targets"] = [target.to_dict() for target in self.targets]
        return data

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "CrawlConfig":
        if not isinstance(data, dict):
            raise ValueError("配置文件顶层必须是 JSON 对象")
        raw_targets = data.get("targets")
        if not isinstance(raw_targets, list) or not raw_targets:
            raise ValueError("配置缺少非空 targets 数组")
        targets = [
            TargetSpec.from_dict(item, index)
            for index, item in enumerate(raw_targets)
            if isinstance(item, dict)
        ]
        if len(targets) != len(raw_targets):
            raise ValueError("targets 中每一项都必须是对象")
        platforms = tuple(
            platform.strip().lower()
            for platform in _string_tuple(data.get("platforms", ["xiaohongshu", "douyin"]))
        )
        download_previews = _bool(data.get("download_previews"), True)
        return cls(
            targets=targets,
            name=str(data.get("name") or "social-reference").strip()[:80],
            platforms=platforms or ("xiaohongshu", "douyin"),
            queries_per_platform=_int(data.get("queries_per_platform"), 3, minimum=1, maximum=5),
            max_pages=_int(data.get("max_pages"), 1, minimum=1, maximum=5),
            page_size=_int(data.get("page_size"), 30, minimum=5, maximum=60),
            max_results_per_target=_int(data.get("max_results_per_target"), 20, minimum=1, maximum=200),
            min_width=_int(data.get("min_width"), 640, minimum=0, maximum=10000),
            min_height=_int(data.get("min_height"), 640, minimum=0, maximum=10000),
            portrait_only=_bool(data.get("portrait_only"), True),
            min_score=_int(data.get("min_score"), 45, minimum=0, maximum=100),
            require_location=_bool(data.get("require_location"), True),
            allow_similar_location=_bool(data.get("allow_similar_location"), False),
            require_person=_bool(data.get("require_person"), True),
            require_scene=_bool(data.get("require_scene"), False),
            require_pose=_bool(data.get("require_pose"), False),
            exclude_commercial=_bool(data.get("exclude_commercial"), False),
            noise_filter=_bool(data.get("noise_filter"), True),
            enrich_notes=_bool(data.get("enrich_notes"), True),
            max_note_images=_int(data.get("max_note_images"), 9, minimum=1, maximum=30),
            download_previews=download_previews,
            person_detection=str(
                data.get("person_detection")
                or (DEFAULT_PERSON_DETECTION if download_previews else "off")
            ).strip().lower(),
            preview_max_bytes=_int(data.get("preview_max_bytes"), 600_000, minimum=10_000, maximum=5_000_000),
            request_interval=_float(data.get("request_interval"), 1.2, minimum=0.0, maximum=120.0),
            request_timeout=_float(data.get("request_timeout"), 20.0, minimum=1.0, maximum=120.0),
            max_seconds=_float(data.get("max_seconds"), 180.0, minimum=5.0, maximum=3600.0),
            user_agent=str(data.get("user_agent") or "PortraitCoach/0.18 (public reference screening; no login)"),
        )


def load_config(path: str | Path) -> CrawlConfig:
    config_path = Path(path)
    data = json.loads(config_path.read_text(encoding="utf-8-sig"))
    return CrawlConfig.from_dict(data)


def quick_config(
    *,
    place: str,
    spot: str | None = None,
    scene: str | None = None,
    shot: str = "any",
    poses: str | tuple[str, ...] = (),
    styles: str | tuple[str, ...] = (),
    platforms: str | tuple[str, ...] = ("xiaohongshu", "douyin"),
    **overrides: Any,
) -> CrawlConfig:
    """Build a one-target config from CLI flags."""

    target = TargetSpec(
        id="quick-target",
        place=place.strip(),
        spot=spot.strip() if spot else None,
        scene=scene.strip() if scene else None,
        shot=normalize_shot(shot),
        poses=_string_tuple(poses),
        styles=_string_tuple(styles),
    )
    data: dict[str, Any] = {
        "name": f"quick-{target.label}",
        "targets": [target.to_dict()],
        "platforms": list(_string_tuple(platforms)),
    }
    data.update({key: value for key, value in overrides.items() if value is not None})
    return CrawlConfig.from_dict(data)
