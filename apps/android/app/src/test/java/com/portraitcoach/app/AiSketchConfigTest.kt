package com.portraitcoach.app

import org.junit.Test
import org.junit.Assert.*

class AiSketchConfigTest {
    @Test fun usesShortLivedSessionForSketchOnly() = kotlinx.coroutines.runBlocking {
        val transport = object : BusinessTransport {
            override suspend fun request(method: String, url: String, token: String, key: String?, body: String?): ApiResponse {
                assertEquals("POST", method)
                assertEquals("https://example.com/v1/sessions", url)
                assertEquals("installation", token)
                assertNull(body)
                return ApiResponse(201, """{"access_token":"short-session"}""")
            }
        }
        val config = issueSketchSession("https://example.com", "installation", transport)
        assertEquals("https://example.com/v1/sketch", config.endpoint)
        assertEquals("short-session", config.token)
    }

    @Test fun acceptsSecureGatewayAndUsbLoopback() {
        AiSketchConfig("https://example.com/v1/sketch","test-token").validate()
        AiSketchConfig("http://127.0.0.1:8787/v1/sketch","test-token").validate()
    }
    @Test fun rejectsUnconfiguredAndCredentialBearingUrls() {
        listOf("", "http://example.com/v1/sketch", "https://key@example.com/v1/sketch", "https://example.com/v1/sketch?key=secret", "file:///tmp/sketch").forEach {
            assertTrue(runCatching { AiSketchConfig(it,"test-token").validate() }.isFailure)
        }
    }
    @Test fun requiresTokenAndRejectsHeaderInjection() {
        listOf("", "abc\r\nAuthorization: injected").forEach {
            assertTrue(runCatching { AiSketchConfig("https://example.com/v1/sketch",it).validate() }.isFailure)
        }
    }
    @Test fun aiProvenanceSurvivesCropAndFit() {
        val ref=ImportedReference(referenceShape(PracticeGuide()),.75f,aiGenerated=true)
        assertTrue(ref.cropped(0f,0f,1f,1f).fit(1f).aiGenerated)
    }
}
