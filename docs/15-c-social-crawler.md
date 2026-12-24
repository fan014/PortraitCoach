# 15 · C：小红书 / 抖音公开索引预筛爬虫

日期：2026-12-20。对应 [0.17 社交搜图需求](12-social-search.md) 中“C 负责查询、去重、排序与逐条权限映射”的一部分。  
本次交付的是**可直接运行的参考素材预筛爬虫**：按地点、具体景点、场景、景别和姿势词，从小红书/抖音的公开索引结果中筛选候选，下载小尺寸审核缩略图，生成可读的审核页和结构化清单。

## 1. 先明确边界：预筛队列不是训练集

- 公开搜索结果可见、原帖可访问，不等于获得下载、二次展示、模型训练或商业复用授权。
- 所有社交候选统一标记为 `rights.status=link_only`、`training_eligible=false`、`review_only=true`，`preview_allowed=false`、`download_allowed=false`、`derivation_allowed=false`、`training_allowed=false`。
- 爬虫只把索引/公开笔记页里的**小尺寸审核缩略图**落到 `review/previews/`，用于人工判断“是否值得联系作者取得授权”。不下载完整原图，不把任何候选写入训练目录。
- 未登录、未使用 Cookie、未调用私有签名接口、未轮换账号或代理。360 图片索引与小红书笔记页不可用时就如实记为 `empty`、`partial` 或具体错误，不绕过。
- 要制作训练集，需要另行走授权素材入库：有明确授权记录的原图、肖像权/商标等核查、许可范围和到期时间，再交给训练管线。不要把 `review/previews/` 当作训练输入。

## 2. 实现位置

```text
services/worker/portraitcoach_worker/social_crawler/
  __main__.py           CLI：配置文件模式 + 单人快捷参数模式
  config.py             TargetSpec / CrawlConfig / JSON 加载与校验
  queries.py            地名/场景/景别/姿势词解析、查询生成、文本证据匹配
  http.py               仅 HTTPS + 主机白名单 + 重定向复验 + 按主机限速的公开客户端
  discovery.py          360 公开图片索引解析、链接规范化、小红书公开笔记页解析与多图展开
  filters.py            硬过滤、解释性评分、link_only 权利记录
  person_detection.py   可选：torchvision 轻量 COCO 人物检测（在审核缩略图上）
  pipeline.py           发现 → 展开 → 过滤 → 排序 → 审核缩略图 → 产物
  report.py             CSV 与静态 HTML 审核页
services/worker/examples/social-crawl.wuzhen-hangzhou.json
services/worker/tests/test_social_crawler.py   8 项离线测试
```

运行时沿用 worker 现有依赖；只有开启 `person_detection` 时才需要 `torch`/`torchvision` 和已下载的预训练权重。其余路径不联网、不依赖模型也能测试。

## 3. 搜索与筛选流程

1. **查询生成**：每个目标、每个平台最多发 3 条查询（可配 1–5）。
2. **公开索引发现**：请求 `https://image.so.com/j` 的公开 JSON 结果，只接受最终落到所选平台域名的链接。
3. **链接规范化**：小红书 `discovery/item/{id}` 统一为 `www.xiaohongshu.com/explore/{id}`；抖音只接受 `/note/{id}`（图文）或 `/video/{id}`（视频）；Instagram、微博、通用网页走各自规则。
4. **小红书笔记展开（可选）**：对通过索引元数据预筛的小红书笔记，读取一次公开 `/explore/{id}` 页；若可访问，提取标题、正文、作者、互动字段和 `imageList`，一条笔记展开为多张图。遇到 404、登录跳转或无图时保留索引命中，不重试、不绕过。
5. **硬过滤**：明显无关/安全词、噪声词、自定义排除词、商业信号（可关）、地点证据、场景、姿势、人像线索、尺寸、竖图、最低分。
6. **排序**：按可解释评分从高到低，取每目标前 `max_results_per_target`；同图按媒体键去重，溢出记 `target_limit`。
7. **可选画面人物门禁**：在已下载的审核缩略图上运行轻量人物检测；`person_count=0` 时拒绝 `no_person_in_preview`，用来拦掉“标题写拍照、画面其实是纯风景”的候选。
8. **产物**：JSONL、CSV、`review/index.html` 和 `summary.json`。

