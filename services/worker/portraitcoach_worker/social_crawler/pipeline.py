"""End-to-end crawl: discover -> enrich -> filter -> rank -> review artifacts."""
from __future__ import annotations

import hashlib
import json
import logging
import time
import urllib.parse
from collections import OrderedDict, defaultdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable

from ..http_client import HttpFetchError
from .config import PLATFORM_LABELS, CrawlConfig, TargetSpec
from .discovery import (
    PREVIEW_ALLOWED_HOSTS,
    RawImage,
    XhsNote,
    fetch_360_page,
    fetch_xhs_note,
    xhs_note_to_raw_images,
)
from .filters import Evaluation, evaluate_image, link_only_rights
from .http import PublicHttpClient, host_matches
from .person_detection import PersonDetectorUnavailable, create_person_detector
from .queries import build_queries
from .report import write_candidates_csv, write_report

logger = logging.getLogger(__name__)

_ERROR_STATUSES = {"timeout", "rate_limited", "error"}
_PLATFORM_ORDER = {"xiaohongshu": 0, "douyin": 1, "instagram": 2, "weibo": 3, "web": 4}
_NOTICE = (
    "公开索引命中不等于授权。所有社交候选保持 link_only / training_allowed=false；"
    "本地缩略图仅用于人工筛选，完整原图、训练、发布和再分发需另行取得授权。"
)


def _iso_from_timestamp(timestamp: float) -> str:
    return datetime.fromtimestamp(timestamp, tz=timezone.utc).astimezone().isoformat(timespec="seconds")


def _slug(value: str, fallback: str = "social-crawl") -> str:
    slug = "".join(ch if ch.isalnum() or ch in "-_" else "-" for ch in value.strip()).strip("-")
    return slug[:48] or fallback


def _status_for_error(exc: HttpFetchError) -> tuple[str, str]:
    if exc.kind == "rate_limited":
        return "rate_limited", "PROVIDER_RATE_LIMITED"
    if exc.kind == "timeout":
        return "timeout", "PROVIDER_TIMEOUT"
    if exc.kind == "blocked":
        return "error", "PROVIDER_ACCESS_REFUSED"
    if exc.kind == "decode":
        return "error", "PROVIDER_DECODE_ERROR"
    if exc.kind == "network":
        return "error", "PROVIDER_NETWORK_ERROR"
    if exc.kind == "too_large":
        return "error", "PROVIDER_RESPONSE_TOO_LARGE"
    if exc.kind == "disallowed":
        return "error", "PROVIDER_URL_DISALLOWED"
    if exc.kind == "http":
        return "error", "PROVIDER_HTTP_ERROR"
    return "error", "PROVIDER_ERROR"


def _sniff_image(data: bytes) -> tuple[str, str] | None:
    if data.startswith(b"\xff\xd8\xff"):
        return "jpg", "image/jpeg"
    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return "png", "image/png"
    if len(data) >= 12 and data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "webp", "image/webp"
    if data[:6] in (b"GIF87a", b"GIF89a"):
        return "gif", "image/gif"
    return None


def _write_jsonl(path: Path, records: list[dict[str, Any]]) -> None:
    with path.open("w", encoding="utf-8", newline="\n") as handle:
        for record in records:
            handle.write(json.dumps(record, ensure_ascii=False) + "\n")


def _preview_referer(url: str) -> str:
    host = (urllib.parse.urlsplit(url).hostname or "").lower()
    if host.endswith("xhscdn.com"):
        return "https://www.xiaohongshu.com/"
    return "https://image.so.com/"


def download_preview(
    client: PublicHttpClient,
    image: RawImage,
    *,
    filename_base: str,
    preview_dir: Path,
    deadline: float,
    max_bytes: int,
) -> dict[str, Any]:
    """Fetch a small review thumbnail.  This is never an original/training asset."""
    if not image.preview_url:
        return {"local_preview": None, "preview_mime": None, "preview_sha256": None, "preview_error": "no_preview_url"}
    host = (urllib.parse.urlsplit(image.preview_url).hostname or "").lower()
    if not host_matches(host, PREVIEW_ALLOWED_HOSTS):
        return {"local_preview": None, "preview_mime": None, "preview_sha256": None, "preview_error": "preview_host_not_allowed"}
    try:
        response = client.get(
            image.preview_url,
            allowed_suffixes=PREVIEW_ALLOWED_HOSTS,
            deadline=deadline,
            max_bytes=max_bytes,
            accept="image/avif,image/webp,image/png,image/jpeg,image/*;q=0.8",
            extra_headers={"Referer": _preview_referer(image.preview_url)},
        )
    except HttpFetchError as exc:
        return {"local_preview": None, "preview_mime": None, "preview_sha256": None, "preview_error": f"preview_http_{exc.kind}"}
    sniffed = _sniff_image(response.data)
    if sniffed is None:
        return {"local_preview": None, "preview_mime": None, "preview_sha256": None, "preview_error": "preview_not_an_image"}
    extension, mime = sniffed
    filename = f"{filename_base}.{extension}"
    (preview_dir / filename).write_bytes(response.data)
    return {
        "local_preview": f"review/previews/{filename}",
        "preview_mime": mime,
        "preview_sha256": hashlib.sha256(response.data).hexdigest(),
        "preview_error": None,
    }


