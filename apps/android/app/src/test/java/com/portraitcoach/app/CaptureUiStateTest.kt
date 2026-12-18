package com.portraitcoach.app

import com.portraitcoach.app.capture.CaptureError
import com.portraitcoach.app.capture.CaptureEvent
import com.portraitcoach.app.capture.CaptureUiState
import com.portraitcoach.app.capture.reduce
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只验证状态机规则，不涉及 CameraX 与真机；相机硬件行为仍由真机验收覆盖。
 * 依据 docs/06 B3 与真机 D2 缺陷 P1（相机未就绪时快门不得静默失败）。
 */
class CaptureUiStateTest {
    private fun ready() = CaptureUiState()
        .reduce(CaptureEvent.PreviewAttached(1260, 2750))
        .reduce(CaptureEvent.CameraOpened)

    @Test fun lateTickAfterCancellationCannotSave() {
        val armed = ready().reduce(CaptureEvent.TimerChanged(true)).reduce(CaptureEvent.ShutterPressed)
        for (event in listOf(CaptureEvent.ShutterPressed, CaptureEvent.Paused, CaptureEvent.Detached)) {
            val stopped = armed.reduce(event)
            assertEquals(stopped, stopped.reduce(CaptureEvent.CountdownTick))
            assertFalse(stopped.saving)
        }
    }

    @Test fun initialShutterIsDisabledUntilCameraOpens() {
        val state = CaptureUiState()
        assertFalse(state.shutterEnabled)
        assertEquals("启动中", state.shutterLabel)
        assertNull(state.error)
    }

    @Test fun previewWithoutCameraShowsExplicitHint() {
        val state = CaptureUiState().reduce(CaptureEvent.PreviewAttached(1260, 2750))
        assertTrue(state.previewReady)
        assertFalse(state.cameraReady)
        assertEquals("相机正在启动，暂不能拍摄", state.cameraHint)
    }

    @Test fun cameraOpenedEnablesShutter() {
        val state = ready()
        assertTrue(state.cameraReady)
        assertTrue(state.shutterEnabled)
        assertEquals("拍照", state.shutterLabel)
        assertNull(state.cameraHint)
    }

    @Test fun cameraFailureIsReportedAndBlocksShutter() {
        val state = ready().reduce(CaptureEvent.CameraFailed())
        assertEquals(CaptureError.CAMERA_UNAVAILABLE, state.error)
        assertFalse(state.shutterEnabled)
        assertNotNull(state.cameraHint)
    }

    @Test fun shutterBeforeReadyReturnsNotReadyInsteadOfSilence() {
        val state = CaptureUiState().reduce(CaptureEvent.ShutterPressed)
        assertEquals(CaptureError.NOT_READY, state.error)
        assertFalse(state.saving)
        assertFalse(state.shutterEnabled)
    }

    @Test fun shutterWhileReadyStartsSaving() {
        val state = ready().reduce(CaptureEvent.ShutterPressed)
        assertTrue(state.saving)
        assertFalse(state.shutterEnabled)
        assertEquals("保存中", state.shutterLabel)
    }

    @Test fun repeatedShutterWhileSavingIsIgnored() {
        val once = ready().reduce(CaptureEvent.ShutterPressed)
        val twice = once.reduce(CaptureEvent.ShutterPressed)
        assertTrue(twice.saving)
        assertEquals(once, twice)
    }

    @Test fun countdownModeDelaysShutterUntilLastTick() {
        val armed = ready().reduce(CaptureEvent.TimerChanged(true)).reduce(CaptureEvent.ShutterPressed)
        assertEquals(3, armed.countdown)
        assertFalse(armed.saving)
        val second = armed.reduce(CaptureEvent.CountdownTick)
        assertEquals(2, second.countdown)
        assertFalse(second.saving)
        val nearEnd = second.reduce(CaptureEvent.CountdownTick)
        assertEquals(1, nearEnd.countdown)
        assertFalse(nearEnd.saving)
        val fired = nearEnd.reduce(CaptureEvent.CountdownTick)
        assertTrue(fired.saving)
        assertEquals(0, fired.countdown)
    }

    @Test fun cancellingCountdownDoesNotTakePhoto() {
        val armed = ready().reduce(CaptureEvent.TimerChanged(true)).reduce(CaptureEvent.ShutterPressed)
        val cancelled = armed.reduce(CaptureEvent.ShutterPressed)
        assertEquals(0, cancelled.countdown)
        assertFalse(cancelled.saving)
        assertTrue(cancelled.shutterEnabled)
    }

    @Test fun leavingForegroundCancelsCountdown() {
        val armed = ready().reduce(CaptureEvent.TimerChanged(true)).reduce(CaptureEvent.ShutterPressed)
        val paused = armed.reduce(CaptureEvent.Paused)
        assertEquals(0, paused.countdown)
        assertFalse(paused.saving)
    }

    @Test fun saveSuccessClearsSavingAndExposesUri() {
        val saved = ready().reduce(CaptureEvent.ShutterPressed)
            .reduce(CaptureEvent.SaveSucceeded("content://media/external/images/media/1000032046"))
        assertFalse(saved.saving)
        assertEquals("content://media/external/images/media/1000032046", saved.savedUri)
        assertNull(saved.error)
        assertTrue(saved.shutterEnabled)
    }

    @Test fun saveFailureKeepsCameraUsableForRetry() {
        val failed = ready().reduce(CaptureEvent.ShutterPressed).reduce(CaptureEvent.SaveFailed())
        assertFalse(failed.saving)
        assertEquals(CaptureError.SAVE_FAILED, failed.error)
        assertTrue(failed.shutterEnabled)
    }

    @Test fun retryResetsCameraReadyUntilReopen() {
        val retried = ready().reduce(CaptureEvent.CameraFailed()).reduce(CaptureEvent.Retry)
        assertFalse(retried.cameraReady)
        assertNull(retried.error)
        assertEquals("正在重新启动相机…", retried.cue)
    }

    @Test fun detachDropsReadinessButKeepsUserPreference() {
        val detached = ready().reduce(CaptureEvent.TimerChanged(true)).reduce(CaptureEvent.Detached)
        assertFalse(detached.cameraReady)
        assertFalse(detached.previewReady)
        assertFalse(detached.shutterEnabled)
        assertTrue(detached.countdownEnabled)
    }

    @Test fun zoomIsClampedToDeviceRange() {
        val ranged = ready().reduce(CaptureEvent.Capabilities(true, .6f, 5f))
        assertEquals(.6f, ranged.zoomMin, 0f)
        assertEquals(5f, ranged.zoomMax, 0f)
        assertEquals(1f, ranged.zoomRatio, 0f)
        assertEquals(5f, ranged.reduce(CaptureEvent.ZoomChanged(9f)).zoomRatio, 0f)
        assertEquals(.6f, ranged.reduce(CaptureEvent.ZoomChanged(.1f)).zoomRatio, 0f)
    }

    @Test fun capabilityChangeClampsExistingZoom() {
        val zoomed = ready().reduce(CaptureEvent.Capabilities(false, 1f, 5f))
            .reduce(CaptureEvent.ZoomChanged(2f))
        assertEquals(2f, zoomed.zoomRatio, 0f)
        val narrowed = zoomed.reduce(CaptureEvent.Capabilities(false, 1f, 1.5f))
        assertEquals(1.5f, narrowed.zoomRatio, 0f)
    }

    @Test fun cueTextIsStoredVerbatim() {
        val state = ready().reduce(CaptureEvent.Cue("把人物放到画面更下方"))
        assertEquals("把人物放到画面更下方", state.cue)
    }
}
