package com.portraitcoach.app

import android.content.Context
import android.net.Uri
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.Color
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.LifecycleEventObserver

@Composable
fun CoachFlow(
    onExit: () -> Unit,
    camera: @Composable (Int, String?, ReferenceAttribution?, () -> Unit, () -> Unit, () -> Unit) -> Unit,
) {
    var route by rememberSaveable { mutableStateOf("launch") }
    val screens = rememberSaveableStateHolder()
    val inspirationState = rememberExternalInspirationState()

    BackHandler(route == "gallery" || route == "inspiration") {
        route = "camera"
    }

    when (route) {
        "camera" -> screens.SaveableStateProvider("camera") {
            camera(0, null, null, { route = "gallery" }, { route = "inspiration" }, onExit)
        }
        "gallery" -> PhotoGallery { route = "camera" }
        "plan" -> PlanFlow(onBackToInspiration = { route = "inspiration" }) { template, uri, attribution, gallery, back ->
            camera(template, uri, attribution, gallery, back, back)
        }
        "inspiration" -> screens.SaveableStateProvider("inspiration") {
            InspirationScreen(inspirationState, onPlan = { route = "plan" }, onBack = { route = "camera" }) {
                // The editor reads the prepared snapshot synchronously on its first frame.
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
    onPlan: () -> Unit,
    onBack: () -> Unit,
    onUseReference: () -> Unit,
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
    var style by rememberSaveable { mutableStateOf("自然") }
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
            OutlinedButton(onClick = onPlan) { Text("行程找图与文件导入") }
            ExternalInspirationPanel(
                state = inspirationState,
                style = style,
                searcher = { repo.inspiration(it) },
                onReviewReady = onUseReference,
            )
        }
    }
}

@Composable
private fun PlanFlow(
    onBackToInspiration: () -> Unit,
    repositoryFactory: (DemoScenario) -> TravelSearchRepository = { DemoTravelSearchRepository(it) },
    camera: @Composable (Int, String?, ReferenceAttribution?, () -> Unit, () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("business-search", android.content.Context.MODE_PRIVATE) }
    var live by rememberSaveable { mutableStateOf(true) }
    var remoteUri by rememberSaveable { mutableStateOf<String?>(null) }
    var remoteAttribution by remember { mutableStateOf<ReferenceAttribution?>(null) }
    var remoteReturn by rememberSaveable { mutableStateOf("results") }
    var preparing by remember { mutableStateOf(false) }
    val inspirationState = rememberExternalInspirationState()
    val scope = rememberCoroutineScope()
    var preparationJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val repo = remember(prefs) {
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
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var foreground by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer); onDispose { lifecycle.removeObserver(observer) }
    }
    var route by rememberSaveable { mutableStateOf("plan") }
    DisposableEffect(route) { onDispose { preparationJob?.cancel() } }
    var galleryReturn by rememberSaveable { mutableStateOf("plan") }
    var itinerary by rememberSaveable { mutableStateOf("") }
    var style by rememberSaveable { mutableStateOf("自然") }
    var scenarioName by rememberSaveable { mutableStateOf(DemoScenario.RESULTS.name) }
    var submittedText by rememberSaveable { mutableStateOf("") }
    var submittedStyle by rememberSaveable { mutableStateOf("自然") }
    var submittedScenario by rememberSaveable { mutableStateOf(DemoScenario.RESULTS.name) }
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    var template by rememberSaveable { mutableIntStateOf(0) }
    var selectedTitle by rememberSaveable { mutableStateOf("") }
    var validation by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<TravelSearchResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var lastFailure by remember { mutableStateOf<Throwable?>(null) }
    var loading by remember { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()
    DisposableEffect(remoteUri) {
        val file = remoteUri?.let(Uri::parse)?.takeIf { it.scheme == "file" }?.path
        val activity = context as? android.app.Activity
        onDispose { if (activity?.isChangingConfigurations == false) file?.let { File(it).delete() } }
    }
    fun startCamera(index: Int) {
        screens.removeState("camera")
        remoteUri = null
        remoteAttribution = null
        template = index
        route = "camera"
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            startCamera(0)
            remoteUri = uri.toString()
            remoteAttribution = ReferenceAttribution.localImport()
            remoteReturn = "plan"
        }
    }
    fun openGallery() { galleryReturn = route; route = "gallery" }
    fun back() {
        route = when (route) {
            "gallery" -> galleryReturn
            "review" -> "results"
            "camera" -> "plan"
            else -> "plan"
        }
    }
    BackHandler { if (route == "plan") onBackToInspiration() else back() }
    fun exportReport(failure: Throwable?) {
        scope.launch {
            try {
                val report = ErrorReporter.build(
                    context,
                    failure,
                    linkedMapOf(
                        "当前页面" to route,
                        "行程" to submittedText.take(2000),
                        "风格" to submittedStyle,
                        "尝试次数" to attempt.toString(),
                        "界面提示" to (error ?: "无"),
                    ),
                )
                val uri = withContext(Dispatchers.IO) { ErrorReporter.saveToDownloads(context, report) }
                ErrorReporter.share(context, uri)
                Toast.makeText(context, "错误报告已保存到下载目录 PortraitCoach", Toast.LENGTH_LONG).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exportError: Exception) {
                DebugLog.record("report", "导出失败 ${exportError.javaClass.simpleName}: ${exportError.message ?: ""}")
                Toast.makeText(context, "导出错误报告失败：${exportError.message ?: exportError.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
        }
    }
    // Cancellation on navigation prevents a late result replacing the current screen.
    LaunchedEffect(route, attempt, foreground, repo, live) {
        if (route == "results" && foreground && result == null) {
            loading = true; error = null; result = null; lastFailure = null
            DebugLog.record("search", "开始搜索 endpoint=${BuildConfig.API_ORIGIN} live=$live")
            try {
                val provider = if (live) repo
                    else repositoryFactory(DemoScenario.valueOf(submittedScenario))
                result = provider
                    .search(TravelSearchRequest(submittedText, submittedStyle))
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) {
                  lastFailure = failure
                  DebugLog.record("search", "搜索失败 ${failure.javaClass.simpleName}: ${failure.message ?: ""}")
                  error = failure.message ?: "搜索失败，请重试"
              }
            finally { loading = false }
        }
    }
    when (route) {
        "camera" -> screens.SaveableStateProvider("camera") {
            camera(template, remoteUri, remoteAttribution, { openGallery() }, {
                if (remoteUri != null) route = remoteReturn else back()
            })
        }
        "gallery" -> PhotoGallery(backLabel = when (galleryReturn) {
            "camera" -> "拍摄"
            "plan" -> "行程"
            else -> "参考"
        }) { back() }
        else -> Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (route == "plan") TextButton(onClick = onBackToInspiration) { Text("返回灵感") }
                else TextButton(onClick = { back() }) { Text("返回") }
                Text("拍照搭子", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { openGallery() }) { Text("我的相册") }
            }
            Text("旅行计划  →  选参考  →  对照拍摄", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            when (route) {
                "plan" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("下一站，想怎么拍？", style = MaterialTheme.typography.headlineMedium)
                    Text("写下每天的目的地与景点，再挑一个喜欢的构图。")
                    DemoNotice("搜索参考图片默认使用外部灵感：后端代理公开图片索引并缓存/重试；结果为仅浏览的外部灵感，原帖链接始终保留。")
                    if (BuildConfig.DEBUG) {
                        TextButton(onClick = { exportReport(lastFailure) }) { Text("导出调试报告") }
                    }
                    OutlinedTextField(value = itinerary, onValueChange = { itinerary = it; validation = null },
                        label = { Text("旅行计划") }, placeholder = { Text("第一天：乌镇西栅，河边全身照\n第二天：东栅巷道，半身人像") },
                        modifier = Modifier.fillMaxWidth(), minLines = 5, maxLines = 8,
                        isError = validation != null,
                        supportingText = { Text(validation ?: "${itinerary.length} / 4000 字 · 建议每天一行") })
                    TextButton(onClick = { itinerary = "第一天：乌镇西栅，河边全身照\n第二天：东栅巷道，半身人像"; validation = null }) { Text("填入两日行程示例") }
                    Text("拍摄偏好", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("自然", "清新", "氛围感").forEach { option ->
                            FilterChip(selected = style == option, onClick = { style = option }, label = { Text(option) })
                        }
                    }
                    Button(onClick = {
                        validation = itineraryError(itinerary)
                        if (validation == null) {
                            submittedText = itinerary.trim(); submittedStyle = style; submittedScenario = scenarioName
                            val keyword = inspirationKeywordFromItinerary(itinerary)
                            inspirationState.search(scope, keyword, forceEnable = true, style = style) { repo.inspiration(it) }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("搜索参考图片（外部灵感）") }
                    ExternalInspirationPanel(
                        state = inspirationState,
                        style = style,
                        searcher = { keyword -> repo.inspiration(keyword) },
                        onReviewReady = { startCamera(0) },
                    )
                    OutlinedButton(onClick = { filePicker.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth()) {
                        Text("从手机文件导入照片")
                    }
                    OutlinedButton(onClick = { startCamera(0) }, modifier = Modifier.fillMaxWidth()) { Text("直接拍摄 / 从相机导入样图") }
                    Spacer(Modifier.height(16.dp))
                }
                "results" -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)) {
                    item { Text("给这趟旅行选个构图", style = MaterialTheme.typography.headlineSmall) }
                    if (loading) item {
                        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(); Spacer(Modifier.height(16.dp)); Text("正在准备模拟参考…")
                            TextButton(onClick = { route = "plan" }) { Text("取消，修改行程") }
                            if (live) TextButton(onClick = {
                                scope.launch {
                                    try { repo.cancel(); route = "plan" }
                                    catch (e: CancellationException) { throw e }
                                    catch (e: Exception) {
                                        lastFailure = e
                                        DebugLog.record("search", "取消失败 ${e.javaClass.simpleName}: ${e.message ?: ""}")
                                        error = e.message
                                    }
                                }
                            }) { Text("请求取消服务任务") }
                        }
                    }
                    error?.let { message -> item {
                        DemoNotice(message)
                        lastFailure?.let { failure ->
                            val detail = if (failure is BusinessApiError) {
                                val prefix = if (failure.fromJob) "任务失败" else "HTTP ${failure.status}"
                                prefix + failure.code.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                            } else failure.javaClass.simpleName
                            Text("错误详情：$detail", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        Button(onClick = { result = null; attempt++ }) { Text("续查 / 重试") }
                        OutlinedButton(onClick = { exportReport(lastFailure) }) { Text("导出错误报告") }
                        TextButton(onClick = { route = "plan" }) { Text("返回重新搜索") }
                    } }
                    result?.let { response ->
                        item { DemoNotice(response.notice) }
                        if (response.groups.isEmpty()) item {
                            TextButton(onClick = { route = "plan" }) { Text("修改行程再试") }
                        }
                        response.groups.forEach { group ->
                            item(key = "group:${group.id}") { Text(group.place, style = MaterialTheme.typography.titleMedium) }
                            items(group.items, key = { "candidate:${group.id.length}:${group.id}:${it.id}" }) { candidate ->
                                Card(Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (candidate.remote == null) CompositionPreview(candidate.templateIndex, false, Modifier.width(84.dp).height(112.dp))
                                        else CandidateThumbnail(candidate, context, Modifier.width(84.dp).height(112.dp))
                                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                                            Text(candidate.title, style = MaterialTheme.typography.titleMedium)
                                            Text(candidate.remote?.let { "来源：${it.provider}\n${if (it.location == "matched") "地点匹配" else if (it.location == "unknown") "地点未核实" else "同类场景灵感"}\n${if(it.process) "允许本地轮廓" else "仅供浏览，不能生成轮廓"}" }
                                                ?: "内置示意 · 本机练习，无外部图片", style = MaterialTheme.typography.bodySmall)
                                            candidate.remote?.let { remote ->
                                                Text("作者：${remote.author.cleanAuthor() ?: "见原帖"}", style = MaterialTheme.typography.bodySmall)
                                                TextButton(enabled = remote.link, onClick = {
                                                    runCatching { safeServiceUrl(remote.source); context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(remote.source))) }
                                                        .onFailure { lastFailure = it; error = "来源链接暂不可打开" }
                                                }) { Text("查看来源") }
                                            }
                                            if (candidate.remote?.process != false) TextButton(enabled = !preparing, onClick = {
                                                if (candidate.remote == null) { template = candidate.templateIndex; selectedTitle = candidate.title; route = "review" }
                                                else { preparationJob = scope.launch {
                                                    preparing = true; error = null
                                                    try {
                                                        val media = repo.reference(candidate)
                                                        val file = downloadReference(context, media)
                                                        startCamera(0)
                                                        remoteUri = android.net.Uri.fromFile(file).toString()
                                                        remoteAttribution = ReferenceAttribution.verifiedRemote(candidate.title, candidate.remote?.author, candidate.remote?.source)
                                                        remoteReturn = "results"
                                                    } catch (e: CancellationException) { throw e }
                                                      catch (e: Exception) {
                                                          lastFailure = e
                                                          DebugLog.record("reference", "参考图准备失败 ${e.javaClass.simpleName}: ${e.message ?: ""}")
                                                          error = e.message ?: "参考图片不可用，请换图"
                                                      }
                                                    finally { preparing = false }
                                                } }
                                            }) { Text(if (preparing) "准备参考图…" else "选择并确认轮廓") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { OutlinedButton(onClick = { startCamera(0) }, modifier = Modifier.fillMaxWidth()) { Text("直接拍摄 / 导入自己的样图") } }
                }
                "review" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(selectedTitle, style = MaterialTheme.typography.headlineSmall)
                    DemoNotice("内置轮廓预览 · 并非从搜索图片生成。真实图片可在拍摄页“导入样图”中裁剪、生成并确认。")
                    CompositionPreview(template, false, Modifier.fillMaxWidth().height(330.dp))
                    Text("人物放进轮廓，调整机位后拍摄。辅助线不会写入照片。")
                    Button(onClick = { startCamera(template) }, modifier = Modifier.fillMaxWidth()) { Text("使用这个构图，开始拍摄") }
                    TextButton(onClick = { route = "results" }) { Text("重新选择") }
                }
            }
        }
    }

}

@Composable
private fun DemoNotice(text: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Text(text, Modifier.fillMaxWidth().padding(14.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CompositionPreview(template: Int, mirrored: Boolean, modifier: Modifier) {
    Box(modifier.background(Color(0xFF253A34)), contentAlignment = Alignment.Center) {
        FramingOverlay(Modifier.fillMaxSize(), PracticeGuide(template, mirrored), null, 0L, false, false, null,
            appearance = OutlineAppearance(white = true))
    }
}
