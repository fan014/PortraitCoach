import csv
import json
import urllib.parse

from portraitcoach_worker.http_client import HttpFetchError
from portraitcoach_worker.social_crawler.__main__ import main as crawler_main
from portraitcoach_worker.social_crawler.config import CrawlConfig, TargetSpec
from portraitcoach_worker.social_crawler.discovery import (
    RawImage,
    canonical_source_link,
    parse_360_response,
    parse_xhs_note,
)
from portraitcoach_worker.social_crawler.filters import evaluate_image, link_only_rights
from portraitcoach_worker.social_crawler.http import HttpResponse
from portraitcoach_worker.social_crawler.pipeline import run_crawl
from portraitcoach_worker.social_crawler.queries import build_queries


def make_raw(**overrides):
    values = dict(
        discovery_id="img-1",
        platform="xiaohongshu",
        source_url="https://www.xiaohongshu.com/explore/aaaaaaaaaaaaaaaaaaaaaaaa",
        post_id="aaaaaaaaaaaaaaaaaaaaaaaa",
        content_type="image_post",
        title="乌镇西栅河边全身照 女生站立侧身 自然氛围感 #拍照姿势",
        description="",
        tags=("拍照姿势",),
        author=None,
        preview_url="https://p0.ssl.qhimgs1.com/thumb.jpg",
        media_url="https://img.example/photo.jpg",
        media_id="img-1",
        width=1080,
        height=1440,
        mime="image/jpeg",
        query="site:xiaohongshu.com 乌镇 西栅 拍照姿势 全身",
        target_id="wuzhen-xizha",
    )
    values.update(overrides)
    return RawImage(**values)


def xhs_state_html(note_id, *, images, title="乌镇西栅河边拍照姿势", author="测试作者"):
    image_list = []
    for index, (preview, media) in enumerate(images):
        image_list.append({
            "fileId": f"file-{index + 1}",
            "width": 1080,
            "height": 1440,
            "urlPre": preview,
            "urlDefault": media,
            "infoList": [
                {"imageScene": "WB_PRV", "url": preview},
                {"imageScene": "WB_DFT", "url": media},
            ],
        })
    state = {
        "note": {
            "noteDetailMap": {
                note_id: {
                    "note": {
                        "noteId": note_id,
                        "title": title,
                        "desc": "乌镇西栅河边拍照姿势，女生全身站立侧身，自然氛围感。",
                        "time": 1700000000000,
                        "user": {"nickname": author},
                        "interactInfo": {
                            "likedCount": "1.2万", "collectedCount": "345",
                            "commentCount": "12", "shareCount": "",
                        },
                        "tagList": [{"name": "乌镇旅拍"}],
                        "imageList": image_list,
                        "ipLocation": None,
                    },
                    "pendingIds": "__SET__",
                }
            }
        }
    }
    serialized = json.dumps(state, ensure_ascii=False)
    serialized = serialized.replace('"__SET__"', "new Set([])")
    serialized = serialized.replace('"ipLocation": null', '"ipLocation": undefined')
    return f"<html><body><script>window.__INITIAL_STATE__={serialized};</script></body></html>"


def index_record(record_id, title, link, *, width=1080, height=1440, site="www.xiaohongshu.com"):
    return {
        "id": record_id,
        "title": title,
        "litetitle": "",
        "width": str(width),
        "height": str(height),
        "imgtype": "JPEG",
        "site": site,
        "link": link,
        "img": f"https://img.example/{record_id}.jpg",
        "_thumb": f"https://p0.ssl.qhimgs1.com/{record_id}.jpg",
        "thumb": f"https://p0.ssl.qhimgs1.com/{record_id}.jpg",
    }


