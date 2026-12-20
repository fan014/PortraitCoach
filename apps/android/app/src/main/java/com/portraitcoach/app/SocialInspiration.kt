package com.portraitcoach.app

import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SocialPlatform(val label: String, val domain: String) {
    XIAOHONGSHU("小红书", "xiaohongshu.com"),
    DOUYIN("抖音", "douyin.com"),
}

/**
 * Public-index result shown in the "external inspiration" panel. It is not a
 * [TravelCandidate] and cannot be turned into a pose reference implicitly.
 */
data class SocialInspirationItem(
    val id: String,
    val platform: SocialPlatform,
    val title: String,
    val sourceUrl: String,
    val previewUrl: String?,
    val author: String? = null,
    val width: Int? = null,
    val height: Int? = null,
) {
    val attributionLine: String
        get() = "来源：${platform.label} · 作者：${author?.takeIf { it.isNotBlank() } ?: "见原帖"}"

    fun referenceAttribution(): ReferenceAttribution =
        ReferenceAttribution.socialPrivate(platform.label, author, title, sourceUrl)
}

data class SocialInspirationResult(
    val items: List<SocialInspirationItem>,
    val notices: List<String> = emptyList(),
)

fun inspirationKeywordFromItinerary(text: String): String {
    val first = text.lineSequence().map(String::trim).firstOrNull(String::isNotBlank).orEmpty()
    var value = first.replace(Regex("^第[一二三四五六七八九十百0-9]+天\\s*[:：、.\\-]?\\s*"), "")
    value = value.split('。', '；', ';', '，', ',', '\n').firstOrNull(String::isNotBlank).orEmpty().trim()
    value = value.removePrefix("去").trim()
    value = value.replace(Regex("(?:[一二两三四五六七八九十0-9]+日(?:游|行程)?|旅游|旅行|攻略|拍照|拍全身|拍半身)+$"), "").trim()
    return (value.ifBlank { first }).take(24)
}

/** Short, site-scoped query; long pose/style terms dilute the public image index. */
fun socialInspirationQuery(platform: SocialPlatform, keyword: String): String =
    "site:${platform.domain} ${keyword.trim()} 拍照"

fun socialInspirationUrl(platform: SocialPlatform, keyword: String): String {
    require(keyword.isNotBlank()) { "请先输入地点或场景" }
    return socialInspirationUrlForQuery(socialInspirationQuery(platform, keyword))
}

private fun socialInspirationUrlForQuery(rawQuery: String): String {
    val query = URLEncoder.encode(rawQuery, "UTF-8")
    return "https://image.so.com/j?q=$query&src=srp&sn=0&pn=20"
}

private val xhsNoteRegex = Regex("/(?:explore|discovery/item)/([0-9a-fA-F]{24})(?:/|$)")
private val douyinPostRegex = Regex("/(video|note)/(\\d{8,})(?:/|$)")

/** Only canonical public post links are allowed; profile, search and short-link pages are not posts. */
fun canonicalSocialSourceUrl(link: String): Pair<SocialPlatform, String>? {
    val normalized = when {
        link.startsWith("//") -> "https:$link"
        link.startsWith("http://") -> "https://" + link.removePrefix("http://")
        else -> link.trim()
    }
    val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
    val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
    if (uri.userInfo != null || uri.scheme != "https") return null
    return when {
        host == SocialPlatform.XIAOHONGSHU.domain || host.endsWith(".${SocialPlatform.XIAOHONGSHU.domain}") -> {
            val id = xhsNoteRegex.find(uri.path.orEmpty())?.groupValues?.get(1)?.lowercase() ?: return null
            SocialPlatform.XIAOHONGSHU to "https://www.xiaohongshu.com/explore/$id"
        }
        host == SocialPlatform.DOUYIN.domain || host.endsWith(".${SocialPlatform.DOUYIN.domain}") -> {
            val match = douyinPostRegex.find(uri.path.orEmpty()) ?: return null
            SocialPlatform.DOUYIN to "https://www.douyin.com/${match.groupValues[1]}/${match.groupValues[2]}"
        }
        else -> null
    }
}

