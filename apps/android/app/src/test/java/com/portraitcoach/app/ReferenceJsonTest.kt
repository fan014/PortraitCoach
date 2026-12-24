package com.portraitcoach.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceJsonTest {
    @Test fun pendingReviewSnapshotRoundTripsWithoutLosingGeometry() {
        val reference = ImportedReference(
            referenceShape(PracticeGuide()), .75f,
            personLines = listOf(PersonLine(listOf(GuidePoint(.2f, .3f), GuidePoint(.4f, .6f)))),
            attribution = ReferenceAttribution(
                origin = ReferenceOrigin.SOCIAL_PRIVATE, platform = "xiaohongshu",
                title = "测试参考", sourceUrl = "https://example.test/note/1",
            ),
        )
        val draft = ReferenceDraft(
            horizontal = .1f..1f,
            vertical = .2f..1f,
            lines = listOf(SceneLine(listOf(GuidePoint(.2f, .3f), GuidePoint(.4f, .6f)), SceneDepth.BACKGROUND)),
            points = listOf(GuidePoint(.5f, .6f)),
            depth = SceneDepth.BODY_DETAIL,
            drawing = true,
        )
        val restored = PendingReferenceJson.decode(
            PendingReferenceJson.encode("content://picker/pending/1", reference, draft),
        )

        assertEquals("content://picker/pending/1", restored.uri)
        assertEquals(reference, restored.reference)
        assertEquals(draft, restored.draft)
    }

    @Test fun versionOnePendingSnapshotStillLoadsWithEmptyDraft() {
        val reference = ImportedReference(referenceShape(PracticeGuide()), .75f)
        val legacy = org.json.JSONObject()
            .put("version", 1)
            .put("uri", "file:///pending.jpg")
            .put("reference", ReferenceJson.encode(reference))
        val restored = PendingReferenceJson.decode(legacy.toString())
        assertEquals(reference, restored.reference)
        assertEquals(ReferenceDraft(), restored.draft)
    }

    @Test fun appliedReferenceCodecRejectsCorruptData() {
        assertTrue(runCatching { ReferenceJson.decode(org.json.JSONObject("{}")) }.isFailure)
        assertTrue(runCatching { PendingReferenceJson.decode("not-json") }.isFailure)
    }
}