class FakeHttpClient:
    def __init__(self, *, index_by_platform, details=None, previews=None, fail_platform=None):
        self.index_by_platform = index_by_platform
        self.details = details or {}
        self.previews = previews or {}
        self.fail_platform = fail_platform
        self.calls = []

    def get(self, url, *, allowed_suffixes, deadline, max_bytes, accept="*/*", extra_headers=None):
        self.calls.append(url)
        if "image.so.com/j" in url:
            query = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query)["q"][0]
            if "site:xiaohongshu.com" in query:
                platform = "xiaohongshu"
            elif "site:douyin.com" in query:
                platform = "douyin"
            else:
                platform = "web"
            if platform == self.fail_platform:
                raise HttpFetchError("rate_limited", "rate limited", status=429, retry_after=30)
            payload = {"total": 1, "list": self.index_by_platform.get(platform, [])}
            return HttpResponse(
                json.dumps(payload, ensure_ascii=False).encode("utf-8"),
                "application/javascript; charset=utf-8",
                url,
            )
        for post_id, html in self.details.items():
            if f"/explore/{post_id}" in url:
                return HttpResponse(html.encode("utf-8"), "text/html; charset=utf-8", url)
        if url in self.previews:
            return HttpResponse(b"\xff\xd8\xff\xe0" + b"review-thumb", "image/jpeg", url)
        if "/explore/" in url:
            return HttpResponse(
                b"not found",
                "text/html; charset=utf-8",
                "https://www.xiaohongshu.com/404?error_code=300031",
            )
        raise HttpFetchError("http", "unexpected fake URL", status=404)


def test_target_queries_are_short_scoped_and_deduplicated():
    target = TargetSpec(
        id="wuzhen-xizha",
        place="乌镇",
        spot="西栅",
        scene="河边",
        shot="full_body",
        poses=("站立", "侧身"),
        styles=("自然",),
    )
    queries = build_queries(target, "xiaohongshu", 3)
    assert len(queries) == 3
    assert len(set(queries)) == 3
    assert all(query.startswith("site:xiaohongshu.com ") for query in queries)
    assert "乌镇 西栅 拍照 全身" in queries[0]
    assert "乌镇 拍照姿势 全身" in queries[1]
    assert "乌镇 西栅 拍照 姿势 全身" in queries[2]
    assert "自然" not in " ".join(queries)
    assert "站立" not in " ".join(queries)
    assert target.label == "乌镇·西栅·河边·全身"
    assert build_queries(target, "douyin", 1)[0].startswith("site:douyin.com ")


def test_parse_360_filters_requested_platform_and_canonicalises_urls():
    xhs_id = "63b12814000000001f0010ca"
    payload = {"list": [
        index_record("x1", "乌镇旅拍 #拍照姿势 #全身", f"http://www.xiaohongshu.com/discovery/item/{xhs_id}"),
        index_record("d1", "乌镇拍照", "https://www.douyin.com/video/7342545507379596563", site="www.douyin.com"),
        index_record("bad", "用户主页", "https://www.xiaohongshu.com/user/profile/655c4da5000000000403af3c"),
        index_record("other", "别站", "https://example.com/gallery/1"),
    ]}
    result = parse_360_response(payload, requested_platform="xiaohongshu", query="q", target_id="t")
    assert len(result) == 1
    item = result[0]
    assert item.platform == "xiaohongshu"
    assert item.source_url == f"https://www.xiaohongshu.com/explore/{xhs_id}"
    assert item.post_id == xhs_id
    assert item.preview_url.startswith("https://p0.ssl.qhimgs1.com/")
    assert item.width == 1080 and item.height == 1440
    assert "拍照姿势" in item.tags

    douyin = parse_360_response(payload, requested_platform="douyin", query="q", target_id="t")
    assert [entry.content_type for entry in douyin] == ["video_post"]
    web = parse_360_response(payload, requested_platform="web", query="q", target_id="t")
    assert [entry.platform for entry in web] == ["web"]
    assert canonical_source_link("http://www.douyin.com/note/7498333356146707727")[1] == (
        "https://www.douyin.com/note/7498333356146707727"
    )


def test_parse_xhs_note_handles_js_tokens_and_expandable_images():
    note_id = "6074d031000000000102bd9b"
    html = xhs_state_html(
        note_id,
        images=[
            ("http://sns-webpic-qc.xhscdn.com/p1.jpg", "http://sns-webpic-qc.xhscdn.com/m1.jpg"),
            ("http://sns-webpic-qc.xhscdn.com/p2.jpg", "http://sns-webpic-qc.xhscdn.com/m2.jpg"),
        ],
    )
    note = parse_xhs_note(html, note_id)
    assert note is not None
    assert note.note_id == note_id
    assert note.title == "乌镇西栅河边拍照姿势"
    assert note.author == "测试作者"
    assert note.liked_count == 12000
    assert note.collected_count == 345 and note.comment_count == 12 and note.share_count is None
    assert note.tags == ("乌镇旅拍",)
    assert len(note.images) == 2
    assert note.images[0].preview_url == "https://sns-webpic-qc.xhscdn.com/p1.jpg"
    assert note.images[0].media_url == "https://sns-webpic-qc.xhscdn.com/m1.jpg"
    assert parse_xhs_note(html, "ffffffffffffffffffffffff") is None


