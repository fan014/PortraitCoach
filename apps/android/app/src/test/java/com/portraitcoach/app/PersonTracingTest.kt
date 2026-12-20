package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class PersonTracingTest {
    private val w=48
    private fun mask(body: (Int,Int)->Boolean) = FloatArray(w*w) { if(body(it%w,it/w)) .95f else .05f }
    private val anchors=listOf(GuidePoint(.4f,.3f),GuidePoint(.6f,.3f),GuidePoint(.4f,.6f),GuidePoint(.6f,.6f))
    @Test fun followsWideClothingAndPreservesGapBetweenLegs() {
        val data=mask { x,y -> (x in 10..37 && y in 8..29) || (x in 13..20 && y in 30..43) || (x in 27..34 && y in 30..43) }
        val lines=PersonTracing.extract(w,w,data,FloatArray(w*w),anchors)
        val outer=lines.first { !it.detail }
        assertTrue(outer.closed)
        assertTrue(outer.points.any { it.x<.23f })
        assertTrue(outer.points.any { it.x in .42f.. .6f && it.y>.75f })
        assertTrue(lines.none { it.detail })
    }
    @Test fun ignoresUnrelatedDisconnectedForeground() {
        val data=mask { x,y -> (x in 10..37 && y in 8..40) || (x in 0..4 && y in 0..47) }
        val lines=PersonTracing.extract(w,w,data,FloatArray(w*w),anchors)
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.all { line -> line.points.all { it.x>.15f } })
    }
    @Test fun rejectsMaskWithoutPoseSupport() {
        val data=mask { x,_ -> x<5 }
        assertTrue(PersonTracing.extract(w,w,data,FloatArray(w*w),anchors).isEmpty())
    }
    @Test fun extractsInteriorContrastAsOptionalDetails() {
        val data=mask { x,y -> x in 8..40 && y in 5..43 }
        val gray=FloatArray(w*w) { if(it%w<24) .1f else .9f }
        val lines=PersonTracing.extract(w,w,data,gray,anchors)
        assertTrue(lines.any { it.detail })
        assertTrue(lines.filter { it.detail }.all { it.points.all { p -> p.x in .45f.. .55f } })
    }
    @Test fun croppingClipsCrossingSegmentWithoutInventingBorder() {
        val line=PersonLine(listOf(GuidePoint(0f,.5f),GuidePoint(1f,.5f)))
        val result=line.cropped(.25f,.25f,.75f,.75f).single()
        assertEquals(GuidePoint(0f,.5f),result.points.first())
        assertEquals(GuidePoint(1f,.5f),result.points.last())
        assertFalse(result.closed)
    }
    @Test fun cropDoesNotConnectDisconnectedVisiblePieces() {
        val line=PersonLine(listOf(GuidePoint(.2f,.4f),GuidePoint(.2f,.9f),GuidePoint(.8f,.9f),GuidePoint(.8f,.4f)))
        assertEquals(2,line.cropped(0f,0f,1f,.6f).size)
    }
    @Test fun fittingUsesSameTransformForContourAndPose() {
        val shape=referenceShape(PracticeGuide())
        val points=listOf(shape.joints.getValue(Joint.LEFT_SHOULDER),shape.joints.getValue(Joint.RIGHT_SHOULDER))
        val reference=ImportedReference(shape,.75f,personLines=listOf(PersonLine(points)))
        val fitted=reference.fit(1.5f)
        assertEquals(fitted.shape.joints.getValue(Joint.LEFT_SHOULDER),fitted.personLines.single().points.first())
    }
    @Test fun manualClothingLinesDoNotChangeLensRecommendation() {
        val shape=referenceShape(PracticeGuide())
        val reference=ImportedReference(shape,.75f,scenery=listOf(SceneLine(listOf(GuidePoint(.3f,.3f),GuidePoint(.5f,.5f)),SceneDepth.BODY_DETAIL)))
        assertTrue(reference.lensAdvice(1f,3f).startsWith("建议 2.0×"))
    }
    @Test fun extractsMultiplePeopleAsCompositionFramesAndDropsTinyUnrelatedBlob() {
        val w = 96
        val data = FloatArray(w * w) { i ->
            val x = i % w; val y = i / w
            val first = x in 12..34 && y in 10..82
            val second = x in 55..82 && y in 18..86
            val tiny = x in 0..2 && y in 0..2
            if (first || second || tiny) .95f else .05f
        }
        val primaryAnchors = listOf(GuidePoint(.25f,.3f),GuidePoint(.35f,.3f),GuidePoint(.25f,.6f),GuidePoint(.35f,.6f))
        val outlines = PersonTracing.extractPeople(w,w,data,FloatArray(w*w),primaryAnchors,maxPeople=4).filter { !it.detail }
        assertTrue(outlines.any { line -> line.points.all { it.x < .45f } })
        assertTrue(outlines.any { line -> line.points.all { it.x > .5f } })
        assertTrue(outlines.none { line -> line.points.all { it.x < .05f } })
        val single = PersonTracing.extract(w,w,data,FloatArray(w*w),primaryAnchors)
        assertTrue(single.isNotEmpty())
        assertTrue(single.all { line -> line.points.all { it.x < .45f } })
    }
}
