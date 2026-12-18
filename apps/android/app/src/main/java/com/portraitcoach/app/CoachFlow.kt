package com.portraitcoach.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
fun CoachFlow(
    repositoryFactory: (DemoScenario) -> TravelSearchRepository = { DemoTravelSearchRepository(it) },
    camera: @Composable (Int, String?, () -> Unit, () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("business-search", android.content.Context.MODE_PRIVATE) }
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint", null) ?: BuildConfig.API_ORIGIN) }
    var pilot by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf(false) }
    var live by rememberSaveable { mutableStateOf(true) }
    var remoteUri by rememberSaveable { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var preparationJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val repo = remember(endpoint, pilot) {
        if (pilot.isBlank()) null else {
            val identity = java.security.MessageDigest.getInstance("SHA-256").digest((endpoint + "\u0000" + pilot).toByteArray()).joinToString("") { "%02x".format(it) }
            BusinessSearchRepository(endpoint, pilot, object : SearchCheckpoint {
                override fun get(name: String) = prefs.getString("$identity:$name", null)
                override fun put(name: String, value: String?) { prefs.edit().putString("$identity:$name", value).commit() }
            })
        }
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
    var loading by remember { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()
    fun startCamera(index: Int) {
        screens.removeState("camera")
        remoteUri = null
        template = index
        route = "camera"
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
    BackHandler(route != "plan") { back() }
    // Cancellation on navigation prevents a late result replacing the current screen.
    // Restoring results replays only the local demo; a live adapter must persist its job ID.
    LaunchedEffect(route, attempt, foreground, repo, live) {
        if (route == "results" && foreground && result == null) {
            loading = true; error = null; result = null
            try {
                val provider = if (live) repo ?: error("请重新填写内测凭据后续查原任务")
                    else repositoryFactory(DemoScenario.valueOf(submittedScenario))
                result = provider
                    .search(TravelSearchRequest(submittedText, submittedStyle))
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) { error = failure.message ?: "搜索失败，请重试" }
            finally { loading = false }
        }
    }
    when (route) {
        "camera" -> screens.SaveableStateProvider("camera") {
            camera(template, remoteUri, { openGallery() }, { if (remoteUri != null) route = "results" else back() })
        }
        "gallery" -> PhotoGallery(backLabel = when (galleryReturn) {
            "camera" -> "拍摄"
            "plan" -> "行程"
            else -> "参考"
        }) { back() }
        else -> Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (route != "plan") TextButton(onClick = { back() }) { Text("返回") }
                Text("拍照搭子", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { settings = true }) { Text("接口") }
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
                    DemoNotice(if (live) {
                        if (repo == null) "真实搜图 · 连接服务后自动按行程找图，也可直接用下方网页搜索。"
                        else "真实搜图 · 行程将发给已配置服务，地点与拍摄偏好可用于公开网页检索。"
                    } else "模拟模式 · 本地练习构图，按行程分段展示前 14 组")
                    if (BuildConfig.DEBUG) TextButton(onClick = { live = !live; result = null }) {
                        Text(if (live) "开发调试 · 使用模拟数据" else "返回真实搜图")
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
                    var scenariosOpen by remember { mutableStateOf(false) }
                    if (!live) Box {
                        TextButton(onClick = { scenariosOpen = true }) { Text("模拟状态：${DemoScenario.valueOf(scenarioName).label} ▾") }
                        DropdownMenu(expanded = scenariosOpen, onDismissRequest = { scenariosOpen = false }) {
                            DemoScenario.entries.forEach { option ->
                                DropdownMenuItem(text = { Text(option.label) }, onClick = { scenarioName = option.name; scenariosOpen = false })
                            }
                        }
                    }
                    Button(onClick = {
                        if (live && repo == null) {
                            settings = true
                            return@Button
                        }
                        validation = itineraryError(itinerary)
                        if (validation == null) {
                            submittedText = itinerary.trim(); submittedStyle = style; submittedScenario = scenarioName
                            if (live) repo?.newSearch()
                            result = null; attempt++; route = "results"
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (!live) "查找参考构图 · 模拟" else if (repo == null) "连接真实搜图服务" else "搜索参考图片") }
                    if (live) WebInspiration(style)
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
                                    try { repo?.cancel(); route = "plan" }
                                    catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { error = e.message }
                                }
                            }) { Text("请求取消服务任务") }
                        }
                    }
                    error?.let { message -> item {
                        DemoNotice(message)
                        Button(onClick = { result = null; attempt++ }) { Text("续查 / 重试") }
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
                                                TextButton(enabled = remote.link, onClick = {
                                                    runCatching { safeServiceUrl(remote.source); context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(remote.source))) }
                                                        .onFailure { error = "来源链接暂不可打开" }
                                                }) { Text("查看来源") }
                                            }
                                            if (candidate.remote?.process != false) TextButton(enabled = !preparing, onClick = {
                                                if (candidate.remote == null) { template = candidate.templateIndex; selectedTitle = candidate.title; route = "review" }
                                                else { preparationJob = scope.launch {
                                                    preparing = true; error = null
                                                    try {
                                                        val media = repo?.reference(candidate) ?: error("请配置业务凭据")
                                                        val file = downloadReference(context, media)
                                                        startCamera(0); remoteUri = android.net.Uri.fromFile(file).toString()
                                                    } catch (e: CancellationException) { throw e }
                                                      catch (e: Exception) { error = e.message ?: "参考图片不可用，请换图" }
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
    if (settings) BusinessSettings(endpoint, onSave = { address, token ->
        endpoint = address; pilot = token; prefs.edit().putString("endpoint", address).apply()
        live = true; result = null; settings = false; attempt++
    }, onClose = { settings = false })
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