def test_filter_scores_specific_pose_and_never_marks_social_as_trainable():
    target = TargetSpec(
        id="wuzhen-xizha", place="乌镇", spot="西栅", scene="河边",
        shot="full_body", poses=("站立", "侧身"), styles=("自然",),
    )
    config = CrawlConfig(targets=[target], exclude_commercial=True)
    image = make_raw()
    evaluation = evaluate_image(image, target, config)
    assert evaluation.passed
    assert evaluation.location_match == "matched"
    assert evaluation.scene_match == "matched"
    assert evaluation.shot_match == "matched"
    assert all(item["matched"] for item in evaluation.pose_matches)
    assert evaluation.score >= 80
    rights = link_only_rights(None, "xiaohongshu")
    assert rights["status"] == "link_only"
    assert rights["training_allowed"] is False
    assert rights["preview_allowed"] is False
    assert rights["review_preview_allowed"] is True

    ad = evaluate_image(make_raw(title="乌镇西栅免费旅拍套餐 化妆造型 全身拍照姿势"), target, config)
    assert "commercial_content" in ad.reject_reasons
    assert ad.commercial_signal is True

    city_only = evaluate_image(make_raw(title="乌镇女生全身站立拍照姿势"), target, config)
    assert city_only.location_match == "similar_scene"
    assert "location_mismatch" in city_only.reject_reasons

    landscape = evaluate_image(make_raw(width=1440, height=1080), target, config)
    assert "landscape" in landscape.reject_reasons

    noise = evaluate_image(make_raw(title="乌镇西栅地图 拍照姿势 全身 站立"), target, config)
    assert "off_topic_or_safety" in noise.reject_reasons


