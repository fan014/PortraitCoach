# 05 · 接口定义与接入说明

> [0.17 需求更新与验收分工](12-social-search.md) · 默认真实搜图。C 负责公开网页与社交平台自动检索，优先抖音、小红书、Instagram。A 负责部署、任务与数据权限。下文与此次调整冲突的范围以更新为准。

开发基线为 Android 0.15.0。本页供架构、拍照、采集、UI 四个角色联调。字段类型、必填项、请求体、状态码和响应结构以 [OpenAPI 3.1 契约](../contracts/portraitcoach.v1.openapi.yaml) 为准。排期见 [三周开发计划](06-delivery-plan.md)。

**实现状态**：9 个内测业务操作已可在本地运行，已接入 Wikimedia Commons，社交检索和预发环境待接。现有独立手绘网关另有 1 个操作。3 个云手绘业务操作和 9 个后续操作仍为契约定义。本地启动、模拟场景和 C 的接入点见 [业务 API README](../services/api/README.md)。以下示例中的 ID 和网址用于联调示意。

## 1. 内测业务 API

| 方法与路径 | 输入 | 成功响应与调用时机 | 负责人 |
|---|---|---|---|
| `POST /v1/sessions` | 内测凭据放在 Bearer 头，无请求体 | `201` 返回会话 ID、访问令牌和到期时间。已有测试身份的新会话继续使用同一身份下未到期的资源 | A，D 调用 |
| `GET /v1/providers/capabilities` | 业务会话 | `200` 返回来源启用状态、图搜、链接解析、下载、展示、衍生和云处理能力。D 可据此显示覆盖范围 | A 提供，C 维护 |
| `POST /v1/search-jobs` | `itinerary_text` 必填，`locale`、`preferences`、`providers` 选填 | `202` 返回任务 ID 和状态地址。前端用同一幂等键防止重复提交 | A 提供，C 执行，D 调用 |
| `GET /v1/jobs/{id}` | 任务 ID | `200` 返回类型、阶段、状态、结果地址和错误。结果成功后按地址读取 | A，D 调用 |
| `DELETE /v1/jobs/{id}` | 任务 ID | `200` 确认取消。成功、失败等已结束任务返回 `409`，已取消任务重复调用仍成功 | A，D 调用 |
| `GET /v1/search-jobs/{id}/results` | 已完成搜索的任务 ID，`cursor`、`limit` 选填 | `200` 返回按天或景点分组的候选、来源状态、下页游标。按 `group_id` 跨页合并 | A、C，D 调用 |
| `POST /v1/references` | `source_type=candidate` 与 `image_id`。启用云手绘后可用 `source_type=upload` 与 `upload_id` | `201` 返回 `reference_id`、使用权限和可用媒体地址。候选过期或撤销返回 `410` | A，B/D 消费 |
| `GET /v1/references/{id}` | 参考图 ID | `200` 查询自己的参考图，重验权限后刷新原图短期地址 | A，B/D 调用 |
| `DELETE /v1/references/{id}` | 参考图 ID | `202` 返回清理任务。立即撤销本服务访问并停止签发链接。旧签名到期前的表现由存储或代理撤销能力决定 | A，D 调用 |

本地实现通过响应中的短期 `media.url` 下载图片。客户端直接发 GET，地址已带签名，无需会话令牌。每次请求都会重新检查参考图状态，因此删除后已签发的链接也会失效。

正式启用云手绘的业务封装排在三周之后。端侧线条化是三周版的默认路径，现有开发网关可独立联调。

| 方法与路径 | 输入 | 成功响应与说明 |
|---|---|---|
| `POST /v1/uploads` | MIME、字节数、用途 `sketch`、同意版本 | `201` 返回上传 ID、短期签名地址、`PUT` 和必需请求头。客户端随后向该地址发 `PUT` 上传原始字节，按对象存储返回状态判断。上传后创建参考图 |
| `POST /v1/analysis-jobs` | `reference_id`、`kind=cloud_sketch`、`consent_version`、可选归一化裁剪框 | `202` 创建分析任务。服务端重验素材允许衍生及发送给当前供应商 |
| `GET /v1/analysis-jobs/{id}/result` | 已成功的分析任务 ID | `200` 返回裁剪后画幅宽高、结构线、生成方式、可选手绘预览地址。用户确认后应用 |

## 2. 协议、任务和错误

