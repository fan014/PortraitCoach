# 17 · 外部灵感后端代理、手机文件导入与多人构图框架（0.20.0）

日期：2026-12-20。对应需求：

1. “小红书/抖音暂时没有取到公开结果”经常出现，把外部灵感请求移到自己的后端；
2. UI 的“搜索参考图片”默认改用外部灵感，旧业务图源暂不作为手机主路径；
3. 支持从手机文件自行导入照片；
4. 外部灵感和手机文件得到的照片都直接提取人物构图框架（可能多人），拍摄时使用这些框架；
5. 找到已有“提取框架”的实现并说明扩展方式。

## 1. 外部灵感后端代理

### 1.1 新接口

`services/api/portraitcoach_api/inspiration.py` 新增 `InspirationService`，`app.py` 新增：

- `POST /v1/inspiration/search`（需要现有匿名安装会话）
  - 请求：`{"keyword":"乌镇西栅 全身","platforms":["xiaohongshu","douyin"]}`，关键词 1–60 字，平台可选。
  - 响应：`outcome`（`full/partial/empty/failed`）、`items`、`sources`、`notice`。
  - 每条 item 含 `id/platform/platform_label/title/source_url/preview_url/author/author_display/width/height/review_only=true/training_allowed=false`。
  - `author` 为空时 `author_display` 固定为“见原帖”，原帖链接始终保留。
- `GET /v1/inspiration/preview?ticket=...`（签名短时地址，不要求会话）
  - ticket 由服务端用现有 `SIGNING_KEY` 签发，30 分钟过期；只代理白名单公开缩略图主机的 HTTPS 图片，最大 650KB。
  - 图片失败返回 `502 INSPIRATION_PREVIEW_UNAVAILABLE`，App 可重试或打开原帖。

新接口已加入 [OpenAPI 契约](../contracts/portraitcoach.v1.openapi.yaml)（`InspirationSearchRequest/Item/SourceReport/SearchResponse`）。

### 1.2 稳定性策略

- **查询变体**：每平台先查 `site:域名 {关键词} 拍照`，为空时再查 `site:域名 {关键词} 拍照姿势`；不再只依赖一条查询。
- **有限重试**：超时、网络错误、429、5xx 才重试一次（约 0.3–2.5 秒退避；遵守上限后的 `Retry-After`）；403/其他 4xx 不重试。
- **短时缓存**：成功结果缓存 10 分钟（可配），空结果约 3 分钟，失败约 25 秒；缓存在进程内，最多 256 个关键词/平台组合。缓存命中不访问第三方。
- **上次成功回退**：`_last_good` 保留最近成功结果 1 小时；如果公开索引临时失败，返回 `sources[].status=partial`、`reason_code=STALE_CACHE` 和旧图片，并在响应中带提示，而不是让界面空白。
- **请求节流**：同一服务内查询公开索引串行化，最小间隔 0.6 秒，单请求超时 7 秒，总预算 14 秒。
- **不绕过限制**：不使用账号、Cookie、代理池、验证码绕过或浏览器伪装；索引返回 403 就如实报告。

可用环境变量：

| 变量 | 默认 | 说明 |
|---|---:|---|
| `PORTRAITCOACH_INSPIRATION_TIMEOUT` | 7 | 单次公开索引请求超时秒数，2–30 |
| `PORTRAITCOACH_INSPIRATION_INTERVAL` | 0.6 | 同主机请求最小间隔，0–10 |
| `PORTRAITCOACH_INSPIRATION_CACHE_TTL` | 600 | 成功结果缓存秒数，30–3600 |
| `PORTRAITCOACH_INSPIRATION_BUDGET` | 14 | 一次查询总预算秒数，4–40 |
| `PORTRAITCOACH_INSPIRATION_STALE_TTL` | 3600 | 上次成功结果可回退的秒数 |
| `PORTRAITCOACH_INSPIRATION_USER_AGENT` | 项目默认 | 服务端访问公开索引的 User-Agent |

### 1.3 本地真实索引验证

在本机用 `InspirationService` 直接访问公开索引：

```text
关键词：乌镇西栅 全身
首次：outcome=full，1.56s，items=34（小红书 25、抖音 9）
缓存：0.000s，sources 均 cached=True
预览代理：首条预览 12,117 字节，image/jpeg，JPEG 魔数正确
```

