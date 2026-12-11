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

@Composable
fun CoachFlow(
    repositoryFactory: (DemoScenario) -> TravelSearchRepository = { DemoTravelSearchRepository(it) },
    camera: @Composable (Int, () -> Unit, () -> Unit) -> Unit,
) {
    var route by rememberSaveable { mutableStateOf("plan") }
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
    LaunchedEffect(route, attempt) {
        if (route == "results") {
            loading = true; error = null; result = null
            try {
                result = repositoryFactory(DemoScenario.valueOf(submittedScenario))
                    .search(TravelSearchRequest(submittedText, submittedStyle))
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) { error = failure.message ?: "搜索失败，请重试" }
            finally { loading = false }
        }
    }
    when (route) {
        "camera" -> screens.SaveableStateProvider("camera") {
            camera(template, { openGallery() }, { back() })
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
                    DemoNotice("UI 联调模式 · 使用本地模拟数据，尚未连接图片搜索服务。按行程分段展示前 14 组。")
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
                    Box {
                        TextButton(onClick = { scenariosOpen = true }) { Text("模拟状态：${DemoScenario.valueOf(scenarioName).label} ▾") }
                        DropdownMenu(expanded = scenariosOpen, onDismissRequest = { scenariosOpen = false }) {
                            DemoScenario.entries.forEach { option ->
                                DropdownMenuItem(text = { Text(option.label) }, onClick = { scenarioName = option.name; scenariosOpen = false })
                            }
                        }
                    }
                    Button(onClick = {
                        validation = itineraryError(itinerary)
                        if (validation == null) {
                            submittedText = itinerary.trim(); submittedStyle = style; submittedScenario = scenarioName
                            attempt++; route = "results"
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("查找参考构图 · 模拟") }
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
                        }
                    }
                    error?.let { message -> item {
                        DemoNotice(message)
                        Button(onClick = { attempt++ }) { Text("重试") }
                    } }
                    result?.let { response ->
                        item { DemoNotice(response.notice) }
                        if (response.groups.isEmpty()) item {
                            TextButton(onClick = { route = "plan" }) { Text("修改行程再试") }
                        }
                        response.groups.forEach { group ->
                            item(key = group.id) { Text(group.place, style = MaterialTheme.typography.titleMedium) }
                            items(group.items, key = { it.id }) { candidate ->
                                Card(Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        CompositionPreview(candidate.templateIndex, false, Modifier.width(84.dp).height(112.dp))
                                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                                            Text(candidate.title, style = MaterialTheme.typography.titleMedium)
                                            Text("内置示意 · 同类场景灵感", style = MaterialTheme.typography.labelMedium)
                                            Text("来源：应用练习模板\n用途：本机练习，无外部图片", style = MaterialTheme.typography.bodySmall)
                                            TextButton(onClick = { template = candidate.templateIndex; selectedTitle = candidate.title; route = "review" }) { Text("选择并确认轮廓") }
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
