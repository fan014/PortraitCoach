package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class PoseShapeTest {
    private val neutral = referenceShape(PracticeGuide())
    @Test fun mirrorSwapsAnatomicalSidesAndIsReversible() {
        val mirrored = neutral.mirrored()
        val left = neutral.joints.getValue(Joint.LEFT_WRIST)
        assertEquals(left.mirrored(), mirrored.joints.getValue(Joint.RIGHT_WRIST))
        neutral.joints.forEach { (joint, point) ->
            assertEquals(point.x, mirrored.mirrored().joints.getValue(joint).x, .0001f)
        }
    }
    @Test fun referenceHasElbowsAndKneesForBentLimbs() {
        limbChains.flatten().forEach { assertNotNull(neutral.joints[it]) }
    }
    @Test fun missingWristDoesNotPassArmCheck() {
        val hidden = PoseShape(neutral.joints - Joint.LEFT_WRIST)
        assertTrue(neutralArmCue(hidden).contains("入画"))
    }
    @Test fun raisedArmGetsActionCue() {
        val raised = PoseShape(neutral.joints + (Joint.RIGHT_WRIST to GuidePoint(.3f, .1f)))
        assertTrue(neutralArmCue(raised).contains("垂下"))
    }
    @Test fun neutralArmsPassWithNoAestheticScore() {
        assertTrue(neutralArmCue(neutral).contains("位置合适"))
    }
    @Test fun foreshortenedTorsoIsNotJudged() {
        val points = neutral.joints.toMutableMap()
        points[Joint.LEFT_HIP] = points.getValue(Joint.LEFT_SHOULDER)
        points[Joint.RIGHT_HIP] = points.getValue(Joint.RIGHT_SHOULDER)
        assertTrue(neutralArmCue(PoseShape(points)).contains("不便判断"))
    }

    @Test fun frontPreviewSwapsLabelsOnlyBecauseCoordinatesAreAlreadyMirrored() {
        val live = neutral.forCameraPreview(CameraFacing.FRONT)
        assertEquals(neutral.joints.getValue(Joint.LEFT_WRIST), live.joints.getValue(Joint.RIGHT_WRIST))
        assertEquals(neutral, live.withMirroredLabels())
        assertEquals(neutral.joints[Joint.NOSE], live.joints[Joint.NOSE])
    }

    @Test fun rearPreviewAndItsSavedImageKeepAnatomicalOrientation() {
        assertEquals(neutral, neutral.forCameraPreview(CameraFacing.BACK))
        assertFalse(CameraFacing.BACK.requiresSavedImageMirror())
        assertTrue(CameraFacing.FRONT.requiresSavedImageMirror())
        assertEquals(CameraFacing.BACK, CameraFacing.FRONT.next())
    }
}
