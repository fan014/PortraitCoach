package com.portraitcoach.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceDraftTest {
    private val line = SceneLine(listOf(GuidePoint(.1f, .2f), GuidePoint(.3f, .4f)), SceneDepth.BACKGROUND)

    @Test fun cropChangesInvalidateSceneStrokesAndPoints() {
        val dirty = ReferenceDraft(lines = listOf(line), points = listOf(GuidePoint(.2f, .2f)), drawing = true)
        val next = dirty.cropChanged(.1f..1f, 0f..1f)
        assertNotSame(dirty, next)
        assertTrue(next.lines.isEmpty())
        assertTrue(next.points.isEmpty())
        assertTrue(next.cropDirty)
        assertTrue(next.dirty)
    }

    @Test fun settingTheSameCropIsANoOp() {
        val draft = ReferenceDraft(lines = listOf(line))
        assertSame(draft, draft.cropChanged(0f..1f, 0f..1f))
    }

    @Test fun minimumCropSpanAndBoundsAreEnforced() {
        val draft = ReferenceDraft()
        assertTrue(runCatching { draft.cropChanged(.1f..1f, .2f..4f) }.isFailure)
        assertTrue(runCatching { draft.cropChanged(-.1f..1f, 0f..1f) }.isFailure)
        assertTrue(runCatching { ReferenceDraft(horizontal = .8f..1f) }.isFailure)
    }

    @Test fun pendingPointsOnlyCountAsDirtyWhileEditing() {
        val initial = ReferenceDraft()
        assertFalse(initial.dirty)
        val drawing = initial.toggleDrawing().addPoint(GuidePoint(.2f, .2f)).addPoint(GuidePoint(.3f, .3f))
        assertTrue(drawing.dirty)
        assertTrue(drawing.points.isNotEmpty())
        assertFalse(drawing.addLine().lines.isEmpty())
        assertTrue(drawing.addLine().points.isEmpty())
    }

    @Test fun drawingIsIgnoredWhenNotInDrawingModeAndCapsAreHonoured() {
        assertTrue(ReferenceDraft().addPoint(GuidePoint(.2f, .2f)).points.isEmpty())
        assertTrue(ReferenceDraft(points = listOf(GuidePoint(.2f, .2f))).addLine().lines.isEmpty())
        val full = ReferenceDraft(
            lines = (0 until 12).map { SceneLine(listOf(GuidePoint(.1f, .1f), GuidePoint(.2f, .2f)), SceneDepth.FOREGROUND) },
            points = listOf(GuidePoint(.2f, .2f), GuidePoint(.3f, .3f)),
            drawing = true,
        )
        assertEquals(12, full.addLine().lines.size)
        assertTrue(full.addLine().points.isNotEmpty())
        val points = ReferenceDraft(points = (0 until 80).map { GuidePoint(.1f, .1f) }, drawing = true)
        assertTrue(points.addPoint(GuidePoint(.2f, .2f)).points.size == 80)
    }

    @Test fun undoRemovesOnlyTheLastItem() {
        val drawing = ReferenceDraft(drawing = true, lines = listOf(line), points = listOf(GuidePoint(.2f, .2f), GuidePoint(.3f, .3f)))
        assertEquals(listOf(GuidePoint(.2f, .2f)), drawing.undoPoint().points)
        assertTrue(drawing.undoLine().lines.isEmpty())
        assertTrue(ReferenceDraft().undoPoint() == ReferenceDraft())
        assertTrue(ReferenceDraft().undoLine() == ReferenceDraft())
    }

    @Test fun manualDraftRoundTripsThroughSavedStateJson() {
        val draft = ReferenceDraft(
            horizontal = .1f.. .9f,
            vertical = .2f.. .8f,
            lines = listOf(line, SceneLine(listOf(GuidePoint(.6f, .7f), GuidePoint(.8f, .9f)), SceneDepth.BODY_DETAIL)),
            points = listOf(GuidePoint(.42f, .43f)),
            depth = SceneDepth.BODY_DETAIL,
            drawing = true,
        )
        val restored = ReferenceDraft.fromJson(draft.toJson())
        assertEquals(draft, restored)
        assertTrue(runCatching { ReferenceDraft.fromJson("not-json") }.isFailure)
    }
}
