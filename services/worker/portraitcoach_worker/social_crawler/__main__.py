"""CLI for the public-page social reference crawler."""
from __future__ import annotations

import argparse
import json
import logging
import re
import sys
import time
from pathlib import Path
from typing import Any

from .config import CrawlConfig, load_config, normalize_shot, quick_config
from .queries import build_queries, describe_target, platform_label
from .pipeline import run_crawl


def _configure_stdout() -> None:
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8")
        except (AttributeError, ValueError):
            pass


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="python -m portraitcoach_worker.social_crawler",
        description="按地点/场景/姿势/景别，从公开图片索引预筛小红书、抖音等参考候选（只输出 link_only 审核队列）。",
    )
    parser.add_argument("config", nargs="?", help="JSON 配置文件；省略时用 --place 等快捷参数")
    parser.add_argument("--place", help="地点，例如 乌镇 / 杭州")
    parser.add_argument("--spot", help="具体景点，例如 西栅 / 断桥")
    parser.add_argument("--scene", help="场景，例如 河边 / 巷道 / 门前")
    parser.add_argument("--shot", default=None, help="景别：any / full_body / half_body 或 全身 / 半身")
    parser.add_argument("--poses", help="姿势关键词，逗号分隔，例如 站立,侧身,回眸")
    parser.add_argument("--styles", help="风格关键词，逗号分隔，例如 自然,温柔")
    parser.add_argument("--platforms", help="平台，逗号分隔：xiaohongshu,douyin,instagram,weibo,web")
    parser.add_argument("--out", help="输出目录（必须不存在或为空）；默认 .data/social-crawl/<时间>-<名称>")
    parser.add_argument("--queries-per-platform", type=int, default=None, help="每个目标/平台最多发出的查询数")
    parser.add_argument("--max-pages", type=int, default=None, help="每条查询最多读取的索引页数")
    parser.add_argument("--page-size", type=int, default=None, help="每页最多接收的索引结果数")
    parser.add_argument("--max-items", type=int, default=None, help="每个目标最多保留的候选数")
    parser.add_argument("--min-width", type=int, default=None)
    parser.add_argument("--min-height", type=int, default=None)
    parser.add_argument("--min-score", type=int, default=None, help="最低分（0-100）")
    parser.add_argument("--max-seconds", type=float, default=None, help="整个任务的时间预算")
    parser.add_argument("--interval", type=float, default=None, help="同一主机两次请求的最小间隔秒数")
    parser.add_argument("--allow-similar-location", action="store_true", help="允许仅命中城市/上位地点的同类场景候选")
    parser.add_argument("--allow-landscape", action="store_true", help="允许横图（默认只保留竖图）")
    parser.add_argument("--no-location-required", action="store_true", help="关闭地点文字证据硬过滤")
    parser.add_argument("--no-person-required", action="store_true", help="关闭人像线索硬过滤")
    parser.add_argument("--strict", action="store_true", help="要求场景和至少一个指定姿势在文本中命中，并排除商业广告")
    parser.add_argument("--exclude-commercial", action="store_true", help="排除含预约/套餐/跟拍等商业信号的条目")
    parser.add_argument("--include-commercial", action="store_true", help="快捷模式下允许商业信号条目（默认排除）")
    parser.add_argument("--no-previews", action="store_true", help="不下载 240px 左右的审核缩略图；auto 人物检测会自动关闭")
    parser.add_argument("--no-enrich", action="store_true", help="不读取小红书公开笔记页，仅使用索引元数据")
    parser.add_argument("--person-detect", action="store_true", help="兼容开关：显式开启 auto 人物检测（默认已开启）")
    parser.add_argument("--require-person-detect", action="store_true", help="要求每张候选完成画面人物检测，否则拒绝")
    parser.add_argument("--dry-run", action="store_true", help="只打印生成的查询，不联网")
    parser.add_argument("--quiet", action="store_true")
    parser.add_argument("--verbose", action="store_true")
    return parser


def _apply_overrides(config: CrawlConfig, args: argparse.Namespace) -> CrawlConfig:
    if args.queries_per_platform is not None:
        config.queries_per_platform = max(1, min(5, args.queries_per_platform))
    if args.max_pages is not None:
        config.max_pages = max(1, min(5, args.max_pages))
    if args.page_size is not None:
        config.page_size = max(5, min(60, args.page_size))
    if args.max_items is not None:
        config.max_results_per_target = max(1, min(200, args.max_items))
    if args.min_width is not None:
        config.min_width = max(0, args.min_width)
    if args.min_height is not None:
        config.min_height = max(0, args.min_height)
    if args.min_score is not None:
        config.min_score = max(0, min(100, args.min_score))
    if args.max_seconds is not None:
        config.max_seconds = max(5.0, args.max_seconds)
    if args.interval is not None:
        config.request_interval = max(0.0, args.interval)
    if args.platforms:
        config.platforms = tuple(
            part.strip().lower() for part in re.split(r"[,，]", args.platforms) if part.strip()
        )
    if args.allow_similar_location:
        config.allow_similar_location = True
    if args.allow_landscape:
        config.portrait_only = False
    if args.no_location_required:
        config.require_location = False
    if args.no_person_required:
        config.require_person = False
    if args.strict:
        config.require_scene = True
        config.require_pose = True
        config.exclude_commercial = True
    if args.exclude_commercial:
        config.exclude_commercial = True
    if args.no_previews:
        config.download_previews = False
    if args.no_enrich:
        config.enrich_notes = False
    if args.require_person_detect:
        config.person_detection = "required"
    elif args.person_detect and config.person_detection == "off":
        config.person_detection = "auto"
    # Re-validate after direct attribute edits.
    return CrawlConfig.from_dict(config.to_dict())


