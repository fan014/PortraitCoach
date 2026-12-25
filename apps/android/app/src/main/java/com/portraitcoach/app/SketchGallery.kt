package com.portraitcoach.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.provider.MediaStore
import java.util.UUID
import java.io.File
import java.security.MessageDigest
import java.security.DigestOutputStream
import android.util.AtomicFile
import android.net.Uri
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Publish only a complete PNG. The existing PhotoLibrary indexes this folder. */
internal suspend fun saveSketch(context: Context, sketch: Bitmap, reference: ImportedReference) = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "PortraitCoach_AI_${UUID.randomUUID()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PortraitCoach")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        checkNotNull(resolver.openOutputStream(uri)).use { stream ->
            val output = DigestOutputStream(stream, digest)
            check(sketch.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.flush()
        }
        val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        check(resolver.update(uri, ready, null, null) == 1)
        // Gallery publication is independent of this optional private offline index.
        runCatching {
            val file = sketchIndex(context, digest.digest())
            val atomic = AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(ReferenceJson.encode(reference).toString().toByteArray())
                atomic.finishWrite(stream)
            } catch (error: Exception) {
                atomic.failWrite(stream)
                throw error
            }
            file.parentFile?.listFiles()?.filter { it.extension == "json" }
                ?.sortedByDescending { it.lastModified() }?.drop(100)?.forEach { it.delete() }
        }
    } catch (failure: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw failure
    }
}

// Match content, not gallery filenames or transient picker URIs. No upload permissions are stored.
private fun sketchIndex(context: Context, digest: ByteArray): File {
    val key = digest.joinToString("") { "%02x".format(it) }
    return File(context.noBackupFilesDir, "sketch-poses/$key.json")
}

internal fun loadSketchReference(context: Context, uri: Uri): ImportedReference? {
    if (!File(context.noBackupFilesDir, "sketch-poses").isDirectory) return null
    return runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            if (input.read() != 0x89) return null
            digest.update(0x89.toByte())
            val buffer = ByteArray(16384)
            var total = 1
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                total += n
                if (total > 8_000_000) return null
                digest.update(buffer, 0, n)
            }
        } ?: return null
        val file = sketchIndex(context, digest.digest())
        if (!file.isFile) return null
        ReferenceJson.decode(JSONObject(file.readText())).takeIf { it.aiGenerated && it.personLines.isNotEmpty() }
    }.getOrNull()
}
