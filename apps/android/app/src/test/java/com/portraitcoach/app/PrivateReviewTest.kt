package com.portraitcoach.app

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class PrivateReviewTest {
    private val photo = ImportedReference(referenceShape(PracticeGuide()), .75f,
        attribution = ReferenceAttribution.socialPrivate("抖音", null, "乌镇", "https://example.org/post"))
    private fun temporary() = File.createTempFile("reference-", ".image")

    @After fun clear() = PendingReviewSession.clear()

    @Test fun repeatSelectionOpensOnlyAfterNewSnapshotIsReady() = runBlocking {
        val opened = mutableListOf<ImportedReference>()
        for (item in listOf(photo, photo.copy(aspectRatio = .9f))) {
            val file = temporary()
            preparePrivateReview({ file }, { item }, { source, analyzed ->
                assertTrue(source.exists())
                assertSame(item, analyzed)
                "file:///pending.jpg"
            }) {
                val pending = checkNotNull(PendingReviewSession.current)
                assertEquals("file:///pending.jpg", pending.uri)
                assertSame(item, pending.reference)
                opened.add(pending.reference)
            }
            assertFalse(file.exists())
            PendingReviewSession.clear()
        }
        assertEquals(2, opened.size)
    }

    @Test fun failedRecognitionNeverOpensCameraOrSaves() = runBlocking {
        val file = temporary()
        val failure = runCatching {
            preparePrivateReview({ file }, { throw IllegalArgumentException("missing shoulders") },
                { _, _ -> error("unexpected save") }, { fail("unexpected navigation") })
        }.exceptionOrNull()
        assertEquals("missing shoulders", failure?.message)
        assertFalse(file.exists())
        assertNull(PendingReviewSession.current)
    }

    @Test fun failedSaveCannotNavigate() = runBlocking {
        val file = temporary()
        val failure = runCatching {
            preparePrivateReview({ file }, { photo }, { _, _ -> error("no space") },
                { fail("unexpected navigation") })
        }.exceptionOrNull()
        assertEquals("no space", failure?.message)
        assertFalse(file.exists())
        assertNull(PendingReviewSession.current)
    }

    @Test fun cancelledImportCleansTemporaryFile() = runBlocking {
        val file = temporary()
        val failure = runCatching {
            preparePrivateReview({ file }, { throw CancellationException() }, { _, _ -> error("unexpected save") },
                { fail("unexpected navigation") })
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertFalse(file.exists())
        assertNull(PendingReviewSession.current)
    }
}
