package com.portraitcoach.app.reference

import com.portraitcoach.app.ImportedReference
import com.portraitcoach.app.PersonLine
import org.json.JSONArray
import org.json.JSONObject

/**
 * 与 `contracts/portraitcoach.v1.openapi.yaml#/components/schemas/OutlineTemplate` 对齐的轮廓结构。
 *
 * 坐标空间固定为 [COORDINATE_SPACE]：先按 EXIF 校正方向 → 再裁剪 → 再归一化到 [0,1]，
 * `(0,0)` 是**裁剪后**画面左上角，`(1,1)` 是右下角。镜像只在渲染期作用一次，不写入本结构，
 * 因此同一份模板可在左右翻转时复用而不产生二次翻转（docs/03 §3、docs/05 §3）。
 *
 * 与磁盘格式的关系：`ReferenceImporter` 的 `reference-pose.json`（v1–v4）是本地编辑态，
 * 含 scenery 与 detail 线；本类是**对外交接态**，只保留契约允许的字段。两者并存，互不覆盖。
 */
data class OutlineTemplate(
    val referenceId: String,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val method: Method,
    val personLines: List<PersonLine>,
    val schemaVersion: Int = SCHEMA_VERSION,
    val coordinateSpace: String = COORDINATE_SPACE,
) {
    init {
        require(referenceId.isNotBlank() && referenceId.length <= MAX_ID_LENGTH) { "referenceId 不合法" }
        require(sourceWidth in 1..MAX_DIMENSION && sourceHeight in 1..MAX_DIMENSION) { "参考图尺寸不合法" }
        require(personLines.size <= MAX_LINES) { "轮廓线条过多" }
    }

    /** 契约里的 `method` 是开放字符串；这里只接受已实现的两种。 */
    enum class Method(val wire: String) {
        LOCAL_OUTLINE("local_outline"),
        CLOUD_SKETCH("cloud_sketch");

        companion object {
            fun of(wire: String): Method? = entries.firstOrNull { it.wire == wire }
        }
    }

    fun toJson(): String {
        val lines = JSONArray()
        personLines.forEach { line ->
            val points = JSONArray()
            line.points.forEach { point ->
                points.put(JSONObject().put("x", point.x.toDouble()).put("y", point.y.toDouble()))
            }
            lines.put(JSONObject().put("points", points).put("closed", line.closed).put("detail", line.detail))
        }
        return JSONObject()
            .put("schema_version", schemaVersion)
            .put("coordinate_space", coordinateSpace)
            .put("reference_id", referenceId)
            .put("source_width", sourceWidth)
            .put("source_height", sourceHeight)
            .put("method", method.wire)
            .put("person_lines", lines)
            .toString()
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val COORDINATE_SPACE = "upright_crop_normalized"
        const val MAX_LINES = 256
        const val MAX_ID_LENGTH = 128
        const val MAX_DIMENSION = 100_000

        /**
         * 从已确认的本地参考生成交接结构。`width`/`height` 必须是**裁剪后**的像素尺寸，
         * 否则坐标空间与契约不一致。detail 线是本地编辑辅助，不进入交接态。
         */
        fun from(
            reference: ImportedReference,
            referenceId: String,
            width: Int,
            height: Int,
            method: Method = Method.LOCAL_OUTLINE,
        ): OutlineTemplate = OutlineTemplate(
            referenceId = referenceId,
            sourceWidth = width,
            sourceHeight = height,
            method = method,
            personLines = reference.personLines.filter { !it.detail },
        )

        /** 解析失败或字段不在契约范围内时返回 null，不抛给调用方。 */
        fun parse(json: String): OutlineTemplate? = try {
            val root = JSONObject(json)
            require(root.getInt("schema_version") == SCHEMA_VERSION)
            require(root.getString("coordinate_space") == COORDINATE_SPACE)
            val id = root.getString("reference_id")
            val width = root.getInt("source_width")
            val height = root.getInt("source_height")
            val method = Method.of(root.getString("method")) ?: return null
            val array = root.getJSONArray("person_lines")
            val lines = (0 until array.length()).map { index ->
                val line = array.getJSONObject(index)
                val points = line.getJSONArray("points")
                val coords = (0 until points.length()).map { i ->
                    val point = points.getJSONObject(i)
                    com.portraitcoach.app.GuidePoint(
                        point.getDouble("x").toFloat(),
                        point.getDouble("y").toFloat(),
                    )
                }
                PersonLine(coords, line.optBoolean("closed", false), line.optBoolean("detail", false))
            }
            OutlineTemplate(id, width, height, method, lines)
        } catch (_: Exception) {
            null
        }
    }
}