### 3.1 查询为什么这么短

实测发现，公开图片索引的 `site:` 过滤在查询变长后急剧变差：加入“站立、侧身、河边、自然”等词后，常返回大量其他站点结果，经平台过滤后为 0；而短查询

```text
site:xiaohongshu.com 乌镇 西栅 拍照 全身
site:douyin.com 乌镇 拍照姿势 全身
```

能稳定返回对应平台结果。因此默认策略是：

- 查询 1：`site:平台 地点 景点 拍照 景别`
- 查询 2：`site:平台 地点 拍照姿势 景别`（去掉具体景点，用于召回；后续仍用目标地点硬过滤）
- 查询 3：`site:平台 地点 景点 拍照 姿势 景别`
- `extra_queries` 中的自定义查询优先排在查询 1 之后。
- 姿势、场景、风格词不放进默认发现查询，而是进入过滤和评分；标题元数据常不写这些词，图片本身是否满足必须由审核页人工确认，或后续在**获授权素材**上做姿态/构图模型分析。

### 3.2 过滤与评分

文本证据只取候选自身的标题、摘要、标签，不拿“搜索词里出现了”当命中。地名别名使用 `catalog.py` 词表；拉丁别名带词边界与 `-数字` 防护。

| 项目 | 规则 |
|---|---|
| 地点 | 有具体景点时，命中景点为 `matched`；只命中城市/上位地点为 `similar_scene`（默认拒绝，`allow_similar_location=true` 才保留）；默认 `require_location=true` |
| 场景 | 按场景别名匹配，如“河边”等价“临水”；默认只计分，不硬拒绝；`require_scene=true` 或 CLI `--strict` 才硬拒绝 |
| 景别 | 文本出现“全身/半身”等为 `matched`；出现相反景别为 `mismatch`；未写明为 `unknown` |
| 姿势 | 支持 20 组姿势同义词（站立、坐姿、行走、回眸、侧身、背影、撑伞、倚靠、提裙摆、摸帽子等）；未在标题出现的姿势仍会列为“待人工确认”；`require_pose=true` 或 `--strict` 才要求至少命中一个 |
| 人像线索 | 人物词、人像词、姿势/拍照/旅拍等意图词；默认 `require_person=true` |
| 商业信号 | 套餐、团购、预约、化妆、造型、租借、客片、跟拍、约拍等；配置 `exclude_commercial=true` 或快捷模式默认排除 |
| 画质 | 索引尺寸低于 `min_width/min_height` 拒绝；默认 `portrait_only=true` 拒绝横图 |
| 画面人物 | `person_detection=auto/required` 时对审核缩略图检测；纯风景拒绝，多主体只标记不硬拒绝 |
| 安全/噪声 | 复用 `relevance.is_off_topic` 的安全与明显无关词，另加头像/壁纸/海报/logo/模板等噪声词 |

评分（0–100，`score_breakdown` 逐项给出原因和分值）：

| 维度 | 上限 | 说明 |
|---|---:|---|
| 地点 | 30 | `matched` 30，`similar_scene` 10 |
| 场景 | 15 | 文本命中场景词 |
| 姿势 | 15 | 按指定姿势命中比例给分 |
| 景别 | 10 | 命中 10，未写明 4，相反 0 |
| 人像线索 | 10 | 标题/摘要/标签存在人物或拍照意图 |
| 画质 | 10 | 最小边 ≥1000 且总像素 ≥120 万为 10；≥800 且 ≥70 万为 8；达到最低尺寸为 5 |
| 来源 | 5 | 优先小红书/抖音/Instagram/微博；普通网页 3 |
| 风格 | 5 | 仅当文本提及指定风格词；未提及不代表视觉上不符合 |
| 商业信号 | -8 | 可解释扣分；`exclude_commercial=true` 时直接拒绝 |

