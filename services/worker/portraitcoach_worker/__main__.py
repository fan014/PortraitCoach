"""Command-line entry point for C's first-week work.

Examples (run from the repository root):
    python -m portraitcoach_worker --plan "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。"
    python -m portraitcoach_worker "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。" --styles 自然

The module paths need PYTHONPATH to include ``services/worker`` and
``services/api``; see services/worker/README.md.
"""
from __future__ import annotations

import argparse
import dataclasses
import json
import os
import sys
import time
from pathlib import Path
from types import SimpleNamespace


def _configure_stdout() -> None:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    except (AttributeError, ValueError):
        pass


def main(argv: list[str] | None = None) -> int:
    _configure_stdout()
    parser = argparse.ArgumentParser(
        prog="python -m portraitcoach_worker",
        description="PortraitCoach C worker: parse a Chinese itinerary and query the first source.",
    )
    parser.add_argument("itinerary", nargs="?", help="multiple-day itinerary text")
    parser.add_argument("--plan", action="store_true", help="print parsed groups/queries without network access")
    parser.add_argument("--styles", default="", help="comma-separated style words, for example: 自然,温柔")
    parser.add_argument("--shot", choices=["any", "half_body", "full_body"], default="any")
    parser.add_argument("--media-dir", default=".data/media", help="private media directory shared with the API")
    parser.add_argument("--max-seconds", type=int, default=60, help="overall search budget")
    parser.add_argument("--no-media", action="store_true", help="do not download preview media")
    parser.add_argument("--text", help="read itinerary text from a UTF-8 file instead of argv")
    args = parser.parse_args(argv)

    itinerary = args.itinerary
    if args.text:
        itinerary = Path(args.text).read_text(encoding="utf-8")
    if not itinerary or not itinerary.strip():
        parser.error("provide an itinerary or --text FILE")
    styles = [part.strip() for part in args.styles.split(",") if part.strip()]

    from .itinerary import parse_itinerary

    if args.plan:
        plan = parse_itinerary(itinerary, styles=styles, shot=args.shot)
        print(json.dumps({
            "destination": plan.destination,
            "groups": [dataclasses.asdict(group) for group in plan.groups],
        }, ensure_ascii=False, indent=2))
        return 0

    if args.no_media:
        os.environ["PORTRAITCOACH_FETCH_MEDIA"] = "0"

    from portraitcoach_api.schemas import SearchRequest
    from portraitcoach_api.search import SearchUnavailable

    from .backend import create_backend

    backend = create_backend(SimpleNamespace(media_dir=Path(args.media_dir)))
    request = SearchRequest(
        itinerary_text=itinerary,
        preferences={"styles": styles, "shot": args.shot},
    )
    try:
        batch = backend.search(request, deadline=int(time.time()) + args.max_seconds)
    except SearchUnavailable:
        print(json.dumps({"outcome": "failed", "code": "SOURCE_UNAVAILABLE"}, ensure_ascii=False))
        return 2
    print(json.dumps(batch.model_dump(mode="json"), ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
