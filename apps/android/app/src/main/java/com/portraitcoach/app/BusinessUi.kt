package com.portraitcoach.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
