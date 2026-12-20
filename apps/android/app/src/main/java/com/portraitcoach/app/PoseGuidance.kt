package com.portraitcoach.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

data class PoseGuidanceResult(
    val matched: Boolean,
    val cue: String,
    val missing: Boolean = false,
)

/**
 * Geometry-only comparison of the imported reference pose and the live pose.
 *
 * Coordinates are expressed in a body-local frame (shoulder midpoint origin,
 * torso length unit, axes following the torso). This removes the user's
 * position and subject size from the pose comparison; composition placement is
 * still handled separately by [AutoGuidance]. It deliberately does not judge
 * fingers, facial expression, clothing or aesthetic quality.
 */
object PoseGuidance {
    private data class LocalFrame(
        val originX: Float, val originY: Float,
        val downX: Float, val downY: Float,
        val rightX: Float, val rightY: Float,
        val scale: Float,
    ) {
        fun project(point: GuidePoint): Pair<Float, Float> {
            val vx = (point.x - originX) / scale
            val vy = (point.y - originY) / scale
            return (vx * rightX + vy * rightY) to (vx * downX + vy * downY)
        }
    }

    private data class Adjustment(
        val priority: Int,
        val magnitude: Float,
        val cue: String,
        val missing: Boolean = false,
    )

    private fun midpoint(a: GuidePoint, b: GuidePoint) = GuidePoint((a.x + b.x) / 2f, (a.y + b.y) / 2f)

    private fun frame(shape: PoseShape): LocalFrame? {
        val ls = shape.joints[Joint.LEFT_SHOULDER] ?: return null
        val rs = shape.joints[Joint.RIGHT_SHOULDER] ?: return null
        val lh = shape.joints[Joint.LEFT_HIP] ?: return null
        val rh = shape.joints[Joint.RIGHT_HIP] ?: return null
        val shoulders = midpoint(ls, rs)
        val hips = midpoint(lh, rh)
        val dx = hips.x - shoulders.x
        val dy = hips.y - shoulders.y
        val length = hypot(dx, dy)
        if (!length.isFinite() || length < .035f) return null
        val downX = dx / length
        val downY = dy / length
        // For an upright torso, down=(0,1) and right=(1,0).
        return LocalFrame(shoulders.x, shoulders.y, downX, downY, downY, -downX, length)
    }

    private fun sideLabel(reference: PoseShape, primary: Joint, secondary: Joint, oppositePrimary: Joint, oppositeSecondary: Joint): String {
        fun averageX(a: Joint, b: Joint): Float? {
            val values = listOfNotNull(reference.joints[a]?.x, reference.joints[b]?.x)
            return if (values.isEmpty()) null else values.average().toFloat()
        }
        val left = averageX(primary, secondary)
        val right = averageX(oppositePrimary, oppositeSecondary)
        return if (left != null && right != null && left <= right) "画面左侧" else "画面右侧"
    }

    private fun compareLocal(
        reference: PoseShape, actual: PoseShape,
        referenceFrame: LocalFrame, actualFrame: LocalFrame,
        joint: Joint, side: String,
        xTolerance: Float, yTolerance: Float,
        verticalCue: (String, Boolean) -> String, horizontalCue: (String, Boolean) -> String,
        priority: Int,
    ): Adjustment? {
        val target = reference.joints[joint] ?: return null
        val live = actual.joints[joint] ?: return null
        val ref = referenceFrame.project(target)
        val now = actualFrame.project(live)
        val dx = now.first - ref.first
        val dy = now.second - ref.second
        val nx = abs(dx) / xTolerance
        val ny = abs(dy) / yTolerance
        if (nx <= 1f && ny <= 1f) return null
        val magnitude = sqrt(nx * nx + ny * ny)
        // Positive dy means the live joint is lower than the reference.
        return if (ny >= nx) {
            Adjustment(priority, magnitude, verticalCue(side, dy > 0f))
        } else {
            Adjustment(priority, magnitude, horizontalCue(side, dx > 0f))
        }
    }