private fun safePreviewUrl(value: String?): String? {
    if (value.isNullOrBlank()) return null
    val normalized = if (value.startsWith("//")) "https:$value" else value.trim()
    val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (uri.scheme != "https" || uri.userInfo != null || uri.port !in listOf(-1, 443)) return null
    val allowed = host == "qhimgs1.com" || host.endsWith(".qhimgs1.com") ||
        host == "qhimgs.com" || host.endsWith(".qhimgs.com")
    return if (allowed) uri.toString() else null
}

private fun cleanInspirationText(value: String?): String =
    value.orEmpty().replace(Regex("\\s+"), " ").trim().take(180)

private fun positiveInt(value: Any?): Int? = when (value) {
    is Number -> value.toInt().takeIf { it > 0 }
    else -> value?.toString()?.toIntOrNull()?.takeIf { it > 0 }
}

fun parseSocialInspiration(payload: JSONObject, platform: SocialPlatform, limit: Int = 12): List<SocialInspirationItem> {
    val array = payload.optJSONArray("list") ?: return emptyList()
    val result = mutableListOf<SocialInspirationItem>()
    val seenIds = mutableSetOf<String>()
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        val source = canonicalSocialSourceUrl(item.optString("link")) ?: continue
        if (source.first != platform) continue
        val sourceUrl = source.second
        val preview = safePreviewUrl(item.optString("_thumb")) ?: safePreviewUrl(item.optString("thumb"))
        if (preview == null) continue
        val rawId = item.optString("id").takeIf { it.isNotBlank() }
            ?: MessageDigest.getInstance("SHA-256").digest("$sourceUrl|$preview".toByteArray())
                .joinToString("") { "%02x".format(it) }.take(24)
        if (!seenIds.add(rawId)) continue
        val author = cleanInspirationText(item.optString("author")).ifBlank { null }
        result += SocialInspirationItem(
            id = rawId,
            platform = platform,
            title = cleanInspirationText(item.optString("title")).ifBlank { "未命名外部灵感" },
            sourceUrl = sourceUrl,
            previewUrl = preview,
            author = author,
            width = positiveInt(item.opt("width")),
            height = positiveInt(item.opt("height")),
        )
        if (result.size >= limit) break
    }
    return result
}

/** Parse the backend relay response; the app only uses its own API in the normal path. */
fun parseInspirationResponse(payload: JSONObject, limit: Int = 16): SocialInspirationResult {
    val items = mutableListOf<SocialInspirationItem>()
    val array = payload.optJSONArray("items") ?: return SocialInspirationResult(
        emptyList(), listOf("后端灵感服务返回格式不完整，请稍后重试"),
    )
    val seen = mutableSetOf<String>()
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        val platform = when (item.optString("platform")) {
            "xiaohongshu" -> SocialPlatform.XIAOHONGSHU
            "douyin" -> SocialPlatform.DOUYIN
            else -> continue
        }
        val source = canonicalSocialSourceUrl(item.optString("source_url")) ?: continue
        if (source.first != platform) continue
        val rawPreview = item.optString("preview_url").takeUnless { it.isBlank() || it == "null" }
        val preview = rawPreview?.let { runCatching { safeServiceUrl(it).toString() }.getOrNull() }
            ?: rawPreview?.takeIf { it.startsWith("https://") && uriHost(it)?.endsWith("qhimgs1.com") == true }
        val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
        if (!seen.add(id)) continue
        items += SocialInspirationItem(
            id = id,
            platform = platform,
            title = cleanInspirationText(item.optString("title")).ifBlank { "未命名外部灵感" },
            sourceUrl = source.second,
            previewUrl = preview,
            author = cleanInspirationText(item.optString("author")).ifBlank { null },
            width = positiveInt(item.opt("width")),
            height = positiveInt(item.opt("height")),
        )
        if (items.size >= limit) break
    }
    val notices = mutableListOf<String>()
    payload.optString("notice").takeUnless { it.isBlank() || it == "null" }?.let { notices += it }
    val sources = payload.optJSONArray("sources")
    if (sources != null) {
        for (index in 0 until sources.length()) {
            val source = sources.optJSONObject(index) ?: continue
            val status = source.optString("status")
            if (status !in setOf("ok", "empty")) {
                val label = cleanInspirationText(source.optString("platform_label")).ifBlank { "部分平台" }
                val code = source.optString("reason_code").takeUnless { it.isBlank() || it == "null" }
                val line = when (status) {
                    "timeout" -> "请求超时"
                    "rate_limited" -> "暂时被限流"
                    "error" -> if (code == "STALE_CACHE") "暂时使用上次结果" else "请求失败"
                    "partial" -> "暂时使用上次结果"
                    else -> "暂未取到结果"
                }
                notices += "$label：$line"
            }
        }
    }
    return SocialInspirationResult(items, notices.distinct())
}

