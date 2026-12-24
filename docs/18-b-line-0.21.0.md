# B 线 0.21.0 执行记录：可恢复裁剪、前摄镜像与本机诊断

日期：2026-12-24。基线：`origin/main` / `b94c34d`。范围：B 线 Android 单人照片指导，不触及服务端、模型和许可策略。结论：**自动化门禁通过；最终候选包已在 HONOR TNA-AN00（Android 14）上通过“导入 → 裁剪 → 强杀 → 重开恢复 → 应用轮廓”的 P0 主链路。vivo 真机、前摄成片镜像、诊断数值与性能指标仍未完成真机验收，因此 0.21.0 仍是内测候选，不是正式发布。**

## 1. 本批交付

### P0 安全裁剪、可恢复草稿与进程恢复

- 编辑页使用 edge-to-edge 并消费系统安全区，操作条固定在滚动内容之外；上下/左右裁剪滑条额外内收 `24.dp`，避免从把手外侧开始拖动时落入系统侧滑返回热区。未使用悬浮窗或绕过系统权限。
- 裁剪范围、景物线、未完成点和当前描线模式统一由不可变 `ReferenceDraft` 管理：相同裁剪值是 no-op，修改裁剪才清除景物线，最少保留 25% 跨度，点数/线数有上限。
- 仅手动草稿进入 `rememberSaveable` JSON，旋转屏幕可恢复裁剪、景物线和未完成点；AI 结果和进行中的网络请求不进入草稿，旋转后回到本地轮廓视图。
- 有未保存内容时，取消或返回先确认；“继续编辑”保留现场，“放弃并取消”才关闭编辑页。成功应用本地轮廓后离开编辑页，不留下旧草稿。裁剪命中保护主体时继续显示红色提示并禁用“应用本地轮廓”。
- **进程被强杀后的恢复**（真机验收时发现并补齐）：
  - 待确认会话增加 `ReferenceJson.kt` 与 `PendingReferenceReview`，保存版本 2 的 `files/reference-pending.json`，包含裁剪、景物线、未完成点和描线模式；版本 1 仍可读取，草稿默认值回退。
  - `ReferenceImporter.savePending()` 将当前参考图缩到最长边不超过 1280 的 JPEG 预览放入应用私有目录 `files/reference-pending-preview.jpg`。系统选择器的临时 content URI 授权在强杀后可能失效，私有预览使编辑页仍能显示、裁剪和应用。原始大图不复制进待确认缓存，预览不上传；确认/取消后清除。
  - `CoachFlow.kt` 在根路由检查 `PendingReviewSession.current`，发现待确认会话就恢复到相机/编辑确认路由，不再因冷启动先落回“旅行计划”而跳过恢复。
  - `ReferenceReview.kt` 先恢复待确认草稿，随后仅在草稿变化时防抖 300ms 写入待确认 JSON；`saveDraft` 校验会话身份，避免迟到写入覆盖新会话。若确实无法生成/读取预览，编辑页给出“图片预览失败，请重新导入”，不崩溃。

### P1 前/后摄与镜像语义

- 默认仍为后置，后置行为不变。可用时可在“拍摄设置”切到前置；设备无前置则回退后置并明确提示。保存或倒计时期间禁止切换，切换重置观测，避免旧镜头提示“就绪”残留。
- 前摄预览镜像，送给骨架绘制的标签随显示镜像交换、坐标不变；参考图“左右翻转动作”仍是独立设置，不混为一谈。
- 前摄成片保存到 MediaStore 前用 `ImageDecoder` 软件解码并水平镜像，使**成片与用户看到的镜像预览同向**；临时文件在完成/失败后删除。后摄仍直接写 MediaStore。此路径保留 JPEG 内容，重编码会去掉原始 EXIF。

### P2 本机观测

