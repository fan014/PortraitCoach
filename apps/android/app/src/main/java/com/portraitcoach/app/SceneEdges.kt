package com.portraitcoach.app

import android.graphics.Bitmap
import kotlin.math.*

/** Find long, supported perspective edges outside the subject, in source-image coordinates. */
internal object SceneEdges {
    fun extract(bitmap: Bitmap, subject: ImportedReference): List<SceneLine> {
        val scale = min(1f, 320f / max(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        try { small.getPixels(pixels, 0, w, 0, 0, w, h) }
        finally { if (small !== bitmap) small.recycle() }
        return detect(w, h, pixels, subject)
    }

    private data class Edge(val x: Int, val y: Int, val normal: Int, val strength: Int)
    private data class Segment(val a: GuidePoint, val b: GuidePoint, val score: Float, val normal: Int)

    fun detect(w: Int, h: Int, pixels: IntArray, subject: ImportedReference): List<SceneLine> {
        if (min(w, h) < 24) return emptyList()
        val gray = IntArray(w * h) {
            val rgb = pixels[it]
            ((rgb shr 16 and 255) * 3 + (rgb shr 8 and 255) * 6 + (rgb and 255)) / 10
        }
        val left = IntArray(h) { w }
        val right = IntArray(h) { -1 }
        fun mask(x: Int, y: Int, radius: Int) {
            for (row in max(0, y-radius)..min(h-1, y+radius)) {
                left[row] = min(left[row], x-radius)
                right[row] = max(right[row], x+radius)
            }
        }
        for (line in subject.personLines) for (pt in line.points)
            mask((pt.x*w).toInt(), (pt.y*h).toInt(), 3)
        val joints = subject.shape.joints.values
        if (subject.personLines.isEmpty()) {
            val x1 = (joints.minOf { it.x } * w).toInt()
            val x2 = (joints.maxOf { it.x } * w).toInt()
            for (y in (joints.minOf { it.y } * h).toInt()..(joints.maxOf { it.y } * h).toInt()) {
                mask(x1, y, 4)
                mask(x2, y, 4)
            }
        }
        val bins = 90
        val cosines = FloatArray(bins) { cos(it * PI / bins).toFloat() }
        val sines = FloatArray(bins) { sin(it * PI / bins).toFloat() }
        val radius = hypot(w.toDouble(), h.toDouble()).toInt() + 2
        val stride = radius + 2
        val votes = IntArray(stride * bins)
        val edges = ArrayList<Edge>()
        fun distance(x: Int, y: Int, angle: Int) = x * cosines[angle] + y * sines[angle]
        for (y in 2 until h-2) for (x in 2 until w-2) {
            if (x in left[y]..right[y]) continue
            val i = y*w+x
            val dx = gray[i+1] - gray[i-1] + gray[i+w+1] - gray[i+w-1] + gray[i-w+1] - gray[i-w-1]
            val dy = gray[i+w] - gray[i-w] + gray[i+1+w] - gray[i+1-w] + gray[i-1+w] - gray[i-1-w]
            val strength = abs(dx) + abs(dy)
            if (strength < 95) continue
            val normal = ((atan2(dy.toDouble(), dx.toDouble()) * bins / PI).roundToInt() + bins) % bins
            edges += Edge(x, y, normal, strength.coerceAtMost(450))
            for (offset in -4..4) {
                val angle = (normal + offset + bins) % bins
                votes[angle * stride + ((distance(x,y,angle) + radius)/2).roundToInt()] += min(4, strength/80)
            }
        }
        val candidates = ArrayList<Segment>()
        val minLength = max(12, min(w,h) / 8)
        for (peak in votes.indices.filter { votes[it] >= minLength }.sortedByDescending { votes[it] }.take(120)) {
            val angle = peak / stride
            val rho = (peak % stride)*2 - radius
            val c = cosines[angle]
            val s = sines[angle]
            val support = IntArray(2*radius+1)
            for (edge in edges) {
                val delta = abs(angle - edge.normal)
                if (min(delta, bins - delta) > 9 || abs(distance(edge.x,edge.y,angle) - rho) > 1.6f) continue
                val u = (edge.y*c - edge.x*s).roundToInt() + radius
                support[u] = max(support[u], edge.strength)
            }
            fun point(u: Int) = GuidePoint(((rho*c - (u-radius)*s)/w).coerceIn(0f,1f),
                ((rho*s + (u-radius)*c)/h).coerceIn(0f,1f))
            var start = -1
            var end = -1
            var count = 0
            var strength = 0
            for (u in 0..support.size) {
                if (start >= 0 && (u == support.size || u-end > 5)) {
                    val length = end-start+1
                    if (length >= minLength && count >= length * .55f) {
                        val a = point(start)
                        val b = point(end)
                        val near = 1f - abs((a.y+b.y)/2 - subject.template.center.y)
                        candidates += Segment(a,b,(count + strength/320f) * (.6f + near),angle)
                    }
                    start = -1
                    count = 0
                    strength = 0
                }
                if (u < support.size && support[u] > 0) {
                    if (start < 0) start = u
                    end = u
                    count++
                    strength += support[u]
                }
            }
        }
        val kept = mutableListOf<Segment>()
        for (line in candidates.sortedByDescending { it.score }) {
            val x = (line.a.x + line.b.x)*w/2
            val y = (line.a.y + line.b.y)*h/2
            if (kept.any {
                val delta = abs(line.normal - it.normal)
                val angle = it.normal
                val dx = x - it.a.x*w
                val dy = y - it.a.y*h
                val along = -dx*sines[angle] + dy*cosines[angle]
                min(delta,bins-delta) < 6 && abs(dx*cosines[angle]+dy*sines[angle]) < 6 &&
                    along >= -5 && along <= hypot((it.b.x-it.a.x)*w, (it.b.y-it.a.y)*h)+5
            }) continue
            kept += line
            if (kept.size == 10) break
        }
        return kept.map { SceneLine(listOf(it.a,it.b), SceneDepth.BACKGROUND) }
    }
}

internal fun sceneForCrop(lines: List<SceneLine>, frame: CropFrame): List<SceneLine> =
    lines.flatMap { line ->
        PersonLine(line.points).cropped(frame.x.start, frame.y.start, frame.x.endInclusive, frame.y.endInclusive)
            .filter { it.points.size <= 80 }.map { SceneLine(it.points, line.depth) }
    }.take(12)
