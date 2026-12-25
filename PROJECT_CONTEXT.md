# 拍照搭子 PortraitCoach｜新对话交接

更新于 2026-12-25（本机时间）。负责人是 A。项目按三周课程综合实验推进。本文记录一个时间点，开始工作前先核对 Git 和构建产物。

## 先读这 30 秒

用户输入旅行计划，挑选构图参考或导入照片，裁剪并提取人物轮廓，再叠加到相机预览中对照拍摄。基础拍摄和轮廓提取可在手机上完成。云端 AI 手绘是额外选项。

**当前版本为 Android 0.27.0，versionCode 32。下一步优先真机复测多图切换、手绘保存与支撑线简化效果。**

| 位置 | 交接基线 |
| --- | --- |
| [GitHub main](https://github.com/fan014/PortraitCoach/tree/main) | 本次同步前远端为 b94c34d。本地 db45a08 已合入 Commons HTML、社交图片人物筛选、相机首页和 0.21.0 草稿恢复。整合后的[代码提交 59ae20a](https://github.com/fan014/PortraitCoach/commit/59ae20a) 与本交接记录一起推送 |
| 本机 | Windows PowerShell，D:\Projects\PortraitCoach。安装包位于 releases/PortraitCoach-0.27.0-debug.apk，不随源码提交。包名、签名与 0.26.0 一致，versionCode 从 31 升至 32。后续按 0.x.0 递增，避免 0.x.1，且同步递增 versionCode |
| 线上 | 仅更新独立手绘服务。主业务后端上次记录基线为 b94c34d，本次未重新部署主后端 |

## 2026-12-25 更新记录

- **导入与筛选**。外部灵感分批加载，手机预检预览图能否提取人物轮廓，区分可用、可手动标点和检测失败。本机导入支持手动标点。私人参考保存在本机，应用后回到相机对照拍摄。
- **同帖多图**。在“编辑样图构图”左右滑动，点“选用这张”替换构图。搜索预览与原帖图片分开，切图不会上传。乌镇样例（抖音 7294785155665759500）公开页当时返回 5 张。平台未返回图集时保留搜索预览。相关代码见 PostAlbum.kt、AlbumPreview.kt。
- **编辑与保存**。底部保留操作栏，拖动裁剪框并确认后生效。修改裁剪后可点“AI 手绘”恢复上次构图。生成图自动保存到手机相册 PortraitCoach，失败可重试。应用后保存结构线及来源。相关代码见 ReferenceReview.kt、SketchGallery.kt、SketchJob.kt。
- **AI 手绘**。用户反馈第一版景物线过密。最新 [Seedream 提示词](services/sketch-api/server.py) 在同一次生图中保留人物和手持物，只用一至三笔短线标记直接接触的支撑面。无明确接触时留白，省略远景、连续栏柱和雕花。相机使用生成图提取的路径，本地自动景物线仅用于本地轮廓模式。提示词更新无需重装，旧图不会自动改变。
- **部署**。13:48 已备份为 server.py.bak-20261225-134808，更新并重启 portraitcoach-sketch。线上 server.py 的 SHA-256 为 a915b61eb8786af8636dbd4ace981f1ac059fd838dce778f4156c8504324cfe0。未带会话访问手绘接口返回预期的 401。

## 分工与入口

| 人员 | 职责 | 从哪里看 |
| --- | --- | --- |
| A（我） | 架构、数据、接口契约、会话、集成、部署、测试和交付 | [架构](docs/02-system-architecture.md)、[OpenAPI](contracts/portraitcoach.v1.openapi.yaml)、[主服务](services/api)、[手绘网关](services/sketch-api) |
| B | CameraX 拍摄、人物线条化、姿势引导、裁剪和镜像 | [0.21.0 验收记录](docs/18-b-line-0.21.0.md)、ReferenceReview.kt、MainActivity.kt |
| C | 旅行计划解析、全网图源、爬虫、相关性和人物筛选。优先抖音、小红书、Instagram | [worker](services/worker)、[社交检索](docs/15-c-social-crawler.md) |
| D | Android 前端 UI、首页、相机交互与状态提示 | [Android 源码](apps/android/app/src/main/java/com/portraitcoach/app)、CoachFlow.kt |

全网搜索是需求目标，各平台可用性要分别验证。区分搜索入口、候选链接、可下载图片和内置练习模板。图源接入和搜索 API 由 C 负责，A 负责契约与联调。

## 新对话第一步

在仓库根目录执行以下只读检查。Git 跟踪分支可能落后，联网时用最后一行核对远端。

```powershell
git status -sb
git log -4 --oneline --decorate
git diff --name-only --diff-filter=U
git stash list
Get-ChildItem releases -Filter *.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 3 Name,LastWriteTime
git ls-remote origin refs/heads/main
```

1. 之前的合并冲突已经解决。保留已有 stash 备份，避免重复应用。artifacts 下的历史产物和 sites/portraitcoach-intro 独立仓库未纳入本次同步。
2. 真机复测本机导入、滑动换图、底部按钮、拖动裁剪、强杀恢复、相册保存失败重试、应用私人参考、前摄镜像和搜索预检。
3. 待验收新提示词效果。重点对照倚栏、坐桥、平地站立三种姿势，检查支撑线位置与背景留白。0.27.0 仍有“主要景物”的旧提示文案，下次发版可改成“直接接触的支撑面”。

## 本地开发与测试

- Android 使用 Kotlin、Compose、CameraX、ML Kit。包名 `com.portraitcoach.app`，minSdk 29，compileSdk / targetSdk 35。JDK 17、Gradle 8.11.1、Android SDK 35，本机工具链 `D:\android-toolchain`。构建脚本优先检测仓库下的 `.local-toolchain`。
- Gradle 属性 `portraitCoachOrigin` 控制 `BuildConfig.API_ORIGIN`。默认公网 HTTPS，手机无需连接电脑或手填内测凭据。本机联调可用 `http://127.0.0.1:8000`，真机访问电脑回环地址需先做 ADB 端口反转。
- Python 主服务本地启动脚本为 `./scripts/start-business-api.ps1`，默认端口 8000。图源配置见 [部署示例](infra/pilot/README.md)。本机测试配置与 ECS 分开管理。

```powershell
# 确认工作区无冲突后执行。默认依次构建 Debug、跑 Android 单测和 Lint
./scripts/android.ps1
# APK 输出在 apps/android/app/build/outputs/apk/debug/app-debug.apk

# 模拟手绘网关测试，不调用真实模型
Push-Location services/sketch-api
try { python -m pytest -q --tb=short } finally { Pop-Location }
```

**验证范围**。0.27.0 的 assembleDebug 成功，Android 单测 188 项通过，Lint 无问题。最新手绘服务模拟测试 14 项通过。已验证签名与版本号，未连接真机，未调用收费模型验证最新提示词。

## 服务器与接口

阿里云北京 ECS，Ubuntu 22.04，2 核 2 GiB，公网峰值 2 Mbps。无域名，默认入口 `https://60.205.244.91`。Nginx 转发到两套 systemd 服务。仓库的 Docker Compose 是部署参考，现有 ECS 用 systemd 管理本项目。

| 项目 | 业务 API | AI 手绘 |
| --- | --- | --- |
| 服务 | portraitcoach.service | portraitcoach-sketch.service |
| 回环端口 | 127.0.0.1:18080 | 127.0.0.1:8787 |
| 代码 | /opt/portraitcoach/services | /opt/portraitcoach/sketch |
| 工作目录 | /var/lib/portraitcoach | /var/lib/portraitcoach-sketch |
| 受限配置 | /etc/portraitcoach/pilot.env | /etc/portraitcoach/sketch.env |

- 安装身份通过 `POST /v1/sessions` 换取短期 Bearer 会话。使用 `GET /v1/providers/capabilities` 查看能力，`/v1/search-jobs` 和 `/v1/search-jobs/{id}/results` 提交与查询任务，`/v1/inspiration/search` 用于灵感搜索。
- `POST /v1/sketch` 由独立网关校验会话并调用火山方舟 Seedream 5.0 Flash。全服 `SKETCH_DAILY_LIMIT=10`，并发 1。**限额不保证免费。用户仅授权免费测试，勿触发可能收费的真实生成。** 密钥 `ARK_API_KEY` 已在服务器受限配置中，勿复制密钥、令牌、私钥或完整环境文件到聊天、APK 或 Git。
- 私人参考默认在本机处理，不进入公共模板库或离线包。0.27.0 移除了二次确认弹窗。点击上传生成或重新生成按钮直接发送当前裁剪图，可能产生费用。换图、裁剪和恢复草稿不会自动上传。

只读检查命令（需本机已有 SSH 授权）：

```powershell
ssh root@60.205.244.91 'systemctl is-active nginx portraitcoach portraitcoach-sketch'
ssh root@60.205.244.91 'curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1:18080/openapi.json'
curl.exe -sS -o NUL -w "%{http_code}" https://60.205.244.91/v1/providers/capabilities
```

此前在 ECS 上检查到三项服务 active、内部 OpenAPI 200、HTTPS 未携带会话返回 401（符合预期）。这只验证服务和鉴权入口，未验证外部手机网络、搜索结果或生图效果。

## 直接复制给新对话

> 我是拍照搭子项目 A，负责架构、数据、集成与部署。请先阅读根目录 PROJECT_CONTEXT.md，检查当前 Git、stash、未跟踪文件和最新 APK，再概括与记录的差异。以 0.27.0 和最新支撑线提示词为基线，保留草稿恢复和相册自动保存。只做免费测试，不输出密钥。本次任务是____。

每次整合、打包或部署后，更新开头的日期、远端与本地提交、APK、线上版本、测试范围和剩余问题。详细开发历史记入 [WORKLOG](docs/WORKLOG.md)。
