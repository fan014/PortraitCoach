package com.portraitcoach.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Owned by one pending review, independent of the editor composition. Never holds consent. */
internal class SketchJob<T : Any>(private val scope: CoroutineScope) {
    private var task: Job? = null
    var result by mutableStateOf<T?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var saved by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun generate(request: suspend () -> T, save: suspend (T) -> Unit) {
        if (busy || (result != null && !saved)) return
        busy = true
        error = null
        task = scope.launch {
            try {
                val next = request()
                result = next
                saved = false
                persist(next, save)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalArgumentException) {
                error = failure.message ?: "AI 返回结果无法使用"
            } catch (_: Exception) {
                error = "AI 请求失败或超时，未自动重试。"
            } finally { busy = false }
        }
    }

    fun retrySave(save: suspend (T) -> Unit) {
        val current = result ?: return
        if (busy || saved) return
        busy = true
        error = null
        task = scope.launch {
            try { persist(current, save) } finally { busy = false }
        }
    }

    private suspend fun persist(value: T, save: suspend (T) -> Unit) {
        try {
            save(value)
            saved = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "手绘已生成，但未存入相册。请检查存储空间后重试保存，无需重新生成。"
        }
    }

    fun reset() {
        task?.cancel()
        task = null
        result = null
        error = null
        busy = false
        saved = false
    }
}