def test_pipeline_produces_review_queue_and_rejects_ads_and_bad_sources(tmp_path):
    target = TargetSpec(
        id="wuzhen-xizha", place="乌镇", spot="西栅", scene="河边",
        shot="full_body", poses=("站立", "侧身"),
    )
    config = CrawlConfig(
        targets=[target],
        platforms=("xiaohongshu", "douyin"),
        queries_per_platform=1,
        max_pages=1,
        page_size=10,
        max_results_per_target=5,
        min_width=500,
        min_height=600,
        min_score=45,
        exclude_commercial=True,
        enrich_notes=True,
        download_previews=True,
        person_detection="off",
        max_seconds=60,
    )
    good_note = "bbbbbbbbbbbbbbbbbbbbbbbb"
    dead_note = "cccccccccccccccccccccccc"
    previews = {
        f"https://p0.ssl.qhimgs1.com/{name}.jpg": b"\xff\xd8\xff\xe0" + b"x"
        for name in ("dead", "douyin")
    }
    previews.update({
        "https://sns-webpic-qc.xhscdn.com/a1.jpg": b"\xff\xd8\xff\xe0" + b"a1",
        "https://sns-webpic-qc.xhscdn.com/a2.jpg": b"\xff\xd8\xff\xe0" + b"a2",
    })
    xhs_html = xhs_state_html(
        good_note,
        images=[
            ("https://sns-webpic-qc.xhscdn.com/a1.jpg", "https://sns-webpic-qc.xhscdn.com/full1.jpg"),
            ("https://sns-webpic-qc.xhscdn.com/a2.jpg", "https://sns-webpic-qc.xhscdn.com/full2.jpg"),
        ],
    )
    index = {
        "xiaohongshu": [
            index_record(
                "a1", "乌镇西栅河边拍照姿势 女生全身站立侧身",
                f"https://www.xiaohongshu.com/discovery/item/{good_note}",
            ),
            index_record(
                "a2", "乌镇西栅河边拍照姿势 女生全身站立侧身",
                f"https://www.xiaohongshu.com/discovery/item/{good_note}",
            ),
            index_record(
                "dead", '乌镇西栅 "quoted" & <b 拍照姿势 全身 站立',
                f"https://www.xiaohongshu.com/discovery/item/{dead_note}",
            ),
            index_record("ad", "乌镇西栅免费旅拍套餐 化妆造型 全身拍照姿势", "https://www.xiaohongshu.com/explore/dddddddddddddddddddddddd"),
            index_record("wide", "乌镇西栅河边全身站立侧身拍照", "https://www.xiaohongshu.com/explore/eeeeeeeeeeeeeeeeeeeeeeee", width=1440, height=1080),
        ],
        "douyin": [
            index_record(
                "douyin", "乌镇西栅拍照姿势 女生全身站立",
                "https://www.douyin.com/note/7498333356146707727",
                site="www.douyin.com",
            ),
        ],
    }
    fake = FakeHttpClient(index_by_platform=index, details={good_note: xhs_html}, previews=previews)
    out = tmp_path / "run"
    summary = run_crawl(
        config, out, client=fake, run_id="test-run",
        now_fn=lambda: 1_700_000_000.0, monotonic_fn=lambda: 0.0,
    )

    assert summary["raw_total"] == 6
    assert summary["candidate_total"] == 4
    assert summary["previews_downloaded"] == 4
    assert summary["detail_attempt_total"] == 2
    assert summary["detail_success_total"] == 1
    assert summary["detail_failure_total"] == 1
    assert [source["status"] for source in summary["sources"]] == ["ok", "ok"]

    candidates = [json.loads(line) for line in (out / "candidates.jsonl").read_text(encoding="utf-8").splitlines()]
    rejected = [json.loads(line) for line in (out / "rejected.jsonl").read_text(encoding="utf-8").splitlines()]
    assert len(candidates) == 4 and len(rejected) == 2
    assert all(candidate["training_eligible"] is False for candidate in candidates)
    assert all(candidate["rights"]["status"] == "link_only" for candidate in candidates)
    assert all(candidate["author_display"] == (candidate["author"] or "见原帖") for candidate in candidates)
    expanded = [candidate for candidate in candidates if candidate["expanded_from_note"]]
    assert len(expanded) == 2
    assert all(candidate["author"] == "测试作者" for candidate in expanded)
    assert len({candidate["candidate_id"] for candidate in candidates}) == 4
    assert any(candidate["platform"] == "douyin" for candidate in candidates)
    assert any(candidate["title"].startswith("乌镇西栅 \"quoted\"") for candidate in candidates)
    assert all((out / candidate["local_preview"]).exists() for candidate in candidates)
    assert {reason for item in rejected for reason in item["reasons"]} == {"commercial_content", "landscape"}

    summary_file = json.loads((out / "summary.json").read_text(encoding="utf-8"))
    assert summary_file["run_id"] == "test-run"
    assert summary_file["targets"][0]["candidate_count"] == 4
    html_text = (out / "review" / "index.html").read_text(encoding="utf-8")
    assert "仅限内部人工筛选，不是训练集" in html_text
    assert "training_allowed=false" in html_text
    assert "&quot;quoted&quot; &amp; &lt;b" in html_text
    assert "乌镇西栅 \"quoted\" & <b" not in html_text
    assert "作者：见原帖" in html_text
    with (out / "candidates.csv").open("r", encoding="utf-8-sig", newline="") as handle:
        rows = list(csv.DictReader(handle))
    assert len(rows) == 4
    assert {row["rights_status"] for row in rows} == {"link_only"}


def test_pipeline_records_rate_limit_as_partial_source(tmp_path):
    target = TargetSpec(id="wuzhen", place="乌镇", spot="西栅", shot="full_body")
    config = CrawlConfig(
        targets=[target], platforms=("xiaohongshu", "douyin"), queries_per_platform=1,
        max_results_per_target=5, min_width=500, min_height=600, exclude_commercial=True,
        download_previews=False, enrich_notes=False, max_seconds=30,
    )
    index = {"xiaohongshu": [
        index_record("x", "乌镇西栅女生全身拍照姿势", "https://www.xiaohongshu.com/explore/aaaaaaaaaaaaaaaaaaaaaaaa"),
    ]}
    fake = FakeHttpClient(index_by_platform=index, fail_platform="douyin")
    summary = run_crawl(config, tmp_path / "run", client=fake, now_fn=lambda: 1_700_000_000.0, monotonic_fn=lambda: 0.0)
    sources = {source["platform"]: source for source in summary["sources"]}
    assert sources["xiaohongshu"]["status"] == "ok"
    assert sources["douyin"]["status"] == "rate_limited"
    assert summary["candidate_total"] == 1
    assert summary["targets"][0]["platforms"][1]["status"] == "rate_limited"


