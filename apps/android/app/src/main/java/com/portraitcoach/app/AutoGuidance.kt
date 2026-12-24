package com.portraitcoach.app

import kotlin.math.abs

data class SubjectBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2
    val height get() = bottom - top
    val valid get() = listOf(left, top, right, bottom).all { it.isFinite() } && right > left && bottom > top
}

data class PoseObservation(val timestamp: Long, val box: SubjectBox?, val confidence: Float,
                           val points: List<GuidePoint> = emptyList(), val error: Boolean = false,
                           val shape: PoseShape? = null,
                           /** Frame start on elapsedRealtime, used for latency only. */
                           val capturedAt: Long = timestamp,
                           /** Callback delivery time on elapsedRealtime, used for freshness and latency. */
                           val deliveredAt: Long = timestamp)
data class AutoCue(val text: String, val aligned: Boolean = false)

/** Inverse of the clockwise rotation supplied to ML Kit; result is raw buffer pixels. */
fun uprightToBuffer(x: Float, y: Float, width: Int, height: Int, rotation: Int): GuidePoint = when (rotation) {
    0 -> GuidePoint(x, y)
    90 -> GuidePoint(y, height - x)
    180 -> GuidePoint(width - x, height - y)
    270 -> GuidePoint(width - y, x)
    else -> throw IllegalArgumentException("Rotation must be a multiple of 90")
}

/** Geometry-only composition aid, never an aesthetic score or an automatic shutter. */
class AutoGuidance {
    private var candidate = ""
    private var candidateSince = 0L
    private var shown = AutoCue("寻找人物，请让头部和双脚入画")
    private var shownAt = 0L
    private var alignedSince: Long? = null
    private var previous: SubjectBox? = null

    fun update(observation: PoseObservation?, template: CompositionTemplate, mirror: Boolean, now: Long,
               poseReference: PoseShape? = null): AutoCue {
        val box = observation?.box
        fun reset(text: String): AutoCue {
            candidate = ""
            alignedSince = null
            previous = null
            shown = AutoCue(text)
            shownAt = now
            return shown
        }
        if (observation?.error == true) return reset("检测暂不可用，可关闭自动辅助继续拍摄")
        if (observation == null || now - observation.deliveredAt !in 0..500)
            return reset("等待新的检测画面，请保持手机平稳")
        if (box == null) return reset("寻找人物，请让头部和双脚入画")
        if (!box.valid || !observation.confidence.isFinite() || observation.confidence < .6f)
            return reset("人物被遮挡或不够清楚，请让头部和双脚入画")
        val poseCheck = poseReference?.let { PoseGuidance.assess(it, observation.shape) }
        if (poseCheck?.missing == true) {
            alignedSince = null
            candidate = ""
            shown = AutoCue(poseCheck.cue)
            shownAt = now
            return shown
        }
        val old = previous
        previous = box
        if (old != null && (abs(old.x - box.x) > .20f || abs(old.y - box.y) > .20f)) {
            val cue = reset("人物位置变化较大，请稍停片刻")
            previous = box
            return cue
        }
        val anchor = template.anchor(mirror)
        // Wider exit tolerance avoids rapidly losing alignment around the entry boundary.
        val tolerance = if (shown.aligned) .075f else .05f
        val heightTolerance = if (shown.aligned) .12f else .09f
        val next = when {
            box.left < 0 || box.right > 1 || box.top < 0 || box.bottom > 1 -> "请让头部和双脚完整入画"
            box.x < anchor.x - tolerance -> "把人物放到画面更右侧"
            box.x > anchor.x + tolerance -> "把人物放到画面更左侧"
            box.y < anchor.y - tolerance -> "把人物放到画面更下方"
            box.y > anchor.y + tolerance -> "把人物放到画面更上方"
            box.height < template.height - heightTolerance -> "让人物在画面中更大一些，可适当变焦"
            box.height > template.height + heightTolerance -> "让人物在画面中更小一些，可适当缩小变焦"
            else -> ""
        }
        if (next.isEmpty()) {
            candidate = ""
            if (alignedSince == null) alignedSince = now
            if (poseCheck != null && now - alignedSince!! >= 800) {
                shown = if (poseCheck.matched) AutoCue("构图已稳定 · ${poseCheck.cue}", true) else AutoCue(poseCheck.cue, false)
                return shown
            }
            val poseCue = if (template.checkNeutralArms) neutralArmCue(observation.shape) else template.pose
            shown = if (now - alignedSince!! >= 800) AutoCue("构图已稳定 · $poseCue", true)
                    else AutoCue("构图接近了，请保持片刻")
            return shown
        }
        alignedSince = null
        // A bad frame must immediately revoke the ready state, even during text cooldown.
        if (shown.aligned) shown = AutoCue("构图有变化，请稍作调整")
        if (candidate != next) { candidate = next; candidateSince = now }
        if (now - candidateSince >= 500 && now - shownAt >= 2000) {
            shown = AutoCue(next)
            shownAt = now
        }
        return shown
    }
}
