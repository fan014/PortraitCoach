package com.portraitcoach.app

import kotlin.math.hypot

data class DisplayPose(val shape: PoseShape, val opacity: Float)

/** Display-only smoothing. Held joints must never be passed to readiness rules. */
class DisplayPoseFilter {
    private val joints = mutableMapOf<Joint, Pair<GuidePoint, Long>>()
    private var lastFrame = -1L
    fun clear() { joints.clear(); lastFrame = -1 }
    fun accept(observation: PoseObservation) {
        if (observation.timestamp <= lastFrame) return
        lastFrame = observation.timestamp
        if (observation.error) { joints.clear(); return }
        val fresh = observation.shape?.joints ?: return
        val shoulder = fresh[Joint.LEFT_SHOULDER]
        val previous = joints[Joint.LEFT_SHOULDER]?.first
        if (shoulder != null && previous != null && hypot(shoulder.x - previous.x, shoulder.y - previous.y) > .2f)
            joints.clear()
        fresh.forEach { (joint, point) ->
            if (point.x !in 0f..1f || point.y !in 0f..1f) return@forEach
            val old = joints[joint]
            val p = if (old == null || observation.timestamp - old.second > 700) point else
                GuidePoint(old.first.x + (point.x - old.first.x) * .4f,
                    old.first.y + (point.y - old.first.y) * .4f)
            joints[joint] = p to observation.timestamp
        }
    }
    fun sample(now: Long): DisplayPose? {
        val visible = joints.filterValues { now - it.second in 0..700 }
        val core = listOf(Joint.LEFT_SHOULDER, Joint.RIGHT_SHOULDER, Joint.LEFT_HIP, Joint.RIGHT_HIP)
        if (core.count { visible.containsKey(it) } < 3) return null
        val age = core.mapNotNull { visible[it]?.second }.minOrNull()?.let { now - it } ?: return null
        val opacity = if (age <= 300) 1f else ((700 - age) / 400f).coerceIn(0f, 1f)
        return DisplayPose(PoseShape(visible.mapValues { it.value.first }), opacity)
    }
}

/** Camera feedback must not move a thumb owned by an active gesture or pending request. */
class ZoomInteraction(initial: Float = 1f) {
    var value = initial; private set
    var dragging = false; private set
    var pending = false; private set
    fun drag(value: Float) { dragging = true; pending = true; this.value = value }
    fun release() { dragging = false }
    fun feedback(value: Float) {
        if (!dragging && pending && kotlin.math.abs(value - this.value) < .01f) pending = false
        if (!dragging && !pending) this.value = value
    }
    fun complete(actual: Float) { pending = false; if (!dragging) value = actual }
}
