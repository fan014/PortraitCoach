package com.portraitcoach.app

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.DateFormat
import java.util.Date

private val imageLoads = Semaphore(3)

@Composable
fun LibraryImage(photo: LibraryPhoto, detail: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    var bitmap by remember(photo.originalUri, detail) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(photo.originalUri, detail) { mutableStateOf(false) }
    LaunchedEffect(photo.originalUri, detail) {
        try {
            bitmap = withContext(Dispatchers.IO) { imageLoads.withPermit {
                if (!detail) context.contentResolver.loadThumbnail(photo.originalUri, Size(300, 300), null)
                else ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo.originalUri)) { decoder, info, _ ->
                    val factor = minOf(1f, 2048f / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * factor).toInt().coerceAtLeast(1),
                        (info.size.height * factor).toInt().coerceAtLeast(1))
                }
            } }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { failed = true }
    }
    Box(modifier.background(Color(0xFF202923)), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), photo.name, Modifier.fillMaxSize(),
            contentScale = if (detail) ContentScale.Fit else ContentScale.Crop) }
            ?: Text(if (failed) "照片不可用" else "加载中", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun PhotoGallery(backLabel: String = "拍摄", onCamera: () -> Unit) {
    val context = LocalContext.current
    var photos by remember { mutableStateOf<List<LibraryPhoto>>(emptyList()) }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var viewerIds by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var updating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(refresh) {
        loading = true
        error = null
        try {
            photos = withContext(Dispatchers.IO) { PhotoLibrary(context).use { it.refresh() } }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { error = "读取相册失败，请重试" }
        finally { loading = false }
    }
    val selected = photos.find { it.id == selectedId }
    BackHandler { if (selectedId != null) selectedId = null else onCamera() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (selectedId != null) selectedId = null else onCamera() }) {
                Text(if (selectedId != null) "‹ 相册" else "‹ $backLabel")
            }
            Text(if (selectedId != null) "照片" else "我的相册", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(enabled = !loading && !updating, onClick = { refresh++ }) { Text("刷新") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (selectedId != null) {
            val viewing = viewerIds.mapNotNull { id -> photos.find { it.id == id } }
            PhotoPager(viewing, selectedId!!, loading || updating, onFavorite = { photo ->
                updating = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { PhotoLibrary(context).use { it.favorite(photo.id, !photo.favorite) } }
                        photos = photos.map { if (it.id == photo.id) it.copy(favorite = !photo.favorite) else it }
                    } catch (cancelled: CancellationException) { throw cancelled }
                      catch (_: Exception) { error = "收藏保存失败，请重试" }
                    finally { updating = false }
                }
            }, onError = { error = it })
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !favorites, onClick = { favorites = false }, label = { Text("全部 ${photos.size}") })
                FilterChip(selected = favorites, onClick = { favorites = true }, label = { Text("收藏") })
            }
            val shown = if (favorites) photos.filter { it.favorite } else photos
            if (shown.isEmpty() && !loading && error == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(if (favorites) "还没有收藏的照片" else "还没有照片，去拍下第一张吧")
                }
            } else LazyVerticalGrid(columns = GridCells.Adaptive(100.dp), modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(shown, key = { it.id }) { photo ->
                    Box(Modifier.aspectRatio(1f).clickable { viewerIds = ArrayList(shown.map { it.id }); selectedId = photo.id }) {
                        LibraryImage(photo, false, Modifier.fillMaxSize())
                        if (photo.favorite) Text("★", Modifier.align(Alignment.TopEnd).padding(6.dp), color = Color.White)
                    }
                }
            }
            Text("本应用拍摄 · 原图保留在设备上", style = MaterialTheme.typography.labelSmall)
        }
    }
}

