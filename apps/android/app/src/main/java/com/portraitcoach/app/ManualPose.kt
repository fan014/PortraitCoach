package com.portraitcoach.app

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.min

internal val manualTargets = listOf(
    Joint.NOSE to "鼻尖或面部中心", Joint.LEFT_SHOULDER to "人物左肩",
    Joint.RIGHT_SHOULDER to "人物右肩", Joint.LEFT_HIP to "人物左胯", Joint.RIGHT_HIP to "人物右胯",
)

internal fun manualPose(points: List<GuidePoint>): PoseShape? {
    if (points.size != manualTargets.size || points.any { it.x !in 0f..1f || it.y !in 0f..1f }) return null
    if (points.maxOf { it.y } - points.minOf { it.y } < .05f) return null
    if (points[1] == points[2] || points[3] == points[4]) return null
    return PoseShape(manualTargets.mapIndexed { i, target -> target.first to points[i] }.toMap())
}

internal class ManualPoseRequest(val image: Bitmap) {
    val answer = CompletableDeferred<PoseShape>()
}

internal class ManualPosePicker {
    var request by mutableStateOf<ManualPoseRequest?>(null)
        private set
    suspend fun ask(image: Bitmap): PoseShape {
        val next = ManualPoseRequest(image)
        request = next
        try { return next.answer.await() }
        finally { request = null }
    }
}

@Composable
internal fun rememberManualPosePicker(): ManualPosePicker {
    val picker = remember { ManualPosePicker() }
    picker.request?.let { request ->
        val image = remember(request) { request.image.asImageBitmap() }
        var points by remember(request) { mutableStateOf(emptyList<GuidePoint>()) }
        val pose = manualPose(points)
        fun cancel() { request.answer.cancel() }
        Dialog(onDismissRequest = ::cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            EditorLayout(actions = {
                OutlinedButton(onClick = ::cancel, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(onClick = { pose?.let { request.answer.complete(it) } },
                    enabled = pose != null, modifier = Modifier.weight(2f)) { Text("进入编辑") }
            }) {
                Text("手动定位人物", style = MaterialTheme.typography.titleLarge)
                Text("未能自动识别完整姿势。请在图上标出面部、双肩和两侧胯部，左右以人物自身为准。",
                    style = MaterialTheme.typography.bodySmall)
                Text(manualTargets.getOrNull(points.size)?.let { "第 ${points.size + 1}/5 步 · 点选${it.second}" }
                    ?: if (pose == null) "标记太近，请撤销后重新点选" else "定位完成，可继续编辑",
                    color = MaterialTheme.colorScheme.primary)
                Canvas(Modifier.fillMaxWidth().weight(1f).pointerInput(image) {
                    detectTapGestures { tap ->
                        val scale = min(size.width.toFloat() / image.width, size.height.toFloat() / image.height)
                        if (scale <= 0f || points.size >= manualTargets.size) return@detectTapGestures
                        val x = (tap.x - size.width / 2f) / (image.width * scale) + .5f
                        val y = (tap.y - size.height / 2f) / (image.height * scale) + .5f
                        if (x in 0f..1f && y in 0f..1f) points = points + GuidePoint(x, y)
                    }
                }) {
                    val scale = min(size.width / image.width, size.height / image.height)
                    val w = image.width * scale
                    val h = image.height * scale
                    val left = (size.width - w) / 2
                    val top = (size.height - h) / 2
                    drawImage(image, dstOffset = IntOffset(left.toInt(), top.toInt()),
                        dstSize = IntSize(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1)))
                    points.forEach {
                        val at = androidx.compose.ui.geometry.Offset(left + w * it.x, top + h * it.y)
                        drawCircle(Color.Black, 7.dp.toPx(), at)
                        drawCircle(Color(0xFF75F9D1), 5.dp.toPx(), at)
                    }
                }
                Row {
                    TextButton(enabled = points.isNotEmpty(), onClick = { points = points.dropLast(1) }) { Text("撤销上一步") }
                    TextButton(enabled = points.isNotEmpty(), onClick = { points = emptyList() }) { Text("重新标记") }
                }
            }
        }
    }
    return picker
}
