package com.portraitcoach.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test

class SketchJobTest {
    private val job = SketchJob<String>(CoroutineScope(Dispatchers.Unconfined))
    private val gallery = mutableListOf<String>()

    @Test fun failureKeepsPreviewAndRetryDoesNotGenerateAgain() {
        var requests = 0
        job.generate({ requests++; "png" }, { error("storage full") })
        assertEquals("png", job.result)
        assertNotNull(job.error)
        assertFalse(job.saved)
        job.generate({ requests++; "replacement" }, { gallery.add(it) })
        job.retrySave { gallery.add(it) }
        job.retrySave { gallery.add(it) }
        assertEquals(1, requests)
        assertEquals(listOf("png"), gallery)
        assertTrue(job.saved)
        assertNull(job.error)
    }

    @Test fun pendingRequestOutlivesObserverAndIgnoresDuplicateTaps() {
        val response = CompletableDeferred<String>()
        job.generate({ response.await() }, { gallery.add(it) })
        assertTrue(job.busy)
        job.generate({ "duplicate" }, { gallery.add(it) })
        response.complete("first")
        assertEquals(listOf("first"), gallery)
        assertEquals("first", job.result)
        assertFalse(job.busy)
    }

    @Test fun newCropClearsOnlyPreviewAndEachSuccessIsSaved() {
        job.generate({ "first" }, { gallery.add(it) })
        job.generate({ "second" }, { gallery.add(it) })
        job.reset()
        assertNull(job.result)
        assertFalse(job.saved)
        assertEquals(listOf("first", "second"), gallery)
    }

    @Test fun failedRegenerationKeepsLastSuccess() {
        job.generate({ "first" }, { gallery.add(it) })
        job.generate({ error("timeout") }, { gallery.add(it) })
        assertEquals("first", job.result)
        assertTrue(job.saved)
        assertNotNull(job.error)
        assertEquals(listOf("first"), gallery)
    }

    @Test fun cancelledRequestCannotReplaceAnotherPhoto() {
        val response = CompletableDeferred<String>()
        job.generate({ response.await() }, { gallery.add(it) })
        job.reset()
        job.generate({ "new" }, { gallery.add(it) })
        response.complete("old")
        assertEquals("new", job.result)
        assertEquals(listOf("new"), gallery)
    }
}
