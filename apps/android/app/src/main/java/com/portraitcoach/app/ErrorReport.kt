package com.portraitcoach.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.net.URI
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object DebugLog {
    internal const val MAX_ENTRIES = 200
    private val entries = ArrayDeque<String>()
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

    fun record(tag: String, message: String) {
        val line = "${LocalDateTime.now().format(timeFormat)} [$tag] ${message.take(4000)}"
        synchronized(entries) {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
    }

    fun snapshot(): List<String> = synchronized(entries) { entries.toList() }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}

internal fun loggablePath(url: String): String = runCatching {
    val uri = URI(url)
    buildString {
        append(uri.rawPath?.takeIf { it.isNotBlank() } ?: "/")
        uri.rawQuery?.let { append('?').append(it) }
    }
}.getOrDefault("<invalid-url>")

internal fun formatErrorReport(meta: Map<String, String>, failure: Throwable?, logs: List<String>): String = buildString {
    appendLine("=== PortraitCoach 调试错误报告 ===")
    meta.forEach { (name, value) -> appendLine("$name: $value") }
    appendLine()
    appendLine("--- 异常信息 ---")
    if (failure == null) {
        appendLine("无未处理异常（手动导出调试日志）")
    } else {
        appendLine("异常类型: ${failure.javaClass.name}")
        appendLine("异常消息: ${failure.message ?: "(无)"}")
        if (failure is BusinessApiError) {
            if (failure.fromJob) appendLine("任务结果: failed") else appendLine("HTTP 状态: ${failure.status}")
            appendLine("错误码: ${failure.code.ifBlank { "(空)" }}")
            failure.requestId?.let { appendLine("request_id: $it") }
        }
        appendLine("堆栈:")
        appendLine(failure.stackTraceToString())
    }
    appendLine()
    appendLine("--- 操作日志（最近 ${logs.size} 条）---")
    if (logs.isEmpty()) appendLine("(无日志)") else logs.forEach { appendLine(it) }
    appendLine("=== 报告结束 ===")
}

object ErrorReporter {
    private val fileTimeFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)
    private val displayTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun build(context: Context, failure: Throwable?, details: Map<String, String> = emptyMap()): String {
        val meta = linkedMapOf(
            "生成时间" to LocalDateTime.now().format(displayTimeFormat),
            "应用版本" to "${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})",
            "包名" to context.packageName,
            "设备" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "系统" to "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "API 地址" to BuildConfig.API_ORIGIN,
        )
        details.forEach { (name, value) -> meta[name] = value }
        return formatErrorReport(meta, failure, DebugLog.snapshot())
    }

    fun saveToDownloads(context: Context, report: String): Uri {
        val resolver = context.contentResolver
        val fileName = "portraitcoach-error-${LocalDateTime.now().format(fileTimeFormat)}.txt"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PortraitCoach")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("无法创建错误报告文件")
        try {
            resolver.openOutputStream(uri)?.use { it.write(report.toByteArray(Charsets.UTF_8)) }
                ?: error("无法写入错误报告文件")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (failure: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
    }

    fun share(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "PortraitCoach 错误报告")
            putExtra(Intent.EXTRA_TEXT, "PortraitCoach 调试错误报告，详见附件。")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "分享错误报告"))
    }
}