互动字段（点赞/收藏/评论/分享）如公开笔记页提供就原样记录，缺失为 `null`；不据此宣称“高赞”，也不作为主要排序依据。

## 4. 使用方式

在仓库根目录设置：

```powershell
$env:PYTHONPATH = "$PWD\services\worker;$PWD\services\api"
```

### 4.1 只生成查询（不联网）

```powershell
python -m portraitcoach_worker.social_crawler `
  --place 乌镇 --spot 西栅 --scene 河边 --shot 全身 `
  --poses 站立,侧身 --styles 自然 --dry-run
```

### 4.2 单人快捷抓取：先看审核页

```powershell
python -m portraitcoach_worker.social_crawler `
  --place 乌镇 --spot 西栅 --scene 河边 --shot 全身 `
  --poses 站立,侧身 --styles 自然 `
  --platforms xiaohongshu,douyin `
  --queries-per-platform 3 --max-pages 1 --page-size 20 --max-items 12 `
  --min-width 500 --min-height 600 --interval 1.0 --max-seconds 150 `
  --person-detect `
  --out .data/social-crawl/my-wuzhen-run
```

默认输出目录为 `.data/social-crawl/<时间>-<名称>/`，已被 `.gitignore` 忽略。快捷模式默认：

- 排除商业信号；
- 只保留竖图；
- 要求具体景点文字证据（`--allow-similar-location` 可放宽到城市/上位地点，并标 `similar_scene`）；
- 不要求场景/姿势词一定出现在标题里；需要更严时加 `--strict`（要求场景 + 至少一个姿势命中 + 排除商业）。

### 4.3 两目标配置文件

```powershell
python -m portraitcoach_worker.social_crawler `
  services/worker/examples/social-crawl.wuzhen-hangzhou.json `
  --out .data/social-crawl/wuzhen-hangzhou `
  --person-detect
```

配置文件顶层字段：

| 字段 | 默认 | 说明 |
|---|---|---|
| `name` | `social-reference` | 运行名称 |
| `targets[].id` | 自动 | 目标唯一 slug |
| `targets[].place` | 必填 | 城市或主要地点，如 乌镇 / 杭州 |
| `targets[].spot` | 空 | 具体景点，如 西栅 / 断桥 |
| `targets[].scene` | 空 | 场景词，如 河边 / 巷道 / 门前 |
| `targets[].shot` | `any` | `any` / `full_body` / `half_body`，或 全身 / 半身 |
| `targets[].poses` | `[]` | 一个或多个姿势词 |
| `targets[].styles` | `[]` | 风格词，只用于文本加分 |
| `targets[].exclude_keywords` | `[]` | 自定义排除词 |
| `targets[].extra_queries` | `[]` | 追加自定义查询；自动补平台前缀，已带 `site:`/URL 的原样使用 |
| `platforms` | `["xiaohongshu","douyin"]` | 还可选 `instagram`、`weibo`、`web`；Instagram/微博未做真实验收 |
| `queries_per_platform` | 3 | 每目标/平台最多查询数，1–5 |
| `max_pages` | 1 | 每条查询最多请求的索引页数；`sn` 从 0 起 |
| `page_size` | 30 | 每页最多接收的索引条数，5–60 |
| `max_results_per_target` | 20 | 每目标最多保留候选数 |
| `min_width` / `min_height` | 640 / 640 | 最低索引尺寸；未知尺寸不因本项拒绝 |
| `portrait_only` | true | 只保留竖图（宽 > 高拒绝） |
| `min_score` | 45 | 最低分，低于则 `low_score` |
| `require_location` | true | 地点硬过滤总开关 |
| `allow_similar_location` | false | 是否接受仅命中城市/上位地点的 `similar_scene` |
| `require_person` | true | 人像线索硬过滤总开关 |
| `require_scene` | false | 是否要求场景词命中 |
| `require_pose` | false | 是否要求至少一个指定姿势命中 |
| `exclude_commercial` | false（配置）/ true（快捷）/ true（示例） | 排除商业信号 |
| `noise_filter` | true | 无关/噪声词过滤 |
| `enrich_notes` | true | 是否展开公开小红书笔记页 |
| `max_note_images` | 9 | 一条笔记最多展开图片数 |
| `download_previews` | true | 是否下载审核缩略图；关闭则审核页无图 |
| `person_detection` | `auto`（有审核缩略图时） | `off` / `auto` / `required`；`auto` 是默认值；关闭预览时 `auto` 退化为 `off` |
| `request_interval` | 1.2 | 同一主机两次请求最小间隔秒数 |
| `request_timeout` | 20 | 单请求超时 |
| `max_seconds` | 180 | 整个任务时间预算 |

