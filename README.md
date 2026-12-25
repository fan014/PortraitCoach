# 拍照搭子 · PortraitCoach

让不会拍照的人，也能为喜欢的人拍出满意的人像。

Android 0.27.0 内测版（build 32）｜2026-12-25｜Android 单测 188 项通过，Lint 无问题。当前版本与待验收项见[项目交接记录](PROJECT_CONTEXT.md)。

四人并行开发，目标在三个工作周内交付 Android 内测版。从 [三周开发计划](docs/06-delivery-plan.md)、[接口说明](docs/05-data-and-api.md) 和 [OpenAPI 3.1](contracts/portraitcoach.v1.openapi.yaml) 开始。

## 产品闭环

输入目的地或参考照片 → 找到适合现场的拍摄模板 → 看剪影调整构图 → 按短句调整动作 → 自动辅助曝光与对焦 → 拍摄与选片 → 自然修图 → 保存照片。

主场景：用户去乌镇旅游，希望给对象拍好看的照片。产品负责把喜欢的参考风格变成现场可以执行的步骤，并在准备阶段给出服装、妆容建议。

## 文档导航

| 文档 | 内容 |
|---|---|
| [01 产品需求](docs/01-product-requirements.md) | 定位、用户故事、功能范围、交互与验收 |
| [02 系统架构](docs/02-system-architecture.md) | 手机端、后端、模型、部署和模块边界 |
| [03 核心算法](docs/03-guidance-and-ai.md) | 参考图解析、剪影、构图和动作指导、修图 |
| [04 内容来源](docs/04-content-and-platforms.md) | 社交平台接入、高赞排序、来源授权、乌镇内容方案 |
| [05 数据与接口](docs/05-data-and-api.md) | 已实现接口、内测接口、第三方图源、Android 模块接口和联调样例 |
| [06 三周开发计划](docs/06-delivery-plan.md) | 四人分工、逐周安排、交付标准和风险 |
| [07 乌镇完整案例](docs/07-wuzhen-walkthrough.md) | 出行准备到拍后导出的完整产品流程 |
| [08 决策与资料](docs/08-decisions-and-sources.md) | 默认假设、待确认项、官方资料和研究边界 |
| [目录说明](docs/09-repository-layout.md) | 后续工程目录及迁移说明 |
| [15 社交素材预筛爬虫](docs/15-c-social-crawler.md) | 小红书/抖音公开索引、地点/姿势/画质过滤、人物门禁与 `link_only` 审核队列 |
| [16 端侧姿势指导与外部灵感](docs/16-android-pose-guidance-and-inspiration.md) | 本地骨架/轮廓/实时动作提示、外部灵感开关与作者/原帖引用、本机私人参考 |
| [17 后端灵感代理与多人框架](docs/17-inspiration-backend-and-multiperson.md) | 后端缓存/重试/预览代理、默认外部灵感搜索、手机文件导入、多人人物外沿框架 |
| [18 B 线 0.21.0 执行记录](docs/18-b-line-0.21.0.md) | 可恢复裁剪、前摄与成片镜像语义、本机诊断、自动化结果与待补真机清单 |

## 当前设计决策

- 核心价值是现场拍摄指导；高赞是选图信号，用户是否容易复现更重要。
- 首版聚焦单人、旅行、静态人像；拍摄者和被拍者通常是情侣或朋友。
- Android 原生优先验证，iOS 原生架构预留；如果首批用户主要使用 iPhone，可在开发前调整顺序。
- 实时人体分析、剪影和相机控制在手机本地运行。云端处理参考图理解、内容检索和可选增强修图。
- 自有与授权模板、用户导入先交付；自动搜索社交平台是明确的后续能力和首期调研事项。
- 所有文档中的性能、排期和转化指标均为规划目标，不是实测结果。乌镇示例是产品脚本，不是已抓取的高赞内容。

## 项目目录

主目录：`D:\Projects\PortraitCoach`。`apps/android` 提供 Android 原型，`services/sketch-api` 提供 Seedream 手绘转换网关，`services/api` 提供可在本机联调的内测业务接口。

## 0.21 可恢复裁剪、前摄镜像与本机诊断（内测候选）

- 编辑参考图时会避开系统手势/侧滑返回热区，取消与应用操作条完整可见；有未保存裁剪或景物线时退出先确认；旋转屏幕可恢复手动草稿，AI 结果不在旋转后误恢复。
- 相机默认仍为后置，可在拍摄设置中切到可用前摄；前摄显示镜像预览，并保存同向的镜像成片。参考图的“左右翻转动作”仍是独立设置。
- 新增仅本机的最近运行诊断（姿态延迟、提示耗时、拍照保存耗时和失败计数），不保存照片/关键点、不上传；指导文案只作构图与动作建议，不做外貌评价。
- **验证：** Android **150 项**单元测试通过，`assembleDebug` 成功，`lintDebug` 无问题；Python 服务回归 125 passed、2 skipped。最终 debug 候选已在 **HONOR TNA-AN00 / Android 14** 上通过“本地导入 → 裁剪 → 强杀 → 重开恢复预览与裁剪 → 应用本地轮廓”；**vivo 真机、前摄镜像成片、完整手势矩阵与性能指标尚未验收**。详见 [18 · B 线 0.21.0 执行记录](docs/18-b-line-0.21.0.md)。

## 0.20 外部灵感后端代理、文件导入与多人框架

