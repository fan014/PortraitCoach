package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class SceneAlbumTest {
    private val source = "https://www.douyin.com/note/7294785155665759500"
    private val reference = ImportedReference(referenceShape(PracticeGuide()), .75f)

    @Test fun publicAlbumKeepsOrderAndChecksPostAndHost() {
        val images = (1..5).map { """{"uri":"photo$it","url_list":["https://p3-sign.douyinpic.com/$it"]}""" }
        val extra = """{"uri":"bad","url_list":["https://douyinpic.com.example.org/1","https://localhost/2"]}"""
        val list = (images + images.first() + extra).joinToString(",")
        val html = """<script>window._ROUTER_DATA = {"loaderData":{"video_(id)/page":{"videoInfoRes":{"item_list":[{"aweme_id":"7294785155665759500","images":[$list]}]}}}};</script>"""
        assertEquals((1..5).map { "https://p3-sign.douyinpic.com/$it" }, PostAlbum.parse(source, html).map { it.first() })
        assertTrue(PostAlbum.parse(source.dropLast(1)+"1", html).isEmpty())
        assertTrue(PostAlbum.parse(source, "<html>unavailable</html>").isEmpty())
        assertNull(PostAlbum.page("https://example.org/note/7294785155665759500"))
    }

    @Test fun albumPositionSurvivesPendingDraft() {
        val photo = reference.copy(attribution = ReferenceAttribution.socialPrivate("抖音", null, "乌镇", source)
            .copy(albumPosition = 3))
        val decoded = PendingReferenceJson.decode(PendingReferenceJson.encode("content://local", photo))
        assertEquals(3, decoded.reference.attribution.albumPosition)
    }

    @Test fun localBridgeStopsAtPersonAndBlankPictureStaysBlank() {
        val w = 200
        val h = 240
        val pixels = IntArray(w*h) { -1 }
        assertTrue(SceneEdges.detect(w,h,pixels,reference).isEmpty())
        for (y in 0 until h) for (x in 0 until w) {
            if (y in (90+x/10)..(108+x/10)) pixels[y*w+x] = 0xff303030.toInt()
        }
        val scene = SceneEdges.detect(w,h,pixels,reference)
        assertTrue(scene.any { line -> line.points.all { it.x < .5f } })
        assertTrue(scene.any { line -> line.points.all { it.x > .5f } })
        assertFalse(scene.any { line -> line.points.minOf { it.x } < .4f && line.points.maxOf { it.x } > .6f })
    }

    @Test fun croppingClipsTheVisiblePartOfARailing() {
        val line = SceneLine(listOf(GuidePoint(0f,.5f),GuidePoint(.6f,.5f)),SceneDepth.BACKGROUND)
        val points = sceneForCrop(listOf(line), CropFrame(.2f.. .8f, .25f.. .75f)).single().points
        assertEquals(0f, points.first().x, .0001f)
        assertEquals(2f/3, points.last().x, .0001f)
    }
}
