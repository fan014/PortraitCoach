package com.portraitcoach.app

import kotlin.math.min

enum class SceneDepth { FOREGROUND, BACKGROUND, BODY_DETAIL }
data class SceneLine(val points: List<GuidePoint>, val depth: SceneDepth) {
    init { require(points.size in 2..80 && points.all { it.x in 0f..1f && it.y in 0f..1f }) }
}

data class ImportedReference(val shape: PoseShape, val aspectRatio: Float,
                             val scenery: List<SceneLine> = emptyList(),
                             val personLines: List<PersonLine> = emptyList(), val aiGenerated: Boolean = false,
                             val attribution: ReferenceAttribution = ReferenceAttribution.localImport()) {
    init {
        require(aspectRatio.isFinite() && aspectRatio in .1f..10f) { "图片比例不适合用作样图" }
        val required = setOf(Joint.NOSE, Joint.LEFT_SHOULDER, Joint.RIGHT_SHOULDER, Joint.LEFT_HIP, Joint.RIGHT_HIP)
        require(required.all { shape.joints.containsKey(it) }) { "请选单人样图，确保头、双肩和腰部清楚可见" }
        require(scenery.size <= 12)
        require(personLines.size <= 256)
        require(shape.joints.values.all { it.x in 0f..1f && it.y in 0f..1f }) { "人物超出画面，请更换样图" }
        require(template.height > .005f) { "人物太小，请选择人物更清楚的样图" }
    }
    val template: CompositionTemplate get() {
        val framing = listOf(Joint.NOSE, Joint.LEFT_SHOULDER, Joint.RIGHT_SHOULDER,
            Joint.LEFT_HIP, Joint.RIGHT_HIP, Joint.LEFT_KNEE, Joint.RIGHT_KNEE,
            Joint.LEFT_ANKLE, Joint.RIGHT_ANKLE).mapNotNull { shape.joints[it] }
        val top = framing.minOf { it.y }
        val bottom = framing.maxOf { it.y }
        val padding = (bottom - top) * .07f
        val t = (top - padding).coerceAtLeast(0f)
        val b = (bottom + padding * .4f).coerceAtMost(1f)
        return CompositionTemplate("我的样图", GuidePoint((framing.minOf { it.x } + framing.maxOf { it.x }) / 2,
            (t + b) / 2), (b - t).coerceAtLeast(.001f), "先让人物位置接近参考轮廓", "按参考轮廓调整动作，可随时手动拍摄")
    }
    /** Crop image coordinates first; omitted limbs remain omitted rather than fabricated. */
    fun cropped(left: Float, top: Float, right: Float, bottom: Float): ImportedReference {
        require(left >= 0 && top >= 0 && right <= 1 && bottom <= 1 && right > left && bottom > top)
        fun inside(p: GuidePoint) = p.x in left..right && p.y in top..bottom
        fun convert(p: GuidePoint) = GuidePoint((p.x-left)/(right-left), (p.y-top)/(bottom-top))
        return copy(shape = PoseShape(shape.joints.filterValues(::inside).mapValues { convert(it.value) }),
            aspectRatio = aspectRatio * (right-left)/(bottom-top),
            personLines = personLines.flatMap { it.cropped(left,top,right,bottom) }.take(256),
            scenery = scenery.mapNotNull { line ->
                // Do not connect disconnected pieces across a cropped-away corner.
                if (line.points.all(::inside)) line.copy(points = line.points.map(::convert)) else null
            })
    }
    val fullBody get() = listOf(Joint.LEFT_ANKLE, Joint.RIGHT_ANKLE).all { it in shape.joints }
    fun lensAdvice(minZoom: Float, maxZoom: Float): String {
        val environment = scenery.filter { it.depth != SceneDepth.BODY_DETAIL }
        val layered = environment.map { it.depth }.toSet().size == 2
        val preferred = if (environment.isNotEmpty()) 1f else 2f
        val zoom = preferred.coerceIn(minZoom, maxZoom)
        val reason = if (layered) "保留近处桥栏与远处建筑层次" else if (environment.isNotEmpty()) "保留人物周围环境" else "突出人物，可后退调整构图"
        return "建议 ${"%.1f".format(java.util.Locale.ROOT, zoom)}× · $reason。层次由手动标记提供，非实测景深；虚化请结合人像模式。"
    }
    /** Fit the reference image without stretching its pose when viewport ratios differ. */
    fun fit(viewAspect: Float): ImportedReference {
        require(viewAspect.isFinite() && viewAspect > 0)
        val xScale = min(1f, aspectRatio / viewAspect)
        val yScale = min(1f, viewAspect / aspectRatio)
        fun convert(p: GuidePoint) = GuidePoint(.5f + (p.x - .5f) * xScale, .5f + (p.y - .5f) * yScale)
        return copy(shape = PoseShape(shape.joints.mapValues { (_, p) ->
            GuidePoint(.5f + (p.x - .5f) * xScale, .5f + (p.y - .5f) * yScale)
        }), aspectRatio = viewAspect, scenery = scenery.map { it.copy(points = it.points.map(::convert)) },
            personLines = personLines.map { it.mapped(::convert) })
    }
}