- 业务路由统一使用 HTTPS 和 JSON，时间使用 UTC ISO 8601。媒体通过短期地址传输。开发手绘网关沿用 Base64 JSON。客户端按不透明 ID 处理资源，不能由 ID 推断可访问性。
- API 校验当前身份、资源归属、素材用途和到期状态。不存在和无权访问他人资源统一返回 `404`。测试凭据按人或设备发放，可撤销，业务令牌与搜索或模型密钥分开。供应商密钥留在服务端。
- 创建、删除等会改变状态的业务操作按契约要求发送 `Idempotency-Key`。同身份、方法、路径、键、请求摘要重复提交复用业务结果。相同键换请求返回 `409`。重放参考图仍须验证访问范围。只需用新键重试明确失败且用户重新发起的任务。
- 异步状态为 `queued → running → succeeded | failed | cancelled`。结果完成后与任务终态一起提交。取消后不发布迟到结果，已开始的外部调用可能仍会结束。客户端按 `Retry-After` 或 1、2、4 秒退避查询，切后台停止轮询，恢复时用已有任务 ID 续查。
- 搜索结果 `full` 表示请求的可用来源已完成且有图片，`partial` 表示部分来源或查询失败但已有结果，`empty` 表示搜索正常完成且未返回候选，`fallback` 表示返回另行标注的授权回退结果。全部来源失败且无回退时任务进入 `failed`。来源 `result_count` 是该来源保留的结果数，允许跨来源去重后总量减少。
- 已成功的搜索结果采用稳定排序与不透明游标。默认每页最多 20 张，最多 50 张。首次提交行程上限 4000 字符。首轮建议任务与结果至少保留 24 小时，媒体签名 5 分钟。最终阈值在第 1 周按来源限制和测试环境确认。
- 云手绘请求接受 JPEG 或 PNG。上传记录绑定身份、用途、对象键和字节数，提交参考图前确认上传完成并检查实际类型、解码尺寸和授权。本地选图不需要调用上传接口。

| HTTP | 典型业务码 | 前端行为 |
|---|---|---|
| 400 | `INVALID_REQUEST`、`INVALID_CURSOR` | 提示修改请求或重新加载第一页 |
| 401 | `SESSION_EXPIRED`、`INVALID_TOKEN` | 重新建立会话，再读取未到期的任务 |
| 403 | `SOURCE_PERMISSION_REQUIRED`、`CONSENT_REQUIRED`、`FEATURE_DISABLED` | 提示限制，提供重选或本地入口 |
| 404 | `NOT_FOUND` | 返回上一级或选择现有资源 |
| 409 | `JOB_NOT_READY`、`JOB_TERMINAL`、`IDEMPOTENCY_CONFLICT`、`UPLOAD_INCOMPLETE` | 按情况继续等待、刷新任务或校正请求 |
| 410 | `ASSET_EXPIRED`、`ASSET_REVOKED`、`RESULT_EXPIRED` | 重新检索或换图 |
| 413 / 415 | `PAYLOAD_TOO_LARGE`、`UNSUPPORTED_MEDIA` | 缩小图片、重新裁剪或换格式 |
| 422 | `INVALID_ITINERARY`、`INVALID_CROP`、`NO_PERSON_DETECTED`、`LOW_CONFIDENCE` | 修正输入或改选主体清晰的照片。异步分析对应错误也可出现在 `job.error` |
| 429 | `RATE_LIMITED`、`QUOTA_EXCEEDED` | 遵循 `Retry-After`，保留页面输入 |
| 502 / 503 / 504 | `PROVIDER_FAILED`、`SERVICE_UNAVAILABLE`、`PROVIDER_TIMEOUT` | 查现有任务，显示降级或重试。本地拍摄保持可用 |

业务错误示例：

```json
{"code":"ASSET_REVOKED","message":"这张参考图已不可用，请换一张。","retryable":false,"request_id":"req_demo"}
```

## 3. 四人联调样例

**SearchRequest** · 旅行计划

```json
{
  "itinerary_text": "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。",
  "locale": "zh-CN",
  "preferences": {"styles": ["自然"], "shot": "any"}
}
```

**JobAccepted** · 提交后查询状态

```json
{"job_id":"job_demo_01","status":"queued","status_url":"/v1/jobs/job_demo_01"}
```

**SearchResults** · 联调样例，图片与来源为占位值

