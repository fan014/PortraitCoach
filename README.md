# 拍照搭子 · PortraitCoach

让不会拍照的人，也能为喜欢的人拍出满意的人像。

版本：M0 开发中 ｜ 日期：2026-09-29 ｜ 状态：Android 相机与静态轮廓验证原型。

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

## 当前设计决策

- 核心价值是现场拍摄指导；高赞是选图信号，用户是否容易复现更重要。
- 首版聚焦单人、旅行、静态人像；拍摄者和被拍者通常是情侣或朋友。
- Android 原生优先验证，iOS 原生架构预留；如果首批用户主要使用 iPhone，可在开发前调整顺序。
- 实时人体分析、剪影和相机控制在手机本地运行。云端处理参考图理解、内容检索和可选增强修图。
- 自有与授权模板、用户导入先交付；自动搜索社交平台是明确的后续能力和首期调研事项。
- 所有文档中的性能、排期和转化指标均为规划目标，不是实测结果。乌镇示例是产品脚本，不是已抓取的高赞内容。

## 项目目录

主目录：`D:\Projects\PortraitCoach`。`apps/android` 提供 Android 原型，`services/sketch-api` 提供 Seedream 手绘转换网关，`services/api` 提供可在本机联调的内测业务接口。

## 0.17 内测

默认进入真实搜图。自动检索目前由 Wikimedia Commons 提供。抖音、小红书、Instagram 和全网图片按钮会通过浏览器打开 Bing 检索，手动输入地点即可使用。三平台自动检索由 C 负责，见 [需求、接口与验收](docs/12-social-search.md)。A 的 [单机部署说明](infra/pilot/README.md) 包含 HTTPS 与默认服务地址配置。

## 联调真实行程搜索

1. 按 [业务 API 说明](services/api/README.md) 安装依赖，在仓库根目录运行 `./scripts/start-search-api.ps1`。保留窗口，记下临时内测凭据。该脚本已加载 Wikimedia 搜索模块。
2. 运行 `./scripts/android.ps1`，在 USB 调试设备安装 `apps/android/app/build/outputs/apk/debug/app-debug.apk`。用 Android SDK 的 adb 执行 `adb reverse tcp:8000 tcp:8000`。
3. 在应用顶部的“接口”填写 `http://127.0.0.1:8000` 和本次凭据，切换至真实模式。输入“杭州两日。第一天西湖断桥拍全身，第二天灵隐寺拍半身。”，选择允许下载和衍生的图片，确认轮廓后拍照，最后在相册检查成片。

### 2026-12-18 联调记录

Android 调试包构建成功，112 项 JVM 测试通过。Lint 无错误，提示检查搜索断点的同步写入。业务 API 与搜索模块通过 69 项离线测试，手绘网关通过 12 项测试。

另用 FastAPI TestClient、SQLite 和真实 Wikimedia 图源验证了会话、提交、任务执行、分组结果、创建参考、刷新引用及签名下载。乌镇两日返回 2 组 3 张，杭州两日返回 2 组 8 张，各成功下载一张参考图。候选数量会随图源变化。此次未连接手机，真机取图、轮廓叠加、拍照和相册回看仍待验证。

要单独复测联网链路，在 PowerShell 设置 `$env:PC_LIVE_TEST='1'` 后运行 `python -m pytest -q -s services/worker/tests/test_live_reference.py`。默认跳过联网用例。

## 开发与工作记录

- [C 的行程搜索与图源](docs/10-c-week1-search.md) 和 [人像相关性筛选](docs/11-c-week2-relevance.md)

- [D 第二周业务接口接入与进度检查](docs/11-android-week2-integration.md)

- [D · Android UI 首轮交付与联调](docs/10-android-ui-handoff.md)：行程输入、模拟分组构图、轮廓确认、拍摄和相册入口。
- [Android 构建与真机验证](apps/android/README.md)
- [业务 API 启动与 C/D 联调](services/api/README.md)
- [持续工作日志](docs/WORKLOG.md)
- 使用已有 `D:\android-toolchain`：在项目根目录运行 `./scripts/android.ps1`，执行 Debug 构建与 Lint。

