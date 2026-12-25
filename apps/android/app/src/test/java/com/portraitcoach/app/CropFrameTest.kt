package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class CropFrameTest {
    private val full = CropFrame()
    private val inset = CropFrame(.2f.. .8f, .1f.. .9f)

    @Test fun allCornersResizeBothAxesAndLeaveOriginalUntouched() {
        for (x in listOf(0f, 1f)) for (y in listOf(0f, 1f)) {
            val handle = full.hit(x, y, .08f, .05f)!!
            val next = full.drag(handle, if (x == 0f) .2f else -.2f, if (y == 0f) .1f else -.1f)
            assertEquals(if (x == 0f) .2f..1f else 0f.. .8f, next.x)
            assertEquals(if (y == 0f) .1f..1f else 0f.. .9f, next.y)
        }
        assertEquals(CropFrame(), full)
    }

    @Test fun edgeDoesNotChangeOtherAxisAndOutsideIsIgnored() {
        val edge = inset.hit(.19f, .5f, .04f, .04f)!!
        assertEquals(inset.y, inset.drag(edge, .2f, -.2f).y)
        assertNull(inset.hit(.01f, .5f, .04f, .04f))
        assertNull(inset.hit(.8f, -.2f, .04f, .04f))
    }

    @Test fun moveClampsToSourceAndKeepsSize() {
        val move = inset.hit(.5f, .5f, .04f, .04f)!!
        val next = inset.drag(move, 3f, -2f)
        assertEquals(.4f, next.x.start, .00001f)
        assertEquals(1f, next.x.endInclusive, .00001f)
        assertEquals(0f, next.y.start, .00001f)
        assertEquals(.8f, next.y.endInclusive, .00001f)
    }

    @Test fun repeatedDragsAlwaysProduceValidDraftBounds() {
        val random = Random(23)
        var frame = full
        repeat(5000) {
            val handle = CropFrame.Handle(random.nextInt(-1, 2), random.nextInt(-1, 2))
            frame = frame.drag(handle, random.nextFloat() - .5f, random.nextFloat() - .5f)
            ReferenceDraft(horizontal = frame.x, vertical = frame.y)
        }
    }

    @Test fun cancellingAndRestoringDoNotLoseSavedSketchOrSendAgain() {
        val job = SketchJob<Pair<CropFrame, String>>(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        var requests = 0
        job.generate({ requests++; inset to "preview" }, {})
        val before = ReferenceDraft(horizontal = inset.x, vertical = inset.y)
        val changed = before.cropChanged(full.x, full.y)
        val saved = job.result!!
        assertNotEquals(saved.first, CropFrame(changed.horizontal, changed.vertical))
        assertEquals(before, changed.cropChanged(saved.first.x, saved.first.y))
        assertEquals("preview", job.result!!.second)
        assertEquals(1, requests)
        assertTrue(job.saved)
    }
}
