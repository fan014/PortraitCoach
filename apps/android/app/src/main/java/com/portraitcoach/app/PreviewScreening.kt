package com.portraitcoach.app

import android.content.Context
import android.net.Uri
import android.util.LruCache
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class CheckedPreview(val bytes: ByteArray, val reference: ImportedReference?) {
    suspend fun temporaryFile(context: Context): File = withContext(Dispatchers.IO) {
        val file = File.createTempFile("reference-", ".image", context.cacheDir)
        try {
            file.writeBytes(bytes)
            file
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }
}

/** Session-only cache. No draft, album entry or upload permission is created by screening. */
internal class PreviewScreening(private val context: Context) {
    private val importer = ReferenceImporter(context)
    private val inference = Mutex()
    private val cache = object : LruCache<SocialInspirationItem, CheckedPreview>(12 * 1024 * 1024) {
        override fun sizeOf(key: SocialInspirationItem, value: CheckedPreview) =
            value.bytes.size + 32768 + (value.reference?.personLines?.sumOf { it.points.size } ?: 0) * 32
    }

    fun cached(item: SocialInspirationItem): CheckedPreview? = cache.get(item)
    fun clear() = cache.evictAll()

    suspend fun check(item: SocialInspirationItem): OutlineStatus = withContext(Dispatchers.IO) {
        // Own the temporary file through cancellation, including a download finishing
        // between the IO dispatcher and its caller.
        val file = downloadReference(context, checkNotNull(item.previewUrl))
        try {
            val reference = inference.withLock {
                currentCoroutineContext().ensureActive()
                importer.screen(Uri.fromFile(file), item.referenceAttribution())
            }
            val status = outlineStatus(reference)
            if (file.length() <= 2_000_000) {
                val bytes = file.readBytes()
                currentCoroutineContext().ensureActive()
                cache.put(item, CheckedPreview(bytes, reference?.takeIf { status == OutlineStatus.READY }))
            }
            status
        } finally {
            file.delete()
        }
    }
}
