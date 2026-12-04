package com.portraitcoach.app

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
fun ColumnScope.PhotoPager(photos: List<LibraryPhoto>, initialId: Long, busy: Boolean,
                          onFavorite: (LibraryPhoto) -> Unit, onError: (String) -> Unit) {
    if (photos.isEmpty()) { Text("照片已不在相册中，请返回列表"); return }
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = photos.indexOfFirst { it.id == initialId }.coerceAtLeast(0),
        pageCount = { photos.size })
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(pager.currentPage) { scale = 1f; offset = Offset.Zero }
    val photo = photos[pager.currentPage.coerceIn(photos.indices)]
    HorizontalPager(state = pager, key = { photos[it].id }, beyondViewportPageCount = 1,
        userScrollEnabled = scale <= 1.01f && !busy,
        modifier = Modifier.weight(1f).fillMaxWidth()) { index ->
        val current = pager.currentPage == index
        Box(Modifier.fillMaxSize().clipToBounds()
            .pointerInput(photos[index].id) {
                detectTapGestures(onDoubleTap = {
                    scale = if (scale > 1.01f) 1f else 2f
                    offset = Offset.Zero
                })
            }
            .pointerInput(photos[index].id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        // At 1x, single-finger drags belong to the pager, not the image.
                        if (event.changes.count { it.pressed } >= 2 || scale > 1.01f) {
                            val next = (scale * event.calculateZoom()).coerceIn(1f, 4f)
                            val pan = event.calculatePan()
                            scale = if (next < 1.02f) 1f else next
                            offset = if (scale == 1f) Offset.Zero else Offset(
                                (offset.x + pan.x).coerceIn(-size.width * (scale - 1) / 2, size.width * (scale - 1) / 2),
                                (offset.y + pan.y).coerceIn(-size.height * (scale - 1) / 2, size.height * (scale - 1) / 2))
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }) {
            LibraryImage(photos[index], true, Modifier.fillMaxSize().graphicsLayer {
                scaleX = if (current) scale else 1f; scaleY = if (current) scale else 1f
                translationX = if (current) offset.x else 0f; translationY = if (current) offset.y else 0f
            })
        }
    }
    Text("${pager.currentPage + 1} / ${photos.size} · ${if (scale > 1.01f) "双击还原后切换照片" else "左右滑动切换 · 双击放大"}",
        style = MaterialTheme.typography.labelMedium)
    Text(DateFormat.getDateTimeInstance().format(Date(photo.takenAt)), style = MaterialTheme.typography.bodyMedium)
    Text("${photo.width} × ${photo.height} · 原图", style = MaterialTheme.typography.labelSmall)
    Row {
        TextButton(enabled = !busy && !pager.isScrollInProgress, onClick = { onFavorite(photo) }) {
            Text(if (photo.favorite) "★ 已收藏" else "☆ 收藏")
        }
        TextButton(onClick = { scale = 1f; offset = Offset.Zero }) { Text("还原") }
        TextButton(enabled = !pager.isScrollInProgress, onClick = {
            try {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, photo.originalUri)
                    clipData = ClipData.newUri(context.contentResolver, "照片", photo.originalUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "分享照片"))
            } catch (_: Exception) { onError("暂时无法分享，请确认照片仍存在") }
        }) { Text("分享") }
    }
}
