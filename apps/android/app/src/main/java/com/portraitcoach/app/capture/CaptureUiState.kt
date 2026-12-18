package com.portraitcoach.app.capture

/**
 * 界面可见的拍摄状态。纯 Kotlin，不含 Android 类型，便于在 JVM 单测里验证状态机。
 * 字段名与 docs/05 §6 的 CaptureUiState 对齐：previewReady / capabilities / cue / countdown /
 * saving / savedUri / error。D 侧只读本状态，不直接接触 CameraX。
 */
data class CaptureUiState(
    val previewReady: Boolean = false,
    val cameraReady: Boolean = false,
    val focusMetering: Boolean = false,
    val zoomMin: Float = 1f,
    val zoomMax: Float = 1f,
    val zoomRatio: Float = 1f,
    val cue: String = "正在启动相机…",
    val countdown: Int = 0,
    val countdownEnabled: Boolean = false,
    val saving: Boolean = false,
    /** 仅保存成功后非空；不保存 Bitmap 或 Uri 对象，保持可测。 */
    val savedUri: String? = null,
    val error: CaptureError? = null,
) {
    /** 相机尚未就绪时禁用快门，而不是静默无响应（真机 D2 缺陷 P1）。 */
    val shutterEnabled: Boolean get() = cameraReady && !saving && countdown == 0
    val shutterLabel: String get() = when {
        saving -> "保存中"
        countdown > 0 -> "取消"
        !cameraReady -> "启动中"
        countdownEnabled -> "3秒拍"
        else -> "拍照"
    }
    /** 相机启动期间给出明确提示，避免用户以为点坏了。 */
    val cameraHint: String? get() = when {
        previewReady && !cameraReady -> "相机正在启动，暂不能拍摄"
        error != null -> "相机不可用，可点“重新启动相机”"
        else -> null
    }
}

enum class CaptureError {
    CAMERA_UNAVAILABLE,
    SAVE_FAILED,
    FOCUS_UNSUPPORTED,
    /** 相机就绪前就收到快门事件；用于观测，不弹给用户。 */
    NOT_READY,
}

/** 由相机实现或界面发出的单条事件；reducer 是纯函数，便于穷举测试。 */
sealed interface CaptureEvent {
    data class PreviewAttached(val width: Int, val height: Int) : CaptureEvent
    data object CameraOpened : CaptureEvent
    data class CameraFailed(val error: CaptureError = CaptureError.CAMERA_UNAVAILABLE) : CaptureEvent
    data object Detached : CaptureEvent
    data class Capabilities(val focusMetering: Boolean, val zoomMin: Float, val zoomMax: Float) : CaptureEvent
    data class ZoomChanged(val ratio: Float) : CaptureEvent
    data object ShutterPressed : CaptureEvent
    data object CountdownTick : CaptureEvent
    data object CountdownCancelled : CaptureEvent
    data object Paused : CaptureEvent
    data class SaveSucceeded(val uri: String) : CaptureEvent
    data class SaveFailed(val error: CaptureError = CaptureError.SAVE_FAILED) : CaptureEvent
    data class Cue(val text: String) : CaptureEvent
    data class TimerChanged(val enabled: Boolean) : CaptureEvent
    data object Retry : CaptureEvent
}

/**
 * 状态迁移。所有分支都对应 docs 里已约定的行为：倒计时取消不触发快门、切后台取消倒计时、
 * 保存期间禁止重复快门、失败可重试、辅助线不进入成片（由渲染层保证，不进本状态）。
 */
fun CaptureUiState.reduce(event: CaptureEvent): CaptureUiState = when (event) {
    is CaptureEvent.PreviewAttached -> copy(previewReady = event.width > 0 && event.height > 0)
    CaptureEvent.CameraOpened -> copy(cameraReady = true, error = null, savedUri = null)
    is CaptureEvent.CameraFailed -> copy(
        cameraReady = false, saving = false, countdown = 0, error = event.error,
        cue = "相机启动失败，请重试",
    )
    CaptureEvent.Detached -> CaptureUiState(countdownEnabled = countdownEnabled)
    is CaptureEvent.Capabilities -> copy(
        focusMetering = event.focusMetering,
        zoomMin = event.zoomMin,
        zoomMax = event.zoomMax,
        zoomRatio = zoomRatio.coerceIn(event.zoomMin, event.zoomMax),
    )
    is CaptureEvent.ZoomChanged ->
        copy(zoomRatio = event.ratio.coerceIn(zoomMin, zoomMax))
    CaptureEvent.ShutterPressed -> when {
        saving -> this
        countdown > 0 -> copy(countdown = 0)
        !cameraReady -> copy(error = CaptureError.NOT_READY)
        countdownEnabled -> copy(countdown = COUNTDOWN_SECONDS, error = null, savedUri = null)
        else -> copy(saving = true, error = null, savedUri = null)
    }
    CaptureEvent.CountdownTick -> when {
        countdown <= 0 -> this
        countdown == 1 -> copy(countdown = 0, saving = true)
        else -> copy(countdown = countdown - 1)
    }
    CaptureEvent.CountdownCancelled -> if (countdown == 0) this else copy(countdown = 0)
    CaptureEvent.Paused -> copy(countdown = 0)
    is CaptureEvent.SaveSucceeded -> copy(saving = false, savedUri = event.uri, error = null)
    is CaptureEvent.SaveFailed -> copy(saving = false, error = event.error)
    is CaptureEvent.Cue -> copy(cue = event.text)
    is CaptureEvent.TimerChanged -> copy(countdownEnabled = event.enabled, countdown = 0)
    CaptureEvent.Retry -> copy(error = null, cameraReady = false, cue = "正在重新启动相机…")
}

const val COUNTDOWN_SECONDS = 3