- “搜索参考图片”默认改为外部灵感：Android 先从行程提取短关键词并调用业务后端 `POST /v1/inspiration/search`；后端负责查询变体、有限重试、短时缓存、上次成功结果回退和签名预览代理。旧图源不再是手机主路径。
- 从手机文件导入照片后，端侧 ML Kit 提取骨架和人物外沿，私人参考不入公共库或离线包。点击“上传并生成 AI 手绘”会直接上传当前裁剪图，可能收费。
- 外部灵感和手机文件导入都复用并扩展了已有框架提取链路：`ReferenceImporter.analyze` → `PersonTracing.extractPeople(maxPeople=6)` → `FramingOverlay`；多人参考会叠加所有显著人物外沿，主人物仍做实时姿势比较（ML Kit Pose 无多人骨架 API）。
- 手机当前连接的内测服务器需要重新部署 `services/api` + `services/worker` 才启用新代理接口；未部署时新 APK 自动回退直连公开索引（同样带重试与第二查询变体）。
- 验证：Android 134 项测试通过，APK 0.20.0 / build 21 构建与 Lint 通过；Python API+worker `113 passed, 2 skipped`（worker 96 通过、API 17 通过）。真机文件选择器、多人叠加与相机效果仍待验收。详见 [17 · 后端灵感代理、手机文件导入与多人构图框架](docs/17-inspiration-backend-and-multiperson.md)。

## 0.19 端侧姿势指导与外部灵感

Android 0.19.0 / build 20 新增：

- 本地骨架/轮廓不仅做叠加，还实时比较参考与镜头的腕、肘、踝、膝位置，给出“把手抬高/放低、脚向画面某侧移”等端侧动作提示；半身参考也能指导，构图稳定后姿势接近才进入就绪状态。
- App 行程页新增“外部灵感（仅浏览）”：用户自行开启开关并搜索公开图片索引（小红书/抖音），卡片固定显示平台、作者或“见原帖”和“查看原帖”按钮。外部结果不会进入轮廓指导或离线包。
- 外部灵感可逐张“存为私人参考”：仅下载缩略图到本机缓存，经相机确认页在端侧提取骨架后保存为私人参考；来源固定为 `SOCIAL_PRIVATE`，禁用云手绘、不进入公共模板库/离线包，离开相机时删除临时缓存。
- 本地导入与社交私人参考不再默认允许云端手绘；来源/作者/原帖 URL/用途限制写入版本 5 参考 JSON，旧参考兼容读取。
- 验证：130 项 Android 单元测试通过，`assembleDebug` 成功，`lintDebug` 无问题；worker 测试 `74 passed, 2 skipped`。真机相机/ML Kit 交互仍未验证。

详见 [16 · Android 端侧姿势指导与外部灵感](docs/16-android-pose-guidance-and-inspiration.md)。

## 0.18 免登录内测

安装后直接输入行程，点击“搜索参考图片”。默认连接 https://60.205.244.91，首次搜索自动换取短期会话，无需电脑或个人内测凭据。本地导图和拍摄不依赖网络。卸载或清除应用数据后会生成新的匿名身份，之前的搜索任务无法恢复。

自动检索使用 Wikimedia Commons，服务端访问图源超时时可用“网页找灵感”手动搜索，或使用自有样图。社交平台自动检索的分工见 [需求与验收](docs/12-social-search.md)。

### 开发联调

1. 运行 `./scripts/android.ps1` 构建公网调试包，输出在 `apps/android/app/build/outputs/apk/debug/app-debug.apk`。
2. 如需本机联调，先按 [业务 API 说明](services/api/README.md) 安装依赖，运行 `./scripts/start-search-api.ps1`。在另一个窗口运行 `./scripts/android.ps1 -Tasks @('-PportraitCoachOrigin=http://127.0.0.1:8000','assembleDebug')` 并执行 `adb reverse tcp:8000 tcp:8000`。
3. 服务器需设置 `PORTRAITCOACH_GUEST_SESSIONS=1`。此开关允许任何联网客户端申请匿名会话，保留旧版内测账号。每个安装独立保存随机密钥，服务端按身份隔离任务，访客提交时全局待执行及运行中的搜索合计达到 8 个即返回 429。公网部署同时在 Nginx 限制会话创建频率。

### 2026-12-18 联调记录

Android 调试包构建成功，112 项 JVM 测试通过。Lint 无错误，提示检查搜索断点的同步写入。业务 API 与搜索模块通过 69 项离线测试，手绘网关通过 12 项测试。

另用 FastAPI TestClient、SQLite 和真实 Wikimedia 图源验证了会话、提交、任务执行、分组结果、创建参考、刷新引用及签名下载。乌镇两日返回 2 组 3 张，杭州两日返回 2 组 8 张，各成功下载一张参考图。候选数量会随图源变化。此次未连接手机，真机取图、轮廓叠加、拍照和相册回看仍待验证。

要单独复测联网链路，在 PowerShell 设置 `$env:PC_LIVE_TEST='1'` 后运行 `python -m pytest -q -s services/worker/tests/test_live_reference.py`。默认跳过联网用例。

## 开发与工作记录

- [C 的行程搜索与图源](docs/10-c-week1-search.md) 和 [人像相关性筛选](docs/11-c-week2-relevance.md)
- [C 的社交参考预筛爬虫](docs/15-c-social-crawler.md)：公开索引发现、解释性评分、可选画面人物检测；产物仅用于人工授权前筛选。

- [D 第二周业务接口接入与进度检查](docs/11-android-week2-integration.md)

- [D · Android UI 首轮交付与联调](docs/10-android-ui-handoff.md)：行程输入、模拟分组构图、轮廓确认、拍摄和相册入口。
- [Android 构建与真机验证](apps/android/README.md)
- [业务 API 启动与 C/D 联调](services/api/README.md)
- [持续工作日志](docs/WORKLOG.md)
- 使用已有 `D:\android-toolchain`：在项目根目录运行 `./scripts/android.ps1`，执行 Debug 构建与 Lint。
