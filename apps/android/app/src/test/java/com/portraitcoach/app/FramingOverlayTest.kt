package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class FramingOverlayTest {
    private val box = SubjectBox(.3f, .1f, .7f, .9f)
    @Test fun staleAndFutureFramesAreHidden() {
        val observation = PoseObservation(1000, box, 1f)
        assertNull(observation.visibleBounds(1501))
        assertNull(observation.visibleBounds(999))
        assertNotNull(observation.visibleBounds(1500))
    }
    @Test fun lowConfidenceAndErrorsDoNotDrawBoxes() {
        assertNull(PoseObservation(0, box, .59f).visibleBounds(0))
        assertNull(PoseObservation(0, box, 1f, error = true).visibleBounds(0))
        assertNull(PoseObservation(0, box, Float.NaN).visibleBounds(0))
    }
    @Test fun paddingDoesNotMutateGuidanceBounds() {
        val observation = PoseObservation(0, box, 1f)
        val visible = observation.visibleBounds(0)!!
        assertTrue(visible.left < box.left)
        assertTrue(visible.right > box.right)
        assertEquals(box.top, visible.top)
        assertEquals(box, observation.box)
    }
    @Test fun invalidAndMissingGeometryIsHidden() {
        assertNull(PoseObservation(0, null, 1f).visibleBounds(0))
        assertNull(PoseObservation(0, box.copy(left = Float.NaN), 1f).visibleBounds(0))
        assertNull(PoseObservation(0, box.copy(right = .1f), 1f).visibleBounds(0))
    }
}
