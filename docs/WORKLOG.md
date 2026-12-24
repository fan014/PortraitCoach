# 工作日志

## 2026-12-11 · B 环境基线与首次构建（第一周 D1）

- 本轮只做环境与基线复测，未修改任何 Android 源码，未做真机验收。以下数字均为本机实测，不是跨机型保证。
- 依据开题报告与 [三周开发计划](06-delivery-plan.md) 第 1 周 B 项（"复测已有相机与相册"）重新建立可复现工具链。
- 工具链根目录 `D:\android-toolchain`，布局与 `scripts/android.ps1` 一致：
  - `jdk-17` → 目录联接指向本机 `C:\Program Files\Zulu\zulu-17`（OpenJDK 17.0.18 LTS）。
  - `gradle-8.11.1`：官方分发包解包，非 Wrapper。
  - `sdk`：cmdline-tools latest、`platforms;android-35`、`build-tools;35.0.0`、`platform-tools` 37.0.3（adb 1.0.41）。
  - AGP 8.7.3 首次构建时自动补装 `build-tools;34.0.0`，与历史日志一致。
- 用户级环境变量已设置：`JAVA_HOME`、`ANDROID_HOME`、`ANDROID_SDK_ROOT`，PATH 追加 platform-tools、cmdline-tools、Gradle 8.11.1。构建脚本仍在进程内覆盖这些值，不依赖全局设置。
- **路径约束（新增已知问题）**：项目位于非 ASCII 路径（`F:\学习资料\智能软件工程 portraitCoach`）时 AGP 直接失败：`Your project path contains non-ASCII characters`。改为按 [工程目录说明](09-repository-layout.md) 约定的 `D:\Projects\PortraitCoach` 后构建正常。`android.overridePathCheck=true` 未启用，避免掩盖后续 aapt2/NDK 路径问题。
- 基线命令：在项目根目录运行 `./scripts/android.ps1`（默认 `assembleDebug` + `testDebugUnitTest` + `lintDebug`）。
- 基线结果：`BUILD SUCCESSFUL in 2m 44s`，53 个任务；Debug 单元测试 **57 项全部通过**（8 个测试类，0 失败 0 跳过）；Lint 报告 **0 个问题**；`app-debug.apk` 108.9 MB（Debug，含端侧 ML Kit 模型）。
- 与开题报告引用的"63 项单元测试"存在 6 项差异。本次以实测 57 项为准，未据此判断历史记录有误，待 A 核对计数口径（是否含 sketch-api 的 8 项模拟测试或已移除的用例）。
- `adb devices` 返回空列表：本轮无连接设备，**未执行安装、权限、旋转、切后台、拍照与相册的真机验收**。构建成功不能替代真机验收。
- 未做：前置相机（未实现）、Seedream 云手绘（无可用方舟凭据）、跨机型坐标与保存裁剪对照。
- 下一批：真机 8 项复测记录；抽取 `CaptureController` / `CaptureUiState`；`OutlineTemplate` 与契约对齐。

## 2026-12-11 · B 第一周 D3–D4：拍摄状态机与轮廓模板契约

- 本轮只动 B 自己的模块：新增 `capture/`、`reference/` 两个包与对应单测；**未改界面、未接线 CameraX、未新增权限**。真机回归留到接线之后。
- D3 · 拍摄状态机（`apps/android/app/src/main/java/com/portraitcoach/app/capture/`）：
  - `CaptureUiState.kt`（107 行）：纯 Kotlin reducer，字段与 [接口说明](05-data-and-api.md) §6 约定一致——`previewReady / cameraReady / focusMetering / zoomMin / zoomMax / zoomRatio / cue / countdown / countdownEnabled / saving / savedUri / error`，另派生 `shutterEnabled / shutterLabel / cameraHint`。
  - `CaptureController.kt`（58 行）：沿用 `attach / detach / setReference / capture` 命名，`capture()` 返回 `CaptureCommand{STARTED, BUSY, NOT_READY}`，让界面能区分"已启动 / 忙 / 相机未就绪"。
  - 把真机 D2 发现的"相机启动期间快门置灰且没有说明"变成可测规则：`shutterLabel` 在未就绪时返回「启动中」，`cameraHint` 返回「相机正在启动，暂不能拍摄」。
  - 17 项单测覆盖：未就绪不拍照、保存期间重复快门被忽略、倒计时取消不触发快门、切后台取消倒计时、保存成功/失败、失败可重试、`detach` 保留用户偏好、倍率夹紧。
  - **未接线原因**：接线要改 `MainActivity`，会与 D 的页面工作重叠；按 [三周开发计划](06-delivery-plan.md) §接口交接，先由 D 确认字段清单再合并。
- D4 · 轮廓模板契约（`apps/android/app/src/main/java/com/portraitcoach/app/reference/OutlineTemplate.kt`）：
  - 与 `contracts/portraitcoach.v1.openapi.yaml` 的 `OutlineTemplate` 一一对应：`schema_version=1`、`coordinate_space=upright_crop_normalized`、`reference_id`、`source_width/height`、`method=local_outline|cloud_sketch`、`person_lines[{points,closed,detail}]`。
  - `parse()` 对未知版本、错误坐标空间、未知 `method`、越界坐标、截断 JSON 一律返回 `null`，不向调用方抛异常。
  - `from(reference, id, width, height)` 生成交接态并**剔除 `detail` 线**：`detail` 是本地编辑辅助（衣服内部强边缘），不属于契约字段。
  - 与本地 `reference-pose.json`（v1–v4）**并存不覆盖**：后者是编辑态（含 scenery 与 detail），前者是对外交接态。
  - 11 项单测：契约字段、坐标样例、往返一致、越界与非法输入拒绝、`from()` 过滤 detail。
  - `ReferenceGeometryTest`（9 项）补齐几何不变量：整幅裁剪不动、裁剪重映射与像素比例更新、`fit()` 不拉伸（竖/方两种视口）、镜像幂等且交换左右语义、线段跨裁剪边被裁切而非丢弃、整段越界被移除、景物线越界整体丢弃。
- 依赖变更：`testImplementation("org.json:json:20231013")`。Android 的 `org.json` 在单元测试里是 stub（调用即抛），加真实实现后 JSON 往返才可测；仅测试作用域，不影响 APK。
- 已知边界：EXIF 方向仍由 `ImageDecoder` 自动纠正，代码中没有显式的方向变换，因此**没有"EXIF 四方向"单测**；真机 D2 的成片方向正确只代表 vivo V2609A 一台机型。这一条仍是 B1 的缺口，不能写成已完成。
- 验证：`./scripts/android.ps1` 通过；单元测试 **94 项全部通过**（基线 57 + 新增 37），Lint **0 问题**，`app-debug.apk` 108.9 MB。本轮无界面改动，因此未做真机回归。
- 提交：`b31bb78`（状态机 + 契约）、`d2fa957`（更正快门缺陷描述）、`4a51822`（轮廓模板、`ReferenceProvider`、20 项单测），分支 `feat/b-capture-controller`。
- 文档同步：[接口说明](05-data-and-api.md) §3 补 Android 侧的 `OutlineTemplate` 与本地编辑态并存的说明，§6 把 `CaptureController` / `ReferenceProvider` 两行从"拟抽取、新增交接"改为当前实现状态，避免下一位读者把未接线当成已完成。
- 下一步：D 确认字段后接 `CameraCaptureController` 并做真机回归；补样图导入成功路径；横屏缺陷交 D 处理。