private fun uriHost(value: String): String? = runCatching { URI(value).host?.lowercase() }.getOrNull()

class SocialInspirationClient {
    suspend fun search(keyword: String): SocialInspirationResult = coroutineScope {
        require(keyword.isNotBlank()) { "请先输入地点或场景" }
        val outcomes = SocialPlatform.entries.map { platform ->
            async(Dispatchers.IO) {
                runCatching { platform to fetchWithFallback(platform, keyword) }
            }
        }.awaitAll()
        val items = mutableListOf<SocialInspirationItem>()
        val notices = mutableListOf<String>()
        for ((index, outcome) in outcomes.withIndex()) {
            outcome.fold(
                onSuccess = { (_, found) -> items += found },
                onFailure = {
                    val detail = it.message?.takeIf(String::isNotBlank)?.let { reason -> "（$reason）" }.orEmpty()
                    notices += "${SocialPlatform.entries[index].label}暂时没有取到公开结果$detail，可稍后重试"
                },
            )
        }
        SocialInspirationResult(items.take(16), notices)
    }

    private class InspirationHttpException(val retryable: Boolean, message: String) : Exception(message)

    private suspend fun fetchWithFallback(platform: SocialPlatform, keyword: String): List<SocialInspirationItem> {
        val base = socialInspirationQuery(platform, keyword)
        val variants = listOf(base, "site:${platform.domain} ${keyword.trim()} 拍照姿势")
        var sawSuccess = false
        var lastError: Exception? = null
        for (query in variants) {
            for (attempt in 0..1) {
                try {
                    val found = fetchQuery(platform, query)
                    sawSuccess = true
                    if (found.isNotEmpty()) return found
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: InspirationHttpException) {
                    lastError = failure
                    if (!failure.retryable || attempt == 1) break
                    delay(500L * (attempt + 1))
                } catch (failure: Exception) {
                    lastError = InspirationHttpException(true, "索引返回内容无法解析")
                    if (attempt == 1) break
                    delay(500L * (attempt + 1))
                }
            }
        }
        if (!sawSuccess && lastError != null) throw lastError
        return emptyList()
    }

    private suspend fun fetchQuery(platform: SocialPlatform, rawQuery: String): List<SocialInspirationItem> =
        withContext(Dispatchers.IO) {
            val connection = safeServiceUrl(socialInspirationUrlForQuery(rawQuery)).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 9000
                connection.readTimeout = 12000
                connection.setRequestProperty("User-Agent", "PortraitCoach/0.18 (Android external inspiration; public index)")
                connection.setRequestProperty("Accept", "application/json, application/javascript;q=0.9")
                connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
                val status = try {
                    connection.responseCode
                } catch (timeout: java.net.SocketTimeoutException) {
                    throw InspirationHttpException(true, "请求超时")
                } catch (_: java.io.IOException) {
                    throw InspirationHttpException(true, "网络错误")
                }
                if (status != 200) {
                    throw InspirationHttpException(
                        retryable = status == 429 || status >= 500,
                        message = if (status == 429) "索引暂时限流" else "索引 HTTP $status",
                    )
                }
                val type = connection.contentType.orEmpty().substringBefore(';')
                if (type != "application/json" && type != "application/javascript" && type != "text/javascript") {
                    throw InspirationHttpException(true, "索引返回了验证页或非 JSON 内容")
                }
                val bytes = try {
                    connection.inputStream.use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > 2_000_000) throw InspirationHttpException(false, "索引返回内容过大")
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                } catch (timeout: java.net.SocketTimeoutException) {
                    throw InspirationHttpException(true, "读取超时")
                } catch (failure: InspirationHttpException) {
                    throw failure
                } catch (_: java.io.IOException) {
                    throw InspirationHttpException(true, "读取网络响应失败")
                }
                parseSocialInspiration(JSONObject(String(bytes, Charsets.UTF_8)), platform)
            } finally {
                connection.disconnect()
            }
        }
}
