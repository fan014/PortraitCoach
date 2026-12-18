package com.portraitcoach.app

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TravelSearchTest {
    @Test fun validatesBlankAndLimitWithoutDiscardingInput() {
        assertNotNull(itineraryError(" \n "))
        assertNotNull(itineraryError("。；;"))
        assertNull(itineraryError("乌".repeat(4000)))
        assertNotNull(itineraryError("乌".repeat(4001)))
    }

    @Test fun groupsOnlyByUserSuppliedStopsAndSkipsEmptyLines() {
        assertEquals(listOf("西栅", "东栅", "河边"), itineraryStops(" 西栅\n\n东栅；河边。 "))
        assertEquals(14, itineraryStops((1..20).joinToString("\n") { "景点$it" }).size)
    }

    @Test fun demoUsesUniqueIdsAndAvailableCameraTemplates() = runBlocking {
        val result = DemoTravelSearchRepository(DemoScenario.RESULTS).search(TravelSearchRequest("西栅\n东栅", "自然"))
        assertEquals(2, result.groups.size)
        val candidates = result.groups.flatMap { it.items }
        assertEquals(candidates.size, candidates.map { it.id }.distinct().size)
        assertTrue(candidates.all { it.templateIndex in practiceTemplates.indices })
        assertTrue(result.notice.contains("非真实"))
    }

    @Test fun emptyAndPartialResultsRemainDistinct() = runBlocking {
        val request = TravelSearchRequest("乌镇", "自然")
        assertTrue(DemoTravelSearchRepository(DemoScenario.EMPTY).search(request).groups.isEmpty())
        val partial = DemoTravelSearchRepository(DemoScenario.PARTIAL).search(request)
        assertTrue(partial.groups.isNotEmpty())
        assertTrue(partial.notice.contains("超时"))
    }

    @Test fun failureIsAnErrorRatherThanEmptySuccess() = runBlocking {
        val result = runCatching {
            DemoTravelSearchRepository(DemoScenario.FAILURE).search(TravelSearchRequest("乌镇", "自然"))
        }
        assertTrue(result.isFailure)
    }

    @Test fun leavingSearchCancelsPendingWork() = runBlocking {
        var delivered = false
        val job = launch {
            DemoTravelSearchRepository(DemoScenario.RESULTS).search(TravelSearchRequest("乌镇", "自然"))
            delivered = true
        }
        yield()
        job.cancelAndJoin()
        assertFalse(delivered)
    }
}
