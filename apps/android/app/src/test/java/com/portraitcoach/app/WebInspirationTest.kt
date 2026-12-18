package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class WebInspirationTest {
    @Test fun searchUsesOnlySelectedSiteAndEncodedTerms() {
        for ((target, domain) in webTargets) {
            val url = java.net.URI(inspirationUrl(target, "乌镇 & #", "自然"))
            assertEquals("www.bing.com", url.host)
            assertNull(url.fragment)
            assertFalse(url.rawQuery.contains("&"))
            assertEquals(domain.isEmpty(), url.path == "/images/search")
            val query = java.net.URLDecoder.decode(url.rawQuery, "UTF-8")
            assertTrue(query.endsWith("乌镇 & # 自然 人像 拍照构图"))
            if (domain.isNotEmpty()) assertTrue(query.startsWith("q=site:$domain "))
        }
    }
}