用 FastAPI TestClient + 真实 `InspirationService` 走新接口：`POST /v1/inspiration/search` 返回 200、34 条，`GET preview_url` 返回 200/12117 字节。离线测试见 `services/api/tests/test_inspiration.py`（5 项，使用假服务/假索引，不访问外网）。

### 1.4 上线要求

手机当前连接的 `https://60.205.244.91` 只有在重新部署 `services/api` + `services/worker` 后才会出现新接口。仓库内的 Dockerfile 已复制这两个包，因此内测机执行：

```sh
cd infra/pilot
docker compose up -d --build
docker compose ps
```

或本机重启 `scripts/start-search-api.ps1` 即可。**未重新部署前，新 APK 的请求会先收到 404，然后自动回退直连公开索引（回退也带有限重试与第二查询变体），不会白屏。**

## 2. Android 0.20.0 的 UI 与导入变化

### 2.1 “搜索参考图片”默认用外部灵感

- 计划页主按钮改为 **“搜索参考图片（外部灵感）”**，点击后从行程提取短关键词（例如“第一天：乌镇西栅，河边全身照” → “乌镇西栅”），调用 `BusinessSearchRepository.inspiration()` → 后端 `/v1/inspiration/search`。
- 不再从这里提交旧业务 `/v1/search-jobs`；旧结果页代码保留供历史/后续联调，但手机主路径不会进入。
- 外部灵感开关对全新安装默认开启，用户仍可手动关闭；主按钮点击时会自动重新开启并搜索。
- 新 `ExternalInspirationState` 统一管理开关、关键词、加载、结果、错误和取消；失败时保留上次成功列表并提示原因。
- 顺序：后端优先 → 若后端不可用（404/502/503/504 或网络异常）才回退直连公开索引。直连回退也增加了两查询变体、两次尝试、明确错误文本和 9s/12s 超时。

### 2.2 从手机文件导入

计划页新增按钮 **“从手机文件导入照片（仅本机）”**，使用系统 `OpenDocument` 文件选择器（`image/*`）：

1. 选择后直接进入相机页参考确认界面，来源 `ReferenceAttribution.localImport()`；
2. `ReferenceImporter.analyze(contentUri, LOCAL_IMPORT)` 在本机解码、运行 ML Kit 姿态/人物分割；
3. 用户确认裁剪和轮廓后保存到本机私人参考（`reference-pose.json` v5）；
4. 默认仅在本机处理，不进入公共模板库或离线包。0.27.0 中点击上传生成按钮直接发送当前裁剪图至云端，仅应使用有权上传的照片。离开相机页不删除用户的原始文件（只读）。

相机页原有的“导入样图”（Photo Picker）继续可用；两条路径最终都走同一个端侧 `ReferenceImporter`。

## 3. 人物构图框架提取：已有实现与多人扩展

### 3.1 原来已有的提取/使用链路

“提取框架”不是新写的另一套模型，原仓库已经实现，位于：

1. [ReferenceImporter.kt](../apps/android/app/src/main/java/com/portraitcoach/app/ReferenceImporter.kt)
   - `ReferenceImporter.analyze(Uri)`：
     - ML Kit `PoseDetection`（`SINGLE_IMAGE_MODE`）得到主要人物 17 个关键点；
     - ML Kit `Segmentation.getClient(SelfieSegmenterOptions...enableRawSizeMask())` 得到人物前景 mask；
     - 调 `PersonTracing.extract(...)` 把 mask 变成衣物外沿/人物轮廓；
     - 结果装入 `ImportedReference(shape, aspectRatio, personLines)`。
2. [PersonTracing.kt](../apps/android/app/src/main/java/com/portraitcoach/app/PersonTracing.kt)
   - 原来的 `extract(width,height,confidence,gray,anchors)` 根据 mask 连接域找到包含姿态锚点的最大人物区域，再沿像素边界提取轮廓并平滑为 `PersonLine`。
3. [ReferenceReview.kt](../apps/android/app/src/main/java/com/portraitcoach/app/ReferenceReview.kt) / [MainActivity.kt](../apps/android/app/src/main/java/com/portraitcoach/app/MainActivity.kt)
   - 确认后 `importer.save(chosen)` 写 `reference-pose.json`（pose、外沿、景物、AI 标记、来源 attribution）。
