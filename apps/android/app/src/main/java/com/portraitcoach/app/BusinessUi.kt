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
private fun InspirationThumbnail(item: SocialInspirationItem, cached: CheckedPreview?, modifier: Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var bitmap by remember(item.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var retry by remember(item.id) { mutableIntStateOf(0) }
    LaunchedEffect(item.id, retry) {
        val url = item.previewUrl ?: return@LaunchedEffect
        failed = false
        try {
            bitmap = withContext(Dispatchers.IO) {
                val file = if (retry == 0 && cached != null) null else downloadReference(context, url)
                try {
                    fun decode(options: BitmapFactory.Options) = if (file != null) {
                        BitmapFactory.decodeFile(file.path, options)
                    } else {
                        val bytes = checkNotNull(cached).bytes
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    decode(bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 80_000_000)
                    decode(BitmapFactory.Options().apply {
                        inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 480)
                    }) ?: error("图片解码失败")
                } finally { file?.delete() }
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
    checked: CheckedInspiration,
    cached: CheckedPreview?,
    privateBusy: Boolean,
    onSavePrivate: (SocialInspirationItem) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val item = checked.item
    var openFailed by remember(item.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InspirationThumbnail(item, cached, Modifier.width(92.dp).height(124.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 3)
                    Text(item.attributionLine, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(checked.status.label, style = MaterialTheme.typography.labelMedium,
                        color = if (checked.ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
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
class ExternalInspirationState(private val prefs: android.content.SharedPreferences, context: Context) {
    internal val screening = PreviewScreening(context.applicationContext)
    var showOther by mutableStateOf(false)
    var total by mutableIntStateOf(0)
        private set
    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set
    var keyword by mutableStateOf("")
    var searching by mutableStateOf(false)
        private set
    var searched by mutableStateOf(false)
        private set
    internal var items by mutableStateOf(emptyList<CheckedInspiration>())
        private set
    var notices by mutableStateOf(emptyList<String>())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var batches: InspirationBatches? = null
    private val pages = mutableListOf<List<CheckedInspiration>>()
    var page by mutableIntStateOf(-1)
        private set
    fun matches(text: String, style: String) = batches?.keyword == text.trim() && batches?.style == style
    val hasPrevious get() = page > 0
    val hasNext get() = page < pages.lastIndex || batches?.hasMore == true
    fun previous() {
        if (!searching && hasPrevious) {
            page--
            items = pages[page]
            notices = emptyList()
            error = null
        }
    }
    private var searchJob: Job? = null
    private var generation = 0

    fun updateEnabled(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
        if (!value) cancel()
    }

    fun stopScreening() {
        generation++
        searchJob?.cancel()
        searchJob = null
        searching = false
    }

    fun cancel() {
        stopScreening()
        batches = null
        screening.clear()
        total = 0
        showOther = false
        pages.clear()
        page = -1
        items = emptyList()
        notices = emptyList()
        searched = false
        error = null
    }

    fun search(
        scope: CoroutineScope,
        rawKeyword: String,
        forceEnable: Boolean = false,
        style: String = "",
        searcher: suspend (String) -> SocialInspirationResult,
    ) {
        if (searching) return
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
        val existing = batches
        if (existing == null || existing.keyword != query || existing.style != style || !hasNext) {
            screening.clear()
            showOther = false
            batches = InspirationBatches(query, style)
            pages.clear()
            page = -1
            items = emptyList()
            searched = false
        } else if (page < pages.lastIndex) {
            page++
            items = pages[page]
            notices = emptyList()
            error = null
            return
        }
        val active = checkNotNull(batches)
        val current = ++generation
        searchJob?.cancel()
        total = 0
        showOther = false
        searching = true
        error = null
        notices = emptyList()
        searchJob = scope.launch {
            try {
                val checked = mutableListOf<CheckedInspiration>()
                for (round in 0..1) {
                    val result = active.next(searcher)
                    if (generation != current) return@launch
                    notices = (notices + result.notices).distinct()
                    searched = true
                    total += result.items.size
                    screenBatch(result.items, screening::check) { row ->
                        if (generation == current) {
                            if (checked.isEmpty()) {
                                pages.add(emptyList())
                                page = pages.lastIndex
                            }
                            checked += row
                            items = checked.toList()
                            pages[page] = items
                        }
                    }
                    if (checked.count { it.ready } >= 4 || !active.hasMore ||
                        result.notices.any { "限流" in it || "超时" in it } ||
                        checked.isNotEmpty() && checked.all { it.status == OutlineStatus.UNAVAILABLE }) break
                }
                if (checked.isEmpty() && generation == current) {
                    notices = notices + if (active.hasMore) "这次没有新图，可继续换一批。"
                        else "已查完当前关键词，试试更具体的地点或动作。"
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
    return remember(prefs) { ExternalInspirationState(prefs, context) }
}

@Composable
fun ExternalInspirationPanel(
    state: ExternalInspirationState,
    style: String,
    searcher: suspend (String) -> SocialInspirationResult,
    onReviewReady: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val manualPosePicker = rememberManualPosePicker()
    var privateJob by remember { mutableStateOf<Job?>(null) }
    val privateBusy = privateJob != null
    var importError by remember { mutableStateOf<String?>(null) }
    fun savePrivate(item: SocialInspirationItem) {
        if (privateBusy) return
        val preview = item.previewUrl ?: return
        privateJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val importer = ReferenceImporter(context)
                val cached = state.screening.cached(item)
                preparePrivateReview(
                    download = { cached?.temporaryFile(context) ?: downloadReference(context, preview) },
                    analyze = { file ->
                        cached?.reference ?: importer.analyze(android.net.Uri.fromFile(file), item.referenceAttribution(), manualPosePicker::ask)
                    },
                    save = { file, reference ->
                        importer.savePending(android.net.Uri.fromFile(file), reference)
                    },
                    onReady = onReviewReady,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalArgumentException) {
                importError = failure.message ?: "未能识别人物，请换一张头部、双肩和腰部清晰的照片。"
            } catch (_: Exception) {
                importError = "图片下载、识别或本机保存失败，请检查网络和存储空间后重试，或换一张照片。"
            } finally {
                privateJob = null
            }
        }
        privateJob?.start()
    }
    if (privateBusy && manualPosePicker.request == null) {
        AlertDialog(onDismissRequest = { privateJob?.cancel() },
            confirmButton = { TextButton(onClick = { privateJob?.cancel() }) { Text("取消") } },
            title = { Text("正在准备私人参考") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("正在下载样图并在本机提取人物轮廓，完成后将打开构图编辑器。")
                }
            })
    }
    importError?.let { reason ->
        AlertDialog(onDismissRequest = { importError = null },
            title = { Text("未能导入私人参考") }, text = { Text(reason) },
            confirmButton = { TextButton(onClick = { importError = null }) { Text("返回选图") } })
    }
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
        Text("手机会自动检查预览图中的人物姿势和轮廓。只有点「存为私人参考」才进入编辑，不会自动上传或保存到相册。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = state.keyword,
            onValueChange = { state.keyword = it.take(60) },
            label = { Text("地点 / 场景，如乌镇西栅 全身") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        val sameSearch = state.matches(state.keyword, style)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sameSearch && state.hasPrevious) {
                OutlinedButton(enabled = !state.searching, onClick = state::previous) { Text("上一批") }
            }
            Button(enabled = state.keyword.isNotBlank() && !state.searching,
                onClick = { state.search(scope, state.keyword, style = style, searcher = searcher) },
                modifier = Modifier.weight(1f)) {
                Text(when {
                    state.searching -> if (state.total == 0) "正在查找公开灵感…" else "正在筛选人物轮廓…"
                    !sameSearch -> "搜索外部灵感"
                    state.hasNext -> "换一批"
                    else -> "已看完，重新搜索"
                })
            }
        }
        if (state.searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (state.total > 0) "已检查 ${state.items.size} / ${state.total} 张" else "正在获取候选图片",
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = state::stopScreening) { Text("停止筛选") }
            }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        state.notices.forEach { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        if (state.searched && !state.searching && state.items.isEmpty() && state.error == null) {
            Text("没有筛到可显示的小红书/抖音原帖，可换个地点或更短的场景词，或稍后重试。", style = MaterialTheme.typography.bodySmall)
        }
        if (state.items.isNotEmpty()) {
            val ready = state.items.filter { it.ready }
            val other = state.items.filterNot { it.ready }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("第 ${state.page + 1} 批 · ${ready.size} 张已提取轮廓", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall)
                if (other.isNotEmpty()) {
                    TextButton(onClick = { state.showOther = !state.showOther }) {
                        Text(if (state.showOther) "只看通过的" else "查看其余 ${other.size} 张")
                    }
                }
            }
            if (ready.isEmpty() && !state.searching) {
                Text(if (other.all { it.status == OutlineStatus.UNAVAILABLE }) "预览或检测失败，请检查网络后重试。"
                    else "本批没有自动提取成功的图片。可换一批，或查看其余图片手动标点。",
                    style = MaterialTheme.typography.bodySmall)
            }
            val visible = if (state.showOther) ready + other else ready
            visible.forEach { checked ->
                key(checked.item.id) {
                    InspirationCard(checked, state.screening.cached(checked.item), privateBusy, ::savePrivate)
                }
            }
        }
    }
}
