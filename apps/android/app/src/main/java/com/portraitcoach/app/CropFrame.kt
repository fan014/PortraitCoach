package com.portraitcoach.app

import kotlin.math.abs
import kotlin.math.min

/** Coordinates are relative to the full, unletterboxed source image. */
internal data class CropFrame(
    val x: ClosedFloatingPointRange<Float> = 0f..1f,
    val y: ClosedFloatingPointRange<Float> = 0f..1f,
) {
    data class Handle(val dx: Int, val dy: Int)

    fun hit(u: Float, v: Float, rx: Float, ry: Float): Handle? {
        fun edge(value: Float, span: ClosedFloatingPointRange<Float>, slop: Float): Int {
            val radius = min(slop, (span.endInclusive - span.start) / 3f)
            return when {
                abs(value - span.start) <= radius -> -1
                abs(value - span.endInclusive) <= radius -> 1
                else -> 0
            }
        }
        val h = Handle(edge(u, x, rx), edge(v, y, ry))
        return h.takeIf { (u in x || h.dx != 0) && (v in y || h.dy != 0) }
    }

    fun drag(handle: Handle, du: Float, dv: Float): CropFrame {
        val move = handle == Handle(0, 0)
        fun adjust(span: ClosedFloatingPointRange<Float>, edge: Int, delta: Float): ClosedFloatingPointRange<Float> {
            if (delta == 0f || (!move && edge == 0)) return span
            val lo = span.start
            val hi = span.endInclusive
            // Leave room for rounding when the draft validates the span after subtraction.
            val limit = ReferenceDraft.MIN_CROP_SPAN + 0.000001f
            if (edge < 0) return (lo + delta).coerceIn(0f, (hi - limit).coerceAtLeast(0f))..hi
            if (edge > 0) return lo..(hi + delta).coerceIn((lo + limit).coerceAtMost(1f), 1f)
            val width = (hi - lo).coerceAtLeast(limit)
            val start = (lo + delta).coerceIn(0f, 1f - width)
            return start..(start + width).coerceAtMost(1f)
        }
        return CropFrame(adjust(x, handle.dx, du), adjust(y, handle.dy, dv))
    }
}
