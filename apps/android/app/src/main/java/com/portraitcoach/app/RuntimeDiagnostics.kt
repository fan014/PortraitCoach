package com.portraitcoach.app

import kotlin.math.ceil

data class LatencySnapshot(val samples: Int, val p50: Long, val p95: Long, val max: Long)

/** Fixed-size local window; values are milliseconds only, never landmark or image data. */
class LatencyWindow(private val capacity: Int = 60) {
    private val values = ArrayDeque<Long>()

    fun add(milliseconds: Long) {
        if (milliseconds < 0) return
        if (values.size == capacity) values.removeFirst()
        values.addLast(milliseconds)
    }

    fun snapshot(): LatencySnapshot? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        fun percentile(fraction: Double): Long {
            val index = (ceil(sorted.size * fraction).toInt() - 1).coerceIn(0, sorted.lastIndex)
            return sorted[index]
        }
        return LatencySnapshot(sorted.size, percentile(.50), percentile(.95), sorted.last())
    }
}

/**
 * On-device, aggregate-only timings for the camera pipeline. There is no
 * network or analytics dependency; settings may copy this summary for a bug
 * report, and the user remains in control of that clipboard action.
 */
class RuntimeDiagnostics {
    private val poseWindow = LatencyWindow()
    private val guidanceWindow = LatencyWindow()
    private val captureWindow = LatencyWindow()
    private var poseFailures = 0
    private var captureFailures = 0

    @Synchronized
    fun recordObservation(observation: PoseObservation, guidanceAt: Long) {
        if (observation.error) {
            poseFailures++
            return
        }
        if (observation.shape == null) return
        poseWindow.add((observation.deliveredAt - observation.capturedAt).coerceAtLeast(0))
        guidanceWindow.add((guidanceAt - observation.deliveredAt).coerceAtLeast(0))
    }

    @Synchronized
    fun recordCapture(durationMs: Long, success: Boolean) {
        if (success) captureWindow.add(durationMs.coerceAtLeast(0)) else captureFailures++
    }

    @Synchronized
    fun exportText(): String {
        fun line(label: String, value: LatencySnapshot?): String =
            value?.let { "$label: ${it.samples} 次，p50 ${it.p50} ms / p95 ${it.p95} ms / 最大 ${it.max} ms" }
                ?: "$label: 暂无样本"
        return listOf(
            "PortraitCoach 本机诊断（不上传）",
            line("姿态帧开始→回调", poseWindow.snapshot()),
            line("回调→构图提示", guidanceWindow.snapshot()),
            line("拍照→保存", captureWindow.snapshot()),
            "姿态处理失败 $poseFailures 次 · 拍照失败 $captureFailures 次",
        ).joinToString("\n")
    }
}
