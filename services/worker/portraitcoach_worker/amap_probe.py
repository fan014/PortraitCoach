"""Probe the official AMap POI 2.0 photo endpoint.

Usage (key from environment):
    $env:PORTRAITCOACH_AMAP_KEY = 'your-web-service-key'
    python -m portraitcoach_worker.amap_probe "乌镇 西栅" --max-photos 3

This prints photo titles, photo URLs and POI source links.  It does not download
or cache images, and it does not assert reuse/derivative rights.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except (AttributeError, ValueError):
        pass

    parser = argparse.ArgumentParser(
        prog="python -m portraitcoach_worker.amap_probe",
        description="Query AMap POI photos via the official Web Service API.",
    )
    parser.add_argument("keyword", nargs="+", help="AMap POI keyword, for example: 乌镇 西栅")
    parser.add_argument("--max-photos", type=int, default=3)
    parser.add_argument("--page-size", type=int, default=5)
    parser.add_argument("--max-seconds", type=int, default=30)
    args = parser.parse_args(argv)
    keyword = " ".join(args.keyword)

    api_key = os.environ.get("PORTRAITCOACH_AMAP_KEY") or os.environ.get("AMAP_KEY") or ""
    from .sources.amap import AmapPoiSource

    source = AmapPoiSource(api_key)
    capability = source.capabilities()[0].model_dump(mode="json")
    result = source.search(
        keyword,
        deadline=time.time() + max(1, args.max_seconds),
        page_size=args.page_size,
    )
    photos = [
        {
            "title": photo.title,
            "url": photo.photo_url,
            "source_url": photo.source_url,
            "poi_id": photo.poi_id,
            "poi_name": photo.poi_name,
            "address": photo.address,
            "cityname": photo.cityname,
            "adname": photo.adname,
        }
        for photo in result.photos[: max(0, args.max_photos)]
    ]
    print(json.dumps({
        "keyword": keyword,
        "status": result.status,
        "reason_code": result.reason_code,
        "capability": capability,
        "rights_policy": "link/preview only; no download or derivative permission asserted",
        "photos": photos,
    }, ensure_ascii=False, indent=2))
    if not api_key or result.status == "disabled":
        return 2
    return 0 if result.status in {"ok", "empty"} else 1


if __name__ == "__main__":
    raise SystemExit(main())
