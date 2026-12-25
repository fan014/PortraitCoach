package com.portraitcoach.app

internal data class SketchCrop(
    val source: String,
    val horizontal: ClosedFloatingPointRange<Float>,
    val vertical: ClosedFloatingPointRange<Float>
)

/** One explicit upload action applies only to the current crop. */
internal class SketchConsent(private val crop: SketchCrop) {
    private var closed = false

    fun cancel() { closed = true }

    fun consume(current: SketchCrop, rightsConfirmed: Boolean): Boolean {
        if (closed || !rightsConfirmed) return false
        closed = true
        return current == crop
    }
}
