package com.portraitcoach.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Unsaved, local-only edits in the reference review screen.
 *
 * This is deliberately separate from the global appearance preference and from
 * cloud AI results. A configuration change may retain this draft, but must
 * never grant upload permission or trigger another network request.
 */
data class ReferenceDraft(
    val horizontal: ClosedFloatingPointRange<Float> = 0f..1f,
    val vertical: ClosedFloatingPointRange<Float> = 0f..1f,
    val lines: List<SceneLine> = emptyList(),
    val points: List<GuidePoint> = emptyList(),
    val depth: SceneDepth = SceneDepth.FOREGROUND,
    val drawing: Boolean = false,
) {
    init {
        require(validCrop(horizontal) && validCrop(vertical))
        require(lines.size <= 12)
        require(points.size <= 80)
        require(points.all { it.x in 0f..1f && it.y in 0f..1f })
    }

    val cropDirty: Boolean
        get() = horizontal.start > 0f || horizontal.endInclusive < 1f ||
            vertical.start > 0f || vertical.endInclusive < 1f

    val dirty: Boolean get() = cropDirty || lines.isNotEmpty() || points.isNotEmpty()

    /** Crop changes always invalidate scene strokes because their coordinates are relative to the crop. */
    fun cropChanged(horizontal: ClosedFloatingPointRange<Float>, vertical: ClosedFloatingPointRange<Float>): ReferenceDraft {
        require(validCrop(horizontal) && validCrop(vertical))
        if (horizontal == this.horizontal && vertical == this.vertical) return this
        return copy(horizontal = horizontal, vertical = vertical, lines = emptyList(), points = emptyList())
    }

    fun toggleDrawing(): ReferenceDraft = copy(drawing = !drawing, points = emptyList())

    fun addPoint(point: GuidePoint): ReferenceDraft {
        if (!drawing || points.size >= 80 || point.x !in 0f..1f || point.y !in 0f..1f) return this
        return copy(points = points + point)
    }

    fun undoPoint(): ReferenceDraft = if (points.isEmpty()) this else copy(points = points.dropLast(1))

    fun addLine(): ReferenceDraft {
        if (points.size < 2 || lines.size >= 12) return this
        return copy(lines = lines + SceneLine(points, depth), points = emptyList())
    }

    fun undoLine(): ReferenceDraft = if (lines.isEmpty()) this else copy(lines = lines.dropLast(1))

    fun toJson(): String {
        val linesJson = JSONArray()
        for (line in lines) {
            val pointsJson = JSONArray()
            for (point in line.points) pointsJson.put(JSONObject().put("x", point.x.toDouble()).put("y", point.y.toDouble()))
            linesJson.put(JSONObject().put("depth", line.depth.name).put("points", pointsJson))
        }
        val pointsJson = JSONArray()
        for (point in points) pointsJson.put(JSONObject().put("x", point.x.toDouble()).put("y", point.y.toDouble()))
        return JSONObject()
            .put("horizontalStart", horizontal.start.toDouble())
            .put("horizontalEnd", horizontal.endInclusive.toDouble())
            .put("verticalStart", vertical.start.toDouble())
            .put("verticalEnd", vertical.endInclusive.toDouble())
            .put("lines", linesJson)
            .put("points", pointsJson)
            .put("depth", depth.name)
            .put("drawing", drawing)
            .toString()
    }

    companion object {
        const val MIN_CROP_SPAN = .25f

        private fun validRange(range: ClosedFloatingPointRange<Float>) =
            range.start.isFinite() && range.endInclusive.isFinite() &&
                range.start >= 0f && range.endInclusive <= 1f && range.endInclusive > range.start

        private fun validCrop(range: ClosedFloatingPointRange<Float>) =
            validRange(range) && range.endInclusive - range.start >= MIN_CROP_SPAN

        fun fromJson(raw: String): ReferenceDraft {
            val json = JSONObject(raw)
            fun range(prefix: String) = json.getDouble("${prefix}Start").toFloat()..
                json.getDouble("${prefix}End").toFloat()
            fun points(array: JSONArray): List<GuidePoint> = buildList {
                for (i in 0 until array.length()) {
                    val point = array.getJSONObject(i)
                    add(GuidePoint(point.getDouble("x").toFloat(), point.getDouble("y").toFloat()))
                }
            }
            val lines = buildList {
                val array = json.getJSONArray("lines")
                for (i in 0 until array.length()) {
                    val line = array.getJSONObject(i)
                    add(SceneLine(points(line.getJSONArray("points")), SceneDepth.valueOf(line.getString("depth"))))
                }
            }
            return ReferenceDraft(
                horizontal = range("horizontal"),
                vertical = range("vertical"),
                lines = lines,
                points = points(json.getJSONArray("points")),
                depth = SceneDepth.valueOf(json.getString("depth")),
                drawing = json.getBoolean("drawing"),
            )
        }
    }
}
