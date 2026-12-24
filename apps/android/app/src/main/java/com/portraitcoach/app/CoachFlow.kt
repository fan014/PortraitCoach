package com.portraitcoach.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun CoachFlow(
    onExit: () -> Unit,
    camera: @Composable (String?, ReferenceAttribution?, () -> Unit, () -> Unit, () -> Unit) -> Unit,
) {
    var route by rememberSaveable { mutableStateOf("launch") }
    var remoteUri by rememberSaveable { mutableStateOf<String?>(null) }
    var source by rememberSaveable { mutableStateOf<Bundle?>(null) }
    val remoteAttribution = remember(source) {
        source?.let {
            ReferenceAttribution(
                origin = ReferenceOrigin.SOCIAL_PRIVATE,
                platform = it.getString("platform"),
                author = it.getString("author"),
                title = it.getString("title"),
                sourceUrl = it.getString("url"),
            )
        }
    }
    val screens = rememberSaveableStateHolder()
    val inspirationState = rememberExternalInspirationState()

    fun clearRemoteReference() {
        remoteUri?.let(Uri::parse)?.takeIf { it.scheme == "file" }?.path?.let { File(it).delete() }
        remoteUri = null
        source = null
    }

    BackHandler(route == "gallery" || route == "inspiration") {
        route = "camera"
    }

    when (route) {
        "camera" -> screens.SaveableStateProvider("camera") {
            camera(remoteUri, remoteAttribution, { route = "gallery" }, { route = "inspiration" }) {
                clearRemoteReference()
                onExit()
            }
        }
        "gallery" -> PhotoGallery { route = "camera" }
        "inspiration" -> screens.SaveableStateProvider("inspiration") {
            InspirationScreen(inspirationState, onBack = { route = "camera" }) { uri, attribution ->
                clearRemoteReference()
                remoteUri = uri.toString()
                source = Bundle().apply {
                    putString("platform", attribution.platform)
                    putString("author", attribution.author)
                    putString("title", attribution.title)
                    putString("url", attribution.sourceUrl)
                }
                route = "camera"
            }
        }
        else -> LaunchScreen { route = "camera" }
    }
}

@Composable
private fun LaunchScreen(onReady: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ready by rememberUpdatedState(onReady)
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(1_000)
            ready()
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        val availableHeight = maxHeight
        Column(
            Modifier.offset(y = availableHeight * 0.27f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("拍照搭子", color = MaterialTheme.colorScheme.primary, fontSize = 48.sp,
                fontWeight = FontWeight.Medium, lineHeight = 56.sp)
            Text("你的出片助手", style = MaterialTheme.typography.titleMedium, letterSpacing = 4.sp)
        }
    }
}

@Composable
private fun InspirationScreen(
    inspirationState: ExternalInspirationState,
    onBack: () -> Unit,
    onUseReference: (Uri, ReferenceAttribution) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) {
        val prefs = context.getSharedPreferences("business-search", Context.MODE_PRIVATE)
        val endpoint = BuildConfig.API_ORIGIN
        val key = "guest:$endpoint"
        val secret = installationSecret(prefs.getString(key, null)) {
            prefs.edit().putString(key, it).apply()
        }
        val identity = java.security.MessageDigest.getInstance("SHA-256")
            .digest(secret.toByteArray()).joinToString("") { "%02x".format(it) }
        BusinessSearchRepository(endpoint, secret, object : SearchCheckpoint {
            override fun get(name: String) = prefs.getString("$identity:$name", null)
            override fun put(name: String, value: String?) {
                prefs.edit().putString("$identity:$name", value).apply()
            }
        })
    }
    val scope = rememberCoroutineScope()
    var style by rememberSaveable { mutableStateOf("自然") }
    var privateBusy by remember { mutableStateOf(false) }
    var privateMessage by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        TextButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp)) { Text("返回拍照") }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("拍摄偏好", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("自然", "清新", "氛围感").forEach { option ->
                    FilterChip(selected = style == option, onClick = { style = option }, label = { Text(option) })
                }
            }
            ExternalInspirationPanel(
                state = inspirationState,
                privateBusy = privateBusy,
                privateMessage = privateMessage,
                searcher = { keyword ->
                    val styleSuffix = " ${style}"
                    repo.inspiration(keyword.trim().take(60 - styleSuffix.length).trimEnd() + styleSuffix)
                },
            ) { item ->
                val preview = item.previewUrl
                if (preview == null) {
                    privateMessage = "这条灵感没有可用的缩略图，请打开原帖查看"
                } else if (!privateBusy) {
                    privateBusy = true
                    privateMessage = "正在本机准备私人参考…"
                    scope.launch {
                        try {
                            val file = downloadReference(context, preview)
                            onUseReference(Uri.fromFile(file), item.referenceAttribution())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            privateMessage = failure.message ?: "私人参考准备失败，请稍后再试"
                        } finally {
                            privateBusy = false
                        }
                    }
                }
            }
        }
    }
}