`person_detection` 说明：

- `off`：只用文本线索。
- `auto`（默认）：尝试加载 `ssdlite320_mobilenet_v3_large`（COCO 预训练）并在审核缩略图上启用视觉人物门禁；包或权重不可用时退回纯文本模式，并在 `summary.json.person_detection` 记录错误。关闭审核缩略图下载（`download_previews=false`）时，默认的 `auto` 自动退化为 `off`。
- `required`：模型不可用或某张缩略图无法完成检测时，该候选以 `person_analysis_unavailable` 拒绝。
- 模型只在审核缩略图上运行，输出 `person_count`、`significant_person_count`、`multi_person`、`max_confidence`、`largest_area_ratio` 和主框。它只解决“画面里有没有人”，不识别姿势、景别、服装或地点，也不保证对背身、极小主体没有漏检。

## 5. 输出物

| 文件 | 内容 |
|---|---|
| `run.json` | 运行配置快照、时间和边界声明 |
| `candidates.jsonl` | 通过所有硬过滤和最低分的候选，一行一条，含来源、评分拆解、权利、人物检测、缩略图相对路径 |
| `candidates.csv` | 同上的扁平表格，UTF-8 BOM，方便 Excel 查看 |
| `rejected.jsonl` | 每条被拒绝记录的 `reasons`、得分、证据与来源，便于调阈值 |
| `summary.json` | 目标/平台/查询级统计、原始命中数、展开次数、错误、来源状态、人物检测状态 |
| `review/previews/*.jpg` | 仅审核用的小尺寸缩略图（通常约 180×240；下载失败会留空并记 `preview_error`） |
| `review/index.html` | 静态审核页：按目标分组、缩略图、原帖链接、评分依据、权利提醒；不加载任何外部脚本 |

常见拒绝原因：`location_mismatch`、`person_cue_missing`、`commercial_content`、`low_score`、`landscape`、`low_resolution`、`off_topic_or_safety`、`noise_keyword`、`no_person_in_preview`、`duplicate_media`、`target_limit`。

审核页、CSV 和 JSONL 新增 `author_display`：公开索引/笔记页提供作者时显示作者，否则明确显示“见原帖”，并始终保留原帖链接。Android 0.19 的“外部灵感（仅浏览）”直接使用同一公开索引，由用户自行开启；其产物只作侧栏灵感并保留原帖入口，不会自动进入轮廓指导或离线包，详见 [16 · Android 端侧姿势指导与外部灵感](16-android-pose-guidance-and-inspiration.md)。

## 6. 真实运行记录（2026-12-20，当前 Windows 开发环境）

两次真实运行均未使用账号、Cookie 或代理；原始产物在本地 `.data/social-crawl/`，不提交仓库。

### 6.1 两目标示例配置 + 人物检测（严格景点）

命令：

```powershell
python -m portraitcoach_worker.social_crawler `
  services/worker/examples/social-crawl.wuzhen-hangzhou.json `
  --out .data/social-crawl/live-wuzhen-hangzhou-v4 --person-detect
```