    fun assess(reference: PoseShape, actual: PoseShape?): PoseGuidanceResult {
        val actualShape = actual
        if (actualShape == null || actualShape.joints.isEmpty())
            return PoseGuidanceResult(false, "让双肩和腰部清楚入画，才能对照姿势", missing = true)
        val referenceFrame = frame(reference)
            ?: return PoseGuidanceResult(false, "参考图缺少肩部或腰部，请重新导入清晰的单人照片", missing = true)
        val actualFrame = frame(actualShape)
            ?: return PoseGuidanceResult(false, "让双肩和腰部清楚入画，才能对照姿势", missing = true)

        val adjustments = mutableListOf<Adjustment>()
        var references = 0

        data class LimbSpec(
            val sideJoint: Joint, val middleJoint: Joint, val endJoint: Joint,
            val oppositeSide: Joint, val oppositeMiddle: Joint, val oppositeEnd: Joint,
            val noun: String, val missingNoun: String,
            val endX: Float, val endY: Float, val middleX: Float, val middleY: Float,
        )
        val limbs = listOf(
            LimbSpec(Joint.LEFT_SHOULDER, Joint.LEFT_ELBOW, Joint.LEFT_WRIST,
                Joint.RIGHT_SHOULDER, Joint.RIGHT_ELBOW, Joint.RIGHT_WRIST,
                "手", "手", .30f, .32f, .38f, .34f),
            LimbSpec(Joint.RIGHT_SHOULDER, Joint.RIGHT_ELBOW, Joint.RIGHT_WRIST,
                Joint.LEFT_SHOULDER, Joint.LEFT_ELBOW, Joint.LEFT_WRIST,
                "手", "手", .30f, .32f, .38f, .34f),
            LimbSpec(Joint.LEFT_HIP, Joint.LEFT_KNEE, Joint.LEFT_ANKLE,
                Joint.RIGHT_HIP, Joint.RIGHT_KNEE, Joint.RIGHT_ANKLE,
                "脚", "脚", .38f, .34f, .42f, .38f),
            LimbSpec(Joint.RIGHT_HIP, Joint.RIGHT_KNEE, Joint.RIGHT_ANKLE,
                Joint.LEFT_HIP, Joint.LEFT_KNEE, Joint.LEFT_ANKLE,
                "脚", "脚", .38f, .34f, .42f, .38f),
        )
        for (limb in limbs) {
            val side = sideLabel(reference, limb.sideJoint, limb.endJoint, limb.oppositeSide, limb.oppositeEnd)
            val referenceHasEnd = reference.joints[limb.endJoint] != null
            val referenceHasMiddle = reference.joints[limb.middleJoint] != null
            if (!referenceHasEnd && !referenceHasMiddle) continue
            references++
            val liveHasEnd = actualShape.joints[limb.endJoint] != null
            val liveHasMiddle = actualShape.joints[limb.middleJoint] != null
            if (referenceHasEnd && !liveHasEnd) {
                adjustments += Adjustment(3, 10f, "${side}的${limb.missingNoun}未完整入画，请让${if (limb.noun == "手") "整条手臂" else "腿和脚"}露出", missing = true)
                continue
            }
            if (referenceHasEnd) {
                compareLocal(
                    reference, actualShape, referenceFrame, actualFrame, limb.endJoint, side,
                    limb.endX, limb.endY,
                    verticalCue = { who, liveLower ->
                        if (limb.noun == "手") "${who}的手再${if (liveLower) "抬高" else "放低"}一些"
                        else "${who}的脚再${if (liveLower) "抬高" else "放低"}一些（站稳或调整站姿）"
                    },
                    horizontalCue = { who, liveRight ->
                        "${who}的${limb.noun}再向画面${if (liveRight) "左" else "右"}侧移一点"
                    },
                    priority = 2,
                )?.let { adjustments += it }
            }
            if (referenceHasMiddle && liveHasMiddle) {
                compareLocal(
                    reference, actualShape, referenceFrame, actualFrame, limb.middleJoint, side,
                    limb.middleX, limb.middleY,
                    verticalCue = { who, liveLower ->
                        if (limb.noun == "手") "${who}的手肘再${if (liveLower) "抬高" else "放低"}一点"
                        else "${who}的膝盖再${if (liveLower) "抬高" else "放低"}一点"
                    },
                    horizontalCue = { who, liveRight ->
                        "${who}的${if (limb.noun == "手") "手肘" else "膝盖"}再向画面${if (liveRight) "左" else "右"}侧移一点"
                    },
                    priority = 1,
                )?.let { adjustments += it }
            }
        }
        if (references == 0)
            return PoseGuidanceResult(true, "参考图缺少可对照的四肢关键点，请按轮廓对齐")
        val worst = adjustments.maxWithOrNull(compareBy<Adjustment> { it.priority }.thenBy { it.magnitude })
            ?: return PoseGuidanceResult(true, "姿势已接近参考 · 保持自然，可以拍摄")
        return PoseGuidanceResult(false, worst.cue, missing = worst.missing)
    }
}