def _candidate_from_evaluation(
    image: RawImage,
    evaluation: Evaluation,
    target: TargetSpec,
) -> dict[str, Any]:
    return {
        "candidate_id": evaluation.candidate_id,
        "target_id": target.id,
        "target_label": target.label,
        "platform": image.platform,
        "platform_label": PLATFORM_LABELS.get(image.platform, image.platform),
        "content_type": image.content_type,
        "title": image.title,
        "description": image.description,
        "tags": list(image.tags),
        "author": image.author,
        "author_display": image.author or "见原帖",
        "source_url": image.source_url,
        "preview_url": image.preview_url,
        "media_url": image.media_url,
        "width": image.width,
        "height": image.height,
        "mime": image.mime,
        "query": image.query,
        "location_match": evaluation.location_match,
        "location_evidence": evaluation.location_evidence,
        "scene_match": evaluation.scene_match,
        "scene_evidence": evaluation.scene_evidence,
        "shot_match": evaluation.shot_match,
        "shot_evidence": evaluation.shot_evidence,
        "pose_matches": evaluation.pose_matches,
        "style_matches": evaluation.style_matches,
        "portrait_cue": evaluation.portrait_cue,
        "commercial_signal": evaluation.commercial_signal,
        "score": evaluation.score,
        "score_breakdown": evaluation.components,
        "published_at": image.published_at,
        "liked_count": image.liked_count,
        "collected_count": image.collected_count,
        "comment_count": image.comment_count,
        "share_count": image.share_count,
        "expanded_from_note": image.expanded_from_note,
        "fetched_via": image.fetched_via,
        "rights": link_only_rights(image.author, image.platform),
        "training_eligible": False,
        "review_only": True,
        "local_preview": None,
        "preview_mime": None,
        "preview_sha256": None,
        "preview_error": None,
        "person_detection": None,
        "person_detection_error": None,
    }


def _rejection_record(
    image: RawImage,
    target: TargetSpec,
    evaluation: Evaluation | None,
    reasons: list[str],
) -> dict[str, Any]:
    return {
        "target_id": target.id,
        "target_label": target.label,
        "platform": image.platform,
        "title": image.title,
        "source_url": image.source_url,
        "query": image.query,
        "media_key": image.media_key,
        "score": evaluation.score if evaluation is not None else None,
        "reasons": list(dict.fromkeys(reasons)),
        "location_match": evaluation.location_match if evaluation is not None else None,
        "location_evidence": evaluation.location_evidence if evaluation is not None else None,
        "scene_match": evaluation.scene_match if evaluation is not None else None,
        "shot_match": evaluation.shot_match if evaluation is not None else None,
        "pose_matches": evaluation.pose_matches if evaluation is not None else [],
    }


def _source_status(records: list[dict[str, Any]], candidate_count: int) -> str:
    if not records:
        return "disabled"
    ok_records = [record for record in records if record["status"] == "ok"]
    failed_records = [record for record in records if record["status"] != "ok"]
    if ok_records:
        if candidate_count > 0:
            return "partial" if failed_records else "ok"
        if failed_records:
            return "partial"
        return "empty"
    return failed_records[0]["status"] if failed_records else "error"


def _combine_platform_status(target_statuses: list[str], candidate_count: int) -> str:
    if not target_statuses:
        return "disabled"
    if candidate_count > 0:
        return "partial" if any(status in _ERROR_STATUSES for status in target_statuses) else "ok"
    if all(status == "empty" for status in target_statuses):
        return "empty"
    if any(status == "empty" for status in target_statuses):
        return "partial"
    for status in target_statuses:
        if status in _ERROR_STATUSES:
            return status
    return "partial"