| 项目 | 结果 |
|---|---|
| 原始索引命中 | 52 |
| 候选 / 拒绝 | 7 / 45 |
| 审核缩略图下载 | 9（含 2 张随后被人物检测拒绝的纯风景） |
| 耗时 | 33.53s |
| 来源状态 | 小红书 `ok`（6 查询，27 原始命中，7 候选）；抖音 `empty`（6 查询，25 原始命中，0 候选） |
| 目标 1 乌镇·西栅·河边·全身 | 7 候选，均为 `location_match=matched` 的小红书候选；最高分 74 “乌镇西栅景区水乡拍照来过从未离开” |
| 目标 2 杭州·断桥·全身 | 0 候选，12 条拒绝 |
| 人物检测 | 模型加载/推理成功（`ssdlite320_mobilenet_v3_large_coco`） |
| 笔记展开 | 尝试 5 次，成功 0 次：360 索引里的小红书旧笔记在当前环境大多跳 404；保留索引元数据继续筛选 |

价值验证：

- 未开人物检测的上一轮（v3）有 9 个候选，其中标题为“乌镇西栅景区水乡拍照…”的一条缩略图实际是河道游船纯风景，却因标题含“拍照”拿到 72 分。v4 开启人物检测后，该条与“杭州旅行断桥残雪雨天拍照姿势”（实际为雪景）均以 `no_person_in_preview` 拒绝，避免了文本线索的典型误报。
- 抖音的 25 条原始命中多为“乌镇”城市级图文（如“当然要拍照记录啦#乌镇…”），没有“西栅”具体景点文字证据；在默认不允许 `similar_scene` 时正确拒绝。它们的缩略图有人，属于“同类场景灵感”而不是“西栅实拍”，不能冒充精准素材。
- 7 个保留候选均为画面中可见人物的乌镇西栅相关笔记，其中包含单人半身/全身、夜景等不同姿态；姿势/河边场景大多未写在标题里，审核页把 `pose_matches` 标为“未在文本命中”，需要人工看图，不宣称自动识别了姿势。

### 6.2 放宽到同类场景（允许城市级证据）以验证抖音链路

命令：

```powershell
python -m portraitcoach_worker.social_crawler `
  --place 乌镇 --spot 西栅 --scene 河边 --shot 全身 `
  --poses 站立,侧身 --styles 自然 --platforms xiaohongshu,douyin `
  --allow-similar-location --queries-per-platform 3 --max-pages 1 `
  --page-size 20 --max-items 15 --min-width 500 --min-height 600 `
  --min-score 35 --interval 1.0 --max-seconds 150 --person-detect `
  --out .data/social-crawl/live-wuzhen-relaxed
```

| 项目 | 结果 |
|---|---|
| 原始索引命中 | 40（小红书 21，抖音 19） |
| 候选 / 拒绝 | 9 / 31 |
| 来源状态 | 小红书 `ok`（7 候选，全部 `matched`）；抖音 `ok`（2 候选，均为 `similar_scene`） |
| 审核缩略图 | 13（含被拒候选的缩略图） |
| 耗时 | 30.0s |
| 抖音候选 | “当然要拍照记录啦#乌镇 #景点打卡 #江南水乡美如画…”等，`location_match=similar_scene`、`scene_match=matched`，人物检测各 1 人，最高 52 分 |

这组记录证明小红书与抖音两个来源都能走通“公开索引 → 过滤 → 缩略图 → 审核页”；抖音的 2 条只算同类场景灵感，不能用作“西栅实拍”训练素材。

### 6.3 查询稳定性观察

- 360 公开索引的 `site:` 过滤有明显波动：同一查询在不同时间可能返回对应平台结果，也可能返回其他站点结果（被平台域名过滤后变成 0）。因此结果数会变；来源状态为 `empty` 表示本次没拿到可保留结果，不等于平台没有内容。
- 查询过长或含姿势词时，命中数常从几十降到 0–2；默认短查询 + 多措辞变体比单条长查询更稳。
- 没有进行自动重试、换 IP、换账号、模拟登录或绕过验证码；运行中收到 429 会记 `rate_limited` 并停止该平台后续查询。