- 姿态样本区分 `capturedAt`/`deliveredAt`；观测年龄和自动辅助“就绪”共享投递时间语义，不把队列/回调延迟误算为画面年龄。
- `RuntimeDiagnostics` 仅在本机内存维护容量 60 的最近样本：姿态开始→回调、回调→提示、拍照→保存的 p50/p95/最大耗时，以及失败计数；不保存照片、关键点或身份信息，不上传。
- 设置底部可复制诊断摘要，用于后续同机比较；单次约几帧的样本不能替代正式性能验收。

## 2. 改动文件

- 修改：`apps/android/app/build.gradle.kts`（0.21.0 / build 22）、`CoachFlow.kt`、`MainActivity.kt`、`ReferenceReview.kt`、`ReferenceImporter.kt`、`PoseAnalyzer.kt`、`PoseShape.kt`、`AutoGuidance.kt`、`FramingOverlay.kt`。
- 新增：`ReferenceDraft.kt`、`ReferenceJson.kt`、`FrontCaptureMirror.kt`、`RuntimeDiagnostics.kt`。
- 新增测试：`ReferenceDraftTest.kt`、`ReferenceJsonTest.kt`、`RuntimeDiagnosticsTest.kt`；扩充 `PoseShapeTest.kt`、`AutoGuidanceTest.kt`。
- 未新增第三方依赖；参考来源/云上传许可、模型、外部灵感搜索和发布签名均未改。

## 3. 已执行且通过的自动化门禁

Android（JDK 17、Gradle 8.11.1、Android SDK；工程路径含非 ASCII 字符，使用 `F:\pcb` 指向工作区的 ASCII junction 构建）：

```powershell
gradle -p F:\pcb\apps\android -Pkotlin.compiler.execution.strategy=in-process `
  --console=plain --no-daemon testDebugUnitTest lintDebug assembleDebug
```

- 最终代码：**BUILD SUCCESSFUL**；Android 单元测试 **150 passed，0 failed，0 errors，0 skipped**（19 个测试类；JUnit XML 汇总）；`lintDebug`：**No Issues Found**。
- 日志：`_verification/final-0.21.0-gates.log`。
- 最终候选包：`releases/PortraitCoach-0.21.0-build22.apk`（debug 构建，**115,633,801 字节**）。
- SHA-256：**`EB31A91AD86492759E6CAF843148607206B001F58DF52B52C65DD7B7020AFF8D`**。设备上安装的 base APK 从包目录导出后的哈希与候选包一致。

Python（服务端代码未修改，仅复跑既有回归）：

- `services/api`：**17 passed**。
- `services/worker`：**96 passed，2 skipped**。
- `services/sketch-api`：**12 passed**。
- 合计 **125 passed，2 skipped**。直接从仓库根跑 pytest 会因未设置两个包路径而收集失败，以上按服务设置路径后的结果。

## 4. 真机状态与边界

**本轮可用真机不是 vivo。** 实际验收设备为 **HONOR TNA-AN00，Android 14 / API 34**，ADB 序列号 `A6BFUT2314014279`（1200×2652；荣耀 60 Pro）。此前 vivo V2609A / `10AG9218UL001ZD` 已从 ADB 消失，**vivo 上的 0.21.0 安装、启动和新功能均未验收**；0.20.0 的 vivo 截图只代表旧包。

### 已在最终候选包上验证

1. 覆盖安装最终 debug APK 成功；设置中版本 `0.21.0`、`versionCode 22`，设备 base APK 哈希与 `releases` 候选一致。
2. 从首页滚动到“从手机文件导入照片（仅本机）”，打开系统文档选择器，选择公开测试人像 `PortraitCoach_QA_portrait.jpg`；进入“编辑样图构图”，本地预览与结构线正常，底部“取消/应用本地轮廓”完整可见。
3. 拖动上下裁剪终点，等待防抖落盘后读取 `files/reference-pending.json`：`version=2`、`uri=file:///data/user/0/com.portraitcoach.app/files/reference-pending-preview.jpg`、`origin=LOCAL_IMPORT`、`verticalEnd=0.899155855178833`，其余裁剪为默认；预览 JPEG 同时存在。
4. `adb shell am force-stop com.portraitcoach.app`，再冷启动 `MainActivity`：仍直接回到“编辑样图构图”，图片和结构线正常、无“图片预览失败”，裁剪终点 UI bounds 保持 `[930,2236][1009,2379]`（拖动前 `[1023..1102]`）。证据：`_verification/honor21_31_force_stop_restored_full.png` 与同名 `.xml`。
5. 点击“应用本地轮廓”：回到相机页，提示“本地轮廓已应用；图片未上传云端”，并显示本地参考轮廓、样图入口及本机导入提示。证据：`_verification/honor21_32_restored_applied.png`。
6. 较早的 0.21.0 调试构建曾完成一次横竖屏往返，裁剪终点 `[909..988]` 保持不变（`honor21_18_crop_before_rotate.*`、`honor21_20_after_rotate_back.*`）；最终补丁增加进程恢复后，单测覆盖序列化，但未再次做完整旋转手测。