class FakeDetector:
    model_name = "fake-person-detector"

    def __init__(self, person_count):
        self.person_count = person_count
        self.paths = []

    def detect(self, image_path):
        self.paths.append(str(image_path))
        return {
            "model": self.model_name,
            "threshold": 0.25,
            "image_width": 180,
            "image_height": 240,
            "person_count": self.person_count,
            "significant_person_count": self.person_count,
            "multi_person": self.person_count >= 2,
            "max_confidence": 0.95 if self.person_count else None,
            "largest_area_ratio": 0.5 if self.person_count else None,
            "main_bbox": [10, 20, 120, 230] if self.person_count else None,
            "people": [],
        }


def test_pipeline_visual_person_gate_rejects_scenery_preview(tmp_path):
    target = TargetSpec(id="wuzhen", place="乌镇", spot="西栅", shot="full_body")
    config = CrawlConfig(
        targets=[target], platforms=("xiaohongshu",), queries_per_platform=1,
        max_results_per_target=5, min_width=500, min_height=600,
        exclude_commercial=True, enrich_notes=False, download_previews=True,
        max_seconds=30,
    )
    index = {"xiaohongshu": [
        index_record("x", "乌镇西栅女生全身拍照姿势", "https://www.xiaohongshu.com/explore/aaaaaaaaaaaaaaaaaaaaaaaa"),
    ]}
    preview = {"https://p0.ssl.qhimgs1.com/x.jpg": b"\xff\xd8\xff\xe0" + b"thumb"}

    fake_scenery = FakeDetector(0)
    rejected_summary = run_crawl(
        config, tmp_path / "scenery",
        client=FakeHttpClient(index_by_platform=index, previews=preview),
        person_detector=fake_scenery, now_fn=lambda: 1_700_000_000.0, monotonic_fn=lambda: 0.0,
    )
    assert rejected_summary["candidate_total"] == 0
    assert rejected_summary["rejected_total"] == 1
    assert rejected_summary["previews_downloaded"] == 1
    assert rejected_summary["person_detection"]["enabled"] is True
    assert len(fake_scenery.paths) == 1
    rejected = json.loads((tmp_path / "scenery" / "rejected.jsonl").read_text(encoding="utf-8"))
    assert rejected["reasons"] == ["no_person_in_preview"]
    assert rejected["person_detection"]["person_count"] == 0

    fake_person = FakeDetector(1)
    accepted_summary = run_crawl(
        config, tmp_path / "person",
        client=FakeHttpClient(index_by_platform=index, previews=preview),
        person_detector=fake_person, now_fn=lambda: 1_700_000_000.0, monotonic_fn=lambda: 0.0,
    )
    assert accepted_summary["candidate_total"] == 1
    candidate = json.loads((tmp_path / "person" / "candidates.jsonl").read_text(encoding="utf-8"))
    assert candidate["person_detection"]["person_count"] == 1
    assert candidate["person_detection"]["model"] == "fake-person-detector"
    html_text = (tmp_path / "person" / "review" / "index.html").read_text(encoding="utf-8")
    assert "画面人物：1 人" in html_text


def test_cli_dry_run_prints_queries(capsys):
    result = crawler_main([
        "--place", "乌镇", "--spot", "西栅", "--scene", "河边",
        "--shot", "全身", "--poses", "站立,侧身", "--dry-run",
    ])
    assert result == 0
    payload = json.loads(capsys.readouterr().out)
    assert payload["platforms"] == ["xiaohongshu", "douyin"]
    assert payload["queries"]["quick-target"]["xiaohongshu"][0].startswith("site:xiaohongshu.com ")


def test_visual_person_detection_defaults_on_and_degrades_without_previews():
    target = TargetSpec(id="wuzhen", place="乌镇", spot="西栅")
    assert CrawlConfig(targets=[target]).person_detection == "auto"
    assert CrawlConfig.from_dict({
        "targets": [{"place": "乌镇"}],
        "download_previews": True,
    }).person_detection == "auto"
    assert CrawlConfig.from_dict({
        "targets": [{"place": "乌镇"}],
    }).person_detection == "auto"
    assert CrawlConfig(targets=[target], download_previews=False).person_detection == "off"
    assert CrawlConfig.from_dict({
        "targets": [{"place": "乌镇"}],
        "download_previews": False,
    }).person_detection == "off"
    assert CrawlConfig.from_dict({
        "targets": [{"place": "乌镇"}],
        "person_detection": "off",
    }).person_detection == "off"