```json
{
  "job_id": "job_demo_01",
  "outcome": "partial",
  "groups": [{
    "group_id": "day1_riverside",
    "day": 1,
    "place": "西栅",
    "scene": "临水栏杆",
    "items": [{
      "image_id": "img_demo_01",
      "provider_id": "licensed_catalog",
      "title": "临水栏杆全身人像",
      "source_url": "https://example.invalid/photos/1",
      "thumbnail_url": "https://example.invalid/thumbs/1.jpg",
      "location_match": "similar_scene",
      "location_evidence": null,
      "rights": {
        "status": "verified",
        "link_allowed": true,
        "preview_allowed": true,
        "download_allowed": true,
        "derivation_allowed": true,
        "cloud_processing_allowed": false
      }
    }]
  }],
  "sources": [
    {"provider_id":"licensed_catalog","status":"ok","result_count":1},
    {"provider_id":"other_index","status":"timeout","result_count":0,"reason_code":"PROVIDER_TIMEOUT"}
  ],
  "next_cursor": null
}
```

**CreateReference** · 把候选交给端侧拍照模块

```json
{"source_type":"candidate","image_id":"img_demo_01"}
```

**OutlineTemplate** · 统一轮廓描述。在三周版中，B 在手机端产出同结构数据供 D 使用

```json
{
  "schema_version": 1,
  "coordinate_space": "upright_crop_normalized",
  "reference_id": "ref_demo_01",
  "source_width": 768,
  "source_height": 1024,
  "method": "local_outline",
  "person_lines": [
    {"points":[{"x":0.3,"y":0.2},{"x":0.5,"y":0.15},{"x":0.58,"y":0.82}],"closed":false,"detail":false}
  ]
}
```

按 EXIF 方向校正原图，再裁剪。轮廓的 `(0,0)` 是裁剪后画面左上角，`(1,1)` 是右下角。叠加到取景器时保留比例，统一变换景物和人物。镜像只作用一次。结构线不写入成片，确认后保存模板。未经权限核验的图仅显示允许的内容或来源链接。地点没有确证时标为「同类场景灵感」。

Android 侧的交接结构见 [reference/OutlineTemplate.kt](../apps/android/app/src/main/java/com/portraitcoach/app/reference/OutlineTemplate.kt)：`schema_version=1`、`coordinate_space=upright_crop_normalized`，未知版本、错误坐标空间、未知 `method` 与越界坐标一律拒绝；`detail` 线只留在本地编辑态，不进入交接结构。本地 `reference-pose.json`（v1–v4）与交接结构并存，互不覆盖。

## 4. 已实现的手绘网关

- 请求 `POST /v1/sketch`，开发默认地址 `http://127.0.0.1:8787/v1/sketch`。独立的 `Authorization: Bearer <SKETCH_APP_TOKEN>` 用于网关访问。上游密钥放在服务端的 `ARK_API_KEY`。Android USB 连通和启动命令见 [网关 README](../services/sketch-api/README.md)。
- 请求 JSON 为 `{"version":1,"image_base64":"<裁剪后的图片字节 Base64>"}`。Android 会先压缩为 JPEG。现有服务请求体最大 9,000,000 字节，单张源图最大 1,600 万像素，内部等比例放入 1024×1024 的画布。
- `200` 返回 `version`、`sketch_base64`、`source_width`、`source_height`、`person_lines`。宽高是后端预处理后、加方形留白前的尺寸。路径坐标以撤除留白后的图为准，路径包含 `points[]`、`closed`、`detail`。
- 错误是 `{"error":"消息"}`。网关使用 400 长度格式异常、401 令牌无效、404 路径错误、413 体积越限、422 输入或线稿无效、429 并发忙、502 上游 HTTP 错误、503 服务不可用、504 上游连接异常或超时。当前最多同时处理 2 个请求，上游超时参数 180 秒，Android 读取超时 210 秒。失败不会自动重复发起付费生成。实现见 [server.py](../services/sketch-api/server.py) 和 [AiSketchClient.kt](../apps/android/app/src/main/java/com/portraitcoach/app/AiSketchClient.kt)。

## 5. 第三方接口与接入条件

