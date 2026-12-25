package com.portraitcoach.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorReportTest {
    @After fun clearLog() {
        DebugLog.clear()
    }

    @Test fun reportIncludesFailureAndRecentRequests() {
        DebugLog.record("http", "→ GET /v1/jobs/job-1")
        DebugLog.record("job", "任务失败 job=job-1 code=JOB_EXPIRED message=处理时间过长")
        val text = formatErrorReport(
            linkedMapOf(
                "生成时间" to "2026-12-18 16:00:00.000",
                "应用版本" to "0.18.0 (versionCode 19, debug)",
                "API 地址" to "https://60.205.244.91",
                "行程" to "乌镇两日",
            ),
            BusinessApiError(422, "JOB_EXPIRED", "搜索任务失败，请重新搜索或直接拍摄",
                requestId = "request-1", fromJob = true),
            DebugLog.snapshot(),
        )

        assertTrue(text.contains("0.18.0"))
        assertTrue(text.contains("https://60.205.244.91"))
        assertTrue(text.contains("任务结果: failed"))
        assertTrue(text.contains("错误码: JOB_EXPIRED"))
        assertTrue(text.contains("request_id: request-1"))
        assertTrue(text.contains("/v1/jobs/job-1"))
        assertTrue(text.contains("乌镇两日"))
        assertTrue(text.contains("=== 报告结束 ==="))
    }

    @Test fun ringBufferKeepsLatestEntriesOnly() {
        repeat(DebugLog.MAX_ENTRIES + 5) { DebugLog.record("test", "line-$it") }
        val logs = DebugLog.snapshot()

        assertEquals(DebugLog.MAX_ENTRIES, logs.size)
        assertFalse(logs.any { it.endsWith("line-0") })
        assertTrue(logs.last().endsWith("line-${DebugLog.MAX_ENTRIES + 4}"))
    }

    @Test fun requestPathLoggingKeepsPathAndQueryOnly() {
        assertEquals("/v1/jobs/job-1?cursor=next", loggablePath("https://60.205.244.91/v1/jobs/job-1?cursor=next"))
        assertEquals("/v1/sessions", loggablePath("https://60.205.244.91/v1/sessions"))
        assertEquals("<invalid-url>", loggablePath("not a url"))
    }

    @Test fun manualReportWithoutFailureIsMarked() {
        val text = formatErrorReport(mapOf("应用版本" to "0.18.0"), null, emptyList())

        assertTrue(text.contains("无未处理异常"))
        assertTrue(text.contains("(无日志)"))
    }
}