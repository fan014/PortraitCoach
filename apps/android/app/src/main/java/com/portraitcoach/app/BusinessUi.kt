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
import androidx.compose.ui.text.input.PasswordVisualTransformation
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

@Composable
fun BusinessSettings(endpoint: String, onSave: (String, String) -> Unit, onClose: () -> Unit) {
    var address by remember { mutableStateOf(endpoint) }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onClose, title = { Text("业务搜索接口") }, text = {
        Column {
            Text("填 A 提供的业务服务根地址与内测凭据。凭据仅保留当前页面内存，重建后需重填。")
            OutlinedTextField(address, { address = it }, label = { Text("https://服务域名") })
            OutlinedTextField(token, { token = it }, label = { Text("内测凭据") }, visualTransformation = PasswordVisualTransformation())
            Text("USB 调试：adb reverse tcp:8080 tcp:8080，然后填 http://127.0.0.1:8080")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(onClick = {
        try {
            val uri = safeServiceUrl(address)
            require(uri.path in listOf("", "/") && uri.query == null) { "请填写服务根地址，不含 /v1 路径" }
            require(token.isNotBlank() && !token.contains('\n') && !token.contains('\r')) { "内测凭据不能为空或包含换行" }
            onSave(address.trim().trimEnd('/'), token.trim())
        } catch (e: Exception) { error = e.message ?: "配置不合法" }
    }) { Text("连接真实服务") } }, dismissButton = { TextButton(onClick = onClose) { Text("取消") } })
}
