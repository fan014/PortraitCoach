"""Probe the official Pexels search API.

Usage:
    $env:PORTRAITCOACH_PEXELS_KEY = 'your-api-key'
    python -m portraitcoach_worker.pexels_probe "Wuzhen people" --max-photos 3

Pexels is an international service; verify API/CDN reachability from the
target network before enabling it for the team.  With --download-dir the probe
stores up to --max-photos validated media files locally for inspection.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import tempfile
import time
from pathlib import Path


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except (AttributeError, ValueError):
        pass

    parser = argparse.ArgumentParser(
        prog="python -m portraitcoach_worker.pexels_probe",
        description="Query the official Pexels image API.",
    )
    parser.add_argument("query", nargs="+", help="Pexels search query, for example: Wuzhen people")
    parser.add_argument("--max-photos", type=int, default=3)
    parser.add_argument("--per-page", type=int, default=10)
    parser.add_argument("--max-seconds", type=int, default=30)
    parser.add_argument("--download-dir", help="download validated media files for local inspection")
    args = parser.parse_args(argv)
    query = " ".join(args.query)

    api_key = os.environ.get("PORTRAITCOACH_PEXELS_KEY") or os.environ.get("PEXELS_API_KEY") or ""
    media_dir = Path(args.download_dir) if args.download_dir else Path(
        tempfile.mkdtemp(prefix="portraitcoach-pexels-probe-")
    )
    from .sources.pexels import PexelsSource

    source = PexelsSource(
        api_key,
        media_dir,
        fetch_media=bool(args.download_dir),
    )
    capability = source.capabilities()[0].model_dump(mode="json")
    deadline = time.time() + max(1, args.max_seconds)
    result = source.search([query], deadline=deadline, per_page=args.per_page)
    photos = []
    for index, photo in enumerate(result.photos[: max(0, args.max_photos)]):
        item = {
            "title": photo.title,
            "source_url": photo.source_url,
            "thumbnail_url": photo.thumbnail_url,
            "author": photo.author,
            "media_urls": list(photo.media_urls),
        }
        if args.download_dir:
            item["media_key"] = source.fetch_media(photo, deadline=deadline)
        photos.append(item)
    print(json.dumps({
        "query": query,
        "status": result.status,
        "reason_code": result.reason_code,
        "capability": capability,
        "rights_policy": "Pexels License; media fetched only for verified sources; cloud processing disabled",
        "photos": photos,
    }, ensure_ascii=False, indent=2))
    if not api_key or result.status == "disabled":
        return 2
    return 0 if result.status in {"ok", "empty"} else 1


if __name__ == "__main__":
    raise SystemExit(main())
