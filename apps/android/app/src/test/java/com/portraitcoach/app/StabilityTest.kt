package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class StabilityTest {
    private val pose = referenceShape(PracticeGuide())
    private fun sample(time: Long, shape: PoseShape = pose) = PoseObservation(time, null, .1f, shape = shape)
    @Test fun lowFullBodyConfidenceDoesNotHideVisibleTorso() {
        val filter = DisplayPoseFilter()
        filter.accept(sample(1000, PoseShape(pose.joints - Joint.LEFT_ANKLE)))
        assertNotNull(filter.sample(1100))
    }
    @Test fun dropoutFadesThenDisappearsWithoutRefreshingAge() {
        val filter = DisplayPoseFilter()
        filter.accept(sample(1000))
        filter.accept(PoseObservation(1100, null, 0f))
        assertEquals(1f, filter.sample(1200)!!.opacity)
        assertTrue(filter.sample(1500)!!.opacity < 1f)
        assertNull(filter.sample(1701))
    }
    @Test fun movementIsSmoothedAndOldFramesIgnored() {
        val filter = DisplayPoseFilter()
        filter.accept(sample(1000))
        val shifted = PoseShape(pose.joints.mapValues { GuidePoint(it.value.x + .04f, it.value.y) })
        filter.accept(sample(1100, shifted))
        filter.accept(sample(1000))
        val x = filter.sample(1100)!!.shape.joints.getValue(Joint.NOSE).x
        assertEquals(pose.joints.getValue(Joint.NOSE).x + .016f, x, .0001f)
    }
    @Test fun clearRemovesHeldPose() {
        val filter = DisplayPoseFilter(); filter.accept(sample(1000)); filter.clear()
        assertNull(filter.sample(1100))
    }
    @Test fun draggingOwnsThumbDespiteCameraFeedbackAndCompletion() {
        val zoom = ZoomInteraction()
        zoom.drag(2f); zoom.feedback(1.1f); zoom.complete(1.5f)
        assertEquals(2f, zoom.value)
        zoom.drag(3f); zoom.release(); zoom.feedback(2f)
        assertEquals(3f, zoom.value)
        zoom.complete(3f); zoom.feedback(3f)
        assertEquals(3f, zoom.value)
    }
    @Test fun idleZoomFollowsCamera() {
        val zoom = ZoomInteraction(); zoom.feedback(.6f)
        assertEquals(.6f, zoom.value)
    }
    @Test fun releasedThumbWaitsForMatchingDeviceFeedback() {
        val zoom = ZoomInteraction()
        zoom.drag(3f); zoom.release(); zoom.feedback(1.4f)
        assertEquals(3f, zoom.value)
        assertTrue(zoom.pending)
        zoom.feedback(3f)
        assertFalse(zoom.pending)
    }
}
