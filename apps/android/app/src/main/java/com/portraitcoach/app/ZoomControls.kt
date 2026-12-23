package com.portraitcoach.app

import androidx.camera.core.Camera
import androidx.camera.core.ZoomState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun ZoomControls(camera: Camera?, enabled: Boolean, modifier: Modifier = Modifier, onChanged: () -> Unit) {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onChanged)
    val interaction = remember(camera) { ZoomInteraction(camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f) }
    var state by remember(camera) { mutableStateOf(camera?.cameraInfo?.zoomState?.value) }
    var thumb by remember(camera) { mutableFloatStateOf(interaction.value) }
    var revision by remember(camera) { mutableIntStateOf(0) }
    var completed by remember(camera) { mutableIntStateOf(0) }
    var error by remember(camera) { mutableStateOf<String?>(null) }
    var active by remember(camera) { mutableStateOf(true) }
    DisposableEffect(camera) {
        active = true
        val observer = Observer<ZoomState> {
            state = it
            interaction.feedback(it.zoomRatio)
            thumb = interaction.value
        }
        camera?.cameraInfo?.zoomState?.observeForever(observer)
        onDispose { active = false; camera?.cameraInfo?.zoomState?.removeObserver(observer) }
    }
    LaunchedEffect(camera) {
        var sent = 0
        while (true) {
            delay(80)
            if (camera == null || revision == sent) continue
            val token = revision
            sent = token
            try {
                val future = camera.cameraControl.setZoomRatio(thumb)
                future.addListener({
                    if (active && revision == token) {
                        try {
                            future.get()
                            interaction.feedback(camera.cameraInfo.zoomState.value?.zoomRatio ?: thumb)
                        } catch (_: Exception) {
                            interaction.complete(camera.cameraInfo.zoomState.value?.zoomRatio ?: 1f)
                            error = "变焦未完成，请重试"
                        }
                        thumb = interaction.value
                        completed = token
                    }
                }, ContextCompat.getMainExecutor(context))
            } catch (_: Exception) {
                if (revision == token) {
                    interaction.complete(camera.cameraInfo.zoomState.value?.zoomRatio ?: 1f)
                    thumb = interaction.value
                    completed = token
                    error = "变焦暂不可用"
                }
            }
        }
    }
    val zoom = state ?: return
    if (zoom.maxZoomRatio <= zoom.minZoomRatio) return
    fun change(value: Float) {
        if (!enabled) return
        if (!interaction.dragging) callback()
        interaction.drag(value.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio))
        thumb = interaction.value
        revision++
        error = null
    }
    var sliderVisible by remember(camera) { mutableStateOf(false) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (sliderVisible && enabled) Surface(
            shape = MaterialTheme.shapes.large,
            color = Color(0xCC101413),
            modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth(0.82f),
        ) {
            Slider(value = thumb.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio),
                onValueChange = ::change, onValueChangeFinished = {
                    interaction.release()
                    if (completed == revision) interaction.feedback(zoom.zoomRatio)
                    thumb = interaction.value
                    callback()
                }, valueRange = zoom.minZoomRatio..zoom.maxZoomRatio,
                enabled = enabled, modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(0.5f, 1f, 2f, 3f).filter { it in zoom.minZoomRatio..zoom.maxZoomRatio }.forEach { ratio ->
                FilledTonalButton(
                    enabled = enabled,
                    onClick = { change(ratio); interaction.release() },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.defaultMinSize(minWidth = 42.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color(0xB3101413), contentColor = Color.White),
                ) { Text(if (ratio < 1f) "0.5" else ratio.toInt().toString()) }
            }
            Button(
                enabled = enabled,
                onClick = { sliderVisible = !sliderVisible },
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp),
            ) { Text(String.format(Locale.ROOT, "%.1f×", thumb)) }
        }
        error?.let {
            Surface(shape = MaterialTheme.shapes.small, color = Color(0xDD101413)) {
                Text(it, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
