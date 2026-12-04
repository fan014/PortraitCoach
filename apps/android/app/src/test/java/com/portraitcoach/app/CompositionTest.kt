package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class CompositionTest {
    @Test fun mirrorFlipsOnlyHorizontalCoordinate() {
        val point = GuidePoint(.2f, .7f).mirrored()
        assertEquals(.8f, point.x, .0001f)
        assertEquals(.7f, point.y, .0001f)
        assertEquals(.2f, point.mirrored().x, .0001f)
    }
    @Test fun mirroringChangesDirectionalCueAndResetsProgress() {
        val original = PracticeGuide(1).advance().advance()
        val mirrored = original.mirror()
        assertEquals(GuideStage.COMPOSITION, mirrored.stage)
        assertTrue(mirrored.cue.contains("左侧"))
        assertTrue(original.template.compositionCue(false).contains("右侧"))
    }
    @Test fun selectingTemplateResetsMirrorAndProgress() {
        val guide = PracticeGuide(1, true, GuideStage.CAPTURE).select(2)
        assertEquals(2, guide.templateIndex)
        assertFalse(guide.mirrored)
        assertEquals(GuideStage.COMPOSITION, guide.stage)
    }
    @Test fun manualStagesAdvanceOneStepAndAllowRestart() {
        var guide = PracticeGuide()
        assertEquals(GuideStage.POSE, guide.advance().stage)
        guide = guide.advance().advance()
        assertEquals(GuideStage.CAPTURE, guide.stage)
        assertEquals(GuideStage.COMPOSITION, guide.advance().stage)
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsOffscreenTemplate() {
        CompositionTemplate("bad", GuidePoint(.5f, .9f), .8f, "", "")
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnknownTemplate() { PracticeGuide().select(99) }
    @Test fun allBuiltinsKeepHeadAndFeetInsideViewport() {
        practiceTemplates.forEach {
            assertTrue(it.center.y - it.height / 2 >= 0f)
            assertTrue(it.center.y + it.height / 2 <= 1f)
            assertTrue(it.pose.isNotBlank())
        }
    }
}
