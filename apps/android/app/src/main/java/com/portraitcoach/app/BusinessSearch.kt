package com.portraitcoach.app

import java.net.URI
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray

data class RemoteCandidate(val source: String, val thumbnail: String?, val provider: String,
    val location: String, val preview: Boolean, val link: Boolean, val process: Boolean,
    val author: String? = null)

fun safeServiceUrl(value: String): URI {
    val uri = URI(value.trim())
    require(uri.host != null && uri.rawUserInfo == null && uri.fragment == null) { "接口地址不合法" }
    require(uri.scheme == "https" || (uri.scheme == "http" && uri.host in listOf("localhost", "127.0.0.1"))) {
        "外部接口必须使用 HTTPS；USB 调试可用 localhost 或 127.0.0.1"
    }
    return uri
}

data class ApiResponse(val status: Int, val body: String, val retrySeconds: Long? = null)
interface BusinessTransport {
    suspend fun request(method: String, url: String, token: String, key: String?, body: String?): ApiResponse
}
class BusinessHttpTransport : BusinessTransport {
    override suspend fun request(method: String, url: String, token: String, key: String?, body: String?) = withContext(Dispatchers.IO) {
        safeServiceUrl(url)
        val label = "$method ${loggablePath(url)}"
        val started = System.nanoTime()
        DebugLog.record("http", "→ $label")
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000; connection.readTimeout = 20000
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer $token")
            key?.let { connection.setRequestProperty("Idempotency-Key", it) }
            body?.let {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { out -> out.write(it.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer); if (n < 0) break
                    require(output.size() + n <= 4_000_000) { "服务返回数据过大" }
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            } ?: byteArrayOf()
            require(bytes.size <= 4_000_000) { "服务返回数据过大" }
            val elapsed = (System.nanoTime() - started) / 1_000_000
            if (status in 200..299) {
                DebugLog.record("http", "← $status $label (${elapsed}ms)")
            } else {
                DebugLog.record("http", "← $status $label (${elapsed}ms) ${String(bytes, Charsets.UTF_8).take(800)}")
            }
            ApiResponse(status, String(bytes, Charsets.UTF_8), connection.getHeaderField("Retry-After")?.toLongOrNull())
        } catch (failure: Exception) {
            val elapsed = (System.nanoTime() - started) / 1_000_000
            DebugLog.record("http", "✗ $label (${elapsed}ms) ${failure.javaClass.simpleName}: ${failure.message ?: ""}")
            throw failure
        } finally { connection.disconnect() }
    }
}

/** Saved values contain operation IDs, never credentials or media URLs. */
interface SearchCheckpoint {
    fun get(name: String): String?
    fun put(name: String, value: String?)
}
class BusinessApiError(val status: Int, val code: String, message: String,
    val requestId: String? = null, val fromJob: Boolean = false) : Exception(message)

internal fun installationSecret(saved: String?, persist: (String) -> Unit): String {
    if (saved != null && Regex("guest_[0-9a-f]{64}").matches(saved)) return saved
    val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
    return ("guest_" + bytes.joinToString("") { "%02x".format(it) }).also(persist)
}

