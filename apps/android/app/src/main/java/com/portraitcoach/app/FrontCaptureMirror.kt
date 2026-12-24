package com.portraitcoach.app

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import java.io.File

/**
 * CameraX mirrors the front preview, not the JPEG returned by ImageCapture.
 * Decode the temporary capture upright, flip the pixels once, then publish it
 * to the gallery. No temporary file is retained after the operation.
 */
object FrontCaptureMirror {
    private const val MAX_PIXELS = 30_000_000L

    fun writeMirroredJpeg(resolver: ContentResolver, source: File): Uri {
        var decoded: Bitmap? = null
        var flipped: Bitmap? = null
        try {
            decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                require(info.size.width > 0 && info.size.height > 0)
                require(info.size.width.toLong() * info.size.height <= MAX_PIXELS) {
                    "照片像素过大，无法安全镜像"
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            flipped = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height,
                Matrix().apply { setScale(-1f, 1f) }, true)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "PortraitCoach_${java.util.UUID.randomUUID()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PortraitCoach")
                put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建相册文件")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    check(flipped.compress(Bitmap.CompressFormat.JPEG, 95, output)) { "照片编码失败" }
                } ?: error("无法写入相册文件")
            } catch (error: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw error
            }
            return uri
        } finally {
            if (flipped != null && flipped !== decoded) flipped.recycle()
            decoded?.recycle()
        }
    }
}
