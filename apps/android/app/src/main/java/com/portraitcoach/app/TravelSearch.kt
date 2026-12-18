package com.portraitcoach.app

import kotlinx.coroutines.delay

/** UI boundary for A/C. Demo entries are built-in compositions, never web search results. */
data class TravelSearchRequest(val itineraryText: String, val style: String)
data class TravelCandidate(val id: String, val title: String, val templateIndex: Int = 0,
    val remote: RemoteCandidate? = null)
data class TravelGroup(val id: String, val place: String, val items: List<TravelCandidate>)
enum class DemoScenario(val label: String) {
    RESULTS("正常结果"), EMPTY("无结果"), FAILURE("搜索失败"), PARTIAL("部分来源失败")
}
data class TravelSearchResult(val groups: List<TravelGroup>, val notice: String)
interface TravelSearchRepository {
    suspend fun search(request: TravelSearchRequest): TravelSearchResult
}

class DemoTravelSearchRepository(private val scenario: DemoScenario) : TravelSearchRepository {
    override suspend fun search(request: TravelSearchRequest): TravelSearchResult {
        require(request.itineraryText.isNotBlank() && request.itineraryText.length <= 4000)
        delay(700)
        if (scenario == DemoScenario.FAILURE) error("模拟搜索失败，行程已保留，请重试或直接拍摄。")
        if (scenario == DemoScenario.EMPTY) return TravelSearchResult(emptyList(), "模拟搜索完成，暂无匹配图片。可修改行程或导入自己的样图。")
        val stops = itineraryStops(request.itineraryText)
        return TravelSearchResult(stops.mapIndexed { index, stop ->
            TravelGroup("stop-$index", stop, listOf(
                TravelCandidate("stop-$index-center", "自然居中 · ${request.style}", 0),
                TravelCandidate("stop-$index-space", "侧身留白 · ${request.style}", 1),
                TravelCandidate("stop-$index-scene", "人与风景 · ${request.style}", 2)))
        }, if (scenario == DemoScenario.PARTIAL) "模拟部分来源超时，展示内置练习构图。" else "以下为内置练习构图，非真实景点图片或全网检索结果。")
    }
}

/** Demo only: preserve the user's own stop labels instead of inventing destinations. */
fun itineraryStops(text: String): List<String> = text.split(Regex("[\\n；;。]+"))
    .map(String::trim).filter(String::isNotBlank).take(14)

fun itineraryError(text: String): String? = when {
    text.isBlank() -> "请先填写目的地、景点或每天的旅行安排"
    text.length > 4000 -> "行程不能超过 4000 字"
    itineraryStops(text).isEmpty() -> "请填写实际的目的地或景点名称"
    else -> null
}
