package com.portraitcoach.app

import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.*
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only the immutable, manual review draft survives process/activity recreation; never AI output. */
private val referenceDraftSaver = Saver<ReferenceDraft, String>(
    save = { it.toJson() },
    restore = { raw -> runCatching { ReferenceDraft.fromJson(raw) }.getOrNull() },
)

@Composable
fun ReferenceReview(uri: Uri, reference: ImportedReference, saving: Boolean,
                    album: List<List<String>>?, onSelectPhoto: (Uri, Int) -> Unit,
                    onConfirm: (ImportedReference) -> Unit, onCancel: () -> Unit, error: String? = null,
                    appearance: OutlineAppearance = OutlineAppearance(), onAppearanceChange: (OutlineAppearance) -> Unit = {}) = key(uri, reference) {
    val context = LocalContext.current
    val previewHeight=(LocalConfiguration.current.screenHeightDp*.36f).coerceIn(120f,320f).dp
    var bitmap by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    var loadError by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        try {
            bitmap = withContext(Dispatchers.IO) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    require(info.size.width.toLong() * info.size.height <= 80_000_000)
                    val scale = minOf(1f, 1280f / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { loadError = true }
    }
    val initialDraft = remember(uri) {
        PendingReviewSession.current?.takeIf { it.uri == uri.toString() }?.draft ?: ReferenceDraft()
    }
    var draft by rememberSaveable(uri, stateSaver = referenceDraftSaver) { mutableStateOf(initialDraft) }
    val draftImporter = remember { ReferenceImporter(context.applicationContext) }
    // Saved state covers rotation; this small debounced snapshot covers process death and a
    // force-stop without ever uploading the photo or bringing back an AI result.
    LaunchedEffect(draft, saving, uri) {
        if (!saving) {
            PendingReviewSession.put(uri.toString(), reference, draft)
            delay(300)
            runCatching { draftImporter.saveDraft(draft, uri.toString(), reference) }
        }
    }
    val horizontal = draft.horizontal
    val vertical = draft.vertical
    val app = context.applicationContext
    val sketch = remember { PendingReviewSession.sketch() }
    val generated = sketch.result
    val currentFrame = CropFrame(horizontal, vertical)
    val aiResult = generated?.takeIf { it.frame == currentFrame }?.image
    var editingCrop by remember { mutableStateOf(false) }
    var restoreSketch by remember { mutableStateOf(false) }
    val aiBusy = sketch.busy
    val needsSave = generated != null && !sketch.saved
    var viewMode by remember(aiResult) { mutableIntStateOf(if (aiResult == null) 2 else 1) }
    var showDiscard by remember { mutableStateOf(false) }
    val cropKey = SketchCrop(uri.toString(), horizontal, vertical)
    var sceneEnabled by rememberSaveable { mutableStateOf(true) }
    var scene by remember { mutableStateOf<List<SceneLine>?>(null) }
    LaunchedEffect(bitmap) {
        val source = bitmap ?: return@LaunchedEffect
        scene = if (reference.aiGenerated || reference.scenery.isNotEmpty()) reference.scenery else
            withContext(Dispatchers.Default) { SceneEdges.extract(source.asAndroidBitmap(), reference) }
    }
    val automaticLines = remember(scene, currentFrame, sceneEnabled) {
        if (sceneEnabled) sceneForCrop(scene.orEmpty(), currentFrame) else emptyList()
    }
    // Seedream already drew the scenery. Never layer detected photo edges over its strokes.
    val combined = if (aiResult != null) draft.lines else (draft.lines + automaticLines).take(12)
    val sceneReady = !sceneEnabled || scene != null
    val busy=saving || aiBusy
    val photos = album.orEmpty()
    val selected = reference.attribution.albumPosition
    val offset = if (selected == null) 1 else 0
    val activePage = selected ?: 0
    val pager = rememberPagerState(initialPage = activePage) { maxOf(activePage + 1, photos.size + offset) }
    val browsing = photos.isNotEmpty() && pager.currentPage != activePage
    val navigationScope = rememberCoroutineScope()
    var viewport by remember { mutableStateOf(IntSize(1, 1)) }
    val cropped = remember(horizontal, vertical, reference) {
        runCatching { reference.cropped(horizontal.start, vertical.start, horizontal.endInclusive, vertical.endInclusive) }.getOrNull()
    }
    val saveImage: suspend (ReviewSketch) -> Unit = { sketchResult ->
        val original = checkNotNull(cropped)
        saveSketch(app, sketchResult.image.sketch, original.copy(
            personLines = sketchResult.image.lines, aiGenerated = true, scenery = emptyList()))
    }
    val workingReference = cropped?.copy(
        personLines = aiResult?.lines ?: cropped.personLines,
        aiGenerated = aiResult != null || cropped.aiGenerated,
        scenery = combined,
    )
    val aspect = reference.aspectRatio * (horizontal.endInclusive-horizontal.start) / (vertical.endInclusive-vertical.start)
    val scaleX = minOf(1f, aspect / (viewport.width.toFloat()/viewport.height))
    val scaleY = minOf(1f, (viewport.width.toFloat()/viewport.height) / aspect)
    val dirty = draft.dirty || generated != null

    fun applyFrame(next: CropFrame) {
        if (busy || needsSave) return
        editingCrop = false
        if (next == currentFrame) return
        draft = draft.cropChanged(next.x, next.y)
        viewMode = if (next == generated?.frame) 1 else 2
    }

    fun requestCancel() {
        if (saving || (aiBusy && needsSave)) return
        if (dirty || aiBusy) showDiscard = true else onCancel()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val sourceImage = bitmap
        if (editingCrop && sourceImage != null) {
            CropEditor(sourceImage, currentFrame, reference, draft.lines.isNotEmpty() || draft.points.isNotEmpty(),
                cancel = { editingCrop = false }, apply = ::applyFrame)
            return@Surface
        }
        fun backToEdit() { navigationScope.launch { pager.animateScrollToPage(activePage) } }
        BackHandler { if (browsing) backToEdit() else requestCancel() }
        EditorLayout(actions = {
            OutlinedButton(enabled = !saving && !(aiBusy && needsSave),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                onClick = { if (browsing) backToEdit() else requestCancel() }) { Text(if (browsing) "返回" else "取消") }
            Button(enabled = !browsing && !pager.isScrollInProgress && !busy && (needsSave || (sceneReady && workingReference != null && bitmap != null && draft.points.isEmpty())),
                modifier = Modifier.weight(2f).heightIn(min = 48.dp),
                onClick = {
                    if (needsSave) sketch.retrySave(saveImage)
                    else workingReference?.let(onConfirm)
                }) {
                Text(when {
                    browsing -> if (saving) "正在提取…" else "请先选用图片"
                    saving || (needsSave && aiBusy) -> "保存中…"
                    needsSave -> "重试保存到相册"
                    workingReference?.aiGenerated == true -> "应用 AI 结构"
                    else -> "应用本地轮廓"
                })
            }
        }) {
            val compact = LocalConfiguration.current.screenHeightDp < 680 || LocalDensity.current.fontScale > 1.2f
            val pageScroll = rememberScrollState()
            val toolsScroll = rememberScrollState()
            LaunchedEffect(aiResult) {
                if (aiResult != null) {
                    pageScroll.scrollTo(0)
                    toolsScroll.scrollTo(0)
                }
            }
            Column(Modifier.weight(1f).then(if (compact) Modifier.verticalScroll(pageScroll) else Modifier)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("编辑样图构图", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    OutlinedButton(enabled = !browsing && !busy && !needsSave && sourceImage != null,
                        onClick = { editingCrop = true }) { Text("裁剪") }
                }
                if (reference.attribution.origin == ReferenceOrigin.SOCIAL_PRIVATE &&
                    reference.attribution.sourceUrl?.let { PostAlbum.page(it) } != null) {
                    Text(when {
                        album == null -> "正在读取原帖图集…"
                        photos.isEmpty() -> "原帖图集暂不可用，仍可编辑当前图片"
                        offset == 1 && pager.currentPage == 0 -> "搜索预览 · 左滑查看原帖 ${photos.size} 张图片"
                        else -> "原帖 ${pager.currentPage + 1 - offset} / ${photos.size} · 左右滑动切换"
                    }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                HorizontalPager(state = pager, userScrollEnabled = photos.isNotEmpty() && !busy && !needsSave,
                    modifier = Modifier.fillMaxWidth().height(previewHeight).onSizeChanged { viewport = it }) { page ->
                    if (page == activePage) {
                        Box(Modifier.fillMaxSize()) {
                            Canvas(Modifier.fillMaxSize().pointerInput(draft.drawing, scaleX, scaleY, draft.points, busy, viewMode) {
                                detectTapGestures { tap ->
                                    if (draft.drawing && !busy && draft.points.size < 80 && viewMode!=1) {
                                        val x = (tap.x/size.width - (1-scaleX)/2)/scaleX
                                        val y = (tap.y/size.height - (1-scaleY)/2)/scaleY
                                        if (x in 0f..1f && y in 0f..1f) draft = draft.addPoint(GuidePoint(x,y))
                                    }
                                }
                            }) {
                                (if(viewMode==1) aiResult?.sketch?.asImageBitmap() else bitmap)?.let { img ->
                                    drawImage(img,
                                        srcOffset = if(viewMode==1) IntOffset.Zero else IntOffset((img.width*horizontal.start).toInt(), (img.height*vertical.start).toInt()),
                                        srcSize = if(viewMode==1) IntSize(img.width,img.height) else IntSize((img.width*(horizontal.endInclusive-horizontal.start)).toInt().coerceAtLeast(1), (img.height*(vertical.endInclusive-vertical.start)).toInt().coerceAtLeast(1)),
                                        dstOffset = IntOffset((size.width*(1-scaleX)/2).toInt(), (size.height*(1-scaleY)/2).toInt()),
                                        dstSize = IntSize((size.width*scaleX).toInt().coerceAtLeast(1), (size.height*scaleY).toInt().coerceAtLeast(1)))
                                }
                                fun at(p: GuidePoint) = Offset(size.width*((1-scaleX)/2+p.x*scaleX),size.height*((1-scaleY)/2+p.y*scaleY))
                                draft.points.zipWithNext().forEach { (a,b) -> drawLine(Color(0xFFFFD180),at(a),at(b), 2.dp.toPx()) }
                                draft.points.forEach { drawCircle(Color(0xFFFFD180),3.dp.toPx(),at(it)) }
                            }
                            if(viewMode==2) workingReference?.let {
                                FramingOverlay(Modifier.fillMaxSize(), PracticeGuide(reference = it.fit(viewport.width.toFloat()/viewport.height)), null,0,false,false,null,appearance=appearance)
                            }
                        }
                    } else {
                        val index = page - offset
                        photos.getOrNull(index)?.let { urls ->
                            AlbumPreview(urls, !busy && !pager.isScrollInProgress) { onSelectPhoto(it, index) }
                        }
                    }
                }
                if (browsing) {
                    Text("选用后将替换当前构图和未应用的描线，已保存的手绘仍留在相册。", style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    listOf("原图","AI 手绘","结构线").forEachIndexed { index,label ->
                        FilterChip(selected=viewMode==index,enabled=!busy && (index!=1 || generated!=null),
                            onClick = {
                                if (index == 1 && aiResult == null && generated != null) {
                                    if (draft.points.isNotEmpty() || draft.lines.isNotEmpty()) restoreSketch = true
                                    else applyFrame(generated.frame)
                                } else viewMode = index
                            }, label = { Text(label) })
                    }
                }
                Column(if (compact) Modifier else Modifier.weight(1f).verticalScroll(toolsScroll)) {
                    if (generated != null && aiResult == null) {
                        Text("已保留上次手绘。点「AI 手绘」可恢复对应构图，无需重新生成。",
                            color = MaterialTheme.colorScheme.primary)
                    }
                    if (reference.aiGenerated && generated == null) {
                        Text("已从本机恢复手绘结构线，可直接应用，无需重新上传。", color = MaterialTheme.colorScheme.primary)
                    }
                    Text(reference.attribution.displayLine(), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    if (aiResult == null && !reference.aiGenerated) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(when {
                            scene == null -> "正在提取景物线…"
                            scene.isNullOrEmpty() -> "未找到明显景物线，可手动补线"
                            else -> "本地景物线 · ${scene.orEmpty().size} 条"
                        }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = sceneEnabled, enabled = !busy, onCheckedChange = {
                            sceneEnabled = it
                            viewMode = 2
                        })
                    }
                    Text("AI 会一起画出人物和主要景物。仅上传有权使用的裁剪图到 Seedream，可能收费，生成后自动存入相册。",
                        style = MaterialTheme.typography.bodySmall)
                    Button(enabled = !busy && !needsSave && sceneReady && cropped != null && bitmap != null && draft.points.isEmpty(),
                        onClick = upload@{
                        if (sketch.busy || saving || needsSave || draft.points.isNotEmpty() || cropped == null) return@upload
                        val source = bitmap?.asAndroidBitmap() ?: return@upload
                        val current = SketchCrop(uri.toString(), horizontal, vertical)
                        if (current != cropKey) return@upload
                        sketch.generate(request = {
                            val input = withContext(Dispatchers.Default) {
                                val x = current.horizontal
                                val y = current.vertical
                                val cut = android.graphics.Bitmap.createBitmap(
                                    source, (source.width * x.start).toInt(), (source.height * y.start).toInt(),
                                    (source.width * (x.endInclusive - x.start)).toInt().coerceAtLeast(1),
                                    (source.height * (y.endInclusive - y.start)).toInt().coerceAtLeast(1)
                                )
                                if (cut === source) cut.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else cut
                            }
                            try {
                                ReviewSketch(AiSketchClient.generate(sketchSession(app), input), currentFrame)
                            } finally { input.recycle() }
                        }, save = saveImage)
                    }) { Text(if (needsSave) "手绘已生成" else if (aiBusy) "正在生成 AI 手绘…" else if (aiResult != null) "重新上传并生成手绘" else "上传并生成 AI 手绘") }
                    if (aiBusy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (needsSave) "正在保存手绘图…" else "正在生成，返回后服务端可能仍会继续处理。")
                    }
                    sketch.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (loadError) Text("图片预览失败，请重新导入", color = MaterialTheme.colorScheme.error)
                    if (sketch.saved) Text("手绘已保存到相册 PortraitCoach。",
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    var showLineSettings by remember { mutableStateOf(false) }
                    TextButton(onClick={ showLineSettings=!showLineSettings }) { Text(if(showLineSettings) "收起线条设置" else "线型 / 粗细 / 不透明度") }
                    if(showLineSettings) OutlineControls(appearance,onAppearanceChange,!busy)
                    Row {
                        FilterChip(selected = draft.drawing, onClick = { if (!busy) { draft=draft.toggleDrawing(); viewMode=2 } }, label = { Text(if (draft.drawing) "结束补线" else "补线 / 景物") })
                        Spacer(Modifier.width(8.dp))
                        TextButton(enabled = !busy && draft.lines.isNotEmpty(), onClick = { draft=draft.undoLine() }) { Text("撤销景物") }
                    }
                    if (draft.drawing) {
                        Row {
                            FilterChip(selected = draft.depth == SceneDepth.FOREGROUND, onClick = { if (!busy) draft=draft.copy(depth=SceneDepth.FOREGROUND) }, label = { Text("前景 · 桥栏") })
                            Spacer(Modifier.width(8.dp))
                            FilterChip(selected = draft.depth == SceneDepth.BACKGROUND, onClick = { if (!busy) draft=draft.copy(depth=SceneDepth.BACKGROUND) }, label = { Text("背景 · 房屋") })
                        }
                        FilterChip(selected=draft.depth==SceneDepth.BODY_DETAIL,onClick={ if(!busy) draft=draft.copy(depth=SceneDepth.BODY_DETAIL) },label={Text("人物 · 衣服细节")})
                        Row {
                            TextButton(enabled = !busy && draft.points.isNotEmpty(),onClick = { draft=draft.undoPoint() }) { Text("撤销点") }
                            TextButton(enabled = !busy && draft.points.size >= 2 && draft.lines.size < 12, onClick = { draft=draft.addLine() }) { Text("完成这条线（${draft.lines.size}/12）") }
                        }
                        Text("沿边缘依次点选，至少 2 点。衣服模式可补领口、袖口和裤腿线。",style=MaterialTheme.typography.bodySmall)
                    }
                    if (cropped == null) Text("裁剪切到了人物主体，请保留头、肩和腰部。",color=MaterialTheme.colorScheme.error)
                    if (draft.points.isNotEmpty()) Text("请先完成描线，或撤销所有点后保存。",style=MaterialTheme.typography.bodySmall)
                    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                }
                }
            }
        }
    }
    if (restoreSketch && generated != null) {
        AlertDialog(
            onDismissRequest = { restoreSketch = false },
            title = { Text("恢复手绘时的构图？") },
            text = { Text("将切回这张手绘对应的裁剪范围，清除当前描线。无需再次上传。") },
            confirmButton = { TextButton(onClick = {
                restoreSketch = false
                applyFrame(generated.frame)
            }) { Text("恢复手绘") } },
            dismissButton = { TextButton(onClick = { restoreSketch = false }) { Text("取消") } },
        )
    }
    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text("放弃未保存的修改？") },
            text = { Text(when {
                aiBusy -> "正在生成手绘。现在退出将中止本机接收，服务端可能仍会继续处理。"
                needsSave -> "手绘图尚未保存，放弃将丢失这张图。可返回编辑页重试保存。"
                sketch.saved -> "未应用的编辑将丢失，已保存的手绘图仍在相册中。"
                else -> "未应用的裁剪和描线将丢失。"
            }) },
            confirmButton = { TextButton(enabled = !(aiBusy && needsSave), onClick = { showDiscard = false; onCancel() }) { Text("放弃并取消") } },
            dismissButton = { TextButton(onClick = { showDiscard = false }) { Text("继续编辑") } },
        )
    }
}