class BusinessSearchRepository(val endpoint: String, private val installationKey: String,
    private val checkpoint: SearchCheckpoint, private val transport: BusinessTransport = BusinessHttpTransport(),
    private val pause: suspend (Long) -> Unit = { delay(it) }) : TravelSearchRepository {
    private var accessToken: String? = null
    private val base = safeServiceUrl(endpoint.trimEnd('/') + "/")
    private fun path(path: String): String {
        val target = base.resolve(path)
        require(target.scheme == base.scheme && target.authority == base.authority && target.path.startsWith("/v1/")) { "服务返回了非法任务地址" }
        return target.toString()
    }
    private suspend fun session(): String {
        accessToken?.let { return it }
        require(installationKey.isNotBlank() && !installationKey.contains('\n') && !installationKey.contains('\r')) { "无法初始化会话" }
        val response = transport.request("POST", path("/v1/sessions"), installationKey, null, null)
        checkResponse(response)
        return JSONObject(response.body).getString("access_token").also { accessToken = it }
    }
    private fun checkResponse(response: ApiResponse) {
        if (response.status !in 200..299) {
            val data = runCatching { JSONObject(response.body) }.getOrNull()
            val code = data?.optString("code").orEmpty()
            val requestId = data?.optString("request_id")?.takeUnless { it.isBlank() || it == "null" }
            val message = when(response.status) {
                401 -> "会话已过期，请重试"
                403 -> "图片或来源不允许此操作，请重选或本地导入"
                410 -> "图片或搜索结果已过期/撤销，请返回重新搜索"
                429 -> "服务限流，请在 ${response.retrySeconds ?: 4} 秒后重试"
                else -> "服务请求失败（${response.status}，$code），可重试或本地拍摄"
            }
            throw BusinessApiError(response.status, code, message, requestId)
        }
    }
    private suspend fun call(method: String, route: String, key: String? = null, body: JSONObject? = null): ApiResponse {
        var response = transport.request(method, path(route), session(), key, body?.toString())
        if (response.status == 401) {
            accessToken = null
            response = transport.request(method, path(route), session(), key, body?.toString())
        }
        checkResponse(response)
        return response
    }
    fun newSearch() { checkpoint.put("operation", null) }
    override suspend fun search(request: TravelSearchRequest): TravelSearchResult {
        require(itineraryError(request.itineraryText) == null)
        val body = JSONObject().put("itinerary_text", request.itineraryText).put("locale", "zh-CN")
            .put("preferences", JSONObject().put("styles", JSONArray().put(request.style)).put("shot", "any"))
        val digest = MessageDigest.getInstance("SHA-256").digest(body.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        var op = checkpoint.get("operation")?.let { JSONObject(it) }
        if (op == null || op.getString("digest") != digest) {
            op = JSONObject().put("digest", digest).put("key", UUID.randomUUID().toString())
            checkpoint.put("operation", op.toString())
        }
        if (!op.has("job")) {
            val accepted = JSONObject(call("POST", "/v1/search-jobs", op.getString("key"), body).body)
            op.put("job", accepted.getString("job_id"))
            checkpoint.put("operation", op.toString())
            DebugLog.record("job", "已受理 job=${op.getString("job")}")
        }
        val jobRoute = "/v1/jobs/" + encode(op.getString("job"))
        var backoff = 1L
        while (true) {
            currentCoroutineContext().ensureActive()
            val response = call("GET", jobRoute)
            val job = JSONObject(response.body)
            when(job.getString("status")) {
                "succeeded" -> break
                "failed" -> {
                    val detail = job.optJSONObject("error")
                    DebugLog.record("job", "任务失败 job=${job.optString("job_id")} code=${detail?.optString("code").orEmpty()} message=${detail?.optString("message").orEmpty()} retryable=${detail?.optBoolean("retryable")} request_id=${detail?.optString("request_id").orEmpty()}")
                    throw BusinessApiError(422, detail?.optString("code").orEmpty(), "搜索任务失败，请重新搜索或直接拍摄",
                        detail?.optString("request_id")?.takeUnless { it.isBlank() || it == "null" }, fromJob = true)
                }
                "cancelled" -> error("服务端搜索已取消，请重新搜索")
                "queued", "running" -> pause((response.retrySeconds ?: backoff).coerceIn(1, 60) * 1000)
                else -> error("未知任务状态，请检查服务版本")
            }
            backoff = (backoff * 2).coerceAtMost(4)
        }
        val groups = linkedMapOf<String, TravelGroup>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        var outcome = "full"
        val sources = linkedSetOf<String>()
        do {
            val page = JSONObject(call("GET", "/v1/search-jobs/${encode(op.getString("job"))}/results" +
                (cursor?.let { "?cursor=${encode(it)}" } ?: "")).body)
            outcome = page.getString("outcome")
            val reports = page.getJSONArray("sources")
            for (i in 0 until reports.length()) { val s = reports.getJSONObject(i); sources += "${s.getString("provider_id")}: ${s.getString("status")}" }
            val array = page.getJSONArray("groups")
            for (i in 0 until array.length()) {
                val group = array.getJSONObject(i); val id = group.getString("group_id")
                val items = group.getJSONArray("items")
                val candidates = (0 until items.length()).map { n ->
                    val item = items.getJSONObject(n); val rights = item.getJSONObject("rights")
                    TravelCandidate(item.getString("image_id"), item.getString("title"), remote = RemoteCandidate(
                        item.getString("source_url"), item.optString("thumbnail_url").takeUnless { it.isBlank() || it == "null" },
                        item.getString("provider_id"), item.getString("location_match"), rights.optBoolean("preview_allowed"),
                        rights.optBoolean("link_allowed"), rights.optString("status") == "verified" && rights.optBoolean("download_allowed") && rights.optBoolean("derivation_allowed"),
                        item.optString("author").takeUnless { it.isBlank() || it == "null" }))
                }
                val old = groups[id]
                groups[id] = TravelGroup(id, listOf(group.optString("place"), group.optString("scene")).filter { it.isNotBlank() && it != "null" }.joinToString(" · "),
                    (old?.items.orEmpty() + candidates).distinctBy { it.id })
            }
            cursor = page.optString("next_cursor").takeUnless { it.isBlank() || it == "null" }
            require(cursor == null || (cursors.add(cursor) && cursors.size <= 100)) { "分页游标重复或结果过多，请缩小行程" }
        } while (cursor != null)
        DebugLog.record("job", "结果 outcome=$outcome groups=${groups.size} sources=${sources.joinToString("；")}")
        return TravelSearchResult(groups.values.toList(), "${when(outcome) { "partial" -> "部分来源失败"; "empty" -> "没有匹配图片"; "fallback" -> "授权回退结果"; else -> "搜索完成" }}\n${sources.joinToString("；")}")
    }
    suspend fun cancel() {
        val op = checkpoint.get("operation")?.let { JSONObject(it) } ?: return
        if (op.has("job")) call("DELETE", "/v1/jobs/${encode(op.getString("job"))}", "cancel-${op.getString("key")}")
        checkpoint.put("operation", null)
    }

    /**
     * Public-index inspiration is relayed by our backend first. Only when that
     * route is unavailable (old server / network failure) does the app fall
     * back to the direct public-index client.
     */
    suspend fun inspiration(keyword: String): SocialInspirationResult {
        require(keyword.isNotBlank()) { "请先输入地点或场景" }
        return try {
            val response = call("POST", "/v1/inspiration/search", body = JSONObject().put("keyword", keyword.trim().take(60)))
            parseInspirationResponse(JSONObject(response.body))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BusinessApiError) {
            if (failure.status in setOf(404, 502, 503, 504)) directInspirationFallback(keyword) else throw failure
        } catch (_: Exception) {
            directInspirationFallback(keyword)
        }
    }

    private suspend fun directInspirationFallback(keyword: String): SocialInspirationResult {
        val direct = SocialInspirationClient().search(keyword)
        return direct.copy(notices = listOf("后端灵感服务暂不可用，已回退直连公开索引") + direct.notices)
    }

    suspend fun reference(candidate: TravelCandidate): String {
        require(candidate.remote?.process == true) { "当前图片仅可查看来源，不能生成轮廓" }
        val name = "reference-${candidate.id}"
        val key = checkpoint.get(name) ?: UUID.randomUUID().toString().also { checkpoint.put(name, it) }
        val created = JSONObject(call("POST", "/v1/references", key,
            JSONObject().put("source_type", "candidate").put("image_id", candidate.id)).body)
        // Refresh the short-lived link and recheck rights even after an idempotent replay.
        val data = JSONObject(call("GET", "/v1/references/${encode(created.getString("reference_id"))}").body)
        val rights = data.getJSONObject("rights")
        require(rights.optString("status") == "verified" && rights.optBoolean("download_allowed") && rights.optBoolean("derivation_allowed")) { "参考图使用权限已变化，请换图" }
        val media = data.getJSONObject("media")
        require(java.time.Instant.parse(media.getString("expires_at")).isAfter(java.time.Instant.now())) { "媒体地址已过期，请重新选择后重试" }
        return media.getString("url").also { safeServiceUrl(it) }
    }
    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
