package com.portraitcoach.app

/** Keep the original location, vary the pose, and never count a renewed preview ticket as new. */
internal class InspirationBatches(val keyword: String, val style: String) {
    private val queries = ((if (style == "自然" || style.isBlank()) listOf("", "人像 全身", style)
        else listOf(style, "", "人像 全身")) + listOf("坐姿", "街拍 走路", "半身 回头", "侧身 人像", "背影", "倚靠", "旅行写真"))
        .map { suffix ->
            val tail = if (suffix.isBlank()) "" else " $suffix"
            keyword.take(60 - tail.length).trimEnd() + tail
        }.distinct()
    private val portraitWords = Regex("人像|写真|姿势|全身|半身|侧身|坐姿|站姿|背影|人物|约拍|旅拍|穿搭|汉服|旗袍|少女|女生|男生")
    private fun rank(item: SocialInspirationItem): Int {
        val portrait = portraitWords.containsMatchIn(item.title)
        val vertical = (item.width ?: 0) > 0 && (item.height ?: 0) > (item.width ?: 0)
        return (if (portrait) 2 else 0) + (if (vertical) 1 else 0)
    }
    private var index = 0
    private val ids = mutableSetOf<String>()
    private val sources = mutableSetOf<String>()
    private val previews = mutableSetOf<String>()
    private val remaining = mutableListOf<SocialInspirationItem>()
    val hasMore get() = remaining.isNotEmpty() || index < queries.size

    suspend fun next(search: suspend (String) -> SocialInspirationResult): SocialInspirationResult {
        val notices = mutableListOf<String>()
        var calls = 0
        while (remaining.count { it.previewUrl != null } < 6 && index < queries.size && calls < 2) {
            val query = queries[index]
            val response = try {
                search(query)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (remaining.isEmpty()) throw failure
                notices += "部分扩展搜索失败，已保留可用结果"
                break
            }
            calls++
            index++
            notices += response.notices
            for (item in response.items.sortedBy { it.previewUrl == null }) {
                if (item.id in ids || item.sourceUrl in sources || item.previewUrl in previews) continue
                ids += item.id
                sources += item.sourceUrl
                item.previewUrl?.let { previews += it }
                remaining += item
            }
            if (response.notices.any { "限流" in it || "超时" in it }) break
        }
        val batch = mutableListOf<SocialInspirationItem>()
        for (preview in listOf(true, false)) {
            val groups = SocialPlatform.entries.map { platform ->
                remaining.filter { it.platform == platform && (it.previewUrl != null) == preview }.sortedByDescending(::rank)
            }
            for (i in 0 until groups.maxOf { it.size }) {
                groups.forEach { group -> if (batch.size < 12) group.getOrNull(i)?.let { batch += it } }
            }
        }
        remaining.removeAll(batch.toSet())
        return SocialInspirationResult(batch, notices.distinct())
    }
}
