package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class AutoGuidanceTest {
    private val template = practiceTemplates[0]
    private fun sample(time: Long, x: Float = .5f, confidence: Float = 1f) =
        PoseObservation(time, SubjectBox(x - .1f, .12f, x + .1f, .9f), confidence)

    @Test fun alignmentRequiresContinuousEightHundredMilliseconds() {
        val engine = AutoGuidance()
        assertFalse(engine.update(sample(0), template, false, 0).aligned)
        assertFalse(engine.update(sample(799), template, false, 799).aligned)
        assertTrue(engine.update(sample(800), template, false, 800).aligned)
    }
    @Test fun staleFrameRevokesAlignmentWithoutNewDetection() {
        val engine = AutoGuidance()
        engine.update(sample(0), template, false, 0)
        assertTrue(engine.update(sample(800), template, false, 800).aligned)
        assertFalse(engine.update(sample(800), template, false, 1301).aligned)
        assertFalse(engine.update(sample(1400), template, false, 1400).aligned)
    }

    @Test fun freshnessUsesCallbackDeliveryNotFrameCaptureStart() {
        val engine = AutoGuidance()
        val first = sample(0).copy(deliveredAt = 900)
        assertFalse(engine.update(first, template, false, 900).aligned)
        // The frame started at 0 but only reached guidance at 1600; the previous
        // observation was already delivered at 900, so alignment is continuous.
        val second = sample(0).copy(deliveredAt = 1600)
        assertTrue(engine.update(second, template, false, 1700).aligned)
        val staleDelivery = sample(0).copy(deliveredAt = 0)
        assertFalse(engine.update(staleDelivery, template, false, 2401).aligned)
    }
    @Test fun occludedSubjectNeverPasses() {
        val engine = AutoGuidance()
        for (time in 0L..3000L step 100) {
            val cue = engine.update(sample(time, confidence = .4f), template, false, time)
            assertFalse(cue.aligned)
            assertTrue(cue.text.contains("遮挡"))
        }
    }
    @Test fun missingSubjectAndErrorsUseFallbacks() {
        val engine = AutoGuidance()
        assertTrue(engine.update(PoseObservation(0, null, 0f), template, false, 0).text.contains("寻找"))
        assertTrue(engine.update(PoseObservation(0, null, 0f, error = true), template, false, 0).text.contains("不可用"))
    }
    @Test fun directionalCueWaitsAndDoesNotFlipImmediately() {
        val engine = AutoGuidance()
        engine.update(sample(0, .41f), template, false, 0)
        assertTrue(engine.update(sample(2000, .41f), template, false, 2000).text.contains("更右侧"))
        assertTrue(engine.update(sample(2100, .59f), template, false, 2100).text.contains("更右侧"))
        assertTrue(engine.update(sample(4100, .59f), template, false, 4100).text.contains("更左侧"))
    }
    @Test fun largeMovementResetsReadiness() {
        val engine = AutoGuidance()
        engine.update(sample(0), template, false, 0)
        engine.update(sample(800), template, false, 800)
        val cue = engine.update(sample(900, .8f), template, false, 900)
        assertFalse(cue.aligned)
        assertTrue(cue.text.contains("变化较大"))
    }
    @Test fun hysteresisAllowsSmallBoundaryNoise() {
        val engine = AutoGuidance()
        engine.update(sample(0), template, false, 0)
        engine.update(sample(800), template, false, 800)
        assertTrue(engine.update(sample(900, .56f), template, false, 900).aligned)
        assertFalse(engine.update(sample(1000, .59f), template, false, 1000).aligned)
    }
    @Test fun invalidCoordinatesCannotPass() {
        val engine = AutoGuidance()
        assertFalse(engine.update(sample(0, Float.NaN), template, false, 0).aligned)
        assertFalse(engine.update(sample(0, confidence = Float.NaN), template, false, 0).aligned)
    }
    @Test fun allQuarterTurnsMapKnownLandmarkBackToRawBuffer() {
        val expected = GuidePoint(120f, 80f)
        assertEquals(expected, uprightToBuffer(120f, 80f, 640, 480, 0))
        assertEquals(expected, uprightToBuffer(400f, 120f, 640, 480, 90))
        assertEquals(expected, uprightToBuffer(520f, 400f, 640, 480, 180))
        assertEquals(expected, uprightToBuffer(80f, 520f, 640, 480, 270))
    }
    @Test fun partialPersonDoesNotPassEvenWithHighConfidence() {
        val engine = AutoGuidance()
        val box = SubjectBox(.4f, -.1f, .6f, .7f)
        engine.update(PoseObservation(0, box, 1f), template, false, 0)
        val cue = engine.update(PoseObservation(2000, box, 1f), template, false, 2000)
        assertFalse(cue.aligned)
        assertTrue(cue.text.contains("完整入画"))
    }

    @Test fun importedReferenceWaitsForPoseMatchAfterCompositionIsStable() {
        val engine = AutoGuidance()
        val reference = referenceShape(PracticeGuide())
        val box = SubjectBox(.4f, .12f, .6f, .9f)
        val raised = PoseShape(reference.joints + (Joint.RIGHT_WRIST to GuidePoint(.3f, .1f)))
        assertFalse(engine.update(PoseObservation(0, box, 1f, shape = raised), template, false, 0, reference).aligned)
        val cues = engine.update(PoseObservation(800, box, 1f, shape = raised), template, false, 800, reference)
        assertFalse(cues.aligned)
        assertTrue(cues.text.contains("放低"))
        val matched = engine.update(PoseObservation(900, box, 1f, shape = reference), template, false, 900, reference)
        assertTrue(matched.aligned)
        assertTrue(matched.text.contains("姿势已接近参考"))
    }
}
