package com.portraitcoach.app

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Both inspiration entry points must hand off a complete review, never a raw download. */
internal suspend fun preparePrivateReview(
    download: suspend () -> File,
    analyze: suspend (File) -> ImportedReference,
    save: suspend (File, ImportedReference) -> String,
    onReady: () -> Unit,
) {
    val file = download()
    try {
        val reference = analyze(file)
        currentCoroutineContext().ensureActive()
        val previewUri = save(file, reference)
        currentCoroutineContext().ensureActive()
        PendingReviewSession.put(previewUri, reference)
        onReady()
    } finally {
        file.delete()
    }
}