4. [PoseAnalyzer.kt](../apps/android/app/src/main/java/com/portraitcoach/app/PoseAnalyzer.kt) + [PoseGuidance.kt](../apps/android/app/src/main/java/com/portraitcoach/app/PoseGuidance.kt)
   - 相机实时侧：ML Kit `PoseDetection` STREAM_MODE 取实时关键点，`PoseGuidance` 比较主人物姿势。
5. [FramingOverlay.kt](../apps/android/app/src/main/java/com/portraitcoach/app/FramingOverlay.kt)
   - `targetOutline()` 遍历 `guide.reference.personLines` 并逐条画到相机预览；`guide.reference.scenery` 另画手动景物线。

### 3.2 本轮多人扩展

- `PersonTracing` 新增 `extractPeople(width,height,confidence,gray,anchors,maxPeople=6)`：
  - 保留原 `extract` 的单主体行为（必须至少两个姿态锚点命中）；
  - 多人模式下：先选有姿态锚点的主人物，再选其他显著 mask 连通域（面积 ≥ 全图 1/400、最小边/高度阈值、忽略噪点小连通域），最多 6 人；
  - 每个选中连通域分别提取外轮廓，最多每人 4 条闭环，合并为 `personLines`；
  - 衣服内部强边缘细节仍按原逻辑生成，但导入确认时只保存人物外沿（`!detail`）。
- `ReferenceImporter.analyze` 改为调用 `extractPeople(..., maxPeople=6)`。因此：
  - 从外部灵感“存为私人参考”的图；
  - 从手机文件导入的图；
  - 原有 Photo Picker 导入的图；
  三类都会保存所有显著人物的外沿到 `personLines`。
- 相机阶段 `FramingOverlay.targetOutline()` 原样绘制所有 `personLines`，因此参考里多人时，预览中会同时叠加多个人物构图框架；姿态指导的主骨架来自 ML Kit 选出的主要人物。

### 3.3 限制：ML Kit Pose 没有多人骨架 API

检查依赖 `pose-detection:18.0.0-beta5` 的 `classes.jar` 后确认：只有 `PoseDetectorOptions`（单个 `PoseDetector`），没有多人 Pose 检测器。因此：

- **多人外沿框架**可以提取、保存、在拍摄时叠加；
- **实时多人的各自姿势比较**目前只对 ML Kit 主人物生效，其他人物只作为目标轮廓参考；
- 多人 mask 可能把靠得很近的人连成一个连通域，或把背景相近的色块纳入；裁剪确认页可以人工修正/裁掉；
- 这正是下一步若要“多人各自姿势匹配”，需要额外模型或在主人物外的区域逐个做单图姿态检测的方向，本轮不虚构此能力。

## 4. 测试与构建

Android 新增/更新测试：

- `SocialInspirationTest`：后端响应解析、作者“见原帖”回退、平台失败状态、行程转短关键词；
- `BusinessSearchTest`：`inspiration()` 请求 `/v1/inspiration/search` 并解析后端返回；
- `PersonTracingTest`：多人 mask 同时提取主人物和额外显著人物，忽略噪点小连通域；原单人物行为保持。

验证结果（2026-12-20）：

```text
Android：16 个测试类，134 项，0 failed；assembleDebug 成功；lintDebug: No issues found
Python：services/worker/tests + services/api/tests = 113 passed, 2 skipped（合并 main 后：worker 96、API 17）
APK：releases/PortraitCoach-0.20.0-build21.apk（114,602,931 字节）
SHA-256：93CA1FA1704AE4749A4F67B28855474AB6508AD2B67617262211D14ABD7650E7
```

## 5. 尚未验证

- 无连接的真机/模拟器（`adb devices` 为空，vivo X100s 仅以 WPD/MTP 出现，USB 调试未暴露 ADB 接口），所以手机文件选择器、真实相机中的多人轮廓叠加与姿势提示仍待真机验收。
- `https://60.205.244.91` 尚未重新部署，新后端接口需按 1.4 节上线后手机才会真正走后端代理；在此之前使用回退直连。
- 多人轮廓提取依赖 ML Kit Selfie Segmentation 的 foreground mask；未验证多人重叠、极小人物、背景误分割和裁剪修正的真实效果。
