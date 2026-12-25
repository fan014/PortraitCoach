package com.portraitcoach.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun EditorLayout(actions: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
                Column {
                    HorizontalDivider()
                    // Keep a visible gutter even on phones reporting zero navigation inset.
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .padding(top = 12.dp, bottom = 36.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically, content = actions)
                }
            }
        }
    ) { reserved ->
        Column(Modifier.fillMaxSize().padding(reserved).padding(horizontal = 16.dp, vertical = 8.dp),
            content = content)
    }
}

@Composable
internal fun CropEditor(image: ImageBitmap, initial: CropFrame, reference: ImportedReference,
                        hasMarks: Boolean, cancel: () -> Unit, apply: (CropFrame) -> Unit) {
    var frame by remember(initial) { mutableStateOf(initial) }
    val valid = remember(frame, reference) {
        runCatching { reference.cropped(frame.x.start, frame.y.start, frame.x.endInclusive, frame.y.endInclusive) }.isSuccess
    }
    BackHandler(onBack = cancel)
    EditorLayout(actions = {
        OutlinedButton(onClick = cancel, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("取消") }
        Button(onClick = { apply(frame) }, enabled = valid,
            modifier = Modifier.weight(2f).heightIn(min = 48.dp)) { Text("完成裁剪") }
    }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("裁剪样图", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { frame = CropFrame() }) { Text("还原全图") }
        }
        val accent = MaterialTheme.colorScheme.primary
        Canvas(Modifier.weight(1f).fillMaxWidth().padding(8.dp).pointerInput(image) {
            val w = image.width.toFloat()
            val h = image.height.toFloat()
            val scale = min(size.width / w, size.height / h)
            if (scale <= 0f) return@pointerInput
            val width = scale * w
            val height = scale * h
            val left = (size.width - width) / 2
            val top = (size.height - height) / 2
            val radius = 24.dp.toPx()
            var handle: CropFrame.Handle? = null
            detectDragGestures(onDragStart = { at ->
                handle = frame.hit((at.x - left) / width, (at.y - top) / height, radius / width, radius / height)
            }) { change, delta ->
                handle?.let {
                    change.consume()
                    frame = frame.drag(it, delta.x / width, delta.y / height)
                }
            }
        }) {
            val scale = min(size.width / image.width, size.height / image.height)
            if (scale <= 0f) return@Canvas
            val w = image.width * scale
            val h = image.height * scale
            val origin = Offset((size.width - w) / 2, (size.height - h) / 2)
            drawImage(image, dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)))
            val l = origin.x + frame.x.start * w
            val t = origin.y + frame.y.start * h
            val r = origin.x + frame.x.endInclusive * w
            val b = origin.y + frame.y.endInclusive * h
            val shade = Color.Black.copy(alpha = .62f)
            drawRect(shade, origin, Size(w, t - origin.y))
            drawRect(shade, Offset(origin.x, b), Size(w, origin.y + h - b))
            drawRect(shade, Offset(origin.x, t), Size(l - origin.x, b - t))
            drawRect(shade, Offset(r, t), Size(origin.x + w - r, b - t))
            drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(1.dp.toPx()))
            for (i in 1..2) {
                val x = l + (r - l) * i / 3
                val y = t + (b - t) * i / 3
                drawLine(Color.White.copy(alpha = .5f), Offset(x, t), Offset(x, b), 1.dp.toPx())
                drawLine(Color.White.copy(alpha = .5f), Offset(l, y), Offset(r, y), 1.dp.toPx())
            }
            val arm = min(20.dp.toPx(), min(r - l, b - t) / 3)
            for (x in listOf(l, r)) for (y in listOf(t, b)) {
                val corner = Offset(x, y)
                val dx = if (x == l) arm else -arm
                val dy = if (y == t) arm else -arm
                for (color in listOf(Color.Black, accent)) {
                    val stroke = if (color == accent) 4.dp.toPx() else 6.dp.toPx()
                    drawLine(color, corner, Offset(x + dx, y), stroke)
                    drawLine(color, corner, Offset(x, y + dy), stroke)
                }
            }
        }
        Text(if (valid) "拖动四角或边框调整大小，拖动框内移动选区。" else "请将头部、双肩和腰部保留在框内。",
            color = if (valid) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium)
        if (hasMarks && frame != initial) Text("完成裁剪会清除原有描线。", color = MaterialTheme.colorScheme.error)
    }
}