def _quick_from_args(args: argparse.Namespace) -> CrawlConfig:
    overrides: dict[str, Any] = {}
    overrides.update({
        "queries_per_platform": args.queries_per_platform,
        "max_pages": args.max_pages,
        "page_size": args.page_size,
        "max_results_per_target": args.max_items,
        "min_width": args.min_width,
        "min_height": args.min_height,
        "min_score": args.min_score,
        "max_seconds": args.max_seconds,
        "request_interval": args.interval,
        "allow_similar_location": True if args.allow_similar_location else None,
        "portrait_only": False if args.allow_landscape else None,
        "require_location": False if args.no_location_required else None,
        "require_person": False if args.no_person_required else None,
        "require_scene": True if args.strict else None,
        "require_pose": True if args.strict else None,
        "exclude_commercial": (
            True if (args.strict or args.exclude_commercial or not args.include_commercial) else False
        ),
        "download_previews": False if args.no_previews else None,
        "enrich_notes": False if args.no_enrich else None,
    })
    return quick_config(
        place=args.place,
        spot=args.spot,
        scene=args.scene,
        shot=normalize_shot(args.shot or "any"),
        poses=args.poses or (),
        styles=args.styles or (),
        platforms=args.platforms or ("xiaohongshu", "douyin"),
        **{key: value for key, value in overrides.items() if value is not None},
    )


def _default_output_dir(config: CrawlConfig) -> Path:
    slug = re.sub(r"[^a-zA-Z0-9_-]+", "-", config.name).strip("-")[:32] or "crawl"
    base = Path(".data") / "social-crawl" / f"{time.strftime('%Y%m%d-%H%M%S')}-{slug}"
    candidate = base
    suffix = 2
    while candidate.exists():
        candidate = base.with_name(f"{base.name}-{suffix}")
        suffix += 1
    return candidate


def main(argv: list[str] | None = None) -> int:
    _configure_stdout()
    parser = _build_parser()
    args = parser.parse_args(argv)
    if args.config and args.place:
        parser.error("配置文件与 --place 快捷参数不能同时使用")
    if not args.config and not args.place:
        parser.error("请提供 config，或至少提供 --place")

    try:
        if args.config:
            config = _apply_overrides(load_config(args.config), args)
        else:
            config = _quick_from_args(args)
            config = _apply_overrides(config, args)
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        parser.error(str(exc))

    if args.dry_run:
        payload = {
            "name": config.name,
            "platforms": list(config.platforms),
            "queries": {
                target.id: {
                    platform: build_queries(target, platform, config.queries_per_platform)
                    for platform in config.platforms
                }
                for target in config.targets
            },
            "targets": [target.to_dict() for target in config.targets],
        }
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return 0

    if not args.quiet:
        logging.basicConfig(
            level=logging.DEBUG if args.verbose else logging.INFO,
            format="[social-crawl] %(message)s",
            stream=sys.stderr,
        )
        for target in config.targets:
            print(f"目标：{describe_target(target)}", file=sys.stderr)
            for platform in config.platforms:
                for query in build_queries(target, platform, config.queries_per_platform):
                    print(f"  {platform_label(platform)} ← {query}", file=sys.stderr)

    output_dir = Path(args.out) if args.out else _default_output_dir(config)
    try:
        summary = run_crawl(config, output_dir)
    except FileExistsError as exc:
        print(f"错误：{exc}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print("已中断。已完成的阶段性文件可能仍保留在输出目录中。", file=sys.stderr)
        return 130

    status_line = " | ".join(
        f"{source['label']}={source['status']}({source['candidate_count']})"
        for source in summary["sources"]
    )
    print(f"预筛完成：候选 {summary['candidate_total']}，拒绝 {summary['rejected_total']}，"
          f"审核缩略图 {summary['previews_downloaded']}，耗时 {summary['elapsed_seconds']}s")
    print(f"来源状态：{status_line}")
    print(f"输出目录：{output_dir.resolve()}")
    print("先看：review\\index.html（图片化审核页）")
    print("数据：candidates.jsonl / candidates.csv / rejected.jsonl / summary.json")
    print("注意：候选均为 link_only，仅用于人工筛选；未取得授权前不得进入训练集或产品图库。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
