package com.portraitcoach.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import java.io.File
import java.net.HttpURLConnection
import kotlinx.coroutines.*

suspend fun downloadReference(context: Context, url: String): File = withContext(Dispatchers.IO) {
    val connection = safeServiceUrl(url).toURL().openConnection() as HttpURLConnection
    val file = File.createTempFile("reference-", ".image", context.cacheDir)
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15000; connection.readTimeout = 20000
        require(connection.responseCode == 200) { "图片不可读取或已过期，请重新选择后重试" }
        require(connection.contentType?.substringBefore(';') in listOf("image/jpeg", "image/png", "image/webp")) { "图片格式不支持" }
        var total = 0
        connection.inputStream.use { input -> file.outputStream().use { output ->
            val buffer = ByteArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer); if (n < 0) break
                total += n; require(total <= 12_000_000) { "图片超过 12MB，请换图" }; output.write(buffer, 0, n)
            }
        } }
        file
    } catch (e: Exception) { file.delete(); throw e }
    finally { connection.disconnect() }
}

@Composable
fun CandidateThumbnail(candidate: TravelCandidate, context: Context, modifier: Modifier) {
    var bitmap by remember(candidate.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(candidate.id) { mutableStateOf(false) }
    var retry by remember(candidate.id) { mutableIntStateOf(0) }
    LaunchedEffect(candidate.id, retry) {
        val remote = candidate.remote ?: return@LaunchedEffect
        if (!remote.preview || remote.thumbnail == null) return@LaunchedEffect
        failed = false
        try {
            val file = downloadReference(context, remote.thumbnail)
            try { bitmap = withContext(Dispatchers.IO) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 80_000_000)
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                    inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 400)
                }) ?: error("图片解码失败")
            } } finally { file.delete() }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { failed = true }
    }
    Box(modifier) {
        bitmap?.let { Image(it.asImageBitmap(), candidate.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: TextButton(onClick = { retry++ }, enabled = candidate.remote?.preview == true && candidate.remote.thumbnail != null) {
                Text(if (failed) "图片失败\n点按重试" else if (candidate.remote?.preview == true) "加载图片" else "仅来源信息")
            }
    }
}

internal val webTargets = linkedMapOf(
    "抖音" to "douyin.com", "小红书" to "xiaohongshu.com",
    "Instagram" to "instagram.com", "全网图片" to ""
)

internal fun inspirationUrl(target: String, keyword: String, style: String): String {
    require(keyword.isNotBlank())
    val domain = webTargets.getValue(target)
    val filter = if (domain.isBlank()) "" else "site:$domain "
    val path = if (domain.isBlank()) "images/search" else "search"
    val query = "$filter${keyword.trim()} $style 人像 拍照构图"
    return "https://www.bing.com/$path?q=" + java.net.URLEncoder.encode(query, "UTF-8")
}

@Composable
fun WebInspiration(style: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var keyword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    Text("网页找灵感", style = MaterialTheme.typography.titleMedium)
    Text("通过浏览器搜索公开页面。只发送下方关键词和风格，部分帖子需登录原平台。", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(value = keyword, onValueChange = { keyword = it.take(80) },
        label = { Text("地点或场景，如乌镇西栅河边") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    webTargets.keys.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth()) {
            row.forEach { target ->
                OutlinedButton(enabled = keyword.isNotBlank(), modifier = Modifier.weight(1f), onClick = {
                    val url = inspirationUrl(target, keyword, style)
                    error = runCatching {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                    }.isFailure
                }) { Text(target) }
            }
        }
    }
    if (error) Text("未能打开浏览器，请检查默认浏览器设置。")
}

@Composable
private fun InspirationThumbnail(item: SocialInspirationItem, modifier: Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var bitmap by remember(item.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var retry by remember(item.id) { mutableIntStateOf(0) }
    LaunchedEffect(item.id, retry) {
        val url = item.previewUrl ?: return@LaunchedEffect
        failed = false
        try {
            val file = downloadReference(context, url)
            try {
                bitmap = withContext(Dispatchers.IO) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 10_000_000)
                    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                        inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 480)
                    }) ?: error("图片解码失败")
                }
            } finally {
                file.delete()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    Box(modifier) {
        bitmap?.let { Image(it.asImageBitmap(), item.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: TextButton(onClick = { retry++ }, enabled = item.previewUrl != null) {
                Text(if (failed) "图片失败\n点按重试" else "加载缩略图")
            }
    }
}

@Composable
private fun InspirationCard(
    item: SocialInspirationItem,
    privateBusy: Boolean,
    onSavePrivate: (SocialInspirationItem) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var openFailed by remember(item.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InspirationThumbnail(item, Modifier.width(92.dp).height(124.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 3)
                    Text(item.attributionLine, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text("公开索引 · 仅作外部灵感；点击原帖核对完整作者与内容。", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(modifier = Modifier.weight(1f), onClick = {
                    openFailed = runCatching {
                        val safe = safeServiceUrl(item.sourceUrl).toString()
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(safe)))
                    }.isFailure
                }) { Text("查看原帖") }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    enabled = !privateBusy && item.previewUrl != null,
                    onClick = { onSavePrivate(item) },
                ) { Text(if (privateBusy) "准备中…" else "存为私人参考") }
            }
            if (openFailed) Text("未能打开原帖，请检查默认浏览器。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

/**
 * User-controlled external inspiration. The switch is off by default and
 * persisted locally. Results stay in this panel: there is deliberately no
 * "extract outline" button here. Saving a private reference is an explicit
 * per-image action that downloads only the preview and processes it on-device.
 */
class ExternalInspirationState(private val prefs: android.content.SharedPreferences) {
    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set
    var keyword by mutableStateOf("")
    var searching by mutableStateOf(false)
        private set
    var searched by mutableStateOf(false)
        private set
    var items by mutableStateOf(emptyList<SocialInspirationItem>())
        private set
    var notices by mutableStateOf(emptyList<String>())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var searchJob: Job? = null
    private var generation = 0

    fun updateEnabled(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
        if (!value) cancel()
    }

    fun cancel() {
        generation++
        searchJob?.cancel()
        searchJob = null
        searching = false
        items = emptyList()
        notices = emptyList()
        searched = false
        error = null
    }

    fun search(
        scope: CoroutineScope,
        rawKeyword: String,
        forceEnable: Boolean = false,
        searcher: suspend (String) -> SocialInspirationResult,
    ) {
        val query = rawKeyword.trim().take(60)
        if (query.isBlank()) {
            error = "请先输入地点或场景"
            return
        }
        keyword = query
        if (forceEnable && !enabled) updateEnabled(true)
        if (!enabled) {
            error = "外部灵感搜索已关闭，请先打开开关"
            return
        }
        val current = ++generation
        searchJob?.cancel()
        searching = true
        error = null
        notices = emptyList()
        searchJob = scope.launch {
            try {
                val result = searcher(query)
                if (generation == current) {
                    items = result.items
                    notices = result.notices
                    searched = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (generation == current) {
                    val reason = failure.message ?: "请求失败"
                    error = if (items.isNotEmpty()) "本次搜索失败，已保留上次结果（$reason）" else "外部灵感搜索失败：$reason，请稍后重试"
                    searched = true
                }
            } finally {
                if (generation == current) searching = false
            }
        }
    }
}

@Composable
fun rememberExternalInspirationState(): ExternalInspirationState {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("social-inspiration", Context.MODE_PRIVATE) }
    return remember(prefs) { ExternalInspirationState(prefs) }
}

@Composable
fun ExternalInspirationPanel(
    state: ExternalInspirationState,
    privateBusy: Boolean,
    privateMessage: String?,
    searcher: suspend (String) -> SocialInspirationResult,
    onSavePrivate: (SocialInspirationItem) -> Unit,
) {
    val scope = rememberCoroutineScope()
    Text("外部灵感（仅浏览）", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("社交灵感搜索")
            Text(
                if (state.enabled) "默认开启，可随时关闭；只有点击搜索才会把关键词发给我们的后端。"
                else "已关闭：不发起搜索，也不会读取或使用任何外部图片。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = state.enabled, onCheckedChange = { state.updateEnabled(it) })
    }
    if (state.enabled) {
        Text("后端代理公开图片索引并带缓存/有限重试。外部图片不会自动进入轮廓、私人参考或离线包。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = state.keyword,
            onValueChange = { state.keyword = it.take(60) },
            label = { Text("地点 / 场景，如乌镇西栅 全身") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(enabled = state.keyword.isNotBlank() && !state.searching, onClick = {
            state.search(scope, state.keyword, forceEnable = false, searcher = searcher)
        }, modifier = Modifier.fillMaxWidth()) { Text(if (state.searching) "正在查找公开灵感…" else "搜索外部灵感") }
        if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        state.notices.forEach { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        if (state.searched && !state.searching && state.items.isEmpty() && state.error == null) {
            Text("没有筛到可显示的小红书/抖音原帖，可换个地点或更短的场景词，或稍后重试。", style = MaterialTheme.typography.bodySmall)
        }
        if (state.items.isNotEmpty()) {
            Text("找到 ${state.items.size} 条外部灵感。每张图都保留原帖入口；需要用于姿势指导时请逐张选择“存为私人参考”。", style = MaterialTheme.typography.bodySmall)
            state.items.forEach { item ->
                key(item.id) { InspirationCard(item, privateBusy, onSavePrivate) }
            }
        }
    }
    privateMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
}
