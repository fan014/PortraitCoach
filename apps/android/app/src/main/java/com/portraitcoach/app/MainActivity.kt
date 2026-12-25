package com.portraitcoach.app

import com.portraitcoach.app.capture.CaptureEvent
import com.portraitcoach.app.capture.CaptureUiState
import com.portraitcoach.app.capture.reduce
import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import androidx.activity.result.PickVisualMediaRequest

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFB2EDD5),
                background = Color(0xFF101413),
                surface = Color(0xFF101413),
            )) {
                Surface(Modifier.fillMaxSize()) {
                    CoachFlow(onExit = ::finish) { initialTemplate, remoteUri, remoteAttribution, onGallery, onInspiration, onBack ->
                        CameraScreen(initialTemplate, remoteUri, remoteAttribution, onGallery, onInspiration, onBack)
                    }
                }
            }
        }
    }

    @Composable
    private fun CameraScreen(initialTemplate: Int, remoteUri: String?, remoteAttribution: ReferenceAttribution?,
                             onOpenGallery: () -> Unit, onOpenInspiration: () -> Unit, onBack: () -> Unit) {
        var permitted by remember { mutableStateOf(checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
        var message by remember { mutableStateOf("点按画面对焦 · 原图不含辅助框") }
        var showOutline by remember { mutableStateOf(true) }
        val outlinePrefs=remember { getSharedPreferences("outline-appearance",MODE_PRIVATE) }
        var appearance by remember { mutableStateOf(OutlineAppearance(
            style=runCatching { OutlineStyle.valueOf(outlinePrefs.getString("style","DASHED")!!) }.getOrDefault(OutlineStyle.DASHED),
            opacity=outlinePrefs.getFloat("opacity",.8f).coerceIn(0f,1f),
            width=outlinePrefs.getFloat("width",1.5f).coerceIn(.5f,4f),
            white=outlinePrefs.getBoolean("white",false),details=outlinePrefs.getBoolean("details",true))) }
        LaunchedEffect(appearance) {
            delay(150)
            outlinePrefs.edit().putString("style",appearance.style.name).putFloat("opacity",appearance.opacity)
                .putFloat("width",appearance.width).putBoolean("white",appearance.white).putBoolean("details",appearance.details).apply()
        }
        var capture by remember { mutableStateOf<ImageCapture?>(null) }
        var activeCamera by remember { mutableStateOf<Camera?>(null) }
        var focusPoint by remember { mutableStateOf<Offset?>(null) }
        var focusRequest by remember { mutableIntStateOf(0) }
        val displayFilter = remember { DisplayPoseFilter() }
        var displayPose by remember { mutableStateOf<DisplayPose?>(null) }
        var settingsOpen by remember { mutableStateOf(false) }
        var aiSettingsOpen by remember { mutableStateOf(false) }
        var frameClock by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        LaunchedEffect(Unit) {
            while (true) { frameClock = SystemClock.elapsedRealtime(); displayPose = displayFilter.sample(frameClock); delay(50) }
        }
        LaunchedEffect(focusRequest) { delay(1500); focusPoint = null }
        var timerEnabled by rememberSaveable { mutableStateOf(false) }


        var shutter by remember { mutableStateOf(CaptureUiState(countdownEnabled = timerEnabled)) }
        val saving = shutter.saving
        val countdown = shutter.countdown
        var retry by remember { mutableIntStateOf(0) }
        var automatic by rememberSaveable { mutableStateOf(true) }
        var facingName by rememberSaveable { mutableStateOf(CameraFacing.BACK.name) }
        val facing = CameraFacing.valueOf(facingName)
        var frontAvailable by remember { mutableStateOf<Boolean?>(null) }
        var observation by remember { mutableStateOf<PoseObservation?>(null) }
        val diagnostics = remember { RuntimeDiagnostics() }
        var diagnosticsText by remember { mutableStateOf(diagnostics.exportText()) }
        val clipboard = LocalClipboardManager.current
        var zoomGeneration by remember { mutableIntStateOf(0) }
        var autoCue by remember { mutableStateOf(AutoCue("正在启动人体检测…")) }
        var templateIndex by rememberSaveable { mutableIntStateOf(initialTemplate) }
        var mirrored by rememberSaveable { mutableStateOf(false) }
        var stageName by rememberSaveable { mutableStateOf(GuideStage.COMPOSITION.name) }
        var viewportSize by remember { mutableStateOf(IntSize.Zero) }
        var imported by remember { mutableStateOf<ImportedReference?>(null) }
        var useImported by rememberSaveable { mutableStateOf(false) }
        var importing by remember { mutableStateOf(false) }
        val manualPosePicker = rememberManualPosePicker()
        val retainedPending = remember { PendingReviewSession.current }
        var candidate by remember { mutableStateOf(retainedPending?.reference) }
        var candidateUri by remember { mutableStateOf(retainedPending?.let { android.net.Uri.parse(it.uri) }) }
        var referenceSaveError by remember { mutableStateOf<String?>(null) }
        val importer = remember { ReferenceImporter(applicationContext) }
        val importScope = rememberCoroutineScope()
        var remoteFinished by rememberSaveable(remoteUri) { mutableStateOf(false) }
        LaunchedEffect(remoteUri, remoteAttribution) {
            if (remoteUri != null && !remoteFinished && candidate == null) {
                importing = true
                try {
                    val uri = android.net.Uri.parse(remoteUri)
                    val analyzed = importer.analyze(uri, remoteAttribution ?: ReferenceAttribution.localImport(), manualPosePicker::ask)
                    val previewUri = importer.savePending(uri, analyzed)
                    PendingReviewSession.put(previewUri, analyzed)
                    candidate = analyzed; candidateUri = android.net.Uri.parse(previewUri)
                    message = when (candidate?.attribution?.origin) {
                        ReferenceOrigin.SOCIAL_PRIVATE -> "私人参考已在本机提取，请确认轮廓"
                        ReferenceOrigin.VERIFIED_REMOTE -> "已核验参考图已就绪，请裁剪并确认轮廓"
                        else -> "参考图片已在本机就绪，请确认轮廓"
                    }
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) { message = e.message ?: "参考图片识别失败，请返回重选" }
                finally { importing = false }
            }
        }
        LaunchedEffect(Unit) {
            imported = importer.load()
            if (candidate == null && (remoteUri == null || remoteFinished)) {
                importer.loadPending()?.let { pending ->
                    PendingReviewSession.put(pending.uri, pending.reference, pending.draft)
                    candidateUri = android.net.Uri.parse(pending.uri)
                    candidate = pending.reference
                }
            }
        }
        val pickReference = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                importing = true
                referenceSaveError = null
                message = "正在本地提取参考动作…"
                importScope.launch {
                    try {
                        val analyzed = importer.analyze(uri, manual = manualPosePicker::ask)
                        val previewUri = importer.savePending(uri, analyzed)
                        PendingReviewSession.put(previewUri, analyzed)
                        candidate = analyzed; candidateUri = android.net.Uri.parse(previewUri); message = "请确认参考轮廓"
                    }
                    catch (cancelled: CancellationException) { message = "已取消导入"; throw cancelled }
                    catch (error: IllegalArgumentException) { message = error.message ?: "样图不适合，请换一张" }
                    catch (_: Exception) { message = "样图识别失败，请选择头、肩和腰部清晰的单人照片" }
                    finally { importing = false }
                }
            }
        }
        fun chooseReference() {
            pickReference.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        val activeReference = if (useImported) imported?.let {
            if (viewportSize.width > 0 && viewportSize.height > 0) it.fit(viewportSize.width.toFloat() / viewportSize.height) else it
        } else null
        val guide = PracticeGuide(templateIndex, mirrored, GuideStage.valueOf(stageName), activeReference)
        LaunchedEffect(automatic, templateIndex, mirrored, retry, permitted, zoomGeneration, activeReference, facingName) {
            val engine = AutoGuidance()
            while (automatic) {
                val now = SystemClock.elapsedRealtime()
                autoCue = if (activeReference?.fullBody == false) {
                    val observed = observation
                    if (observed?.shape == null) AutoCue("按半身 / 坐姿轮廓对齐；双肩和腰部入画后会提示动作", false)
                    else PoseGuidance.assess(referenceShape(guide), observed.shape).let { AutoCue(it.cue, it.matched) }
                } else engine.update(observation, guide.template, mirrored, now,
                    poseReference = referenceShape(guide))
                delay(100)
            }
        }
        fun updateGuide(next: PracticeGuide) {
            templateIndex = next.templateIndex
            mirrored = next.mirrored
            stageName = next.stage.name
        }

        DisposableEffect(Unit) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) shutter = shutter.reduce(CaptureEvent.Paused)
                if (event == Lifecycle.Event.ON_RESUME) {
                    permitted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permitted = it
            if (!it) message = "需要相机权限才能预览。若已禁止再次询问，请在系统设置中开启。"
        }
        val previewView = remember { PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        } }
        DisposableEffect(permitted, retry, viewportSize, automatic, facingName) {
            var disposed = false
            var provider: ProcessCameraProvider? = null
            var boundPreview: Preview? = null
            var boundCapture: ImageCapture? = null
            var boundAnalysis: ImageAnalysis? = null
            var analyzer: PoseAnalyzer? = null
            observation = null
            displayFilter.clear()
            displayPose = null
            if (permitted && viewportSize.width > 0 && viewportSize.height > 0) {
                val future = ProcessCameraProvider.getInstance(this@MainActivity)
                future.addListener({
                    if (!disposed) {
                        try {
                            val cameraProvider = future.get()
                            provider = cameraProvider
                            val wantsFront = facingName == CameraFacing.FRONT.name
                            val frontSupported = runCatching {
                                cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                            }.getOrDefault(false)
                            frontAvailable = frontSupported
                            if (wantsFront && !frontSupported) {
                                facingName = CameraFacing.BACK.name
                                message = "未检测到可用前置摄像头，已继续使用后置"
                                return@addListener
                            }
                            val preview = Preview.Builder().build()
                            val photo = ImageCapture.Builder().build()
                            preview.setSurfaceProvider(previewView.surfaceProvider)
                            val viewport = previewView.viewPort
                                ?: error("Preview viewport is not ready")
                            val group = UseCaseGroup.Builder().setViewPort(viewport)
                                .addUseCase(preview).addUseCase(photo)
                            if (automatic) {
                                val analysis = ImageAnalysis.Builder()
                                    .setResolutionSelector(androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                                        .setResolutionStrategy(androidx.camera.core.resolutionselector.ResolutionStrategy(
                                            android.util.Size(640, 480),
                                            androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                                        .build())
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                boundAnalysis = analysis
                                val executor = ContextCompat.getMainExecutor(this@MainActivity)
                                analyzer = PoseAnalyzer(previewView, executor) {
                                    if (!disposed) {
                                        val presented = it.copy(shape = it.shape?.forCameraPreview(facing))
                                        observation = presented
                                        displayFilter.accept(presented)
                                        diagnostics.recordObservation(presented, SystemClock.elapsedRealtime())
                                        diagnosticsText = diagnostics.exportText()
                                    }
                                }
                                analysis.setAnalyzer(executor, analyzer!!)
                                group.addUseCase(analysis)
                            }
                            val selector = if (wantsFront) CameraSelector.DEFAULT_FRONT_CAMERA
                                else CameraSelector.DEFAULT_BACK_CAMERA
                            activeCamera = cameraProvider.bindToLifecycle(this@MainActivity, selector, group.build())
                            boundPreview = preview
                            boundCapture = photo
                            capture = photo
                            shutter = shutter.reduce(CaptureEvent.CameraOpened)
                            message = if (wantsFront) "前置镜像：预览与成片一致 · 原图不含辅助框"
                                else "点按画面对焦 · 原图不含辅助框"
                        } catch (error: Exception) {
                            shutter = shutter.reduce(CaptureEvent.CameraFailed())
                            capture = null
                            message = "相机启动失败，请重试：${error.javaClass.simpleName}"
                        }
                    }
                }, ContextCompat.getMainExecutor(this@MainActivity))
            }
            onDispose {
                disposed = true
                shutter = shutter.reduce(CaptureEvent.Detached)
                capture = null
                activeCamera = null
                focusPoint = null
                focusRequest++
                boundAnalysis?.clearAnalyzer()
                analyzer?.close()
                boundAnalysis?.let { provider?.unbind(it) }
                boundPreview?.let { provider?.unbind(it) }
                boundCapture?.let { provider?.unbind(it) }
            }
        }
        fun handleShutter(event: CaptureEvent) {
            val previous = shutter
            shutter = previous.reduce(event)
            if (previous.saving || !shutter.saving) return
            val camera = capture
            if (camera == null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                shutter = shutter.reduce(CaptureEvent.SaveFailed())
                message = "相机尚未就绪，请重试"
                return
            }
            val executor = ContextCompat.getMainExecutor(this@MainActivity)
            val captureStartedAt = SystemClock.elapsedRealtime()
            fun saved(uri: String, text: String) {
                shutter = shutter.reduce(CaptureEvent.SaveSucceeded(uri))
                message = text
                diagnostics.recordCapture(SystemClock.elapsedRealtime() - captureStartedAt, true)
                diagnosticsText = diagnostics.exportText()
            }
            fun failed(text: String) {
                shutter = shutter.reduce(CaptureEvent.SaveFailed())
                message = text
                diagnostics.recordCapture(SystemClock.elapsedRealtime() - captureStartedAt, false)
                diagnosticsText = diagnostics.exportText()
            }
            try {
                camera.targetRotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
                if (facing.requiresSavedImageMirror()) {
                    val temporary = File(cacheDir, "front-capture-${UUID.randomUUID()}.jpg")
                    val output = ImageCapture.OutputFileOptions.Builder(temporary).build()
                    camera.takePicture(output, executor, object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                            importScope.launch {
                                try {
                                    val uri = withContext(Dispatchers.IO) {
                                        FrontCaptureMirror.writeMirroredJpeg(contentResolver, temporary)
                                    }
                                    saved(uri.toString(), "已保存镜像照片 · 点左下角查看照片")
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    failed("保存镜像照片失败，请重试")
                                } finally {
                                    temporary.delete()
                                }
                            }
                        }
                        override fun onError(error: ImageCaptureException) {
                            temporary.delete()
                            failed("保存失败，请重试（错误 ${error.imageCaptureError}）")
                        }
                    })
                } else {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "PortraitCoach_${UUID.randomUUID()}.jpg")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PortraitCoach")
                    }
                    val output = ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values).build()
                    camera.takePicture(output, executor, object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                            val uri = result.savedUri
                            if (uri == null) {
                                failed("未取得照片地址，请检查相册")
                                return
                            }
                            saved(uri.toString(), "已保存 · 点左下角查看照片")
                        }
                        override fun onError(error: ImageCaptureException) {
                            failed("保存失败，请重试（错误 ${error.imageCaptureError}）")
                        }
                    })
                }
            } catch (_: Exception) {
                failed("拍摄未完成，请重试")
            }
        }
        LaunchedEffect(countdown) {
            if (countdown > 0) {
                delay(1000)
                if (shutter.countdown == countdown) handleShutter(CaptureEvent.CountdownTick)
            }
        }
        androidx.activity.compose.BackHandler(enabled = countdown > 0) {
            shutter = shutter.reduce(CaptureEvent.CountdownCancelled)
        }
        androidx.activity.compose.BackHandler(enabled = countdown == 0) {
            if (!saving && !importing && candidate == null) onBack()
        }
        val cameraActionsEnabled = candidate == null && !saving && countdown == 0 && !importing
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { settingsOpen = true }, enabled = cameraActionsEnabled,
                    colors = IconButtonDefaults.iconButtonColors(containerColor = Color(0xFF242A27))) {
                    Icon(painterResource(R.drawable.ic_camera_settings), contentDescription = "拍摄设置")
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(MaterialTheme.colorScheme.background)) {
                if (permitted) AndroidView(factory = { previewView },
                    modifier = Modifier.fillMaxSize().clipToBounds().onSizeChanged { viewportSize = it })
                if (permitted) {
                    Box(Modifier.fillMaxSize().pointerInput(activeCamera, saving, countdown) {
                        detectTapGestures { position ->
                            val camera = activeCamera ?: return@detectTapGestures
                            if (saving || countdown > 0) return@detectTapGestures
                            val request = ++focusRequest
                            try {
                                val point = previewView.meteringPointFactory.createPoint(position.x, position.y)
                                val action = FocusMeteringAction.Builder(point,
                                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                    .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS).build()
                                if (!camera.cameraInfo.isFocusMeteringSupported(action)) {
                                    message = "该镜头不支持点按对焦，继续使用自动对焦"
                                    return@detectTapGestures
                                }
                                focusPoint = position
                                message = "正在对焦…"
                                val result = camera.cameraControl.startFocusAndMetering(action)
                                result.addListener({
                                    if (activeCamera === camera && focusRequest == request) {
                                        message = try {
                                            if (result.get().isFocusSuccessful) "对焦完成，可以拍摄"
                                            else "未确认合焦，可再点一次或直接拍摄"
                                        } catch (_: Exception) { "对焦中断，可重新点按画面" }
                                    }
                                }, ContextCompat.getMainExecutor(this@MainActivity))
                            } catch (_: Exception) { message = "暂时无法对焦，可重新点按画面" }
                        }
                    })
                    if (countdown > 0) Text(countdown.toString(), Modifier.align(Alignment.Center),
                        style = MaterialTheme.typography.displayLarge, color = Color.White)
                    if (showOutline) FramingOverlay(Modifier.fillMaxSize(), guide, observation,
                        frameClock, automatic, autoCue.aligned, focusPoint, displayPose, appearance)
                }
                if (permitted) {
                    ZoomControls(
                        activeCamera,
                        enabled = cameraActionsEnabled,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                    ) {
                        observation = null
                        displayFilter.clear()
                        displayPose = null
                        zoomGeneration++
                        focusPoint = null
                        focusRequest++
                    }
                } else {
                    Button(
                        onClick = { permission.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier.align(Alignment.Center),
                    ) { Text("开启相机") }
                }
            }
            Surface(color = Color(0xFF1B2521), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp).heightIn(min = 44.dp, max = 90.dp)
                    .verticalScroll(rememberScrollState())) {
                    Text(if (automatic) "● 智能构图" else "○ 手动练习", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                    Text(if (automatic) autoCue.text else guide.cue, style = MaterialTheme.typography.bodyMedium)
                    Text("仅作构图与动作参考 · 不评价颜值、表情或服装审美",
                        style = MaterialTheme.typography.labelSmall, color = Color(0xFFB7C6BE))
                    activeReference?.let { reference ->
                        val zoom = activeCamera?.cameraInfo?.zoomState?.value
                        Text(reference.lensAdvice(zoom?.minZoomRatio ?: 1f, zoom?.maxZoomRatio ?: 1f),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    guide.reference?.attribution?.let { attribution ->
                        Text(attribution.displayLine(), style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFB7C6BE), maxLines = 2)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CameraShortcut(R.drawable.ic_inspiration, "外部灵感", cameraActionsEnabled,
                    onOpenInspiration, Modifier.weight(1f))
                val canShoot = (shutter.shutterEnabled || countdown > 0) && !importing
                Button(
                    enabled = canShoot,
                    onClick = { handleShutter(CaptureEvent.ShutterPressed) },
                    shape = CircleShape,
                    modifier = Modifier.size(72.dp).border(2.dp, Color.White, CircleShape)
                        .padding(5.dp).semantics { contentDescription = shutter.shutterLabel },
                    contentPadding = PaddingValues(0.dp),
                ) {}
                CameraShortcut(R.drawable.ic_local_import, "本机导入", cameraActionsEnabled,
                    ::chooseReference, Modifier.weight(1f))
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp)) {
                TextButton(onClick = onOpenGallery, enabled = cameraActionsEnabled,
                    modifier = Modifier.align(Alignment.CenterStart), contentPadding = PaddingValues(4.dp)) {
                    Icon(painterResource(R.drawable.ic_local_import), contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("相册")
                }
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(shutter.shutterLabel, color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.size(4.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                }
            }
            Text(message, modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
                .padding(horizontal = 16.dp, vertical = 2.dp), maxLines = 2,
                style = MaterialTheme.typography.labelSmall, color = Color(0xFF9AA9A1))
        }
        if (candidate != null && candidateUri != null) {
            val attribution = candidate!!.attribution
            val album = rememberAlbum(attribution.sourceUrl?.takeIf {
                attribution.origin == ReferenceOrigin.SOCIAL_PRIVATE && PostAlbum.page(it) != null
            })
            ReferenceReview(candidateUri!!, candidate!!, importing,
            album = album,
            onSelectPhoto = { image, position ->
                if (!importing) {
                    importing = true
                    referenceSaveError = null
                    importScope.launch {
                        try {
                            val next = importer.analyze(image, attribution.copy(albumPosition = position), manualPosePicker::ask)
                            val preview = importer.savePending(image, next)
                            PendingReviewSession.put(preview, next)
                            candidateUri = android.net.Uri.parse(preview)
                            candidate = next
                        } catch (cancelled: CancellationException) { throw cancelled }
                          catch (_: Exception) { referenceSaveError = "这张图片暂时无法导入，请换一张或重试" }
                        finally { importing = false }
                    }
                }
            },
            onConfirm = { chosen ->
                importing = true
                referenceSaveError = null
                importScope.launch {
                    try {
                        importer.save(chosen)
                        PendingReviewSession.clear()
                        importer.clearPending()
                        imported = chosen; useImported = true; mirrored = false
                        stageName = GuideStage.COMPOSITION.name; showOutline = true
                        candidate = null; candidateUri = null
                        remoteFinished = true
                        message = when {
                            chosen.aiGenerated -> "AI 手绘结构已应用"
                            chosen.attribution.isPrivate -> "私人参考已应用，不进入公共库或离线包"
                            else -> "本地轮廓已应用"
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                      catch (_: Exception) { referenceSaveError = "保存参考动作失败，请重试" }
                    finally { importing = false }
                }
            }, onCancel = {
                candidate = null; candidateUri = null
                PendingReviewSession.clear()
                importScope.launch { importer.clearPending() }
                remoteFinished = true; message = "已取消导入，保留原模板"
            },
            error = referenceSaveError, appearance = appearance, onAppearanceChange = { appearance=it })
        }
        if (aiSettingsOpen) AiSketchSettings { aiSettingsOpen = false }
        if (settingsOpen) AlertDialog(onDismissRequest = { settingsOpen = false },
            title = { Text("拍摄辅助") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("自动构图", Modifier.weight(1f))
                        Switch(checked = automatic, onCheckedChange = { automatic = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("三秒倒计时", Modifier.weight(1f))
                        Switch(checked = timerEnabled, onCheckedChange = {
                            timerEnabled = it
                            shutter = shutter.reduce(CaptureEvent.TimerChanged(it))
                        })
                    }
                    Text("当前镜头：${facing.title}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                    TextButton(
                        onClick = {
                            val next = facing.next()
                            if (next == CameraFacing.FRONT && frontAvailable != true) {
                                message = "未检测到可用前置摄像头，继续使用后置"
                            } else {
                                settingsOpen = false
                                shutter = shutter.reduce(CaptureEvent.Paused)
                                facingName = next.name
                                message = "正在切换镜头…"
                            }
                        },
                        enabled = facing == CameraFacing.FRONT || frontAvailable == true,
                    ) {
                        Text(if (facing == CameraFacing.BACK) "切换到前置摄像头（镜像预览与成片）" else "切换回后置摄像头")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("动作轮廓", Modifier.weight(1f))
                        Switch(checked = showOutline, onCheckedChange = { showOutline = it })
                    }
                    TextButton(onClick = { updateGuide(guide.mirror()) }) { Text("左右翻转参考动作") }
                    OutlineControls(appearance,{ appearance=it })
                    if (activeReference != null && activeReference.personLines.none { !it.detail })
                        Text("当前为旧版近似轮廓，重新导入样图可提取衣服外沿。",style=MaterialTheme.typography.bodySmall)
                    guide.reference?.attribution?.let { attribution ->
                        Text(attribution.displayLine(), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary)
                        if (attribution.origin == ReferenceOrigin.SOCIAL_PRIVATE)
                            Text("私人参考默认在本机处理。仅点击生成时上传当前裁剪图，不进入公共模板库或离线包。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (!automatic) TextButton(onClick = { updateGuide(guide.advance()) }) { Text("下一步动作提示") }
                    TextButton(onClick = { chooseReference() }, enabled = !importing) { Text("导入拍照样图") }
                    TextButton(onClick = { settingsOpen=false; aiSettingsOpen=true }) { Text("AI 手绘说明") }
                    TextButton(onClick = { retry++; settingsOpen = false }) { Text("重新启动相机") }
                    HorizontalDivider()
                    Text("运行诊断（仅本机，不保存照片或关键点）", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                    Text(diagnosticsText, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString("${BuildConfig.VERSION_NAME}\n$diagnosticsText"))
                        message = "诊断摘要已复制，未上传任何数据"
                    }) { Text("复制诊断摘要") }
                    Text("单人全身效果更佳。轮廓短暂淡出时，构图会重新判断。", style = MaterialTheme.typography.bodySmall)
                }
            }, confirmButton = { TextButton(onClick = { settingsOpen = false }) { Text("完成") } })
    }
}

@Composable
private fun CameraShortcut(
    icon: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(49.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}