def _target_platform_summary(
    platform: str,
    records: list[dict[str, Any]],
    *,
    candidate_count: int,
    processed_count: int,
    detail_attempts: int,
    detail_successes: int,
    detail_failures: int,
) -> dict[str, Any]:
    errors = [
        f"{record['reason_code']}@{record['page'] + 1}"
        for record in records
        if record["status"] != "ok"
    ]
    return {
        "platform": platform,
        "label": PLATFORM_LABELS.get(platform, platform),
        "status": _source_status(records, candidate_count),
        "query_count": len(records),
        "raw_count": sum(record["raw_count"] for record in records),
        "processed_count": processed_count,
        "candidate_count": candidate_count,
        "errors": errors,
        "detail_attempts": detail_attempts,
        "detail_successes": detail_successes,
        "detail_failures": detail_failures,
        "queries": records,
    }


def run_crawl(
    config: CrawlConfig,
    output_dir: str | Path,
    *,
    client: PublicHttpClient | None = None,
    person_detector: Any | None = None,
    run_id: str | None = None,
    now_fn: Callable[[], float] = time.time,
    monotonic_fn: Callable[[], float] = time.monotonic,
) -> dict[str, Any]:
    """Run one crawl and write candidates/rejected/summary plus review artifacts."""
    out = Path(output_dir)
    if out.exists() and any(out.iterdir()):
        raise FileExistsError(f"输出目录非空，请换一个新目录：{out}")
    out.mkdir(parents=True, exist_ok=True)
    preview_dir = out / "review" / "previews"
    preview_dir.mkdir(parents=True, exist_ok=True)

    started_wall = now_fn()
    started_at = _iso_from_timestamp(started_wall)
    started_mono = monotonic_fn()
    deadline = started_mono + config.max_seconds
    actual_run_id = run_id or f"{datetime.fromtimestamp(started_wall).strftime('%Y%m%d-%H%M%S')}-{_slug(config.name)}"
    http = client or PublicHttpClient(
        config.user_agent,
        request_interval=config.request_interval,
        request_timeout=config.request_timeout,
    )
    detector = person_detector
    person_meta: dict[str, Any] = {
        "mode": config.person_detection,
        "enabled": False,
        "model": None,
        "error": None,
    }
    if config.person_detection != "off":
        if detector is not None:
            person_meta.update(enabled=True, model=getattr(detector, "model_name", None))
        else:
            try:
                detector = create_person_detector()
                person_meta.update(enabled=True, model=detector.model_name)
            except PersonDetectorUnavailable as exc:
                person_meta["error"] = str(exc)
                if config.person_detection == "required":
                    raise RuntimeError(f"person_detection=required but detector unavailable: {exc}") from exc
                logger.warning("person detector unavailable; continuing with metadata-only screening: %s", exc)

    (out / "run.json").write_text(
        json.dumps({
            "run_id": actual_run_id,
            "name": config.name,
            "created_at": started_at,
            "notice": _NOTICE,
            "config": config.to_dict(),
        }, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    all_candidates: list[dict[str, Any]] = []
    all_rejected: list[dict[str, Any]] = []
    target_summaries: list[dict[str, Any]] = []
    raw_total = 0
    processed_total = 0
    detail_attempt_total = 0
    detail_success_total = 0
    detail_failure_total = 0
    previews_downloaded = 0
    note_cache: dict[str, tuple[XhsNote | None, str | None]] = {}

    for target in config.targets:
        target_raw = 0
        target_processed = 0
        target_rejected_start = len(all_rejected)
        seen_media: dict[str, str] = {}
        target_selected: list[dict[str, Any]] = []
        platform_records: dict[str, list[dict[str, Any]]] = {}
        platform_meta: dict[str, dict[str, int]] = {}

        for platform in config.platforms:
            queries = build_queries(target, platform, config.queries_per_platform)
            records: list[dict[str, Any]] = []
            index_hits: list[RawImage] = []
            stop_platform = False

            for query in queries:
                for page in range(config.max_pages):
                    if monotonic_fn() >= deadline:
                        record = {
                            "target_id": target.id, "platform": platform, "query": query,
                            "page": page, "status": "timeout", "raw_count": 0,
                            "reason_code": "PROVIDER_TIMEOUT",
                        }
                        records.append(record)
                        stop_platform = True
                        break
                    try:
                        images = fetch_360_page(
                            http,
                            query=query,
                            requested_platform=platform,
                            target_id=target.id,
                            page=page,
                            page_size=config.page_size,
                            deadline=deadline,
                        )
                    except HttpFetchError as exc:
                        status, reason_code = _status_for_error(exc)
                        records.append({
                            "target_id": target.id, "platform": platform, "query": query,
                            "page": page, "status": status, "raw_count": 0,
                            "reason_code": reason_code,
                            "http_status": exc.status,
                        })
                        logger.warning(
                            "social index failed target=%s platform=%s page=%s status=%s code=%s http=%s retry_after=%s",
                            target.id, platform, page + 1, status, reason_code, exc.status, exc.retry_after,
                        )
                        if exc.kind in {"rate_limited", "timeout", "disallowed", "blocked"}:
                            stop_platform = True
                        break
                    raw_total += len(images)
                    target_raw += len(images)
                    records.append({
                        "target_id": target.id, "platform": platform, "query": query,
                        "page": page, "status": "ok", "raw_count": len(images),
                        "reason_code": None,
                    })
                    index_hits.extend(images)
                    if not images:
                        break
                if stop_platform:
                    break

            grouped: "OrderedDict[tuple[str, str], list[RawImage]]" = OrderedDict()
            for image in index_hits:
                grouped.setdefault((image.platform, image.post_id), []).append(image)

            processed: list[RawImage] = []
            detail_attempts = 0
            detail_successes = 0
            detail_failures = 0
            for (hit_platform, post_id), group in grouped.items():
                used_note = False
                if config.enrich_notes and hit_platform == "xiaohongshu":
                    prefilter = any(evaluate_image(hit, target, config).passed for hit in group)
                    if prefilter:
                        detail_attempts += 1
                        detail_attempt_total += 1
                        if post_id not in note_cache:
                            note_cache[post_id] = fetch_xhs_note(http, post_id=post_id, deadline=deadline)
                        note, error = note_cache[post_id]
                        if note is not None and note.images:
                            expanded = xhs_note_to_raw_images(
                                note, group, max_images=config.max_note_images,
                            )
                            if expanded:
                                processed.extend(expanded)
                                detail_successes += 1
                                detail_success_total += 1
                                used_note = True
                        if not used_note:
                            detail_failures += 1
                            detail_failure_total += 1
                            logger.info(
                                "xhs note enrichment skipped target=%s post=%s reason=%s",
                                target.id, post_id, error or "no_images",
                            )
                if not used_note:
                    processed.extend(group)

            processed_total += len(processed)
            target_processed += len(processed)
            for image in processed:
                evaluation = evaluate_image(image, target, config)
                if not evaluation.passed:
                    all_rejected.append(_rejection_record(image, target, evaluation, evaluation.reject_reasons))
                    continue
                if image.media_key in seen_media:
                    all_rejected.append(_rejection_record(
                        image, target, evaluation, ["duplicate_media"],
                    ))
                    continue
                seen_media[image.media_key] = evaluation.candidate_id
                target_selected.append({
                    "image": image,
                    "evaluation": evaluation,
                    "platform": platform,
                })

            platform_records[platform] = records
            platform_meta[platform] = {
                "processed_count": len(processed),
                "detail_attempts": detail_attempts,
                "detail_successes": detail_successes,
                "detail_failures": detail_failures,
            }

        target_selected.sort(key=lambda item: (
            -item["evaluation"].score,
            -((item["image"].width or 0) * (item["image"].height or 0)),
            _PLATFORM_ORDER.get(item["image"].platform, 9),
            item["image"].discovery_id,
        ))
        selected: list[dict[str, Any]] = []
        overflow: list[dict[str, Any]] = []
        platform_candidate_counts: dict[str, int] = defaultdict(int)
        for item in target_selected:
            if len(selected) >= config.max_results_per_target:
                overflow.append(item)
                continue
            image: RawImage = item["image"]
            evaluation: Evaluation = item["evaluation"]
            candidate = _candidate_from_evaluation(image, evaluation, target)
            if config.download_previews:
                if monotonic_fn() >= deadline:
                    candidate["preview_error"] = "deadline"
                else:
                    preview = download_preview(
                        http,
                        image,
                        filename_base=candidate["candidate_id"],
                        preview_dir=preview_dir,
                        deadline=deadline,
                        max_bytes=config.preview_max_bytes,
                    )
                    candidate.update(preview)
                    if preview.get("local_preview"):
                        previews_downloaded += 1

            if config.person_detection != "off":
                detection: dict[str, Any] | None = None
                detection_error: str | None = None
                if detector is None:
                    detection_error = person_meta.get("error") or "detector_unavailable"
                elif not candidate.get("local_preview"):
                    detection_error = candidate.get("preview_error") or "preview_missing"
                else:
                    try:
                        detection = detector.detect(out / candidate["local_preview"])
                    except Exception as exc:
                        detection_error = str(exc) or type(exc).__name__
                        logger.warning(
                            "person detector failed target=%s candidate=%s error=%s",
                            target.id, candidate["candidate_id"], detection_error,
                        )
                if detection is not None:
                    candidate["person_detection"] = detection
                    if int(detection.get("person_count", 0)) == 0:
                        rejection = _rejection_record(
                            image, target, evaluation, ["no_person_in_preview"],
                        )
                        rejection["person_detection"] = detection
                        all_rejected.append(rejection)
                        continue
                else:
                    candidate["person_detection_error"] = detection_error
                    if config.person_detection == "required":
                        rejection = _rejection_record(
                            image, target, evaluation, ["person_analysis_unavailable"],
                        )
                        rejection["person_detection_error"] = detection_error
                        all_rejected.append(rejection)
                        continue

            all_candidates.append(candidate)
            selected.append(item)
            platform_candidate_counts[item["platform"]] += 1

        for item in overflow:
            all_rejected.append(_rejection_record(
                item["image"], target, item["evaluation"], ["target_limit"],
            ))

        platform_summaries: list[dict[str, Any]] = []
        for platform in config.platforms:
            records = platform_records.get(platform, [])
            meta = platform_meta.get(platform, {
                "processed_count": 0, "detail_attempts": 0,
                "detail_successes": 0, "detail_failures": 0,
            })
            platform_summaries.append(_target_platform_summary(
                platform,
                records,
                candidate_count=platform_candidate_counts.get(platform, 0),
                processed_count=meta["processed_count"],
                detail_attempts=meta["detail_attempts"],
                detail_successes=meta["detail_successes"],
                detail_failures=meta["detail_failures"],
            ))

        target_summaries.append({
            "target_id": target.id,
            "label": target.label,
            "day": target.day,
            "place": target.place,
            "spot": target.spot,
            "scene": target.scene,
            "shot": target.shot,
            "poses": list(target.poses),
            "styles": list(target.styles),
            "raw_count": target_raw,
            "processed_count": target_processed,
            "candidate_count": len(selected),
            "rejected_count": len(all_rejected) - target_rejected_start,
            "platforms": platform_summaries,
        })
        logger.info(
            "target done id=%s raw=%d candidates=%d rejected=%d",
            target.id, target_raw, len(selected), len(all_rejected) - target_rejected_start,
        )

    global_sources: list[dict[str, Any]] = []
    for platform in config.platforms:
        target_entries = [
            next(item for item in target["platforms"] if item["platform"] == platform)
            for target in target_summaries
        ]
        candidate_count = sum(item["candidate_count"] for item in target_entries)
        global_sources.append({
            "platform": platform,
            "label": PLATFORM_LABELS.get(platform, platform),
            "status": _combine_platform_status([item["status"] for item in target_entries], candidate_count),
            "query_count": sum(item["query_count"] for item in target_entries),
            "raw_count": sum(item["raw_count"] for item in target_entries),
            "candidate_count": candidate_count,
            "errors": [error for item in target_entries for error in item["errors"]],
        })

    finished_wall = now_fn()
    elapsed = max(0.0, monotonic_fn() - started_mono)
    summary: dict[str, Any] = {
        "run_id": actual_run_id,
        "name": config.name,
        "started_at": started_at,
        "finished_at": _iso_from_timestamp(finished_wall),
        "elapsed_seconds": round(elapsed, 2),
        "raw_total": raw_total,
        "processed_total": processed_total,
        "candidate_total": len(all_candidates),
        "rejected_total": len(all_rejected),
        "previews_downloaded": previews_downloaded,
        "detail_attempt_total": detail_attempt_total,
        "detail_success_total": detail_success_total,
        "detail_failure_total": detail_failure_total,
        "person_detection": person_meta,
        "targets": target_summaries,
        "sources": global_sources,
        "notice": _NOTICE,
    }

    _write_jsonl(out / "candidates.jsonl", all_candidates)
    _write_jsonl(out / "rejected.jsonl", all_rejected)
    write_candidates_csv(out / "candidates.csv", all_candidates)
    write_report(out / "review" / "index.html", summary, all_candidates)
    (out / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    return summary
