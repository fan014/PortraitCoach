"""Review artifacts: JSONL is written by the pipeline; CSV and HTML live here."""
from __future__ import annotations

import csv
import html
from pathlib import Path
from typing import Any

from .config import PLATFORM_LABELS

_LOCATION_LABELS = {
    "matched": "地点确认",
    "similar_scene": "仅同类场景",
    "unknown": "地点未知",
}
_SCENE_LABELS = {
    "matched": "场景命中",
    "unknown": "场景未证实",
    "not_requested": "未指定场景",
}
_SHOT_LABELS = {
    "matched": "景别命中",
    "unknown": "景别未写明",
    "mismatch": "景别不符",
    "not_requested": "未指定景别",
}


def write_candidates_csv(path: Path, candidates: list[dict[str, Any]]) -> None:
    fields = [
        "candidate_id", "target_id", "target_label", "platform", "platform_label",
        "score", "location_match", "location_evidence", "scene_match", "shot_match",
        "pose_matches", "style_matches", "title", "author", "author_display", "width", "height",
        "source_url", "preview_url", "media_url", "published_at", "liked_count",
        "collected_count", "comment_count", "share_count", "rights_status",
        "training_eligible", "review_only", "person_count", "person_confidence",
        "person_area_ratio", "multi_person", "person_detection_model", "person_detection_error",
        "query", "score_reasons",
    ]
    with path.open("w", encoding="utf-8-sig", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=fields, extrasaction="ignore")
        writer.writeheader()
        for candidate in candidates:
            row = dict(candidate)
            row["pose_matches"] = "、".join(
                item["pose"] for item in candidate.get("pose_matches", []) if item.get("matched")
            )
            row["style_matches"] = "、".join(candidate.get("style_matches", []))
            row["rights_status"] = candidate.get("rights", {}).get("status", "link_only")
            detection = candidate.get("person_detection") or {}
            row["person_count"] = detection.get("person_count")
            row["person_confidence"] = detection.get("max_confidence")
            row["person_area_ratio"] = detection.get("largest_area_ratio")
            row["multi_person"] = detection.get("multi_person")
            row["person_detection_model"] = detection.get("model")
            row["person_detection_error"] = candidate.get("person_detection_error")
            row["score_reasons"] = "；".join(
                f"{item['label']}{int(item['points']):+d}：{item['reason']}"
                for item in candidate.get("score_breakdown", [])
            )
            writer.writerow(row)


def _e(value: Any) -> str:
    return html.escape(str(value if value is not None else ""), quote=True)


def _preview_src(candidate: dict[str, Any]) -> str | None:
    preview = candidate.get("local_preview")
    if not preview or candidate.get("preview_error"):
        return None
    return str(preview).removeprefix("review/")


def _badge(label: str, kind: str) -> str:
    css = {
        "good": "badge good", "warn": "badge warn", "bad": "badge bad",
        "muted": "badge muted", "platform": "badge platform",
    }.get(kind, "badge muted")
    return f'<span class="{css}">{_e(label)}</span>'


