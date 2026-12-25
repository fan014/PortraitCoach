package com.portraitcoach.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ImportAndDiscoveryTest {
    private fun item(i: Int, preview: Boolean = true) = SocialInspirationItem(
        "$i", if (i % 2 == 0) SocialPlatform.DOUYIN else SocialPlatform.XIAOHONGSHU,
        "photo $i", "https://example.org/post/$i", if (preview) "https://example.org/thumb/$i" else null,
    )

    @Test fun naturalStyleUsesUnmodifiedLocationAndKeepsLaterResults() = runBlocking {
        val terms = mutableListOf<String>()
        val batches = InspirationBatches("乌镇", "自然")
        val first = batches.next { term ->
            terms += term
            SocialInspirationResult((1..40).map { item(it) }.sortedBy { it.platform })
        }
        assertEquals(listOf("乌镇"), terms)
        assertEquals(12, first.items.size)
        assertEquals(2, first.items.take(2).map { it.platform }.distinct().size)
        val second = batches.next { error("should read from the buffer") }
        assertEquals(12, second.items.size)
        assertTrue(first.items.intersect(second.items.toSet()).isEmpty())
    }

    @Test fun sparseFirstPageBroadensAndRemovesRenewedTickets() = runBlocking {
        val terms = mutableListOf<String>()
        val page = InspirationBatches("乌镇", "清新").next { term ->
            terms += term
            if (terms.size == 1) SocialInspirationResult(listOf(item(1), item(2)))
            else SocialInspirationResult(listOf(item(2).copy(id = "another", previewUrl = "https://example.org/new")) +
                (3..20).map { item(it) })
        }
        assertEquals(listOf("乌镇 清新", "乌镇"), terms)
        assertEquals(12, page.items.map { it.sourceUrl }.distinct().size)
        assertTrue(page.items.none { it.id == "another" })
    }

    @Test fun limitStopsExpansionAndPrioritizesImportablePictures() = runBlocking {
        var calls = 0
        val result = InspirationBatches("桥", "自然").next {
            calls++
            SocialInspirationResult(listOf(item(1, false), item(2)), listOf("暂时被限流"))
        }
        assertEquals(1, calls)
        assertEquals("2", result.items.first().id)
    }

    @Test fun portraitHintsRankAboveSceneryWithoutDiscardingIt() = runBlocking {
        val page = InspirationBatches("乌镇", "自然").next {
            SocialInspirationResult((1..8).map { if (it == 7) item(it).copy(title = "人像写真") else item(it) })
        }
        assertEquals("7", page.items.first { it.platform == SocialPlatform.XIAOHONGSHU }.id)
        assertEquals(8, page.items.size)
    }

    @Test fun partialFailureRetainsAvailablePhotos() = runBlocking {
        var count = 0
        val page = InspirationBatches("公园", "自然").next {
            if (++count == 2) error("timeout")
            SocialInspirationResult(listOf(item(1)))
        }
        assertEquals(listOf(item(1)), page.items)
        assertTrue(page.notices.isNotEmpty())
    }

    @Test fun manualPointsProduceCroppableReferenceWithoutInventedLimbs() {
        val points = listOf(GuidePoint(.5f, .15f), GuidePoint(.65f, .3f), GuidePoint(.35f, .3f),
            GuidePoint(.58f, .65f), GuidePoint(.42f, .65f))
        val pose = checkNotNull(manualPose(points))
        val reference = ImportedReference(pose, .75f).cropped(.1f, .1f, .9f, .9f)
        assertEquals(5, reference.shape.joints.size)
        assertFalse(reference.fullBody)
        assertNull(manualPose(points.take(4)))
        assertNull(manualPose(List(5) { points.first() }))
    }

    @Test fun olderInkImageKeepsStrokesAndRejectsBlankOrColorPhoto() {
        val pixels = IntArray(100 * 100) { -1 }
        assertTrue(traceInk(100, 100, pixels).isEmpty())
        for (y in 10..85) pixels[y * 100 + 50] = 0xff111111.toInt()
        val lines = traceInk(100, 100, pixels)
        assertEquals(76, lines.single().points.size)
        assertTrue(lines.single().points.all { it.x in .50f.. .51f })
        pixels.fill(0xffff3322.toInt(), 0, 2000)
        assertTrue(traceInk(100, 100, pixels).isEmpty())
    }
}
