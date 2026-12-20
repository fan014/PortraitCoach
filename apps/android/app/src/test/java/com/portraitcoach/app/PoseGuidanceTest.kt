package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class PoseGuidanceTest {
    private val neutral = referenceShape(PracticeGuide())

    @Test fun identicalNeutralPoseIsClose() {
        val result = PoseGuidance.assess(neutral, neutral)
        assertTrue(result.matched)
        assertTrue(result.cue.contains("姿势已接近参考"))
    }

    @Test fun raisedLiveHandAsksUserToLowerIt() {
        val raised = PoseShape(neutral.joints + (Joint.RIGHT_WRIST to GuidePoint(.3f, .1f)))
        val result = PoseGuidance.assess(neutral, raised)
        assertFalse("expected mismatch but got cue=${result.cue}", result.matched)
        assertTrue(result.cue.contains("放低"))
    }

    @Test fun raisedReferenceHandAsksUserToRaiseHand() {
        val raisedReference = PoseShape(neutral.joints + (Joint.LEFT_WRIST to GuidePoint(.78f, .08f)))
        val result = PoseGuidance.assess(raisedReference, neutral)
        assertFalse("expected mismatch but got cue=${result.cue}", result.matched)
        assertTrue(result.cue.contains("抬高"))
    }

    @Test fun horizontalMismatchMovesTowardTheReferenceSide() {
        val crossed = PoseShape(neutral.joints + (Joint.RIGHT_WRIST to GuidePoint(.08f, .54f)))
        val result = PoseGuidance.assess(neutral, crossed)
        assertFalse(result.matched)
        assertTrue(result.cue.contains("画面右侧"))
    }

    @Test fun missingLiveHandIsReportedInsteadOfIgnored() {
        val hidden = PoseShape(neutral.joints - Joint.LEFT_WRIST)
        val result = PoseGuidance.assess(neutral, hidden)
        assertFalse(result.matched)
        assertTrue(result.missing)
        assertTrue(result.cue.contains("未完整入画"))
    }

    @Test fun movingAndResizingTheWholePersonDoesNotChangePoseMatch() {
        val moved = PoseShape(neutral.joints.mapValues { (_, point) ->
            GuidePoint(.15f + point.x * .55f, .18f + point.y * .55f)
        })
        assertTrue(PoseGuidance.assess(neutral, moved).matched)
    }

    @Test fun mirroredReferenceMatchesMirroredLivePose() {
        assertTrue(PoseGuidance.assess(neutral.mirrored(), neutral.mirrored()).matched)
    }

    @Test fun missingCoreJointsCannotBeJudged() {
        val hidden = PoseShape(neutral.joints - Joint.LEFT_HIP)
        val result = PoseGuidance.assess(neutral, hidden)
        assertFalse(result.matched)
        assertTrue(result.missing)
        assertTrue(result.cue.contains("双肩和腰部"))
    }

    @Test fun selfOwnedPracticeTemplatesHaveDistinctRealPoseTargets() {
        val second = referenceShape(PracticeGuide(templateIndex = 1))
        val third = referenceShape(PracticeGuide(templateIndex = 2))
        assertNotEquals(neutral.joints[Joint.LEFT_WRIST], second.joints[Joint.LEFT_WRIST])
        assertNotEquals(neutral.joints[Joint.RIGHT_WRIST], third.joints[Joint.RIGHT_WRIST])
        assertFalse(PoseGuidance.assess(second, neutral).matched)
        val thirdAgainstNeutral = PoseGuidance.assess(third, neutral)
        assertFalse("third cue=${thirdAgainstNeutral.cue}", thirdAgainstNeutral.matched)
    }
}
