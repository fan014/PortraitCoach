package com.portraitcoach.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeDiagnosticsTest {
    @Test fun latencyWindowIsBoundedAndReportsNearestRankPercentiles() {
        val window = LatencyWindow(capacity = 4)
        listOf(100L, 200L, 300L, 400L, 500L).forEach(window::add)
        val snapshot = window.snapshot()!!
        assertEquals(4, snapshot.samples)
        assertEquals(300L, snapshot.p50)
        assertEquals(500L, snapshot.p95)
        assertEquals(500L, snapshot.max)
        window.add(10)
        assertEquals(500L, window.snapshot()!!.max)
    }

    @Test fun diagnosticsSeparatesFrameLatencyFromGuidanceLatency() {
        val diagnostics = RuntimeDiagnostics()
        val shape = referenceShape(PracticeGuide())
        val observation = PoseObservation(
            timestamp = 100, box = SubjectBox(.4f, .1f, .6f, .9f), confidence = 1f,
            shape = shape, capturedAt = 100, deliveredAt = 260,
        )
        diagnostics.recordObservation(observation, guidanceAt = 310)
        val text = diagnostics.exportText()
        assertTrue(text.contains("姿态帧开始→回调: 1 次，p50 160 ms"))
        assertTrue(text.contains("回调→构图提示: 1 次，p50 50 ms"))
    }

    @Test fun failedOperationsAreCountedWithoutPollutingLatencySamples() {
        val diagnostics = RuntimeDiagnostics()
        diagnostics.recordObservation(PoseObservation(100, null, 0f, error = true), guidanceAt = 110)
        diagnostics.recordCapture(120, success = false)
        val text = diagnostics.exportText()
        assertTrue(text.contains("姿态帧开始→回调: 暂无样本"))
        assertTrue(text.contains("拍照→保存: 暂无样本"))
        assertTrue(text.contains("姿态处理失败 1 次 · 拍照失败 1 次"))
    }
}
