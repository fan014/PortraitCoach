package com.portraitcoach.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OutlineScreeningTest {
    private val pose = PoseShape(mapOf(
        Joint.NOSE to GuidePoint(.5f, .15f),
        Joint.LEFT_SHOULDER to GuidePoint(.62f, .30f),
        Joint.RIGHT_SHOULDER to GuidePoint(.38f, .30f),
        Joint.LEFT_HIP to GuidePoint(.58f, .62f),
        Joint.RIGHT_HIP to GuidePoint(.42f, .62f),
    ))
    private val contour = PersonLine(listOf(
        GuidePoint(.45f, .1f), GuidePoint(.55f, .1f), GuidePoint(.66f, .28f),
        GuidePoint(.64f, .63f), GuidePoint(.58f, .90f), GuidePoint(.42f, .90f),
        GuidePoint(.36f, .63f), GuidePoint(.34f, .28f),
    ), closed = true)
    private val ref = ImportedReference(pose, .75f, personLines = listOf(contour))
    private fun photo(id: String, preview: String? = "https://example.org/$id.jpg") =
        SocialInspirationItem(id, SocialPlatform.DOUYIN, id, "https://example.org/$id", preview)

    @Test fun onlyMeasuredBodyContoursPass() {
        assertEquals(OutlineStatus.READY, outlineStatus(ref))
        assertEquals(OutlineStatus.NO_POSE, outlineStatus(null))
        assertEquals(OutlineStatus.NO_OUTLINE, outlineStatus(ref.copy(personLines = emptyList())))
        assertEquals(OutlineStatus.NO_OUTLINE, outlineStatus(ref.copy(personLines = listOf(contour.copy(detail = true)))))
    }

    @Test fun rejectsSmallBodyAndUnrelatedContours() {
        val small = PoseShape(pose.joints.mapValues { GuidePoint(it.value.x, it.value.y * .1f) })
        assertEquals(OutlineStatus.NO_POSE, outlineStatus(ref.copy(shape = small)))
        for (line in listOf(
            contour.mapped { GuidePoint(it.x * .3f, it.y) },
            contour.mapped { GuidePoint(it.x, it.y * .2f) },
            contour.copy(points = contour.points.take(3))
        )) assertEquals(OutlineStatus.NO_OUTLINE, outlineStatus(ref.copy(personLines = listOf(line))))
    }

    @Test fun failuresAndMissingLinksDoNotHideLaterMatches() = runBlocking {
        val seen = mutableListOf<String>()
        val results = mutableListOf<CheckedInspiration>()
        screenBatch(listOf(photo("bad"), photo("link", null), photo("manual"), photo("good")), {
            seen += it.id
            when (it.id) {
                "bad" -> error("preview expired")
                "manual" -> outlineStatus(null)
                else -> outlineStatus(ref)
            }
        }, { results += it })
        assertFalse("link" in seen)
        assertEquals(listOf(OutlineStatus.UNAVAILABLE, OutlineStatus.NO_PREVIEW,
            OutlineStatus.NO_POSE, OutlineStatus.READY), results.map { it.status })
        assertEquals(listOf("good"), results.filter { it.ready }.map { it.item.id })
    }

    @Test fun cancellationStopsPublicationAndRemainingWork() = runBlocking {
        val results = mutableListOf<CheckedInspiration>()
        val checked = mutableListOf<String>()
        val failure = runCatching {
            screenBatch(listOf(photo("1"), photo("2"), photo("3")), {
                checked += it.id
                throw CancellationException("left search")
            }, { results += it })
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(results.isEmpty())
        assertFalse("3" in checked)
    }
}
