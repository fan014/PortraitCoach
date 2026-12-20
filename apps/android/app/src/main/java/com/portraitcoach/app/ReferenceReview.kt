package com.portraitcoach.app

import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ReferenceReview(uri: Uri, reference: ImportedReference, saving: Boolean,
                    onConfirm: (ImportedReference) -> Unit, onCancel: () -> Unit, error: String? = null,
                    appearance: OutlineAppearance = OutlineAppearance(), onAppearanceChange: (OutlineAppearance) -> Unit = {},
                    aiConfig: AiSketchConfig = AiSketchConfig(), onConfigureAi: () -> Unit = {},
                    allowCloud: Boolean = reference.attribution.cloudUploadAllowed) {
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
    var horizontal by remember { mutableStateOf(0f..1f) }
    var vertical by remember { mutableStateOf(0f..1f) }
    var aiResult by remember(horizontal,vertical) { mutableStateOf<AiSketchResult?>(null) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiError by remember { mutableStateOf<String?>(null) }
    var viewMode by remember(horizontal,vertical) { mutableIntStateOf(2) }
    val aiScope=rememberCoroutineScope()
    val busy=saving || aiBusy
    var lines by remember { mutableStateOf(emptyList<SceneLine>()) }
    var points by remember { mutableStateOf(emptyList<GuidePoint>()) }
    var depth by remember { mutableStateOf(SceneDepth.FOREGROUND) }
    var drawing by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IntSize(1, 1)) }
    val cropped = remember(horizontal, vertical, reference) {
        runCatching { reference.cropped(horizontal.start, vertical.start, horizontal.endInclusive, vertical.endInclusive) }.getOrNull()
    }
    val workingReference = aiResult?.let { result -> cropped?.copy(personLines=result.lines,aiGenerated=true) } ?: cropped
    val aspect = reference.aspectRatio * (horizontal.endInclusive-horizontal.start) / (vertical.endInclusive-vertical.start)
    val scaleX = minOf(1f, aspect / (viewport.width.toFloat()/viewport.height))
    val scaleY = minOf(1f, (viewport.width.toFloat()/viewport.height) / aspect)
    fun resetLines() { lines = emptyList(); points = emptyList() }
    Dialog(onDismissRequest = { if (!saving) onCancel() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                Text("编辑样图构图", style = MaterialTheme.typography.titleLarge)
                Text("先裁掉截图界面，再点选桥栏、屋顶等边缘。人物与景物按同一画幅映射。", style = MaterialTheme.typography.bodySmall)
                Text(reference.attribution.displayLine(), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
                Box(Modifier.fillMaxWidth().height(previewHeight).onSizeChanged { viewport = it }) {
                    Canvas(Modifier.fillMaxSize().pointerInput(drawing, scaleX, scaleY, points, busy, viewMode) {
                        detectTapGestures { tap ->
                            if (drawing && !busy && points.size < 80 && viewMode!=1) {
                                val x = (tap.x/size.width - (1-scaleX)/2)/scaleX
                                val y = (tap.y/size.height - (1-scaleY)/2)/scaleY
                                if (x in 0f..1f && y in 0f..1f) points = points + GuidePoint(x,y)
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
                        points.zipWithNext().forEach { (a,b) -> drawLine(Color(0xFFFFD180),at(a),at(b), 2.dp.toPx()) }
                        points.forEach { drawCircle(Color(0xFFFFD180),3.dp.toPx(),at(it)) }
                    }
                    if(viewMode==2) workingReference?.let {
                        FramingOverlay(Modifier.fillMaxSize(), PracticeGuide(reference = it.copy(scenery = lines).fit(viewport.width.toFloat()/viewport.height)), null,0,false,false,null,appearance=appearance)
                    }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    listOf("原图","AI 手绘","结构线").forEachIndexed { index,label ->
                        FilterChip(selected=viewMode==index,enabled=!busy && (index!=1 || aiResult!=null),
                            onClick={viewMode=index},label={Text(label)})
                    }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("先裁剪再生成：保留人物、头发和衣服结构，去掉背景、阴影和碎纹理。生成后请切换原图检查位置与动作。",style=MaterialTheme.typography.bodySmall)
                if (!allowCloud) Text(
                    if (reference.attribution.isPrivate) "私人参考仅在本机提取、叠加和对比，不上传云端；云手绘入口未开放。"
                    else "该参考的权限不允许云端处理，云手绘入口未开放。",
                    style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=!busy && allowCloud,onClick=onConfigureAi) { Text(if(aiConfig.endpoint.isBlank()) "配置 Seedream 手绘接口" else "修改 AI 接口") }
                if(aiConfig.endpoint.isNotBlank()) Text("将发送裁剪样图至 ${runCatching { java.net.URI(aiConfig.endpoint).host }.getOrDefault("")}；模型调用可能收费。",style=MaterialTheme.typography.bodySmall)
                Button(enabled=allowCloud && !busy && cropped!=null && bitmap!=null && points.isEmpty(),onClick={
                    try { aiConfig.validate() } catch(e:IllegalArgumentException) { aiError=e.message; return@Button }
                    val source=bitmap?.asAndroidBitmap() ?: return@Button
                    aiBusy=true; aiError=null
                    aiScope.launch {
                        try {
                            val input=withContext(Dispatchers.IO) {
                                val cut=android.graphics.Bitmap.createBitmap(source,(source.width*horizontal.start).toInt(),(source.height*vertical.start).toInt(),
                                    (source.width*(horizontal.endInclusive-horizontal.start)).toInt().coerceAtLeast(1),(source.height*(vertical.endInclusive-vertical.start)).toInt().coerceAtLeast(1))
                                if(cut===source) cut.copy(android.graphics.Bitmap.Config.ARGB_8888,false) else cut
                            }
                            try { aiResult=AiSketchClient.generate(aiConfig,input); viewMode=1 }
                            finally { input.recycle() }
                        } catch(cancelled:CancellationException) { throw cancelled }
                          catch(e:IllegalArgumentException) { aiError=e.message ?: "AI 返回结果无法使用" }
                          catch(_:Exception) { aiError="AI 请求失败或超时，请检查服务；不会自动重试" }
                        finally { aiBusy=false }
                    }
                }) { Text(if(aiBusy) "正在生成 AI 手绘…" else if(aiResult!=null) "重新生成 AI 手绘" else "上传并生成 AI 手绘") }
                if(aiBusy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("可取消返回；已发送的服务端任务可能继续处理。",style=MaterialTheme.typography.bodySmall) }
                aiError?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                if (loadError) Text("图片预览失败，请重新导入", color = MaterialTheme.colorScheme.error)
                Text(if(aiResult!=null) "AI 手绘已生成；结构线来自该手绘图。修改裁剪会清除本次 AI 结果。" else "当前仅为本地参考轮廓，尚未生成 AI 手绘。",
                    style=MaterialTheme.typography.bodySmall)
                var showLineSettings by remember { mutableStateOf(false) }
                TextButton(onClick={ showLineSettings=!showLineSettings }) { Text(if(showLineSettings) "收起线条设置" else "线型 / 粗细 / 不透明度") }
                if(showLineSettings) OutlineControls(appearance,onAppearanceChange,!busy)
                if (!drawing) {
                    Text("裁剪上下边缘", style = MaterialTheme.typography.labelMedium)
                    RangeSlider(value = vertical, onValueChange = { if (it.endInclusive-it.start >= .25f) { vertical=it; resetLines() } }, enabled = !busy)
                    Text("裁剪左右边缘", style = MaterialTheme.typography.labelMedium)
                    RangeSlider(value = horizontal, onValueChange = { if (it.endInclusive-it.start >= .25f) { horizontal=it; resetLines() } }, enabled = !busy)
                    Text("修改裁剪会清除景物描线。脸、双肩和腰部需保留在画面中。",style = MaterialTheme.typography.bodySmall)
                }
                Row {
                    FilterChip(selected = drawing, onClick = { if (!busy) { drawing=!drawing; points=emptyList(); viewMode=2 } }, label = { Text(if (drawing) "返回裁剪" else "补线 / 景物") })
                    Spacer(Modifier.width(8.dp))
                    TextButton(enabled = !busy && lines.isNotEmpty(), onClick = { lines=lines.dropLast(1) }) { Text("撤销景物") }
                }
                if (drawing) {
                    Row {
                        FilterChip(selected = depth == SceneDepth.FOREGROUND, onClick = { if (!busy) depth=SceneDepth.FOREGROUND }, label = { Text("前景 · 桥栏") })
                        Spacer(Modifier.width(8.dp))
                        FilterChip(selected = depth == SceneDepth.BACKGROUND, onClick = { if (!busy) depth=SceneDepth.BACKGROUND }, label = { Text("背景 · 房屋") })
                    }
                    FilterChip(selected=depth==SceneDepth.BODY_DETAIL,onClick={ if(!busy) depth=SceneDepth.BODY_DETAIL },label={Text("人物 · 衣服细节")})
                    Row {
                        TextButton(enabled = !busy && points.isNotEmpty(),onClick = { points=points.dropLast(1) }) { Text("撤销点") }
                        TextButton(enabled = !busy && points.size >= 2 && lines.size < 12, onClick = { lines=lines+SceneLine(points,depth); points=emptyList() }) { Text("完成这条线（${lines.size}/12）") }
                    }
                    Text("沿边缘依次点选，至少 2 点。衣服模式可补领口、袖口和裤腿线。",style = MaterialTheme.typography.bodySmall)
                }
                if (cropped == null) Text("裁剪切到了人物主体，请保留头、肩和腰部。",color = MaterialTheme.colorScheme.error)
                if (points.isNotEmpty()) Text("请先完成描线，或撤销所有点后保存。",style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !saving, onClick = onCancel) { Text("取消") }
                    Button(enabled = !busy && workingReference != null && bitmap != null && points.isEmpty(), onClick = { workingReference?.let { onConfirm(it.copy(scenery=lines)) } }) { Text(if(saving) "保存中…" else if(aiResult!=null) "应用 AI 结构" else "应用本地轮廓") }
                }
            }
        }
    }
}
