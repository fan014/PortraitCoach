package com.portraitcoach.app

import java.net.URI
import java.net.URLDecoder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SocialInspirationTest {
    private val xhsId = "63b12814000000001f0010ca"

    @Test fun queryIsHttpsSiteScopedAndEncoded() {
        for (platform in SocialPlatform.entries) {
            val url = URI(socialInspirationUrl(platform, "乌镇西栅 & 全身"))
            assertEquals("https", url.scheme)
            assertEquals("image.so.com", url.host)
            assertTrue(url.rawQuery.contains("src=srp"))
            val query = URLDecoder.decode(url.rawQuery.substringAfter("q=").substringBefore("&"), "UTF-8")
            assertEquals("site:${platform.domain} 乌镇西栅 & 全身 拍照", query)
        }
    }

    @Test fun onlyCanonicalPublicPostLinksAreAccepted() {
        assertEquals(
            SocialPlatform.XIAOHONGSHU to "https://www.xiaohongshu.com/explore/$xhsId",
            canonicalSocialSourceUrl("http://www.xiaohongshu.com/discovery/item/$xhsId"),
        )
        assertEquals(
            SocialPlatform.DOUYIN to "https://www.douyin.com/note/7498333356146707727",
            canonicalSocialSourceUrl("https://www.douyin.com/note/7498333356146707727"),
        )
        assertNull(canonicalSocialSourceUrl("https://www.xiaohongshu.com/user/profile/655c4da5000000000403af3c"))
        assertNull(canonicalSocialSourceUrl("https://example.com/explore/$xhsId"))
        assertNull(canonicalSocialSourceUrl("https://user:pass@www.xiaohongshu.com/explore/$xhsId"))
    }

    @Test fun parserFiltersOtherPlatformsUnsafeThumbnailsAndDuplicates() {
        val payload = JSONObject(
            """{"list":[
              {"id":"x1","title":"乌镇西栅 拍照姿势","link":"https://www.xiaohongshu.com/discovery/item/$xhsId","_thumb":"https://p0.ssl.qhimgs1.com/x1.jpg","width":"720","height":"960"},
              {"id":"x1","title":"重复","link":"https://www.xiaohongshu.com/explore/$xhsId","_thumb":"https://p0.ssl.qhimgs1.com/x1.jpg"},
              {"id":"d1","title":"抖音图文","link":"https://www.douyin.com/note/7498333356146707727","_thumb":"https://p0.ssl.qhimgs1.com/d1.jpg"},
              {"id":"x2","title":"非白名单缩略图","link":"https://www.xiaohongshu.com/explore/$xhsId","_thumb":"https://evil.example/x2.jpg"},
              {"id":"x3","title":"主页不是帖子","link":"https://www.xiaohongshu.com/user/profile/655c4da5000000000403af3c","_thumb":"https://p0.ssl.qhimgs1.com/x3.jpg"}
            ]}"""
        )
        val items = parseSocialInspiration(payload, SocialPlatform.XIAOHONGSHU)
        assertEquals(1, items.size)
        val item = items.single()
        assertEquals("x1", item.id)
        assertEquals("https://www.xiaohongshu.com/explore/$xhsId", item.sourceUrl)
        assertEquals("https://p0.ssl.qhimgs1.com/x1.jpg", item.previewUrl)
        assertEquals(720, item.width)
        assertEquals("来源：小红书 · 作者：见原帖", item.attributionLine)
        val attribution = item.referenceAttribution()
        assertEquals(ReferenceOrigin.SOCIAL_PRIVATE, attribution.origin)
        assertEquals(item.sourceUrl, attribution.sourceUrl)
        assertFalse(attribution.cloudUploadAllowed)
        assertFalse(attribution.offlinePackAllowed)
    }

    @Test fun douyinParserKeepsOnlyDouyinPostsAndUsesSourceAuthorFallback() {
        val payload = JSONObject(
            """{"list":[
              {"id":"d1","title":"当然要拍照记录啦","author":"原作者甲","link":"https://www.douyin.com/video/7342545507379596563","thumb":"https://p5.ssl.qhimgs1.com/d1.jpg"},
              {"id":"x1","title":"小红书","link":"https://www.xiaohongshu.com/explore/$xhsId","thumb":"https://p0.ssl.qhimgs1.com/x1.jpg"}
            ]}"""
        )
        val item = parseSocialInspiration(payload, SocialPlatform.DOUYIN).single()
        assertEquals("https://www.douyin.com/video/7342545507379596563", item.sourceUrl)
        assertEquals("来源：抖音 · 作者：原作者甲", item.attributionLine)
    }

    @Test fun backendResponseParserKeepsReviewOnlyItemsAndReportsPlatformStatus() {
        val payload = JSONObject(
            """{"outcome":"partial","notice":"抖音暂未取到结果，可稍后重试。","items":[
              {"id":"x1","platform":"xiaohongshu","title":"乌镇西栅 拍照","source_url":"https://www.xiaohongshu.com/explore/$xhsId","preview_url":"https://60.205.244.91/v1/inspiration/preview?ticket=abc","author":null,"author_display":"见原帖","width":720,"height":960},
              {"id":"x2","platform":"xiaohongshu","title":"重复","source_url":"https://www.xiaohongshu.com/explore/$xhsId","preview_url":"https://60.205.244.91/v1/inspiration/preview?ticket=def"}
            ],"sources":[{"platform":"xiaohongshu","platform_label":"小红书","status":"ok","result_count":1},{"platform":"douyin","platform_label":"抖音","status":"rate_limited","reason_code":"PROVIDER_RATE_LIMITED"}]}"""
        )
        val result = parseInspirationResponse(payload)
        assertEquals(2, result.items.size)
        assertEquals("https://60.205.244.91/v1/inspiration/preview?ticket=abc", result.items.first().previewUrl)
        assertEquals("来源：小红书 · 作者：见原帖", result.items.first().attributionLine)
        assertTrue(result.notices.any { it.contains("抖音") && it.contains("限流") })
        assertTrue(result.notices.any { it.contains("暂未取到结果") })
    }

    @Test fun itineraryBecomesShortInspirationKeyword() {
        assertEquals("乌镇西栅", inspirationKeywordFromItinerary("第一天：乌镇西栅，河边全身照\n第二天：东栅巷道，半身人像"))
        assertEquals("乌镇", inspirationKeywordFromItinerary("乌镇两日。第一天西栅河边拍全身"))
        assertEquals("西湖断桥", inspirationKeywordFromItinerary("去西湖断桥拍照"))
    }
}
