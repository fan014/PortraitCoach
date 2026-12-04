package com.portraitcoach.app

import androidx.camera.core.Camera
import androidx.camera.core.ZoomState
import androidx.compose.foundation.layout.*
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
fun ZoomControls(camera: Camera?, enabled: Boolean, onChanged: () -> Unit) {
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
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(String.format(Locale.ROOT, "%.1f×", thumb), Modifier.width(48.dp), style = MaterialTheme.typography.labelLarge)
            Slider(value = thumb.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio),
                onValueChange = ::change, onValueChangeFinished = {
                    interaction.release()
                    if (completed == revision) interaction.feedback(zoom.zoomRatio)
                    thumb = interaction.value
                    callback()
                }, valueRange = zoom.minZoomRatio..zoom.maxZoomRatio,
                enabled = enabled, modifier = Modifier.weight(1f))
            listOf(1f, 2f, 3f).filter { it in zoom.minZoomRatio..zoom.maxZoomRatio }.forEach { ratio ->
                TextButton(enabled = enabled, onClick = { change(ratio); interaction.release() },
                    contentPadding = PaddingValues(4.dp), modifier = Modifier.width(42.dp)) { Text("${ratio.toInt()}×") }
            }
        }
        error?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
    }
}