def _candidate_card(candidate: dict[str, Any]) -> str:
    src = _preview_src(candidate)
    if src:
        visual = (
            f'<a class="thumb" href="{_e(candidate.get("source_url"))}" target="_blank" rel="noopener noreferrer">'
            f'<img src="{_e(src)}" alt="{_e(candidate.get("title", "参考候选"))}" loading="lazy"></a>'
        )
    else:
        visual = '<div class="thumb noimg">暂无缩略图<br><small>打开原帖查看</small></div>'

    platform = candidate.get("platform", "web")
    platform_label = PLATFORM_LABELS.get(platform, platform)
    tags = [
        _badge(platform_label, "platform"),
        _badge(_LOCATION_LABELS.get(candidate.get("location_match", "unknown"), "地点未知"),
               "good" if candidate.get("location_match") == "matched" else "warn"),
    ]
    if candidate.get("scene_match") != "not_requested":
        tags.append(_badge(
            _SCENE_LABELS.get(candidate.get("scene_match", "unknown"), "场景未证实"),
            "good" if candidate.get("scene_match") == "matched" else "warn",
        ))
    if candidate.get("shot_match") != "not_requested":
        tags.append(_badge(
            _SHOT_LABELS.get(candidate.get("shot_match", "unknown"), "景别未写明"),
            {"matched": "good", "unknown": "warn", "mismatch": "bad"}.get(
                candidate.get("shot_match", "unknown"), "muted"
            ),
        ))
    for pose in candidate.get("pose_matches", []):
        if pose.get("matched"):
            tags.append(_badge(f"姿势：{pose['pose']}（{pose['evidence']}）", "good"))
    if candidate.get("commercial_signal"):
        tags.append(_badge("含商业信号", "warn"))
    detection = candidate.get("person_detection")
    if detection:
        confidence = detection.get("max_confidence")
        area = detection.get("largest_area_ratio")
        detail_bits = [f"{detection.get('person_count', 0)} 人"]
        if confidence is not None:
            detail_bits.append(f"置信度 {float(confidence):.2f}")
        if area is not None:
            detail_bits.append(f"最大主体 {float(area):.0%}")
        tags.append(_badge("画面人物：" + " · ".join(detail_bits), "good" if detection.get("person_count") else "bad"))
        if detection.get("multi_person"):
            tags.append(_badge("多主体，需人工确认", "warn"))
    elif candidate.get("person_detection_error"):
        tags.append(_badge("人物检测未完成", "muted"))
    if candidate.get("expanded_from_note"):
        tags.append(_badge("笔记多图展开", "muted"))

    reasons = "".join(
        f'<li><span>{_e(item["label"])} {int(item["points"]):+d}/{int(item["max_points"])}</span>'
        f'{_e(item["reason"])}</li>'
        for item in candidate.get("score_breakdown", [])
    )
    dims = ""
    if candidate.get("width") and candidate.get("height"):
        dims = f'{candidate["width"]}×{candidate["height"]}'
    pose_summary = "、".join(
        f"{item['pose']}（{'命中：' + str(item['evidence']) if item.get('matched') else '未在文本命中'}）"
        for item in candidate.get("pose_matches", [])
    )
    pose_line = f'<div class="meta">姿势：{_e(pose_summary)}</div>' if pose_summary else ""
    author_line = f'<div class="meta">作者：{_e(candidate.get("author") or "见原帖")}</div>'
    detection_line = ""
    if detection:
        detection_line = (
            f'<div class="meta">人物检测：{_e(detection.get("model") or "")} · '
            f'{int(detection.get("person_count", 0))} 人可见 · 阈值 {_e(detection.get("threshold"))}</div>'
        )
    desc = str(candidate.get("description") or "")
    desc_html = f'<p class="desc">{_e(desc[:240])}{"…" if len(desc) > 240 else ""}</p>' if desc else ""

    return (
        '<article class="card">'
        f'{visual}'
        '<div class="body">'
        f'<div class="scoreline"><span class="score">{int(candidate.get("score", 0))}</span><span class="score-unit">分</span>'
        f'<span class="dims">{_e(dims)}</span></div>'
        f'<h3><a href="{_e(candidate.get("source_url"))}" target="_blank" rel="noopener noreferrer">{_e(candidate.get("title", "未命名候选"))}</a></h3>'
        f'<div class="badges">{"".join(tags)}</div>'
        f'{desc_html}{author_line}{pose_line}{detection_line}'
        f'<div class="source"><a href="{_e(candidate.get("source_url"))}" target="_blank" rel="noopener noreferrer">打开原帖</a>'
        f'<span>{_e(candidate.get("location_evidence") or "无地点文字证据")}</span></div>'
        f'<details><summary>评分依据与查询</summary><ul class="reasons">{reasons}</ul>'
        f'<div class="meta">查询：{_e(candidate.get("query"))}</div>'
        f'<div class="meta">权利状态：link_only · training_allowed=false · 仅人工筛选</div></details>'
        '</div></article>'
    )


