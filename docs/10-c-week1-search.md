# 10 · C 第一周：行程找图实现与放行记录

日期：2026-12-17。对应计划：C1 行程拆分、C2 首源适配、C3 去重与失败隔离；首周验收
“两套行程能在后端得到真实候选”。第二周的人像相关性调整、过滤和实测见
[docs/11-c-week2-relevance.md](11-c-week2-relevance.md)；本页保留第一周的实现与实测记录。

## 图源放行状态

探测网络（当前开发环境）的结果：

| 来源 | 探测 | 结论 |
|---|---|---|
| Openverse | `api.openverse.org` 连接超时（WinError 10060） | 当前环境不可用，未启用 |
| Brave Image Search | 连接超时 | 当前环境不可用，未启用 |
| Wikimedia Commons 旧搜索 | `action=query&list=search` 返回 `cirrussearch-too-busy-error` | 不用该入口 |
| Wikimedia Commons REST 搜索 | `GET /w/rest.php/v1/search/page` 返回真实 `File:` 页面 | **首源（技术放行）** |
| Commons imageinfo | 返回许可、作者、尺寸、缩略图和来源页 | 作为首源元数据入口 |
| Commons 高频请求 | 短时间约 10 次请求后出现 HTTP 429 | 默认 1 秒间隔、最多 3 条查询、收到 429 停止；不绕过限流 |

首源确定为 **Wikimedia Commons**。放行验证使用 `PORTRAITCOACH_COMMONS_MAX_QUERIES=1`、
请求间隔 1.5–2 秒，单次最多跑两套行程；真实结果见下文“真实运行记录”。若预发网络
仍触发限流，任务会返回 `outcome=partial` 且 `sources[].status=rate_limited`，不会伪造
成成功或轮换身份重试。

## 已实现

- `services/worker/portraitcoach_worker/itinerary.py`：按“第 N 天/Day N/DN”切分；短语
  地名/场景规则；保留景点顺序；识别全身/半身、风格词；生成中英文查询词和场景降级查询。
  地点未知时生成低置信度或场景分组，不凭图片风格反推地点。
- `services/worker/portraitcoach_worker/sources/wikimedia.py`：公开 REST 搜索 →
  批量 imageinfo → 标准化候选。请求 HTTPS、域名白名单、超时与大小限制、重定向校验；
  只接受 JPEG/PNG。
- `services/worker/portraitcoach_worker/rights.py`：CC0/PD、CC BY、CC BY-SA、
  ND、NC、未知许可能力映射；只有 `derivation_allowed` 且 `download_allowed` 的图才会
  进入本地媒体采集。
- `services/worker/portraitcoach_worker/media.py`：校验签名、尺寸、像素与 5.5 MB 上限，
  按 SHA-256 内容寻址写入 `media_dir`，使用临时文件 + `os.replace`。
- `services/worker/portraitcoach_worker/dedupe.py`：provider+external_id、内容 SHA-1、
  规范化来源 URL 的并查集去重；跨分组只保留一处，优先地点证据更强、尺寸更大的候选。
- `services/worker/portraitcoach_worker/backend.py`：实现 A 的 `SearchBackend`，
  处理 `providers` 选择、分组、来源状态、超时/限流/部分失败、媒体交接；
  `create_backend(settings)` 可直接由 `PORTRAITCOACH_SEARCH_BACKEND` 加载。
- `scripts/start-search-api.ps1` 与 `python -m portraitcoach_worker` CLI。

## 验证

离线单元测试 48 项通过（不访问真实网络）：

```powershell
python -m pytest -q services/worker/tests
```

覆盖解析、两套行程分组、子景点优先、查询词、许可映射、去重、媒体校验、Commons
适配器失败/限流/超时、来源选择、部分失败、空结果和工厂加载。

真实网络验证（当前 Windows 开发环境，2026-12-17）已完成：

