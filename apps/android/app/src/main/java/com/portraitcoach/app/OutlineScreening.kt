package com.portraitcoach.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class OutlineStatus(val label: String) {
    READY("已提取人物轮廓"),
    NO_POSE("未完整识别人物，可手动标点"),
    NO_OUTLINE("未提取到清晰轮廓"),
    NO_PREVIEW("仅可查看原帖"),
    UNAVAILABLE("预览或检测失败，可重试"),
}

internal data class CheckedInspiration(val item: SocialInspirationItem, val status: OutlineStatus) {
    val ready get() = status == OutlineStatus.READY
}

// A valid pose alone also allows the editor to draw a generic guide. Only count a
// measured contour that spans the detected torso, not a tiny mask or detail stroke.
internal fun outlineStatus(reference: ImportedReference?): OutlineStatus {
    if (reference == null || reference.template.height < .2f) return OutlineStatus.NO_POSE
    val joints = reference.shape.joints
    val shoulders = (joints.getValue(Joint.LEFT_SHOULDER).y + joints.getValue(Joint.RIGHT_SHOULDER).y) / 2
    val hips = (joints.getValue(Joint.LEFT_HIP).y + joints.getValue(Joint.RIGHT_HIP).y) / 2
    val center = reference.template.center.x
    val span = kotlin.math.abs(hips - shoulders)
    val tolerance = maxOf(.03f, span * .2f)
    val found = reference.personLines.any { line ->
        if (line.detail || line.points.size < 8) return@any false
        val top = line.points.minOf { it.y }
        val bottom = line.points.maxOf { it.y }
        val left = line.points.minOf { it.x }
        val right = line.points.maxOf { it.x }
        top <= minOf(shoulders, hips) + tolerance && bottom >= maxOf(shoulders, hips) - tolerance &&
            bottom - top >= .12f && right - left >= .04f && center in (left - tolerance)..(right + tolerance)
    }
    return if (found) OutlineStatus.READY else OutlineStatus.NO_OUTLINE
}

/** Two preview downloads at most. The phone serializes the actual ML inference. */
internal suspend fun screenBatch(
    items: List<SocialInspirationItem>,
    screen: suspend (SocialInspirationItem) -> OutlineStatus,
    publish: (CheckedInspiration) -> Unit,
) = coroutineScope {
    for (pair in items.chunked(2)) {
        val jobs = pair.map { item ->
            async {
                val status = if (item.previewUrl == null) OutlineStatus.NO_PREVIEW else try {
                    screen(item)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    OutlineStatus.UNAVAILABLE
                }
                CheckedInspiration(item, status)
            }
        }
        for (job in jobs) {
            val checked = job.await()
            currentCoroutineContext().ensureActive()
            publish(checked)
        }
    }
}
