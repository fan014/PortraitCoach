# PortraitCoach C · 行程找图 Worker（第一、二周 + 备用源 + Commons HTML 模式）

本目录实现 C 角色的行程找图链路：

- 中文多日行程 → 按天/景点/场景分组 → 人像优先的查询词；
- 首个真实来源适配器：**Wikimedia Commons**，默认 HTML 公开页面抓取，保留官方 API 模式；
- 高德 POI 2.0 官方接口备用源（国内可达，只返回景点/场景照片链接）；
- Pexels 官方 API 人像备用源（国际源，需 API Key，可通过派生权限交给拍摄模块）；
- 逐图许可分类、来源/作者/许可链接记录；
- 去重、地点/人像证据排序，以及按标题/描述/分类的人像线索过滤；
- 只有允许下载且允许衍生的图片才会下载、校验并原子写入共享媒体目录；
- 以 A 的 `SearchBackend` 接口接入业务 API。

公开的 Openverse/Brave 在当前探测网络超时，Commons 的旧 `list=search` 接口返回过
`cirrussearch-too-busy-error`；REST 搜索接口成功返回过真实页面。高频探测会触发限制，
因此适配器默认每次请求间隔 1 秒、只使用前 3 条查询，并在收到限流响应时如实报告，
不轮换身份、不继续重试。2026-12-17 已用两套验收行程、完整 HTTP 任务和 reference
媒体交接完成真实运行；第一周结果见 `docs/10-c-week1-search.md`，第二周的人像相关性、
过滤和实测见 `docs/11-c-week2-relevance.md`。

## 目录

```text
portraitcoach_worker/
  catalog.py          地名、场景、风格的小型规则词表
  itinerary.py        行程切分、分组、查询词生成
  relevance.py        人像线索、明显无关内容与安全词过滤
  rights.py           Commons 许可 → 项目 Rights 字段
  dedupe.py           去重和相关度排序
  media.py            图片签名/尺寸校验与内容寻址媒体文件
  http_client.py      HTTPS + 域名白名单 + 大小/超时限制
  sources/wikimedia.py  Commons REST/imageinfo 模式与媒体读取
  sources/wikimedia_html.py   Commons MediaSearch/文件页 HTML 模式
  sources/amap.py     高德 POI 2.0 官方接口与照片解析
  amap_backend.py     高德专属 SearchBackend（link/preview-only）
  amap_probe.py       高德照片探测 CLI
  sources/pexels.py   Pexels 官方 API、媒体下载
  pexels_backend.py   Pexels 人像 SearchBackend
  pexels_probe.py     Pexels 探测/本地验证 CLI
  backend.py          Commons 的 A 接口实现与 create_backend 工厂
  __main__.py         Commons/行程 CLI
tests/                88 个离线单元测试
```

## 运行前

依赖沿用 `services/api/requirements*.txt`（Pydantic 来自业务 API；worker 自身不增加
第三方运行时依赖）。

在仓库根目录：

```powershell
$env:PYTHONPATH = "$PWD\services\worker;$PWD\services\api"
```

### 只看解析结果（不联网）

```powershell
python -m portraitcoach_worker --plan "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。"
python -m portraitcoach_worker --plan "杭州两日。第一天西湖断桥拍照，第二天灵隐寺门口拍半身。"
```

### 跑一次真实来源

```powershell
python -m portraitcoach_worker "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。" `
  --styles 自然 --media-dir .data/c-media --max-seconds 90
```

输出是符合 `SearchBatch` 的 JSON，包含 `groups[].items[].rights`、`media_key` 和
`sources`。可用 `--no-media` 快速只看候选和权限。为避免触发限流，首次建议只跑一套行程并
设置 `PORTRAITCOACH_COMMONS_MAX_QUERIES=1`、`PORTRAITCOACH_COMMONS_REQUEST_INTERVAL=2`；
稳定后再逐项提高。等至少一分钟再跑第二套。

### 启动接真实搜索的业务 API

```powershell
.\scripts\start-search-api.ps1
```

脚本会打印本次内测凭据。Swagger UI 在 `http://127.0.0.1:8000/docs`：先用
`PilotBearer` 调 `POST /v1/sessions`，再换 `SessionBearer` 调
`POST /v1/search-jobs`（带 `Idempotency-Key`），轮询后读取结果。

### Commons HTML 模式

`start-search-api.ps1` 默认以 HTML 模式启动：抓取 `Special:MediaSearch` 公开页面和
文件页，解析内嵌搜索结果、许可模板、作者和分类，不再请求 `api.php`/`rest.php`。
HTML 模式同样按项目 UA、1 秒请求间隔、每组最多 3 条查询、每次最多读取 8 个文件页执行；
不需要 API Key。

