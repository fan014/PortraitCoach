package com.portraitcoach.app

import android.graphics.Bitmap
import kotlin.math.abs

/** Older exported drawings have no pose index. Trace only sparse monochrome ink on white. */
internal fun sketchStrokes(bitmap: Bitmap): List<PersonLine> {
    val factor = minOf(1f, 640f / maxOf(bitmap.width, bitmap.height))
    val w = (bitmap.width * factor).toInt().coerceAtLeast(1)
    val h = (bitmap.height * factor).toInt().coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
    val pixels = IntArray(w * h)
    try { small.getPixels(pixels, 0, w, 0, 0, w, h) }
    finally { if (small !== bitmap) small.recycle() }
    return traceInk(w, h, pixels)
}

internal fun traceInk(w: Int, h: Int, pixels: IntArray): List<PersonLine> {
    require(w > 0 && h > 0 && pixels.size == w * h)
    var white = 0
    var colored = 0
    val ink = BooleanArray(pixels.size) { i ->
        val color = pixels[i]
        val r = color shr 16 and 255
        val g = color shr 8 and 255
        val b = color and 255
        if (minOf(r, g, b) >= 238) white++
        if (maxOf(r, g, b) - minOf(r, g, b) > 16) colored++
        color ushr 24 > 128 && maxOf(r, g, b) < 185
    }
    if (white < pixels.size * .82 || colored > pixels.size * .01 ||
        ink.count { it } !in 30..(pixels.size * .14).toInt()) return emptyList()
    val lines = mutableListOf<PersonLine>()
    for (seed in ink.indices) {
        if (!ink[seed]) continue
        var current = seed
        var previous = -1
        val points = ArrayList<GuidePoint>()
        while (current >= 0 && points.size < 4096) {
            ink[current] = false
            val x = current % w
            val y = current / w
            points.add(GuidePoint((x + .5f) / w, (y + .5f) / h))
            var next = -1
            var best = Int.MAX_VALUE
            for (dy in -1..1) for (dx in -1..1) {
                if (x + dx !in 0 until w || y + dy !in 0 until h) continue
                val n = current + dy * w + dx
                if (!ink[n]) continue
                val cost = if (previous < 0) abs(dx) + abs(dy)
                    else abs(dx - (x - previous % w)) + abs(dy - (y - previous / w))
                if (cost < best) { best = cost; next = n }
            }
            previous = current
            current = next
        }
        if (points.size >= 8) lines += PersonLine(points)
    }
    return lines.sortedByDescending { it.points.size }.take(200).takeIf { it.sumOf { line -> line.points.size } >= 30 }
        ?: emptyList()
}