def render_report(summary: dict[str, Any], candidates: list[dict[str, Any]]) -> str:
    by_target: dict[str, list[dict[str, Any]]] = {}
    for candidate in candidates:
        by_target.setdefault(candidate["target_id"], []).append(candidate)

    sections: list[str] = []
    for target in summary.get("targets", []):
        target_id = target["target_id"]
        items = by_target.get(target_id, [])
        platform_bits = " ".join(
            f'<span class="status">{_e(PLATFORM_LABELS.get(p["platform"], p["platform"]))}：{_e(p["status"])}'
            f'（候选 {p["candidate_count"]}，保留查询 {p["query_count"]}）</span>'
            for p in target.get("platforms", [])
        )
        if items:
            cards = "".join(_candidate_card(candidate) for candidate in items)
        else:
            cards = '<div class="empty">本组没有通过硬过滤和最低分的候选。请查看 rejected.jsonl 的拒绝原因，或放宽配置后重跑。</div>'
        sections.append(
            '<section>'
            f'<div class="section-head"><h2>{_e(target["label"])}</h2>'
            f'<span class="section-count">候选 {len(items)} / 拒绝 {target["rejected_count"]}</span></div>'
            f'<div class="target-meta"><code>{_e(target_id)}</code>{platform_bits}</div>'
            f'<div class="grid">{cards}</div></section>'
        )

    source_rows = "".join(
        f'<tr><td>{_e(PLATFORM_LABELS.get(source["platform"], source["platform"]))}</td>'
        f'<td>{_e(source["status"])}</td><td>{source["query_count"]}</td>'
        f'<td>{source["raw_count"]}</td><td>{source["candidate_count"]}</td>'
        f'<td>{_e(", ".join(source.get("errors", [])) or "—")}</td></tr>'
        for source in summary.get("sources", [])
    )
    generated = _e(summary.get("finished_at") or "")
    name = _e(summary.get("name") or "social-crawl")

    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>参考候选预筛 · {name}</title>
