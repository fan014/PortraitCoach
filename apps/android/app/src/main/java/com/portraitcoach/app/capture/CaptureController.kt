package com.portraitcoach.app.capture

import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.portraitcoach.app.ImportedReference
import kotlinx.coroutines.flow.StateFlow

/**
 * B ↔ D 的相机交接面（docs/05 §6 已约定的名字：attach / detach / setReference / capture）。
 *
 * 边界：
 * - B 负责相机绑定、生命周期、快门、倒计时、保存与失败恢复；
 * - D 只订阅 [state] 并发出命令，不接触 CameraX；界面文案由 D 决定，B 提供状态与错误枚举；
 * - 辅助线渲染仍由 B 的 FramingOverlay 完成，永不下沉到成片。
 */
interface CaptureController {
    val state: StateFlow<CaptureUiState>

    /** 绑定预览与拍照用例。重复调用先释放旧绑定，避免 vivo 等机型上出现反复 CONNECT/DISCONNECT。 */
    fun attach(owner: LifecycleOwner, view: PreviewView, detectPose: Boolean = true)

    /** 释放全部用例与检测器；切页、进相册、切后台时调用。 */
    fun detach()

    /** 用户确认后的参考轮廓；传 null 表示回到内置模板。主动换图会重置上一次的拍摄选择。 */
    fun setReference(reference: ImportedReference?)

    /** 快门。返回本次是否真的发起拍摄，供界面区分“已启动 / 忙 / 相机未就绪”。 */
    fun capture(): CaptureCommand

    /** 点按对焦；与 capture 分开，避免对焦失败被当成拍摄失败。 */
    fun focus(x: Float, y: Float)

    fun setCountdownEnabled(enabled: Boolean)

    fun setZoom(ratio: Float)

    /** 检测帧回调，供 AutoGuidance 与 FramingOverlay 使用（端侧，不上传）。 */
    fun observation(): StateFlow<com.portraitcoach.app.PoseObservation?>
}

enum class CaptureCommand {
    /** 已触发拍照或倒计时。 */
    STARTED,

    /** 保存中或倒计时中，本次忽略。 */
    BUSY,

    /** 相机未就绪：界面应提示“相机正在启动”，而不是静默丢弃（真机 D2 缺陷 P1）。 */
    NOT_READY,
}

data class CaptureConfig(
    val countdownSeconds: Int = COUNTDOWN_SECONDS,
    val jpegQuality: Int = 95,
    val analysisWidth: Int = 640,
    val analysisHeight: Int = 480,
)