```powershell
# 默认 HTML
powershell -ExecutionPolicy Bypass -File .\scripts\start-search-api.ps1

# 切回官方 API 模式
powershell -ExecutionPolicy Bypass -File .\scripts\start-search-api.ps1 -CommonsMode api
```

当前实测（2026-12-18）：Commons 文件页 HTML 解析正常；HTML 模式已经真实返回过
`Wuzhen Xizha 2009-15.jpg`（CC BY-SA 3.0，作者 Gerbil），1280px 媒体文件下载/校验/写入
`media_key` 也正常。但 `Special:MediaSearch` 仍会间歇性返回 `Search is currently too busy`，
一次乌镇运行出现 `partial` / `PROVIDER_RATE_LIMITED`，尚未稳定跑完两套验收行程；同期 REST
API 搜索可以返回结果。因此需要立即稳定运行时请用 `-CommonsMode api`。详细实现和对比见
`docs/14-c-commons-html.md`。

### 高德 POI 备用源（国内官方接口）

高德不是人像图源，而是景点/场景照片的国内备用源，当前是**独立后端**，不会与 Commons
合并。需要高德开放平台的 **Web 服务 API Key**（不是 JS Key）：

```powershell
$env:PORTRAITCOACH_AMAP_KEY = "你的 Web 服务 Key"
python -m portraitcoach_worker.amap_probe "乌镇 西栅" --max-photos 3

# 用高德后端启动业务 API
powershell -ExecutionPolicy Bypass -File .\scripts\start-amap-api.ps1
```

高德照片只返回 `status=link_only`、`preview_allowed=true`、`download/derivation=false`，
不能创建 reference，不能直接交给 B 生成轮廓。没有 Key 时来源状态为 `disabled`，不会伪造
照片。详见 `docs/12-c-amap-poi-source.md`。

### Pexels 人像备用源（国际源，需 API Key）

Pexels 是国际图库；**不是国内源，不保证中国大陆网络稳定可用**。当前开发网络实测
`api.pexels.com`（无 Key 返回 401）和 `images.pexels.com`（示例图片 200）可达，
但 `www.pexels.com` 页面返回 403；组员启用前需自行验证 API、CDN 和 Key 申请入口。

```powershell
$env:PORTRAITCOACH_PEXELS_KEY = "你的 Pexels API Key"
python -m portraitcoach_worker.pexels_probe "Wuzhen people" --max-photos 3

# 用 Pexels 后端启动业务 API
powershell -ExecutionPolicy Bypass -File .\scripts\start-pexels-api.ps1
```

Pexels 照片按来源许可映射为 `PEXELS`，可以下载和衍生（用于本地轮廓），云端处理仍关闭；
Pexels 没有结构化地点字段，地点证据多会标为 `similar_scene`。如果网络不可达，不要把它
当作 Commons 替代，改用本地导入或高德场景图。详见 `docs/13-c-pexels-source.md`。