<style>
:root {{ --ink:#172525; --muted:#64706d; --paper:#f3f0e9; --card:#fffdf8; --line:#dcd6ca; --teal:#16484b; --amber:#a86513; --red:#9f2d23; }}
* {{ box-sizing:border-box; }}
body {{ margin:0; background:var(--paper); color:var(--ink); font-family:"Microsoft YaHei","PingFang SC",system-ui,sans-serif; line-height:1.55; }}
header {{ background:var(--teal); color:#fff; padding:30px 40px 26px; }}
header h1 {{ margin:0 0 6px; font-size:27px; letter-spacing:.04em; }}
header p {{ margin:0; color:#cfe0dc; font-size:14px; }}
.notice {{ margin:22px 32px 0; padding:14px 18px; background:#fff5d9; border-left:5px solid var(--amber); border-radius:4px; font-size:14px; }}
.notice strong {{ color:#7a4708; }}
.overview {{ display:flex; gap:16px; flex-wrap:wrap; padding:22px 32px 8px; }}
.stat {{ background:var(--card); border:1px solid var(--line); border-radius:8px; padding:12px 18px; min-width:130px; }}
.stat b {{ display:block; font-size:23px; color:var(--teal); }}
.stat span {{ color:var(--muted); font-size:12px; }}
section {{ padding:16px 32px 10px; }}
.section-head {{ display:flex; align-items:baseline; gap:16px; border-bottom:2px solid var(--teal); padding-bottom:7px; }}
.section-head h2 {{ margin:0; font-size:20px; }}
.section-count {{ color:var(--muted); font-size:13px; }}
.target-meta {{ margin:10px 0 16px; display:flex; gap:8px; flex-wrap:wrap; align-items:center; font-size:12px; color:var(--muted); }}
.target-meta code {{ background:#e4dfd4; color:var(--ink); padding:2px 7px; border-radius:3px; }}
.status {{ background:#e8eee9; border-radius:10px; padding:2px 9px; }}
.grid {{ display:grid; grid-template-columns:repeat(auto-fill,minmax(300px,1fr)); gap:17px; }}
.card {{ background:var(--card); border:1px solid var(--line); border-radius:9px; overflow:hidden; display:flex; flex-direction:column; box-shadow:0 2px 8px rgba(22,37,37,.05); }}
.thumb {{ display:block; background:#e7e2d8; aspect-ratio:4/3; overflow:hidden; }}
.thumb img {{ width:100%; height:100%; object-fit:contain; display:block; }}
.noimg {{ display:flex; flex-direction:column; align-items:center; justify-content:center; color:var(--muted); font-size:13px; text-align:center; }}
.body {{ padding:14px 16px 15px; display:flex; flex-direction:column; gap:8px; flex:1; }}
.scoreline {{ display:flex; align-items:baseline; gap:4px; }}
.score {{ color:var(--teal); font-size:25px; font-weight:700; }}
.score-unit {{ color:var(--muted); font-size:12px; }}
.dims {{ margin-left:auto; color:var(--muted); font-size:12px; }}
.body h3 {{ margin:0; font-size:15px; line-height:1.45; }}
.body h3 a {{ color:var(--ink); text-decoration:none; }}
.body h3 a:hover {{ color:var(--teal); text-decoration:underline; }}
.badges {{ display:flex; flex-wrap:wrap; gap:5px; }}
.badge {{ display:inline-block; font-size:11px; padding:2px 7px; border-radius:10px; border:1px solid transparent; }}
.badge.good {{ background:#e3f0e8; color:#1e5a3d; border-color:#bcd9c8; }}
.badge.warn {{ background:#fff0d6; color:#7f4b0d; border-color:#e9cf9d; }}
.badge.bad {{ background:#fde4e0; color:#8a241b; border-color:#e8b7af; }}
.badge.muted {{ background:#eeeae2; color:#5c615e; border-color:#dad4c9; }}
.badge.platform {{ background:#e4ecec; color:#15484a; border-color:#c4d7d6; }}
.desc {{ margin:0; font-size:13px; color:#3e4947; }}
.meta {{ font-size:12px; color:var(--muted); }}
.source {{ display:flex; flex-direction:column; gap:2px; font-size:12px; color:var(--muted); margin-top:auto; }}
.source a {{ color:var(--teal); font-weight:600; text-decoration:none; }}
.source a:hover {{ text-decoration:underline; }}
details {{ border-top:1px dashed var(--line); padding-top:7px; font-size:12px; }}
summary {{ cursor:pointer; color:var(--teal); }}
.reasons {{ padding-left:17px; margin:8px 0; color:#4e5956; }}
.reasons li {{ margin-bottom:3px; }}
.reasons span {{ font-weight:600; margin-right:6px; }}
.empty {{ background:var(--card); border:1px dashed var(--line); padding:24px; color:var(--muted); }}
.sources {{ margin:18px 32px 10px; background:var(--card); border:1px solid var(--line); border-radius:8px; padding:14px 18px; }}
.sources h2 {{ margin:0 0 10px; font-size:16px; }}
table {{ width:100%; border-collapse:collapse; font-size:12px; }}
th,td {{ text-align:left; padding:6px 8px; border-bottom:1px solid #ebe5d9; vertical-align:top; }}
th {{ color:var(--muted); font-weight:600; }}
footer {{ padding:20px 32px 34px; color:var(--muted); font-size:12px; }}
@media (max-width:640px) {{ header,section,.overview,.sources,footer {{ padding-left:16px; padding-right:16px; }} .notice {{ margin-left:16px; margin-right:16px; }} .sources {{ margin-left:16px; margin-right:16px; }} }}
</style>
</head>
<body>
<header>
<h1>参考候选预筛 · {name}</h1>
<p>公开索引发现 → 地点 / 场景 / 姿势 / 景别 / 画质硬过滤 → 可解释排序 → 人工复核</p>
</header>
<div class="notice"><strong>仅限内部人工筛选，不是训练集。</strong> 下列候选的权利状态均为 <code>link_only</code>，<code>training_allowed=false</code>。缩略图仅用于判断是否值得联系作者取得授权；未经授权不得用于模型训练、发布、二次分发或进入产品图库。</div>
<div class="overview">
<div class="stat"><b>{summary.get("candidate_total", 0)}</b><span>通过筛选的候选</span></div>
<div class="stat"><b>{summary.get("rejected_total", 0)}</b><span>拒绝记录</span></div>
<div class="stat"><b>{summary.get("raw_total", 0)}</b><span>索引原始命中</span></div>
<div class="stat"><b>{summary.get("detail_success_total", 0)}</b><span>成功展开的笔记</span></div>
<div class="stat"><b>{_e(summary.get("elapsed_seconds", 0))}s</b><span>运行耗时</span></div>
</div>
{"".join(sections)}
<div class="sources"><h2>来源状态</h2><table><thead><tr><th>平台</th><th>状态</th><th>查询数</th><th>原始命中</th><th>候选</th><th>错误</th></tr></thead><tbody>{source_rows}</tbody></table></div>
<footer>生成时间：{generated} · 运行 ID：{_e(summary.get("run_id"))} · 互动数仅作原帖字段记录，缺失时不会当作 0，也不作为“高赞”依据。图片内容、姿势是否可复现以及具体机位仍需人工核验。</footer>
</body>
</html>"""


def write_report(path: Path, summary: dict[str, Any], candidates: list[dict[str, Any]]) -> None:
    path.write_text(render_report(summary, candidates), encoding="utf-8")