### 尚未真机验收，不应写成“达标”

- vivo 真机上的安装/启动以及上述 P0 链路。
- 手势导航与三键导航下，上/下/左/右四边把手分别从外侧、中间、内侧起拖的完整矩阵；1.3× 字体与较矮视口；保护主体提示在最终包上的实际 UI。
- 有修改时按返回/取消的“继续编辑 / 放弃并取消”全链路；本地景物线与未完成点跨旋转/强杀的真机恢复（单测已覆盖数据结构，当前真机只验证了裁剪值）。
- 最终包上的前/后摄切换、前摄预览镜像、前摄成片方向、无前摄回退、后摄普通拍摄回归；HONOR 本轮相机页未能取得有效相机画面，不记通过。
- 前摄与后摄各一张的保存耗时诊断、复制摘要、真人检测准确率、预览 FPS、反馈 P95、30 分钟稳定性/温升。`RuntimeDiagnostics` 是客户端实现，不是实测报告；数字未测不填“达标”。

## 5. 风险与回滚

- 候选是 debug 构建，不是正式签名发布包；不得据此对外宣布 0.21.0 正式版。
- 旧版本 1 待确认快照没有草稿字段、可能引用已失效的 content URI；新包能读取但可能显示“图片预览失败，请重新导入”，这是兼容降级，不应当成新包恢复失败。
- 若后续真机发现严重问题，回退到基线 `b94c34d` 或 0.20.0/build 21；本批没有数据库/服务端迁移，待确认缓存只存在应用私有目录，取消/应用会清理。

## 6. 下一步计划（B 线负责人）

1. **先冻结功能，补完签收矩阵。** 在 vivo V2609A 上安装最终候选（无需重复覆盖已有安装），按上节清单补测；若拿到 HONOR 相机权限，也补前摄与诊断项。一个安装包只装一次，失败先看日志/界面再决定是否重装。
2. **P1 成片方向优先于新功能。** 前摄成片保存后必须在系统相册打开核对与预览同向，并确认无临时文件残留；若方向不对，先修 `FrontCaptureMirror`/方向元数据。
3. **冻结 0.21.0 单人内测条件。** 完成 P0 手势/旋转/强杀/退出矩阵，并得到前摄、后摄、诊断与真人样本的实测结果后，再由 B 线负责人签收。未签收前维持候选状态。
4. **以数据驱动下一迭代。** 若检测/延迟不达目标，先做 ML Kit 输入分辨率、节流、推理线程与提示质量优化；多人骨架、YOLO 替换、离线模板包和云端手绘商业化暂不启动。
5. **CI 固化。** 用 ASCII junction 或 ASCII 工作区跑 Android 单测/Lint；Python 按服务设置包路径；把真机检查单做成人工签收表，不将本机 ADB 坐标脚本当稳定自动化测试。
