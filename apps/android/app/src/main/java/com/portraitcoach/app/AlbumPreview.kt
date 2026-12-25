package com.portraitcoach.app

import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberAlbum(source: String?): List<List<String>>? {
    var photos by remember(source) { mutableStateOf<List<List<String>>?>(null) }
    LaunchedEffect(source) {
        photos = if (source == null) emptyList() else try {
            PostAlbum.load(source)
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { emptyList() }
    }
    return photos
}

@Composable
internal fun AlbumPreview(urls: List<String>, enabled: Boolean, usePhoto: (Uri) -> Unit) {
    val context = LocalContext.current.applicationContext
    var retry by remember { mutableIntStateOf(0) }
    var file by remember(urls, retry) { mutableStateOf<File?>(null) }
    var image by remember(urls, retry) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(urls, retry) { mutableStateOf(false) }
    DisposableEffect(urls, retry) { onDispose { file?.delete() } }
    LaunchedEffect(urls, retry) {
        for (url in urls.take(3)) {
            var downloaded: File? = null
            try {
                val result = withContext(Dispatchers.IO) {
                    val local = downloadReference(context, url)
                    downloaded = local
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(local)) { decoder, info, _ ->
                        require(info.size.width.toLong() * info.size.height <= 80_000_000)
                        val scale = minOf(1f, 1280f / maxOf(info.size.width, info.size.height))
                        decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),
                            (info.size.height*scale).toInt().coerceAtLeast(1))
                    }
                }
                file = downloaded
                image = result
                return@LaunchedEffect
            } catch (cancelled: CancellationException) {
                downloaded?.delete()
                throw cancelled
            } catch (_: Exception) { downloaded?.delete() }
        }
        failed = true
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val ready = image
        when {
            ready != null -> Image(ready.asImageBitmap(), "图集预览", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            failed -> TextButton(onClick = { retry++ }) { Text("加载失败，点按重试") }
            else -> CircularProgressIndicator()
        }
        if (ready != null) {
            Button(onClick = { file?.let { usePhoto(Uri.fromFile(it)) } }, enabled = enabled,
                modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp)) { Text("选用这张") }
        }
    }
}
