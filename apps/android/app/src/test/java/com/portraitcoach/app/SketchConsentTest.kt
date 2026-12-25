package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class SketchConsentTest {
    private val crop = SketchCrop("photo-1", 0f..1f, 0f..1f)

    @Test fun uncheckedAndDismissedRequestsCannotSend() {
        val request = SketchConsent(crop)
        assertFalse(request.consume(crop, false))
        request.cancel()
        assertFalse(request.consume(crop, true))
    }

    @Test fun doubleTapAndRetryNeedFreshConsent() {
        val first = SketchConsent(crop)
        assertTrue(first.consume(crop, true))
        assertFalse(first.consume(crop, true))
        val retry = SketchConsent(crop)
        assertFalse(retry.consume(crop, false))
        assertTrue(retry.consume(crop, true))
    }

    @Test fun changingImageOrCropInvalidatesConsent() {
        for (changed in listOf(crop.copy(source = "photo-2"), crop.copy(horizontal = .1f..1f), crop.copy(vertical = 0f..0.8f))) {
            val request = SketchConsent(crop)
            assertFalse(request.consume(changed, true))
            assertFalse(request.consume(crop, true))
        }
    }

    @Test fun missingAuthorsHaveReadableAttributionEvenForPreviouslySavedData() {
        for (author in listOf(null, "", " ", "null", " NULL ")) {
            val old = ReferenceAttribution(ReferenceOrigin.SOCIAL_PRIVATE, "小红书", author)
            assertTrue(old.displayLine().contains("作者：见原帖"))
            assertFalse(old.offlinePackAllowed)
            assertFalse(old.publicLibraryAllowed)
            val item = SocialInspirationItem("id", SocialPlatform.XIAOHONGSHU, "图", "https://example.org", null, author)
            assertTrue(item.attributionLine.contains("作者：见原帖"))
            assertNull(item.referenceAttribution().author)
        }
        assertEquals("摄影师", "  摄影师 ".cleanAuthor())
    }
}