## 配置

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `PORTRAITCOACH_SEARCH_BACKEND` | 空（API 必须设置） | Commons：`portraitcoach_worker.backend:create_backend`；高德：`portraitcoach_worker.amap_backend:create_backend`；Pexels：`portraitcoach_worker.pexels_backend:create_backend` |
| `PORTRAITCOACH_DEMO` | `0`（真实搜索） | 真实搜索时不能为 `1` |
| `PORTRAITCOACH_SOURCE_WIKIMEDIA` | `1` | 首个来源总开关 |
| `PORTRAITCOACH_FETCH_MEDIA` | `1` | 是否把允许衍生的图下载到共享媒体目录 |
| `PORTRAITCOACH_COMMONS_MODE` | `html` | `html` 使用公开 MediaSearch/文件页；`api` 使用 REST/imageinfo |
| `PORTRAITCOACH_COMMONS_HTML_MAX_FILE_PAGES` | `8` | HTML 模式每次搜索最多读取的文件页数 |
| `PORTRAITCOACH_COMMONS_MAX_QUERIES` | `3` | 每个分组最多实际发出的查询数 |
| `PORTRAITCOACH_COMMONS_REQUEST_INTERVAL` | `1.0` | 两次 Commons 请求的最小间隔秒数 |
| `PORTRAITCOACH_PORTRAIT_FILTER` | `auto` | 人像线索过滤：`auto` 有线索时只保留线索、无线索时保留候选；`strict` 只保留线索；`off` 只排序 |
| `PORTRAITCOACH_WIKIMEDIA_USER_AGENT` | 项目默认 UA | 部署时建议加入可联系的项目/团队标识 |
| `PORTRAITCOACH_AMAP_KEY` | 空 | 高德 Web 服务 Key；缺失则 AMap 来源 disabled |
| `AMAP_KEY` | 空 | 高德 Key 的备用变量名（优先级低于 `PORTRAITCOACH_AMAP_KEY`） |
| `PORTRAITCOACH_SOURCE_AMAP` | `1` | 高德来源总开关 |
| `PORTRAITCOACH_AMAP_MAX_PHOTOS` | `3` | 高德每个分组最多照片数 |
| `PORTRAITCOACH_AMAP_MAX_GROUPS` | `8` | 高德最多处理的分组数 |
| `PORTRAITCOACH_AMAP_REQUEST_INTERVAL` | `0.2` | 两次高德请求最小间隔秒数 |
| `PORTRAITCOACH_PEXELS_KEY` | 空 | Pexels API Key；缺失则 Pexels 来源 disabled |
| `PEXELS_API_KEY` | 空 | Pexels Key 的备用变量名 |
| `PORTRAITCOACH_SOURCE_PEXELS` | `1` | Pexels 来源总开关 |
| `PORTRAITCOACH_PEXELS_MAX_QUERIES` | `2` | 每个分组每轮最多查询数 |
| `PORTRAITCOACH_PEXELS_MAX_GROUPS` | `8` | Pexels 最大分组数 |
| `PORTRAITCOACH_PEXELS_MAX_ITEMS` | `6` | 每个分组最多候选数 |
| `PORTRAITCOACH_PEXELS_MAX_MEDIA` | `4` | 每个分组最多下载媒体数 |
| `PORTRAITCOACH_PEXELS_REQUEST_INTERVAL` | `0.5` | 两次 Pexels 请求最小间隔秒数 |

业务 API 的其余变量见 `services/api/README.md`。`start-search-api.ps1` 已经把
`PYTHONPATH`、Commons 来源工厂和真实模式配置好，默认 Commons HTML 模式并可用
`-CommonsMode api` 切回 API；高德使用 `start-amap-api.ps1`。

## 权限口径（第一周）

| 来源元数据 | 展示 | 下载 | 可生成轮廓 | 说明 |
|---|---|---|---|---|
| CC0 / Public domain | 是 | 是 | 是 | 可写入 `media_key` |
| CC BY / CC BY-SA | 是 | 是 | 是 | 必须保留署名、许可链接；SA 条款仍由下游注意 |
| CC BY-ND | 是 | 是 | 否 | 可展示，不下载用于轮廓 |
| CC BY-NC* | 是 | 否 | 否 | 接口没有 NC 字段，保守处理；仅展示 |
| GFDL / 未知 / 缺失 | 仅来源链接可用 | 否 | 否 | 适配器会跳过，不作为候选返回 |

`verified` 的含义是“按来源元数据核对”，不是法律审查。人物肖像权、商标权等仍可能
独立存在。高德 POI 照片一律是 `link_only`，可预览/跳转，不下载、不衍生、不创建轮廓
reference；其再使用条款需要另行确认。Pexels 照片按来源许可映射为 `verified/PEXELS`，
允许下载和衍生，但云端处理关闭，且正式使用前仍需复核其 API/许可条款。

## 当前完成 / 下一步

已完成：规则解析、C1 分组和查询词、Commons 首源（默认 HTML 模式，保留 REST/imageinfo
API 模式）、权限映射、去重、实际证据排序、人像线索过滤、明显无关/安全和地理同名词防护、
媒体校验/落盘、SearchBackend 工厂、高德 POI 备用源适配器、Pexels 人像备用源适配器、
88 项离线单元测试；两套验收行程已在真实 Commons API 返回候选，完整 API 下也走过
“任务 → 结果 → reference → 可读媒体”。第二周真实运行中，乌镇两日返回 2+1 条、杭州
两日返回 4+4 条（地点证据和人像线索优先，数量比第一周少）。HTML 模式已真实返回过乌镇
西栅候选并完成 1280px 媒体下载；但 MediaSearch 会间歇性返回 “Search is currently too
busy”，尚未稳定完成完整两套行程。高德和 Pexels 适配器尚未用有效 Key 做真实照片验证。

下一步：更可靠的眼/脸/主体检测和质量判定（当前只是可解释的文本线索，不是图像级
人物分割）、更完整排序、跨任务去重与撤销重验、第二个来源/通用索引，以及东栅这类
低覆盖景点的召回。当前 `location_match` 主要依据 Commons 的标题/描述/分类文字证据；
仅匹配到城市时标为 `similar_scene`。