| 行程 | 入口 | 结果 |
|---|---|---|
| 乌镇两日（西栅 / 东栅） | 直接调用 SearchBackend | `outcome=full`；来源 `ok`，保留 20 条；两组各 10 条。西栅组为 `matched`；东栅组直接查询不足，退回同类场景，返回京都/托斯卡纳巷道图并标 `similar_scene` |
| 杭州两日（断桥 / 灵隐寺） | 直接调用 SearchBackend | `outcome=full`；来源 `ok`，保留 20 条；两组各 10 条，地点证据均为 `matched`；包含 CC0、CC BY、CC BY-SA 等许可 |
| 乌镇两日（仅西栅组） | 直接调用 SearchBackend 且开启媒体采集 | 10 条候选，其中 4 张按 `max_media_per_group` 下载并写入 `media_key`；其余保持仅展示 |
| 杭州两日（断桥 / 灵隐寺） | 完整 HTTP 接口 + 内联 Worker | 会话 201，提交 202，任务约 7 秒后 `succeeded`；结果接口返回 20 条、2 组、来源 `ok`。此次关闭了媒体采集，用于验证 API/任务/结果链路 |
| 杭州两日（断桥 / 灵隐寺） | 完整 HTTP 接口 + 媒体采集 + 选图交接 | 任务成功，20 条中 8 条可下载可衍生（每组 4 条）；选一条 CC-BY-4.0 候选 `POST /v1/references` 返回 201，随后签名媒体地址返回 200 `image/jpeg`（440,720 字节） |

另外，`GET /v1/providers/capabilities` 返回 `wikimedia_commons`，说明 A 的
`PORTRAITCOACH_SEARCH_BACKEND=portraitcoach_worker.backend:create_backend` 能正常加载。
真实运行时要观察 `sources` 和每组候选数；上述运行使用的是较保守的查询条数/间隔。
东栅组的降级结果说明“首源技术可用”不等于“人像相关度已达标”，这是第二周的主要改进项。

可复现的真实运行方式（先降低查询量，稳定后再放宽）：

```powershell
$env:PYTHONPATH = "$PWD\services\worker;$PWD\services\api"
$env:PORTRAITCOACH_COMMONS_MAX_QUERIES = '1'
$env:PORTRAITCOACH_COMMONS_REQUEST_INTERVAL = '2'
python -m portraitcoach_worker "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。" `
  --no-media --max-seconds 90
```

完整 HTTP 任务使用 `scripts/start-search-api.ps1`；首次可先设同样两个环境变量并加
`-NoMedia`，观察 `outcome`、`sources` 和每组数量后再开启媒体采集。

## 备用来源调研（未接入）

Commons 已在真实网络跑通，因此第一周不为了“国内源”而替换首源。仍记录备用判断，避免
后续重复踩坑：

- 国内内容平台（小红书、抖音、微博等）的官方开放能力按 `docs/04` 的核验没有面向本项目
  的通用图片搜索/全网检索权限；不走非官方抓取。
- 百度智能云、腾讯云的“图像搜索”是向**自有图片库**做相似图检索，不是公网图片搜索，
  [百度图像搜索文档](https://ai.baidu.com/ai-doc/IMAGESEARCH/Uk3bczr77)、
  [腾讯云图像搜索文档](https://cloud.tencent.cn/document/product/1589/74554)中的接口
  不能替代本项目的图源适配器。
- 高德 Web 服务的 POI 搜索可返回 `photos`（`title`、`url`），
  [官方文档](https://lbs.amap.com/api/webservice/guide/api-advanced/newpoisearch)
  显示需要 Web 服务 Key；它更接近“景点实景图/场景参考”，不是单人旅行人像姿态参考，
  且照片的再使用/衍生授权需要另行核实，第一周未接入。
- Pexels / Pixabay / Unsplash 的官方 API 在当前网络可达，但无 Key 时分别返回 401/400，
  站点页面返回 403；它们不是国内源，后续有 Key 时可作为国际备选，并需复核许可中的
  人物、分发和修改限制。
- 自有授权图库仍是最稳的兜底，但目前没有真实授权素材。

如果 Commons 在部署网络不可达，优先检查代理/DNS/HTTPS、User-Agent 和请求频率；仍不可达
时再评估上述带 Key 的备选或高德场景图，不能改用无授权抓取。

## 仍待完成

- 自动过滤无人物/主体不清晰图片；当前只做了查询词偏向和来源文字/许可过滤。
- 更完整的排序（人物可见性、构图可复现性、风格匹配）和阈值按样本试用。
- 提升东栅这类热度/内容不足景点的召回；必要时启用第二来源。
- 跨任务去重与撤销重验。
