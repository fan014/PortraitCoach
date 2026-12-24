package com.portraitcoach.app

enum class Joint { NOSE, LEFT_EYE, RIGHT_EYE, LEFT_EAR, RIGHT_EAR,
    LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_ELBOW, RIGHT_ELBOW, LEFT_WRIST, RIGHT_WRIST,
    LEFT_HIP, RIGHT_HIP, LEFT_KNEE, RIGHT_KNEE, LEFT_ANKLE, RIGHT_ANKLE }

enum class CameraFacing(val title: String) {
    BACK("后置"), FRONT("前置，镜像预览");
    fun next() = if (this == BACK) FRONT else BACK
}

private fun opposite(joint: Joint): Joint = when {
    joint.name.startsWith("LEFT_") -> Joint.valueOf(joint.name.replaceFirst("LEFT_", "RIGHT_"))
    joint.name.startsWith("RIGHT_") -> Joint.valueOf(joint.name.replaceFirst("RIGHT_", "LEFT_"))
    else -> joint
}

/** Only trustworthy, finite points are stored here. Missing joints stay missing. */
data class PoseShape(val joints: Map<Joint, GuidePoint>) {
    /** Mirrors the image. This also swaps anatomical labels. */
    fun mirrored() = PoseShape(joints.map { (joint, point) ->
        opposite(joint) to point.mirrored()
    }.toMap())

    /**
     * CameraX already maps analysis pixels into a mirrored front preview. The
     * displayed pixels do not move, but anatomical labels must be exchanged
     * when comparing with a reference photo that the user sees as-is.
     */
    fun withMirroredLabels() = PoseShape(joints.map { (joint, point) ->
        opposite(joint) to point
    }.toMap())
}

/** Preview coordinates are already transformed by CameraX; only labels follow the mirror. */
fun PoseShape.forCameraPreview(facing: CameraFacing): PoseShape =
    if (facing == CameraFacing.FRONT) withMirroredLabels() else this

/** The front preview is mirrored by CameraX; ImageCapture bytes are not, so save a mirrored copy. */
fun CameraFacing.requiresSavedImageMirror(): Boolean = this == CameraFacing.FRONT

val limbChains = listOf(
    listOf(Joint.LEFT_SHOULDER, Joint.LEFT_ELBOW, Joint.LEFT_WRIST),
    listOf(Joint.RIGHT_SHOULDER, Joint.RIGHT_ELBOW, Joint.RIGHT_WRIST),
    listOf(Joint.LEFT_HIP, Joint.LEFT_KNEE, Joint.LEFT_ANKLE),
    listOf(Joint.RIGHT_HIP, Joint.RIGHT_KNEE, Joint.RIGHT_ANKLE),
)

fun referenceShape(guide: PracticeGuide): PoseShape {
    guide.reference?.let { return if (guide.mirrored) it.shape.mirrored() else it.shape }
    val center = guide.template.center
    val h = guide.template.height
    fun p(x: Float, y: Float) = GuidePoint(center.x + x * h, center.y + (y - .5f) * h)
    val neutral = mapOf(
        Joint.NOSE to p(0f, .09f),
        Joint.LEFT_SHOULDER to p(.11f, .23f), Joint.RIGHT_SHOULDER to p(-.11f, .23f),
        Joint.LEFT_ELBOW to p(.15f, .39f), Joint.RIGHT_ELBOW to p(-.15f, .39f),
        Joint.LEFT_WRIST to p(.17f, .54f), Joint.RIGHT_WRIST to p(-.17f, .54f),
        Joint.LEFT_HIP to p(.065f, .52f), Joint.RIGHT_HIP to p(-.065f, .52f),
        Joint.LEFT_KNEE to p(.075f, .72f), Joint.RIGHT_KNEE to p(-.075f, .72f),
        Joint.LEFT_ANKLE to p(.09f, .93f), Joint.RIGHT_ANKLE to p(-.09f, .93f),
    )
    // Self-owned practice templates use distinct skeleton targets, not only prose.
    val pose = PoseShape(when (guide.templateIndex) {
        1 -> neutral + mapOf(
            // "留白站姿": one hand rests near the waist, the other arm is relaxed.
            Joint.LEFT_ELBOW to p(.21f, .40f), Joint.LEFT_WRIST to p(.06f, .58f),
        )
        2 -> neutral + mapOf(
            // "环境人像": one hand on the hip, looking into the scene.
            Joint.RIGHT_ELBOW to p(-.25f, .40f), Joint.RIGHT_WRIST to p(-.05f, .56f),
            Joint.LEFT_ELBOW to p(.16f, .40f), Joint.LEFT_WRIST to p(.18f, .55f),
        )
        else -> neutral
    })
    return if (guide.mirrored) pose.mirrored() else pose
}

/** Limited to the explicit neutral-arm template; no invented judgement for other poses. */
fun neutralArmCue(shape: PoseShape?): String {
    val points = shape?.joints ?: return "请让双肩、手肘和双手清楚入画"
    val required = listOf(Joint.LEFT_SHOULDER, Joint.RIGHT_SHOULDER, Joint.LEFT_ELBOW,
        Joint.RIGHT_ELBOW, Joint.LEFT_WRIST, Joint.RIGHT_WRIST, Joint.LEFT_HIP, Joint.RIGHT_HIP)
    if (required.any { points[it] == null }) return "请让双肩、手肘和双手清楚入画"
    val shoulderY = (points.getValue(Joint.LEFT_SHOULDER).y + points.getValue(Joint.RIGHT_SHOULDER).y) / 2
    val hipY = (points.getValue(Joint.LEFT_HIP).y + points.getValue(Joint.RIGHT_HIP).y) / 2
    val torso = hipY - shoulderY
    if (torso < .05f) return "当前角度不便判断手臂，请自行确认动作"
    for ((shoulder, elbow, wrist) in limbChains.take(2)) {
        val s = points.getValue(shoulder)
        val e = points.getValue(elbow)
        val w = points.getValue(wrist)
        if (e.y < s.y + torso * .2f || w.y < s.y + torso * .6f)
            return "让双臂自然垂下，双手稍低于腰部"
    }
    return "双臂位置合适，放松肩膀，表情自然时拍摄"
}
