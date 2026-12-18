# PortraitCoach C · 行程找图 Worker（第一、二周 + 高德备用源）

本目录实现 C 角色的行程找图链路：

- 中文多日行程 → 按天/景点/场景分组 → 人像优先的查询词；
- 首个真实来源适配器：**Wikimedia Commons**；
- 高德 POI 2.0 官方接口备用源（国内可达，只返回景点/场景照片链接）；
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
  sources/wikimedia.py  Commons 搜索、imageinfo、媒体读取
  sources/amap.py     高德 POI 2.0 官方接口与照片解析
  amap_backend.py     高德专属 SearchBackend（link/preview-only）
  amap_probe.py       高德照片探测 CLI
  backend.py          Commons 的 A 接口实现与 create_backend 工厂
  __main__.py         Commons/行程 CLI
tests/                71 个离线单元测试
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

## 配置

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `PORTRAITCOACH_SEARCH_BACKEND` | 空（API 必须设置） | Commons：`portraitcoach_worker.backend:create_backend`；高德：`portraitcoach_worker.amap_backend:create_backend` |
| `PORTRAITCOACH_DEMO` | `0`（真实搜索） | 真实搜索时不能为 `1` |
| `PORTRAITCOACH_SOURCE_WIKIMEDIA` | `1` | 首个来源总开关 |
| `PORTRAITCOACH_FETCH_MEDIA` | `1` | 是否把允许衍生的图下载到共享媒体目录 |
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

业务 API 的其余变量见 `services/api/README.md`。`start-search-api.ps1` 已经把
`PYTHONPATH`、Commons 来源工厂和真实模式配置好；高德使用 `start-amap-api.ps1`。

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
reference；其再使用条款需要另行确认。

## 当前完成 / 下一步

已完成：规则解析、C1 分组和查询词、Commons 首源（REST 搜索 + imageinfo）、权限映射、
去重、实际证据排序、人像线索过滤、明显无关/安全和地理同名词防护、媒体校验/落盘、
SearchBackend 工厂、高德 POI 备用源适配器、71 项离线单元测试；两套验收行程已在真实
Commons 返回候选，完整 API 下也走过“任务 → 结果 → reference → 可读媒体”。第二周
真实运行中，乌镇两日返回 2+1 条、杭州两日返回 4+4 条（地点证据和人像线索优先，数量
比第一周少）。高德适配器尚未用有效 Key 做真实照片验证。

下一步：更可靠的眼/脸/主体检测和质量判定（当前只是可解释的文本线索，不是图像级
人物分割）、更完整排序、跨任务去重与撤销重验、第二个来源/通用索引，以及东栅这类
低覆盖景点的召回。当前 `location_match` 主要依据 Commons 的标题/描述/分类文字证据；
仅匹配到城市时标为 `similar_scene`。