| 能力 | 接口和参数 | 如何接入本项目 |
|---|---|---|
| 通用索引 · Brave Image Search | `GET https://api.search.brave.com/res/v1/images/search`。服务端 `X-Subscription-Token`，查询 `q`、`country`、`search_lang`、`safesearch`、`count` | C 验证套餐和部署网络后开启。接收图片结果与来源链接。通过检索发现图片不能直接推定图片允许下载或做轮廓。[官方接口](https://api-dashboard.search.brave.com/documentation/services/image-search) |
| 开放图片 · Openverse | `GET https://api.openverse.org/v1/images/`。常用 `q`、`license_type`、`page_size`。需要更高额度时按官方流程配置 OAuth 客户端 | 将来源页、作者、许可与缩略图映射到统一候选。每张图仍要核验来源及许可，优先选可做衍生的素材。[官方快速入门](https://docs.openverse.org/api/guides/quickstart.html) |
| 开放媒体 · Wikimedia Commons | `GET https://commons.wikimedia.org/w/api.php`。用 `action=query&generator=search&gsrnamespace=6&gsrsearch=…&prop=imageinfo&iiprop=url|extmetadata&format=json`，实际请求对参数编码 | 用 `continue` 续页。读取文件来源与许可元数据，只展示文字及安全链接，查证后决定媒体是否可用。[搜索](https://www.mediawiki.org/wiki/API:Search) · [文件信息](https://www.mediawiki.org/wiki/API:Imageinfo) |
| 授权来源 · 自有图库 | 项目内部适配器。以来源清单、景点、场景、作者、许可有效期和媒体对象 ID 检索 | 首周可用已有授权图建立基线，也可作为所有外部源失败时的回退。响应注明实际来源 |
| 火山方舟 · Seedream | 现有服务调用 `POST https://ark.cn-beijing.volces.com/api/v3/images/generations`，服务端 Bearer 鉴权。仓库默认模型 `doubao-seedream-5-0-flash-260915` | JSON 发 `model`、`prompt`、单张 PNG data URL `image`、`size=1024x1024`、`response_format=b64_json`、`output_format=png`、`watermark=false`。读取单张 `data[0].b64_json`。账号是否具备实际调用权限仍需联调。[火山引擎 API Explorer](https://api.volcengine.com/api-explorer/?action=ImageGenerations&groupName=%E5%9B%BE%E7%89%87%E7%94%9F%E6%88%90API&serviceCode=ark&version=2024-01-01) |

来源能否使用取决于实际账号、访问条件、图片授权和地区连通。社交平台保持按来源申请和验证，具体待接渠道见 [内容来源说明](04-content-and-platforms.md)。首轮图源策略为按行程天数拆分、查明确地点、结果不足时查同类场景，再做去重和人像可拍性排序。供应商只接收查询所需的地名、场景和拍摄偏好，避免传整段包含酒店地址等无关信息的私人行程。

## 6. Android 和服务内调用契约

| 接口或调用点 | 输入 → 输出 | 状态与边界 |
|---|---|---|
| Android Photo Picker / `ReferenceImporter.analyze(uri)` | 用户选择的图片 URI → 校正方向、人物姿态和轮廓 `ImportedReference` | 已实现。读取选定内容。[Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker) |
| `ImportedReference.cropped(left,top,right,bottom)` / `ReferenceImporter.save/load` | 裁剪边界或确认后的模板 → 同坐标系结构、应用私有保存或恢复 | 已实现。B 负责旧模板兼容与失败时保留原参考 |
| `AiSketchClient.generate(config,image)` | 网关地址、令牌、裁剪图 → 手绘 Bitmap 和 `List<PersonLine>` | 已实现开发调用。云手绘由用户触发，结果待确认 |
| CameraX `Preview`、`ImageAnalysis`、`ImageCapture` | 生命周期、预览 Surface 和快门 → 取景、分析帧、已保存照片 URI 或错误 | 已实现。拍摄、镜头、对焦、变焦走设备能力。拍照原图由 MediaStore 保存。[CameraX](https://developer.android.com/media/camera/camerax) · [MediaStore](https://developer.android.com/training/data-storage/shared/media) |
| `PoseAnalyzer.analyze(frame)` / `AutoGuidance.update(...)` | 取景帧、时间戳、模板、镜像 → 观察与构图提示 | 已实现。端侧处理。参考图单图分割和实时姿态是两条链路。[姿态检测](https://developers.google.com/ml-kit/vision/pose-detection/android) · [人物分割](https://developers.google.com/ml-kit/vision/selfie-segmentation/android) |
| `PhotoLibrary.refresh/list/favorite` | 应用相册目录、照片 ID、收藏值 → 照片条目或更新结果 | 已实现。相册页面读本机索引。分享由用户显式选择 |
| `CaptureController.attach/detach/setReference/capture` 与 `CaptureUiState` | 生命周期、镜头、确认轮廓、快门事件 → capabilities、previewReady、cue、countdown、saving、savedUri、error | **已抽取**（[capture/](../apps/android/app/src/main/java/com/portraitcoach/app/capture/)）：状态机为纯 Kotlin reducer，17 项单测；`capture()` 返回 `STARTED / BUSY / NOT_READY`，相机未就绪时按钮显示「启动中」并给出说明。`MainActivity` 接线待 D 确认字段后合并。D 控制 UI，B 控制相机，切页释放用例。取消倒计时不会触发快门 |
| `ReferenceProvider.open(referenceId)` | 自己的参考图 ID → 可读媒体 URI 或权限、过期错误 | **已定义接口**（[reference/ReferenceProvider.kt](../apps/android/app/src/main/java/com/portraitcoach/app/reference/ReferenceProvider.kt)），返回 `Ready / Cached / Unavailable` 与 `EXPIRED / NOT_ALLOWED / TRANSIENT`。D 从业务接口取短期 `media.url`（5 分钟、下载不带令牌）并缓存成 URI 交给 B；B 不持令牌、不在拍摄链路发网络请求 |
| `ItineraryParser.parse(text,locale,preferences)` | 行程文本 → 按日或顺序排列的地点、场景、置信度和查询词 | C 实现。不能由图片风格反推精确地址。无法解析时仍可用确认后的目的地查询 |
| `ImageSourceAdapter.capabilities()/search(query,cursor,limit)` | 来源配置、结构化查询 → 候选、来源状态、后续游标 | C 提供实现，A 调用。每个来源独立限时和配置，保留许可依据。不向 App 暴露上游密钥 |
| `RightsPolicy.evaluate(asset,purpose)` / `JobStore.claim/finish/cancel` | 素材、用途或任务状态 → 权限判定、租约、状态或结果 | A 实现存储和事务。C 记录证据，B/D 消费权限。过期和已撤销记录在每次交接都重新判断 |

## 7. 后续预留接口

| 方法和路径 | 输入 → 输出 |
|---|---|
| `GET /v1/templates` | 地点、场景、风格、难度、分页 → 已发布模板列表和来源覆盖 |
| `GET /v1/templates/{id}/versions/{version}` | 模板 ID 和版本 → 不可变模板、许可范围及结构线 |
| `POST /v1/offline-packs` | 模板版本数组 → 打包任务 |
| `GET /v1/offline-packs/{id}` | 离线包 ID → 签名地址、SHA-256、模板版本及许可到期时间 |
| `POST /v1/sessions/sync` | 客户端会话 ID、拍摄摘要、同意版本 → 已接收的会话 ID |
| `POST /v1/edit-jobs` | 图片上传 ID、配方、同意版本 → 修图任务 |
| `GET /v1/edit-jobs/{id}/result` | 修图任务 ID → 衍生图地址与使用的配方 |
| `POST /v1/feedback` | 可跳过的反馈、会话 ID、事件 ID → `204` |
| `DELETE /v1/account` | 重认证凭据 → 清理任务与短期状态查询令牌 |

## 8. 数据与运维边界

| 数据 | 保存位置与键 | 访问、保留与清理 |
|---|---|---|
| 内测身份和会话 | PostgreSQL，身份 ID、会话 ID、令牌摘要 | 按身份隔离。续期保留同一测试身份，撤销后拒绝访问 |
| 行程、任务、结果 | PostgreSQL，任务 ID、身份 ID、状态、时间、租约及失败原因 | 只保存完成任务所需内容。检索结果按到期和撤销清理。日志不记录完整行程 |
| 来源、候选、权利记录 | PostgreSQL，来源 ID、外部 ID、候选 ID、证据、许可、期限 | 每个候选绑定任务与来源。原图处理、缓存、展示和衍生分别判定，撤销后停止下发 |
| 私人参考图与可选云手绘 | 私有对象存储与 PostgreSQL 元数据 | 短期签名。待回收上传和衍生图。删除立即限制业务访问，异步清理本方副本 |
| 已确认轮廓、相册和成片 | Android 私有模板、SQLite 索引和 MediaStore 原图 | 默认本地。导出图片留在系统相册。可选云处理只提交用户确认的素材 |
| 后续公共模板、修图配方、反馈和离线包 | 版本化模板、会话、配方和授权清单 | Public 模板发布前审校。衍生图另存。离线包校验版本、校验值和到期策略 |

建议唯一约束为 `(owner_id, method, path, idempotency_key)` 和 `(provider_id, external_id)`。任务重启恢复按租约处理。只读查找和可安全重做的搜索可退避重试，付费生成进入不明确状态时交由用户决定。来源开关、超时、失败率、空结果率、可选图片比例和首张保存成功率写入预发监控。日限额与阈值在首轮联调后按真实样本设置。
