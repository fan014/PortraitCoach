package com.portraitcoach.app

import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Public photo lists only. Never follow a redirect to a login or a different post. */
internal object PostAlbum {
    fun page(source: String): String? {
        val (site, canonical) = canonicalSocialSourceUrl(source) ?: return null
        val id = canonical.substringAfterLast('/')
        return when (site) {
            SocialPlatform.DOUYIN -> if ("/note/" in canonical) "https://www.iesdouyin.com/share/video/$id/" else null
            SocialPlatform.XIAOHONGSHU -> canonical
        }
    }

    private fun imageUrl(raw: String, domain: String): String? {
        val url = raw.trim().replaceFirst(Regex("^http://"), "https://")
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        return url.takeIf { uri.scheme == "https" && uri.rawUserInfo == null && uri.port in listOf(-1, 443) &&
            (host == domain || host.endsWith(".$domain")) }
    }

    private fun objects(array: JSONArray?): List<JSONObject> =
        (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }

    fun parse(source: String, html: String): List<List<String>> {
        val (site, canonical) = canonicalSocialSourceUrl(source) ?: return emptyList()
        val id = canonical.substringAfterLast('/')
        val douyin = site == SocialPlatform.DOUYIN
        val marker = if (douyin) "_ROUTER_DATA" else "__INITIAL_STATE__"
        val start = Regex(marker + """\s*=\s*""").find(html)?.range?.last ?: return emptyList()
        val raw = html.substring(start+1).substringBefore("</script>").trim().trimEnd(';')
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val photos = if (douyin) {
            val loader = root.optJSONObject("loaderData") ?: return emptyList()
            loader.keys().asSequence().flatMap { key ->
                objects(loader.optJSONObject(key)?.optJSONObject("videoInfoRes")?.optJSONArray("item_list")).asSequence()
            }.firstOrNull { it.optString("aweme_id") == id }?.optJSONArray("images")
        } else {
            val notes = root.optJSONObject("note")?.optJSONObject("noteDetailMap") ?: return emptyList()
            notes.keys().asSequence().mapNotNull { notes.optJSONObject(it)?.optJSONObject("note") }
                .firstOrNull { it.optString("noteId") == id }?.optJSONArray("imageList")
        }
        val seen = mutableSetOf<String>()
        return objects(photos).mapNotNull { photo ->
            val urls = if (douyin) {
                val list = photo.optJSONArray("url_list") ?: return@mapNotNull null
                (0 until list.length()).mapNotNull { imageUrl(list.optString(it), "douyinpic.com") }
            } else {
                (listOf(photo.optString("urlDefault"), photo.optString("urlPre")) +
                    objects(photo.optJSONArray("infoList")).map { it.optString("url") })
                    .mapNotNull { imageUrl(it, "xhscdn.com") }
            }
            val first = urls.firstOrNull() ?: return@mapNotNull null
            val key = photo.optString(if (douyin) "uri" else "fileId").ifBlank { first.substringBefore('?') }
            urls.distinct().takeIf { seen.add(key) }
        }
    }

    suspend fun load(source: String): List<List<String>> = withContext(Dispatchers.IO) {
        val url = page(source) ?: return@withContext emptyList()
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7000
            connection.readTimeout = 10000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36")
            if (connection.responseCode != 200) return@withContext emptyList()
            val html = connection.inputStream.bufferedReader().use { input ->
                val buffer = CharArray(8192)
                buildString {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(length + n <= 4_000_000)
                        append(buffer, 0, n)
                    }
                }
            }
            parse(source, html)
        } finally { connection.disconnect() }
    }
}
