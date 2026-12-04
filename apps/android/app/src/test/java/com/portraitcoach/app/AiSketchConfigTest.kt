package com.portraitcoach.app

import org.junit.Test
import org.junit.Assert.*

class AiSketchConfigTest {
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