## 2026-12-11 · B 真机复测（第一周 D2，vivo V2609A / Android 17）

- 设备：vivo V2609A（产品名 PD2609），Android 17（SDK 37），1260×2750，density 560，arm64-v8a，序列号 `10AG9218UL001ZD`。结论仅代表该机型与系统，不是跨机型保证。
- 设备为多用户（0 机主 / 666 XSpace / 999 应用分身）。`adb install` 与 `pm list packages` 必须显式 `--user 0`，否则报 `Shell does not have permission to access user 666`。首次 USB 安装被静默拒绝并使 adb 掉线，重新插拔后成功；判断与 vivo「USB调试（安全设置）」或锁屏策略有关，未在代码侧定位。
- 通过项（截图与日志存放在仓库外 `D:\android-toolchain\_device-evidence\`，不提交）：
  - 安装、启动无崩溃；后置预览正常。
  - 端侧姿态检测与构图提示生效：画面出现人物时给出单条提示，例如「让人物在画面中大一些，可适当变焦」「把人物放到画面更下方」，与 0.15.0 行为一致。
  - 快门保存到 MediaStore `Pictures/PortraitCoach/PortraitCoach_<uuid>.jpg`，实测 3072×3800、4.39 MB，方向正确。
  - **成片不含辅助线**：拉回原图逐像素查看无虚线轮廓，符合开题 8.1「辅助线不写入成片」。
  - **预览有效区 1148×1420（比例 0.8085）与成片 3072×3800（0.8084）一致**：UseCaseGroup + ViewPort 与 FILL_CENTER 在该机型上未出现裁剪错位，属 T02 的正向证据，仅此一台。
  - 应用内相册可打开、显示成片，含「全部 / 收藏」筛选与「本应用拍摄 · 原图保留在设备上」。
  - 点按对焦可用，界面回显「对焦完成，可以拍摄」。
  - 切后台再回前台：预览与检测均恢复。
  - 样图导入的**失败分支正确**：选到不适合的图后提示「请选单人样图，确保头、双肩和腰部清楚可见」，且未覆盖原模板。
- 未通过或待修：
  - **横屏不可用**：切到横屏后预览区高度被压为 0，界面只剩缩放条、提示卡和三个按钮，无法取景或对齐。布局归属 D；B 需在同一改动里复核旋转后轮廓坐标。
  - **相机重绑窗口内快门置灰且没有说明**：16:17:48–16:18:02 期间 `dumpsys media.camera` 记录 6 次 CONNECT/DISCONNECT；该窗口 `capture == null`，快门按钮被 `enabled = capture != null` 置灰（`MainActivity.kt:368`），点击无效，但底部文案仍是「点按画面对焦 · 原图不含辅助框」，用户看不出是相机正在启动。`takePhoto()` 另有一层 `capture ?: return` 兜底，同样没有提示。修正方向：按钮文案改为「启动中」并给一句说明，已在 `CaptureUiState` 中以 `shutterEnabled` / `shutterLabel` / `cameraHint` 三个派生字段实现，等待接线。
  - 拍摄设置对话框内容超出屏幕，需滚动才能看到「导入拍照样图」，高密度屏首屏不可见。
- 未完成：样图导入的**成功路径**尚未在真机验证。Photo Picker 只展示 MediaStore 已索引的媒体，`adb push` 到 `Pictures/` 的文件不会被索引；`MEDIA_SCANNER_SCAN_FILE` 广播与 `content insert` 在 Android 17 上均无效，需人工在设备上选择一张真实人像。
- 本轮未验证：前置相机（未实现）、变焦后的轮廓跟随精度、跨机型对比、云端 Seedream（无可用凭据）。

## 2026-09-30 · 续接：样图导入 0.11.0

- 续接上轮未交付工作：上轮已实现导入解析与几何测试，尚未生成独立发布文件、补齐日志。本轮核对代码并修复确认弹窗内保存错误提示，继续最终构建验证。
- 相册保持原状。拍摄页模板菜单及设置加入导入入口，使用系统 Photo Picker 仅访问用户选中的图片。
- ReferenceImporter 在后台以最长边 1280 解码，ML Kit SINGLE_IMAGE_MODE 提取可信全身关键点；预览原图与动作轮廓，用户确认后才替换参考。低置信度/缺关节/人物太小等失败不覆盖原模板。
- ImportedReference 保存归一化姿态及原图比例；等比例适配取景区域，避免把动作拉伸。参考轮廓和人物构图目标随样图变化，支持人物左右语义镜像。未实现复杂动作自动匹配、多人主体选择或精确分割。
- 私有 AtomicFile 仅保存最近一个已确认姿态 JSON，不保留原始样图副本，不上传。已有模板可随时切回；重启后“我的样图”可重新选择。保存异常在确认弹窗中显示并允许重试。
- 新增 7 项规则测试：自定义弯臂、比例保持、镜像语义、缺关节/无效坐标拒绝、返回内置模板及同尺寸不移动，累计 41 项。真机模型准确度与选择器流程仍待测试。
- 本轮交付目标为 0.11.0 / build 11；最终构建结果与版本校验见后续记录。
- 最终验证：Debug 构建成功，41 项测试全部通过，Lint `No issues found.`；aapt 确认 versionName 0.11.0 / versionCode 11。已生成 `releases/PortraitCoach-0.11.0-build11.apk`，与构建产物 SHA-256 一致：`14B29915D36AAF73DBC54F5F0D25FD7918C7F9DCF8672C71B44D124FBFF3BC6E`。尚未进行真机样图导入验收。

按工作批次追加，区分实际完成、验证结果与待办；不记录私人照片、令牌或凭据。

## 2026-09-29 · M0 启动

- 阅读现有产品、架构、算法、接口与研发计划。仓库只有文档及占位目录，已有文件均为未跟踪状态，保留原内容。
- 初次 PATH 探测未发现 Android 工具；用户指出 `D:\android-toolchain` 后找到可复用环境，纠正“本机缺少工具”的初步判断。
- 确认 JDK 17.0.20.1、Gradle 8.11.1、SDK platform 35、Build Tools 34/35、platform-tools；缓存含 AGP 8.7.3、Kotlin 2.0.21、Compose BOM 2024.10.01。
- 开始 T01/T02：建立 Kotlin + Compose + CameraX 工程，目标为权限处理、后置预览、静态通用轮廓、手动拍摄保存。通用轮廓仅用于技术验证，不代表授权摄影模板或人体检测结果。
- 增加项目构建脚本，显式指定工具目录，环境变量仅影响当前进程。默认 Android 10+，作为 M0 暂定范围。
- 验证与后续结果见下方追加记录。

### 本批交付与验证

- 已实现 Compose 页面、CameraX 后置预览、权限申请、相机初始化重试、静态轮廓开关和 MediaStore 原图保存；文件名使用 UUID，拍摄期间禁止重复触发。
- 增加启动图标与备份配置；应用未声明网络权限，不含云处理。
- 使用 `scripts/android.ps1` 执行 `assembleDebug` 和 `lintDebug`，构建成功，生成 `apps/android/app/build/outputs/apk/debug/app-debug.apk`。
- Lint 无错误；最后可读报告保留 1 项 Android 旧版本备份配置警告。已补上 `fullBackupContent=false` 并重新构建通过，但报告任务被判定为 UP-TO-DATE，未宣称警告已清零。
- 构建曾遇到沙箱不能加载 Gradle native DLL，使用获准的现有用户缓存执行成功。首次构建还提示 SDK XML 工具版本差异及原生库未剥离符号，未阻断 Debug 构建。
- ADB 正常启动，设备列表为空，没有进行安装、实拍或性能验收。
- 下一批：统一预览有效区域与轮廓坐标，加入坐标单元测试；接入姿态推理与指导状态机；连接真机验证权限、旋转、后台恢复和原图保存。M0 尚未完成。

## 2026-09-29 · 第二批：构图练习 0.2.0

- 用户反馈首版“基础功能没有问题”，授权继续。该反馈不等同于完成全部设备、异常及性能测试矩阵。
- 增加三种内置练习模板、归一化构图锚点、左右翻转与同步方向话术；全部使用代码通用骨架，不引入外部摄影素材或授权声明。
- 增加构图、动作、拍摄三步手动指导，切换模板和翻转时重置进度；保持所有阶段可手动拍照。未接入自动姿态识别，界面明确说明。
- 按 CameraX 官方配置指南将 Preview/ImageCapture 放入共用 ViewPort 的 UseCaseGroup，使用 FILL_CENTER，并响应预览布局尺寸变化重新绑定。需真机对照确认保存裁剪。
- 从系统设置返回时刷新权限；保存模板和步骤以跨 Activity 重建恢复。版本号更新为 0.2.0（versionCode 2）。
- 默认构建脚本加入单元测试。`assembleDebug`、`testDebugUnitTest`、`lintDebug` 全部成功：7 项测试通过，0 失败，Lint 输出 `No issues found.`，上一批备份配置警告已消失。
- 输出同路径 Debug APK；本批没有安装到设备或操作用户相册。
- 下一步：端侧姿态分析、检测坐标映射、低置信度降级与自动提示调度；补齐横屏和窄屏布局真机验证。当前仅完成 M0 的部分基础，不宣称完整自动拍摄教练已实现。

## 2026-09-29 · 第三批：端侧构图检测 0.3.0

- 接入 ML Kit Pose Detection 18.0.0-beta5 内置模型，STREAM_MODE。本批先以该 SDK 验证端侧链路，替代原计划中的 MediaPipe 候选；未自训模型。
- 新增 PoseAnalyzer：分析目标 640×480、latest-only、至少 100ms 调用间隔、单个在途推理；任务完成释放图像，关闭功能和页面销毁时关闭检测器，忽略已销毁页面回调。
- 以鼻、双肩、双髋和双踝估计主体范围；先还原旋转，再用 CameraX 变换映射到预览。关键点以黄色点显示，便于真机检查。
- 新增 AutoGuidance：位置和占画面高度纠偏，连续 800ms 稳定确认；低于 0.6 置信度、无人、超过 500ms 的结果、异常或大幅位置变化时撤回稳定状态；加入方向持续时间、2 秒冷却及容差迟滞。
- 自动辅助默认开启，可关闭回到手动步骤。构图稳定仅输出动作话术，不判断动作准确度，不自动拍照，不限制手动快门。
- 检查合并 Manifest 发现 ML Kit 依赖带入 INTERNET，已使用合并规则移除；模型随 APK 打包。保留必要依赖组件，不宣称消除了 SDK 全部内部遥测代码。
- 首次 Lint 指出 CameraX 实验变换 API 缺少 opt-in，已局部声明。新增冷却测试最初误触位置跳变阈值，调整样本以分别验证冷却与跳变场景，未放宽生产阈值。
- `assembleDebug`、`testDebugUnitTest`、`lintDebug` 全部成功：累计 17 项规则测试通过。未进行本版真机检测、断网启动、发热或准确率测试。
- 已知边界：仅单人全身构图，头脚范围是关键点边距估计；多人时可能切换最显著人物，尚无可靠身份锁定；SDK 为 beta，变换 API 为 experimental。完整动作匹配、横屏布局和设备性能仍待后续验证。

## 2026-09-29 · 第四批：透明虚线人体框与点按对焦 0.4.0

- 用户反馈检测成功，要求改为虚线框、至少露出脸部，并继续开发。
- 移除实心头部、粗骨架与黄色关键点，抽出 FramingOverlay：浅色虚线为目标构图，橙色虚线为检测范围，稳定后变绿，矩形内部完全透明。辅助图形不写入照片。
- 检测框两侧增加少量显示留白，不改变构图规则；低置信度、无效坐标、错误、未来时间戳或过期结果不绘制。100ms 刷新时钟用于在没有新结果时及时撤去旧框。
- 继续 T01 相机辅助：点按预览执行对焦和测光，检查设备支持，提供对焦反馈，3 秒自动取消；最新请求标识和相机实例校验避免旧结果覆盖新提示。保留手动快门。
- 版本更新 0.4.0（versionCode 4）。构建、单元测试与 Lint 成功；累计 21 项测试通过，新增覆盖显示框过期、无效输入及显示留白不影响规则。实际脸部可见性、点按对焦与测光效果尚待用户真机验证。
- 后续继续完善动作匹配、布局适配与设备性能验证；当前检测框仍是关键点估计范围，不代表像素级人体分割。

## 2026-09-29 · 第五批：变焦控制 0.5.0

- 按用户要求增加相机变焦，准备与人体框、点按对焦一并测试。
- 独立 ZoomControls 读取 CameraX ZoomState，滑杆覆盖实际最小/最大倍率；倍率文字跟随设备状态，快捷按钮只展示支持的 0.5×/1×/2×/3×/5×。
- 使用 setZoomRatio 实际控制相机，限制越界倍率，忽略过期请求回调并显示失败提示；移除旧相机状态观察器。拍照保存时禁用变焦。
- 调整倍率后清除旧检测并重启构图稳定计时，撤去旧点按标记。相机重新绑定使用默认倍率，暂未实现跨绑定倍率恢复或物理镜头选择。
- 版本更新为 0.5.0（versionCode 5）。运行 Debug 构建、现有 21 项单元测试和 Lint；真机倍率范围、平滑度、变焦取景及与点按对焦配合等待本轮用户测试。

## 2026-09-29 · 第六批：动作外轮廓 0.6.0

- 用户纠正：需要人物动作轮廓的虚线，不是矩形人体框。本批取消人体矩形，参考与检测均改为虚线人形。
- 扩展姿态数据，保留命名肩、肘、腕、髋、膝、踝及头部关键点；低置信度、非有限或画外关节不参与轮廓。
- 使用躯干多边形、圆角肢体和头部椭圆的路径并集合成外轮廓，仅画虚线边缘，内部无填充；不会画粗骨架或实心头部。实际脸部内部区域裁掉参考线和交叠肢体线，尽量保持五官清楚。
- 保留通用参考站姿及检测动作两层，支持左右语义同步镜像。实际轮廓是关键点近似，并非衣服/头发的精细分割；遮挡肢体不会臆补完整轮廓。
- 继续动作指导：居中站姿构图稳定后检查双臂相对高低，提示垂下或显示位置合适；缺关节、躯干过度缩短时降级。其余模板保持静态话术；绿色仍仅代表构图稳定。
- 版本 0.6.0（versionCode 6），Debug 构建通过，累计 27 项测试通过，Lint `No issues found.`。新增覆盖语义镜像、缺失手腕、抬手、自然垂手与不便判断角度。
- 本批没有真机视觉截图验证；需实测动作轮廓、脸部留空、抬手/屈肘/弯腿及变焦后跟随。点按对焦和变焦功能保留。

## 2026-09-29 · 第七批：界面与稳定性修复 0.7.0

- 根据用户截图及反馈修复界面拥挤、预览越界风险、轮廓闪烁和变焦滑杆剧烈抖动。
- UI 改为深绿灰配色、紧凑标题、顶部模板菜单、圆角裁剪取景区、指导卡片、居中圆形快门；翻转/自动辅助/重启相机收进设置，界面显示版本号。
- ZoomControls 将拖动值与异步 ZoomState 分离，固定倍率标签宽度；80ms 合并请求，忽略旧完成回调，松手后等待匹配的倍率反馈，避免旧倍率拉回滑块。构图重置仅在手势开始/结束，不再随每次细小变化清空轮廓。
- DisplayPoseFilter 只用于显示，按关节平滑；缺脚不再以全身最低置信度隐藏整个可见躯干。短暂丢失最多保留 700ms，300ms 后淡出；位置大跳变与错误清空。自动指导仍使用原始检测和 500ms 过期规则，不把保留轮廓当成稳定依据。
- Debug 构建成功，34 项测试通过，Lint 无问题。新增显示丢失淡出、部分身体、坐标平滑、清空及变焦回传回归测试。首次 Lint 检出缩进问题并已修复。
- ADB 设备列表为空，未找到现成模拟器可用于本轮 UI 截图；未声称真机识别率或拖动手感已验证。需复测原截图机型的预览边界、拖动、遮挡和长时间使用。
- aapt 确认 versionName 0.7.0 / versionCode 7，交付 `releases/PortraitCoach-0.7.0-build7.apk`。SHA-256：`830DDA0017AC12BF0B931328C1EA1DA963987157EADA09A5CBC87A0FAB1D43BC`。

## 2026-09-29 · 第八批：倒计时与拍后回看 0.8.0

- 用户授权继续更新。补充拍摄闭环：最近照片本地预览、系统相册打开和三秒倒计时。
- 拍照成功记录本次照片 URI，通过后台线程读取最大 1024×1024 系统缩略图；不申请整个相册读取权限，不覆盖原图。照片被移动或删除、无可用相册应用时提示错误。
- 最近照片入口置于快门左侧；轮廓开关移入拍摄设置。最近 URI 支持 Activity 状态恢复，尚未提供历史照片库或持久会话索引。
- 设置中可打开三秒倒计时，取景区显示数字；再次快门、返回键、切后台、相机重绑时取消。倒计时期间锁定变焦和设置，保留取消按钮；拍摄函数检查生命周期及重复保存，捕获同步拍摄异常。
- 版本 0.8.0 / build 8；Debug 构建、已有 34 项规则回归测试及 Lint 通过。新增倒计时和相册交互尚未通过设备测试，不能用规则测试替代。
- 交付 `releases/PortraitCoach-0.8.0-build8.apk`，以 aapt 核对版本。待真机检查三秒拍摄、取消/后台恢复、相册打开与被删除照片的错误恢复。

## 2026-09-29 · 第九批：内置相册 0.9.0

- 用户明确要求相册直接集成 App，为后续图片修改做准备。移除 PhotoReview 与 ACTION_VIEW 外部相册入口。
- 新增应用内相册页面：自适应网格、全部/收藏筛选、大图详情、1–4 倍双指缩放和平移、还原、日期/尺寸及收藏操作；加载、空状态与不可读照片有提示。
- 新增 SQLite 照片目录 PhotoLibrary，记录稳定 ID、original_uri、元数据、收藏和可用性；使用事务更新索引，不以 REPLACE 覆盖收藏。原图仍在 MediaStore，刷新扫描既有 PortraitCoach 目录，实现覆盖升级兼容。
- 后台读取/解码，图片解码并发限制为 3，大图最长边限制 2048；数据库访问离开主线程。相册与相机分页面，进入相册卸载相机用例，返回保留可保存的界面状态。
- 为后续编辑建立原图关联基础，未实现编辑配方、衍生版本、删除或其他目录导入；不增加全相册读取权限。卸载重装的旧媒体可能需额外授权，本轮不承诺恢复。
- 查询权限依据 Android 官方 scoped MediaStore 文档：https://developer.android.com/training/data-storage/shared/media 。
- 首次构建发现旧 PhotoReview 调用残留，移除后 Debug 构建、已有 34 项规则回归测试及 Lint 通过。没有设备数据库/相册 UI 集成测试，不将回归测试视为新功能真机验收。
- aapt 确认 0.9.0 / build 9，交付 `releases/PortraitCoach-0.9.0-build9.apk`。下一步可在此照片 ID 上实现独立编辑配方与另存新版本。

## 2026-09-29 · 第十批：相册平滑切换 0.10.0

- 用户要求大图左右平滑切换并继续开发。新增 PhotoPager，用 HorizontalPager 实现吸附翻页及相邻页预加载，按稳定照片 ID 标识页面。
- 原始比例的单指拖动交给 Pager；双指或放大后的手势用于缩放和平移，双击 1×/2× 切换，提供还原按钮。切页重置缩放，支持首尾边界。
- 显示当前序号/总数，日期、尺寸、收藏均对应当前页；进入详情时固定浏览集合，收藏内取消收藏不会立即移除当前页，避免突然跳转。
- 新增用户触发的系统分享选择器，分享原图 URI 并授予临时读取权限。开发过程中未分享任何用户照片。
- Debug 构建、现有 34 项规则回归测试及 Lint 通过。新增 Pager 与多指交互尚未真机验证，构建成功不代表手感已验收。
- aapt 核对 0.10.0 / build 10，交付 `releases/PortraitCoach-0.10.0-build10.apk`。编辑配方/另存版本仍为后续开发项。

### 下载版本排查

- 用户反馈下载后仍为 0.3.0。用 SDK aapt 直接读取当前 APK：包名 com.portraitcoach.app、versionCode 6、versionName 0.6.0；构建元数据一致。尚不能确认用户端旧文件来源。
- 此前各版本复用 app-debug.apk 同名链接，存在下载缓存或选错旧文件的可能。新增独立交付文件 `releases/PortraitCoach-0.6.0-build6.apk`，避免同名混淆。
- 源 APK 与交付 APK SHA-256 一致：`2CACCFC1AD3CBA1D951DABEED2D675A655BC0424B4A693D87934CACF4DE95152`。后续交付使用包含版本号的文件名；APK 不纳入 Git。

## 2026-09-30 · 第十二批：插画轮廓、样图裁剪与场景参照 0.12.0

- 根据用户三张参考图，将目标轮廓改为纸白外沿、深色细描边和低透明填充，脸部留空；实时检测改为连续细线，保留原有平滑与失踪淡出。
- 导入确认改为全屏构图编辑：上下/左右范围裁剪，去掉截图界面后重新计算人物坐标与照片比例。图片预览、人物轮廓和场景使用同一等比例适配坐标，避免截图留白造成的人物缩小。修改裁剪会清除已有景物标记。
- 可在样图上依次点选桥栏、屋顶等边缘，保存最多 12 条、每条最多 80 点的折线，支持撤销点/线；前景暖色、背景蓝色。相机同步显示，左右翻转作用于人物和景物。场景为手动标注，未实现自动建筑语义分割或实景匹配。
- 放宽为头、双肩、双髋可信可见；缺少脚部的样图可保存，不补造缺失关节。半身样图用手动对齐提示，关闭全身构图达标判断。
- 倍率建议按已标记的场景层次给出：环境参考优先 1×，纯人物参考 2×，裁到当前相机允许范围。明确说明不是实测景深，不输出虚构的距离、光圈或等效焦距，也不自动切镜头。
- 本地参考 JSON 升为版本 2，保存已裁剪的几何与场景线，兼容版本 1。原图不上传、不另存；相册未修改。
- 新增截图裁剪还原/场景坐标、主体裁剪拒绝、坐姿缺脚、倍率能力约束测试；旧缺膝必须拒绝的测试调整为缺肩必须拒绝，匹配新的部分身体支持。
- 首轮构建成功但测试仍包含旧缺膝断言而失败；更新测试后重新执行完整构建、测试与 Lint。交付验证结果另记。
- 仍需真机验证线条视觉、裁剪滑块、场景点选与滚动冲突、坐姿检测准确度、重启恢复与横竖比例。不宣称像素级服装/头发轮廓或单图真实景深估计。
- 最终验证：Debug 构建成功，45 项单元测试通过，Lint `No issues found.`。aapt 确认 versionName 0.12.0 / versionCode 12；独立交付 `releases/PortraitCoach-0.12.0-build12.apk`，与构建产物 SHA-256 一致：`8212B1CBC31E0827FACADB97A606F2DD638ACEEA49EDCD34F00552B947141105`。本轮未执行真机 UI 验收；ADB 查询因运行环境目录权限失败，未据此判断是否连接设备。

## 2026-09-30 · 第十三批：人物真实外沿与线条外观 0.13.0

- 用户澄清目标为贴合人物、衣服的细虚线，否定上一版粗描边的骨架人形。默认恢复黑色细虚线，取消人物填充与粗白边；导入模式不再叠加骨架拼接的实时人形。
- 接入官方 bundled ML Kit segmentation-selfie 16.0.0-beta6，单图/raw mask 模式，图片仍本地处理。依赖和 API 依据：https://developers.google.com/ml-kit/vision/selfie-segmentation/android 。
- 新增 PersonTracing：按肩髋支持选择掩膜连通区域，提取闭合像素边界、轻度平滑，保留宽松衣物与腿间空隙；过滤无姿态支持的区域。人物内部强对比边缘作为可选细节，最多 36 条；不是语义服饰识别，可能含纹理和阴影。
- 新增 PersonLine 归一化路径、裁剪分段和等比例映射；越出裁剪区的线在边界截断，不连起两个本来不相连的片段。相机绘制时和人物、场景一起镜像。JSON 版本 3 保存路径并兼容旧版。
- OutlineAppearance/OutlineControls 提供虚线/实线/点线、黑白、0–100% 不透明度、0.5–4 粗细、衣服细节开关；拍摄设置与导入预览共用，SharedPreferences 保留选择。脸部不填充，细节线避开参考/检测脸部区域。
- 编辑页新增“人物 · 衣服细节”手动补线；此类线不会被倍率规则误认为前景/背景。分割失败明示回退；旧样图需重新导入以补齐真实外沿。
- 本轮未调用图像生成或上传用户图片；未改相册。骨架内置模板仍是近似轮廓，精确样图路径仅对重新导入且分割成功的图片启用。
- 完整 Debug 构建成功，53 项测试通过、Lint No issues found。新增 8 项测试覆盖宽衣/腿间空隙、无关区域、低可靠掩膜拒绝、内部边缘、裁剪断线与坐标同步、衣服补线不影响镜头建议。ADB 成功启动但设备列表为空，SDK 无模拟器，本轮未作真机视觉验收。
- 交付校验：aapt 确认 0.13.0 / build 13。releases/PortraitCoach-0.13.0-build13.apk 与构建产物 SHA-256 相同：91BDB3D0E6EF5B1288C6A1EF8B696C73613D17238ABBA23B6D32772C8058C974。

## 2026-09-30 · 第十四批：OpenAI 手绘接口与主体结构 0.14.0

- 用户否定噪声轮廓，明确要求先 AI 手绘简化再保留主体结构，并通过异步回复选定 OpenAI 图像服务。本轮按真实生成接口实现，不以本地边缘线冒充 AI 手绘。
- 使用 OpenAI Docs 技能核对图像编辑请求，官方依据 https://developers.openai.com/api/docs/guides/image-generation ：后端 multipart POST /v1/images/edits，读取 data[0].b64_json。模型通过 AI_IMAGE_MODEL 配置，启动脚本示例默认 gpt-image-2，未声称默认最新或账号必然有权限。
- 新增 services/sketch-api：Pillow 等比例白边补到 1024×1024，OpenAI 生成稀疏白底黑线人物手绘，撤除白边后细化黑线、追踪中心线并轻度平滑。提示词要求保留位置/动作/衣服结构，去背景/纹理/阴影/文字、脸留白。生成比例不对、空白/过暗/碎片太多时拒绝，不沿用照片边缘结果。
- 后端鉴权令牌、两任务并发限制、请求/响应体大小限制、超时和不自动重试；无请求图片落盘与 HTTP 内容日志，不下载模型返回的任意 URL，不跟随重定向。模型调用仍把所选照片发送 OpenAI。仅为开发后端，未部署公网。
- App 加入 AI 后端配置、明确上传操作、原图/手绘/结构线预览、重新生成、错误反馈及确认应用。裁剪修改会失效 AI 结果；结果不自动替换模板。固定预览，控件滚动。取消后不应用结果，但不保证已发送的服务商任务停止计费。
- 启用 INTERNET 权限，外部仅 HTTPS；127.0.0.1/localhost 例外用于 adb reverse USB 测试。App 不接收服务商 Key；后端令牌仅存当前页面内存，地址持久化。启动脚本隐藏输入 Key 和令牌且不写文件。
- JSON 升级版本 4，保存 AI 来源与结构，兼容旧样图。移除旧本地 Sobel 细节线的应用与加载，保留主体外沿和手动补线。相册不变。
- 修复用户截图仍显示 0.11.0 的根因：标题硬编码未随 versionName 更新，现改为 BuildConfig.VERSION_NAME。0.12/0.13 APK 元数据曾正确，但画面标题错误。
- Android 初次构建成功而 Lint 检出网络 domain 缺少 includeSubdomains；补 false 后完整构建与 Lint 通过。57 项 Android 单元测试通过，含接口地址/令牌校验和 AI 来源随几何变换保留。后端 8 项模拟测试通过，含鉴权 HTTP 回路、OpenAI 编辑请求格式、留白坐标还原、闭合路径、坏图拒绝。
- 本轮没有真实 OpenAI API Key，没有发送用户照片、没有发生真实生成请求。后端测试的线稿为人工构造，不能视为 AI 质量或真机 UI 验收。实际手绘效果、姿态保持和支付账号可用性仍待配置后验收。
- 交付：releases/PortraitCoach-0.14.0-build14.apk，versionName 0.14.0 / versionCode 14，与构建产物 SHA-256 一致：6FF64CD751782A27BAD3C926B41E0E36021530572086058B0F96E94D0EB0349B。

## 2026-10-02 · 第十五批：切换 Seedream 5.0 Flash 0.15.0

- 用户明确要求更换为火山引擎 Seedream 5.0 Flash。按官方图片生成 API 与模型发布文档，默认模型 doubao-seedream-5-0-flash-260915，上游 https://ark.cn-beijing.volces.com/api/v3/images/generations。资料：https://docs.volcengine.com/docs/ark/image-generation-api?lang=zh 。
- 替换 OpenAI multipart edits 为方舟 JSON 参考图请求，image 为 PNG data URL；固定 1024x1024（满足 Flash 像素范围）、b64_json、png、关闭可见水印以免污染结构线。Flash 单图生成不发送 n、组图/流式参数。严格要求单张内联图片，不下载返回 URL。
- 使用 ARK_API_KEY、SEEDREAM_MODEL、SEEDREAM_API_URL；不读取旧 OpenAI Key，避免误用。启动脚本默认 Flash 模型，提示输入方舟 Key，手机只填自设网关令牌。更新 .env.example、后端 README、Android 当前说明及根 README。
- App 设置入口与提示改为 Seedream 5.0 Flash。保留现有原图/手绘/结构线、坐标恢复、线型与不透明度；相册不变。版本提升 0.15.0 / build 15，标题继续从 BuildConfig 取值。
- 后端 11 项模拟测试通过，包括方舟请求 endpoint/model/base64/鉴权/尺寸/返回格式校验、旧密钥拒绝、外部 HTTP 拒绝、URL-only 响应拒绝且不二次请求，以及已有结构线/留白/网关测试。启动 PowerShell 脚本解析通过。
- Android assembleDebug、57 项单元测试、Lint 通过（No issues found）。工具链出现 SDK XML 版本提示但构建成功，未更改本机 SDK。
- 未提供真实火山方舟 Key，未发送用户照片或执行真实付费模型调用。实际账号权限、手绘效果和真机网络流程尚待配置后验证。
- 交付 releases/PortraitCoach-0.15.0-build15.apk，aapt 核对 0.15.0 / 15；与构建 APK SHA-256 一致：647723E797478A0A026BE3134DBA294EC28AE1CC8590322203950D613D16B5EB。

## 2026-12-04 · D 首轮行程与选图 UI

- 在本地新分支 `feat/android-ui-itinerary-flow` 开发，未推送远端。启动页改为行程输入，接通偏好、模拟分组候选、轮廓预览确认、已有相机及相册。
- 新增 `TravelSearchRepository` UI 适配边界和可取消的模拟实现；提供正常、无结果、失败重试、部分失败四种状态。所有候选明确为内置练习构图，非真实图片检索，不生成虚假的来源、授权或 AI 结果。真实搜索及远端图片交接待 A/C 接入。
- 复用原有本地样图裁剪与确认流程。新选择重置相机模板，从相册返回保留拍摄选项；输入与路由支持重建恢复。相机增加行程返回入口，相册按实际入口显示返回文字。
- 新增 6 项单元测试，覆盖输入边界、分组、候选 ID 与模板交接、空结果/部分结果区分、失败和取消；补齐 `docs/10-android-ui-handoff.md` 联调与手工验收说明。
- 验证：`assembleDebug`、`testDebugUnitTest`、`lintDebug` 全部通过。共 63 项单元测试，零失败，Lint 为 `No issues found`。本机先后解决缺少工具链、IDE 运行时无 jlink、中文路径下测试进程无法启动的问题；完整工具链仅放在忽略提交的 `.local-toolchain/`，验证用临时英文盘符映射已移除。
- 测试包：`apps/android/app/build/outputs/apk/debug/app-debug.apk`，SHA-256：`1C6C32D7BF9922F52D7AF6F77A4D40BF5492FF04F3CAF21325AD13530D3552B9`。沿用原工程版本 0.15.0 / 15，为开发调试包。
- ADB 无连接设备，未做真机布局、拍照保存、裁剪镜像对齐验收；未调用真实搜索或付费手绘服务。

## 2026-12-11 · D 进度检查与第二周客户端接入

- 对照三周计划核对：D1 第一周模拟页面与状态已完成，整理为 `ea0ec12`；由此建立 `feat/android-ui-week2-integration` 承接第二周开发。原有未提交 UI 修改完整保留到第一周提交，不修改课程作业文件。
- 新增业务服务配置、内测会话、持久幂等操作、任务查询/续查/取消、分页分组与去重、来源/预览/处理权限呈现；会话失效可续期一次，取消本地等待不冒充服务取消。
- 网络参考图通过创建与刷新参考重验权限、取得短期媒体地址后限量下载，交接给原有裁剪、轮廓确认和拍摄相册流程。网络参考图禁用云手绘，避免把本地衍生许可当成云处理许可。本地自行导入仍保持原逻辑。
- 草稿及提交快照可恢复，任务记录按服务与凭据身份隔离。返回结果页不重复创建任务；后台停止轮询，恢复后续查同一任务；凭据只存内存，页面重建后需重填。缩略图失败可重试，参考媒体过期可重选刷新。
- Android 版本 0.16.0 / build 16。最终 assembleDebug、74 项单元测试、lintDebug 通过；11 项新增测试含标准 Socket 实际 HTTP 回路。Lint 0 errors、1 warning，为持久幂等记录同步 commit 的性能建议。临时英文路径映射已清理。
- 远端 fetch 连接重置，本地仍未发现业务 API 和采集服务；没有预发地址和真实图源凭据，ADB 无连接设备。因此第二周 Android 客户端代码就绪，第二周联合真机验收仍待 A/C 服务和 B/D 真机联调，不能标为全项目第二周完成。
- 新增 `docs/11-android-week2-integration.md`，说明配置、测试、恢复语义、交接和后续推送方式。仅建立本地提交与分支，未推送。

## 2026-12-20 · C 社交参考素材预筛爬虫（小红书/抖音公开索引）

- 用户要求写爬虫，在小红书、抖音等平台按特定照片的地点和姿势筛选、抓取参考素材。本轮在 `services/worker/portraitcoach_worker/social_crawler/` 实现独立预筛管线，不修改 A 的业务 API 契约。
- 发现层采用 360 公开图片索引 `image.so.com/j`，按目标地点和景别生成 3 条短查询；链接规范化后只保留所选平台域名。小红书可选读取公开 `/explore/{id}` 的 `window.__INITIAL_STATE__`，解析正文、作者、互动字段与多图；失效/登录跳转时回退索引元数据。抖音本轮只用索引元数据，不解析视频正文、不抽帧。
- 过滤层支持地点/景点别名、场景、全身/半身、20 组姿势同义词、人像线索、尺寸、竖图、噪声/安全词、商业词和最低分；输出逐项评分依据。所有候选均为 `rights.status=link_only`、`training_eligible=false`，只下载小尺寸审核缩略图，不下载完整原图或进入训练目录。
- 实测发现公开索引 `site:` 过滤加入过多词后面临召回骤降：带“站立/河边/自然”的长查询常被过滤成 0；改为短查询并用姿势/场景词做后置评分。索引波动和平台无结果时如实记 `empty/partial`，无自动重试、账号轮换或访问控制绕过。
- 新增可选 `person_detection`：在审核缩略图上运行 torchvision `ssdlite320_mobilenet_v3_large` COCO 人物检测，默认关闭，`auto` 不可用时回退纯文本，`required` 时缺检测则拒绝。真实运行中用它拦掉了“标题写拍照、画面其实是游船风景/断桥雪景”的误报；它只判断画面是否有人，不识别姿势。
- 真实运行 1（两目标示例配置，严格具体景点 + 人物检测）：52 原始命中、7 候选、45 拒绝、9 张审核缩略图、33.53s；小红书 `ok` 7 候选，抖音 `empty` 0 候选（多为乌镇城市级内容，不冒充西栅实拍）；杭州断桥组 0 候选。小红书笔记展开尝试 5 次、成功 0 次（公开页大多 404）。
- 真实运行 2（放宽为允许 `similar_scene` + 人物检测）：小红书 7 候选（均 matched），抖音 2 候选（均 similar_scene、有人物），审核缩略图 13 张，30.0s；两来源均 `ok`，证明两平台链路均可用，但抖音 2 条只算同类场景灵感。
- 新增 8 项离线测试，覆盖查询、360 解析、小红书 JS 状态解析、过滤/权利、笔记展开/失效回退、单源 429、人物门禁、CLI dry-run；全量 worker 测试 `74 passed, 2 skipped`。未接入 Android 真机、未导入业务 API `references`、未生成任何可训练数据集。
- 文档：[15 · C 社交预筛爬虫](15-c-social-crawler.md)；示例配置：`services/worker/examples/social-crawl.wuzhen-hangzhou.json`。

## 2026-12-20 · Android 0.19.0：端侧姿势指导、外部灵感与私人参考

- 自有模板和本机导入沿用端侧 ML Kit 骨架/人物外沿提取与 FramingOverlay 叠层；新增 `PoseGuidance` 将参考和实时骨架转换到躯干局部坐标，比较左右手腕/手肘/脚踝/膝盖并输出方向性动作提示。`AutoGuidance` 构图稳定后还需姿势接近才进入就绪；PoseAnalyzer 将脚踝改为可选，以支持半身/坐姿参考。
- `ReferenceAttribution` 区分 `PRACTICE / LOCAL_IMPORT / SOCIAL_PRIVATE / VERIFIED_REMOTE`，随 `ImportedReference` 持久化到参考 JSON 版本 5（兼容 1–4）。本地导入与社交私人参考默认 `cloudUploadAllowed=false`，不能进公共模板库/离线包；只有已核验远程参考可按用户显式操作调用云手绘。旧版默认允许本地导入上云的行为被收紧。
- 行程页将旧浏览器入口替换为“外部灵感（仅浏览）”：开关默认关闭并持久化，仅在用户点击搜索时向公开图片索引发短查询（小红书/抖音）；卡片固定显示来源、作者或“见原帖”以及“查看原帖”，不构造 `TravelCandidate`，没有生成轮廓/直接指导入口。
- 新增“存为私人参考”：先下载白名单缩略图到 App 私有缓存，再进相机确认页做端侧骨架/外沿提取；用户点击应用后才保存为 `SOCIAL_PRIVATE`，并保留平台/作者/标题/原帖 URL。该类参考禁用云手绘，不进入公共模板库/离线包；离开相机时删除临时缩略图。
- `scripts/android.ps1` 支持仓库内 `.local-toolchain`（Gradle 8.11.1 + SDK 35 + 已有 JDK 21）并保留 `D:\android-toolchain` 回退；本地补齐 SDK/构建工具后真实完成 Android 构建。
- 验证：Android 16 个测试类 130 项全通过（新增 PoseGuidanceTest 9 项、SocialInspirationTest 4 项，扩充 AutoGuidance/ImportedReference 权限与未就绪测试）；`assembleDebug` 成功；`lintDebug` 输出 `No issues found`。worker 回归 74 passed、2 skipped。
- 社交爬虫产物增加 `author_display`（索引无作者时为“见原帖”），审核页和 CSV 显式显示作者回退；仍未生成可训练数据集，也未接业务 API `references`。APK 0.19.0 / build 20 交付 `releases/PortraitCoach-0.19.0-build20.apk`（SHA-256 `3591FB2C107B14138EE47A2EC377E2B585ACA6E11C1856D56DD6E6BBFE9970B4`）；无连接真机，不宣称真机 UI、相机姿态精度、发热或延迟验收通过。
- 文档：[16 · Android 端侧姿势指导与外部灵感](16-android-pose-guidance-and-inspiration.md)。

## 2026-12-20 · 0.20.0：外部灵感后端代理、默认外部搜索、文件导入与多人框架

- 新增 `services/api/portraitcoach_api/inspiration.py` 与 `POST /v1/inspiration/search`、签名 `GET /v1/inspiration/preview`：复用 worker 公开索引解析，提供两档短查询变体、超时/429/5xx 一次退避重试、10 分钟成功缓存、约 3 分钟空结果缓存、1 小时上次成功回退（`STALE_CACHE`）与 25 秒失败缓存；串行限速 0.6s、单请求 7s、总预算 14s。失败平台独立报告，403 不重试；不使用账号/Cookie/代理绕过。
- 本机真实索引：`乌镇西栅 全身` 首次 1.56s 返回 34 条（小红书 25、抖音 9），缓存命中 0.000s；预览代理返回 12,117 字节 JPEG。TestClient 端到端验证新接口 200 + 34 条 + 签名预览 200；`services/api/tests/test_inspiration.py` 新增 5 项测试，API 全套 17 passed。
- Android 0.20：计划页主按钮改为“搜索参考图片（外部灵感）”，从行程提取短关键词，优先 `BusinessSearchRepository.inspiration()` 调后端，旧服务器 404/5xx/网络异常才回退增强后的直连客户端（两查询变体、两次尝试、明确错误、失败保留上次结果）。外部灵感全新安装默认开启、可关闭，主按钮会自动开启。
- 新增“从手机文件导入照片（仅本机）”：`OpenDocument image/*` → 相机确认页 → 端侧 ML Kit → 私人参考；不修改用户文件、不上传。新增 `ExternalInspirationState` 统一管理开关/关键词/加载/错误/取消。
- 找到原框架提取实现：`ReferenceImporter.analyze`（ML Kit PoseDetection + Selfie Segmentation）→ `PersonTracing.extract` → `ImportedReference.personLines` → `FramingOverlay.targetOutline()`；已将 `PersonTracing` 扩展为 `extractPeople(maxPeople=6)`，先取姿态锚定主人物，再取其他显著 mask 连通域，忽略小噪点；`ReferenceImporter` 保存所有显著人物外沿，相机叠加全部人物框架。ML Kit pose 库仅单个 PoseDetectorOptions，无多人骨架 API，实时姿势比较仍只对主人物生效。
- 契约新增 InspirationSearchRequest/Item/SourceReport/SearchResponse 与 `/v1/inspiration/search`；`InspirationService` 复用 worker 包，Dockerfile 已复制两包。**线上 60.205.244.91 尚未重新部署**，需在 infra/pilot 执行 `docker compose up -d --build`（或重启本地 start-search-api.ps1）后手机才走后端代理；未部署时 APK 自动回退直连。
- 验证：Android 16 个测试类 134 项全通过（新增后端响应解析、行程关键词、后端 repository 调用、多人 mask 框架测试）；`assembleDebug` 成功、`lintDebug` 无问题；合并 main 后 Python API+worker `113 passed, 2 skipped`（worker 96、API 17）。APK 0.20.0 / build 21：`releases/PortraitCoach-0.20.0-build21.apk`，SHA-256 `93CA1FA1704AE4749A4F67B28855474AB6508AD2B67617262211D14ABD7650E7`（114,602,931 字节）。无连接真机，文件选择器/多人轮廓真机效果未验收。
- 文档：[17 · 外部灵感后端代理、手机文件导入与多人构图框架](17-inspiration-backend-and-multiperson.md)。

## 2026-12-24 · C 社交参考素材预筛默认启用视觉人物检测

- `social_crawler` 的 `person_detection` 默认改为 `auto`：默认在已下载的审核缩略图上运行动态人物检测，纯风景候选以 `no_person_in_preview` 拒绝；模型/权重不可用时仍按 `auto` 回退文本线索并记录错误。
- 设置 `download_previews=false` 时，默认 `auto` 退化为 `off`；显式 `off` 保持关闭，显式 `required` 仍要求人物检测成功。
- 示例配置继续使用 `auto`；预筛产物的 `link_only`、不进入训练集、不进入业务 API `references` 的边界不变。
- 验证：worker 97 passed，2 skipped；services/api 17 passed。

### 2026-12-24 · B 线 0.21.0 内测候选（HONOR P0 主链路验证）

- 从 `origin/main` / `b94c34d` 实现 P0：参考编辑页安全区 inset、裁剪滑条 24dp 内收、固定底部操作区；`ReferenceDraft` 管理裁剪/景物线/未完成点并支持旋转恢复与有修改退出确认；明显裁到主体时禁止应用并可恢复草稿。
- 真机迭代后补齐进程恢复：`ReferenceJson`/`PendingReferenceReview` 保存版本 2 草稿，`ReferenceImporter.savePending()` 保存应用私有、最长边 ≤1280 的本地预览，`CoachFlow` 冷启动把待确认会话导回；取消/应用清理。旧版本 1 快照可读，但旧 content URI 失效时可能只能降级提示重新导入。
- P1：拍摄设置前后摄切换与不可用回退；前摄预览镜像、成片软件镜像以保持方向一致，切换/保存期间禁止切镜头，参考图动作翻转仍独立。P2：`RuntimeDiagnostics` 仅本机统计姿态/提示/保存耗时和失败数，可复制摘要；姿态观测年龄按投递时刻计算。
- 最终自动化：Android **150 项**单元测试通过（19 个测试类，0 failed / 0 skipped），`assembleDebug` 成功，`lintDebug` 无问题；Python 只复跑未改服务：API 17、worker 96（2 skipped）、sketch-api 12，共 125 passed / 2 skipped。日志 `_verification/final-0.21.0-gates.log`。
- 最终候选包：`releases/PortraitCoach-0.21.0-build22.apk`（debug，**115,633,801 字节**），SHA-256 **`EB31A91AD86492759E6CAF843148607206B001F58DF52B52C65DD7B7020AFF8D`**；与真机安装的 base APK 哈希一致。
- **真机：HONOR TNA-AN00 / Android 14 / API 34（序列号 A6BFUT2314014279）**。最终包完成本地导入 → 裁剪 → `am force-stop` → 冷启动仍回到编辑页且预览/裁剪保留（`verticalEnd=0.899155855178833`）→ 应用本地轮廓；证据 `_verification/honor21_31_force_stop_restored_full.png`、`honor21_32_restored_applied.png`。较早 0.21 调试构建完成一次旋转往返裁剪保留。
- **未验收：** vivo V2609A 上的 0.21 安装与功能；四向/多导航模式/1.3× 字体完整矩阵；最终包退出确认与景物线/未完成点真机恢复；前/后摄切换、前摄镜像成片、无前摄回退、后摄回归；诊断数值、30 分钟稳定性、真人检测准确率。HONOR 本轮无有效相机画面，不记通过。0.21.0 仍为内测候选，不是正式发布。
- 后续先冻结功能，按 [18 · B 线 0.21.0 执行记录](18-b-line-0.21.0.md) 补签收；避免重复覆盖安装，一个包只装一次，失败先查日志/界面。未完成前不得对外称 0.21 真机达标。
