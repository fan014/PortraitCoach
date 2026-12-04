package com.portraitcoach.app

/** Normalized coordinates in the shared, upright preview/capture viewport. */
data class GuidePoint(val x: Float, val y: Float) {
    fun mirrored() = GuidePoint(1f - x, y)
}

data class CompositionTemplate(
    val title: String,
    val center: GuidePoint,
    val height: Float,
    val composition: String,
    val pose: String,
    val checkNeutralArms: Boolean = false,
) {
    init {
        require(center.x in 0f..1f && center.y in 0f..1f)
        require(height > 0f && height <= 1f)
        require(center.y - height / 2 >= 0 && center.y + height / 2 <= 1)
    }

    fun anchor(mirror: Boolean) = if (mirror) center.mirrored() else center
    fun compositionCue(mirror: Boolean): String = when {
        anchor(mirror).x > .55f -> "把人物放到画面右侧，脚下留一点空间"
        anchor(mirror).x < .45f -> "把人物放到画面左侧，脚下留一点空间"
        else -> composition
    }
}

val practiceTemplates = listOf(
    CompositionTemplate("居中站姿", GuidePoint(.5f, .51f), .78f,
        "人物放在画面中央，头顶和脚下留一点空间", "呼一口气，肩膀放松，双手自然垂下", true),
    CompositionTemplate("留白站姿", GuidePoint(.65f, .51f), .72f,
        "把人物放到画面右侧", "身体稍微侧向光，轻轻整理一下袖口"),
    CompositionTemplate("环境人像", GuidePoint(.35f, .55f), .52f,
        "把人物放到画面左侧", "自然站稳，看向远处，再慢慢转头看镜头"),
)

enum class GuideStage { COMPOSITION, POSE, CAPTURE }

/** Explicit manual checklist until detector-driven guidance is integrated. */
data class PracticeGuide(val templateIndex: Int = 0, val mirrored: Boolean = false,
                         val stage: GuideStage = GuideStage.COMPOSITION,
                         val reference: ImportedReference? = null) {
    val template get() = reference?.template ?: practiceTemplates[templateIndex]
    fun select(index: Int): PracticeGuide {
        require(index in practiceTemplates.indices)
        return PracticeGuide(index)
    }
    fun mirror() = copy(mirrored = !mirrored, stage = GuideStage.COMPOSITION)
    fun advance() = copy(stage = when (stage) {
        GuideStage.COMPOSITION -> GuideStage.POSE
        GuideStage.POSE -> GuideStage.CAPTURE
        GuideStage.CAPTURE -> GuideStage.COMPOSITION
    })
    val cue get() = when (stage) {
        GuideStage.COMPOSITION -> template.compositionCue(mirrored)
        GuideStage.POSE -> template.pose
        GuideStage.CAPTURE -> "保持手机平稳，表情自然时按下快门"
    }
}