## 7. 测试与验证

离线新增测试（`services/worker/tests/test_social_crawler.py`，8 项）：

1. 查询生成短、有平台前缀、目标/姿势词不污染发现查询，且去重；
2. 360 响应只保留请求平台，规范化小红书/抖音链接与预览地址；
3. 小红书 `__INITIAL_STATE__` 含 `undefined`、`new Set([])` 时可解析，多图、作者、计数、标签正确；
4. 特定地点/场景/景别/姿势得到高分，商业词/城市级/横图/噪声分别被正确拒绝，`link_only` 权利字段不会变成可训练；
5. 假 HTTP 的完整管线：笔记多图展开、失效笔记回退、商业与横图拒绝、去重、预览落盘、CSV/HTML 转义与 `training_allowed=false`；
6. 单平台 429 时记为 `partial` 来源，另一个平台结果保留；
7. 画面人物门禁：`person_count=0` 的纯风景被 `no_person_in_preview` 拒绝；有人物时写入 `person_detection` 并展示在审核页；
8. CLI `--dry-run` 不联网输出查询。

运行结果：

```text
python -m pytest -q services/worker/tests
74 passed, 2 skipped, 1 warning
```

真实运行验证了 360 索引访问、小红书/抖音候选发现、审核缩略图下载、画面人物检测（`torchvision` 权重首次下载约 13.4MB）、静态审核页生成。未做真机展示，也未把任何社交候选导入业务 API 的 `references` 或训练管线。

## 8. 已知限制

- 依赖第三方公开图片索引，覆盖不全且不稳定；不能承诺“全网/全平台”覆盖。
- 小红书多数索引笔记当前不可直接打开（404 或跳登录）；打不开时只用索引标题/尺寸与缩略图，无法获得完整正文、作者和互动。笔记展开仅成功路径有自动化测试，真实成功样本目前为 0（公开可访问的旧笔记不匹配本次景点目标）。
- 抖音只走索引元数据，没有做公开详情页正文/作者解析；抖音视频仅记录原帖链接，不抽帧、不下载视频。图文笔记的完整原图同样不下载。
- 人物检测基于 180–240px 审核缩略图和 COCO 通用检测器，极小人物、背身、严重旋转、遮挡可能漏检或框错；它只决定是否放行到人工复核，不是内容安全审核，也不识别姿势。
- 场景/姿势/景别目前主要是文本证据；标题没有写时只能列为未知，审核者必须看图判断。若要做自动姿态匹配，应在获授权、足够清晰的图上引入姿态估计/关键点模型，而不是用缩略图硬判。
- 未按图片内容去重；同一笔记多张图在笔记展开失败时可能各自作为不同候选出现。
- 跨任务缓存未落盘；同一笔记在单次运行内最多请求一次。搜索索引和公开笔记页改版会导致解析失败。
- Instagram、微博、通用网页只实现了 URL 识别/查询结构，未做真实验收；`web` 结果同样只能 `link_only` 审核，不可直接训练。
- 尚未接入 `SearchBackend` / OpenAPI 的 `providers` 自动检索；当前是独立预筛工具，产物可作为后续 A/C 接口集成的输入。

## 9. 下一步建议

1. 用官方开放平台/授权合作替换或补充公开索引；把每个平台的权限、配额、可展示字段写进 `ProviderCapability`。
2. 把审核结果接入人工标注流程：通过/拒绝、实际姿势标签、具体机位、拍摄提示、许可状态（未联系/已授权/仅链接）。
3. 对获授权原图增加图像级质量与姿态分析（MediaPipe/其他关键点模型），把“姿势匹配”从文本证据升级为姿态相似度。
4. 增加持久缓存、跨任务内容哈希去重、按笔记聚合多图，以及任务级部分失败告警。
