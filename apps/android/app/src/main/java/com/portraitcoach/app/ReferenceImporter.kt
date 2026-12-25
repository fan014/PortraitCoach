package com.portraitcoach.app

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions

class ReferenceImporter(private val context: Context) {
    private companion object {
        // Draft autosave and cancel can both touch the pending file from IO threads.
        val pendingLock = Any()
    }
    private val file get() = AtomicFile(File(context.filesDir, "reference-pose.json"))
    private val pendingFile get() = AtomicFile(File(context.filesDir, "reference-pending.json"))
    suspend fun analyze(
        uri: Uri,
        attribution: ReferenceAttribution = ReferenceAttribution.localImport(),
        manual: suspend (android.graphics.Bitmap) -> PoseShape,
    ): ImportedReference = checkNotNull(analyzeImage(uri, attribution, manual))

    internal suspend fun screen(uri: Uri, attribution: ReferenceAttribution): ImportedReference? =
        analyzeImage(uri, attribution, null)

    private suspend fun analyzeImage(
        uri: Uri,
        attribution: ReferenceAttribution,
        manual: (suspend (android.graphics.Bitmap) -> PoseShape)?,
    ): ImportedReference? = withContext(Dispatchers.IO) {
        if (attribution.origin == ReferenceOrigin.LOCAL_IMPORT) {
            loadSketchReference(context, uri)?.let { return@withContext it }
        }
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            require(info.size.width.toLong() * info.size.height <= 80_000_000) { "图片过大，请先缩小后再导入" }
            val scale = minOf(1f, 1280f / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val detector = PoseDetection.getClient(PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build())
        try {
            val pose = try {
                Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)))
            } catch (_: java.util.concurrent.ExecutionException) { null }
            val ids = mapOf(Joint.NOSE to PoseLandmark.NOSE,
                Joint.LEFT_SHOULDER to PoseLandmark.LEFT_SHOULDER, Joint.RIGHT_SHOULDER to PoseLandmark.RIGHT_SHOULDER,
                Joint.LEFT_ELBOW to PoseLandmark.LEFT_ELBOW, Joint.RIGHT_ELBOW to PoseLandmark.RIGHT_ELBOW,
                Joint.LEFT_WRIST to PoseLandmark.LEFT_WRIST, Joint.RIGHT_WRIST to PoseLandmark.RIGHT_WRIST,
                Joint.LEFT_HIP to PoseLandmark.LEFT_HIP, Joint.RIGHT_HIP to PoseLandmark.RIGHT_HIP,
                Joint.LEFT_KNEE to PoseLandmark.LEFT_KNEE, Joint.RIGHT_KNEE to PoseLandmark.RIGHT_KNEE,
                Joint.LEFT_ANKLE to PoseLandmark.LEFT_ANKLE, Joint.RIGHT_ANKLE to PoseLandmark.RIGHT_ANKLE)
            val points = ids.mapNotNull { (joint, id) ->
                val landmark = pose?.getPoseLandmark(id) ?: return@mapNotNull null
                if (landmark.inFrameLikelihood < .6f || !landmark.inFrameLikelihood.isFinite()) return@mapNotNull null
                val p = GuidePoint(landmark.position.x / bitmap.width, landmark.position.y / bitmap.height)
                if (p.x !in 0f..1f || p.y !in 0f..1f) return@mapNotNull null
                joint to p
            }.toMap()
            val aspect = bitmap.width.toFloat() / bitmap.height
            val automatic = try {
                ImportedReference(PoseShape(points), aspect, attribution = attribution)
                    .takeIf { it.template.height >= .2f }
            } catch (_: IllegalArgumentException) { null }
            val reference = automatic ?: run {
                if (manual == null) return@withContext null
                val shape = withContext(Dispatchers.Main) { manual(bitmap) }
                ImportedReference(shape, aspect, attribution = attribution)
            }
            val strokes = sketchStrokes(bitmap)
            if (strokes.isNotEmpty()) return@withContext reference.copy(personLines = strokes)
            val segmenter = Segmentation.getClient(SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).enableRawSizeMask().build())
            try {
                val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(bitmap, 0)))
                val buffer = mask.buffer
                buffer.rewind()
                val confidence = FloatArray(mask.width * mask.height) { buffer.float }
                val gray = FloatArray(confidence.size) { i ->
                    val x = ((i % mask.width + .5f) * bitmap.width / mask.width).toInt().coerceIn(0, bitmap.width-1)
                    val y = ((i / mask.width + .5f) * bitmap.height / mask.height).toInt().coerceIn(0, bitmap.height-1)
                    val pixel = bitmap.getPixel(x,y)
                    (((pixel shr 16) and 255)*.299f + ((pixel shr 8) and 255)*.587f + (pixel and 255)*.114f)/255f
                }
                val anchors = listOf(Joint.LEFT_SHOULDER, Joint.RIGHT_SHOULDER, Joint.LEFT_HIP, Joint.RIGHT_HIP).mapNotNull { reference.shape.joints[it] }
                reference.copy(personLines = PersonTracing.extractPeople(
                    mask.width, mask.height, confidence, gray, anchors, maxPeople = 6,
                ).filter { !it.detail })
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (_: Exception) { reference } // Review explicitly labels approximate fallback.
            finally { segmenter.close() }
        } finally {
            detector.close()
            // The manual editor may still be drawing its bitmap when dismissed.
            if (manual == null) bitmap.recycle()
        }
    }
    suspend fun save(reference: ImportedReference) = withContext(Dispatchers.IO) {
        writeJson(file, ReferenceJson.encode(reference).toString())
    }

    private fun writeJson(atomic: AtomicFile, data: String) {
        val stream = atomic.startWrite()
        try { stream.write(data.toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
        catch (error: Exception) { atomic.failWrite(stream); throw error }
    }

    suspend fun load(): ImportedReference? = withContext(Dispatchers.IO) {
        try { ReferenceJson.decode(JSONObject(String(file.readFully(), Charsets.UTF_8))) }
        catch (_: Exception) { null }
    }

    /**
     * Copies a small local preview into app-private storage while the picker grant is live.
     * The original photo URI stops being readable after a cold start, while the pose snapshot
     * and unsaved manual draft must still be reviewable and applicable.
     */
    suspend fun savePending(uri: Uri, reference: ImportedReference): String = withContext(Dispatchers.IO) {
        val temp = File(context.filesDir, "reference-pending-preview.tmp")
        val preview = File(context.filesDir, "reference-pending-preview.jpg")
        try {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                require(info.size.width.toLong() * info.size.height <= 80_000_000) { "图片过大，请先缩小后再导入" }
                val scale = minOf(1f, 1280f / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                temp.outputStream().use { output ->
                    require(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, output)) {
                        "无法保存本机预览"
                    }
                }
            } finally { bitmap.recycle() }
            if (preview.exists()) require(preview.delete()) { "无法更新本机待确认样图" }
            require(temp.renameTo(preview)) { "无法保存本机待确认样图" }
            val stored = Uri.fromFile(preview).toString()
            synchronized(pendingLock) {
                writeJson(pendingFile, PendingReferenceJson.encode(stored, reference))
            }
            stored
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    suspend fun saveDraft(draft: ReferenceDraft, uri: String, reference: ImportedReference) = withContext(Dispatchers.IO) {
        synchronized(pendingLock) {
            val current = PendingReviewSession.current
            if (current == null || current.uri != uri || current.reference !== reference || current.draft != draft) return@withContext
            writeJson(pendingFile, PendingReferenceJson.encode(uri, reference, draft))
        }
    }

    suspend fun loadPending(): PendingReferenceReview? = withContext(Dispatchers.IO) {
        try {
            PendingReferenceJson.decode(String(pendingFile.readFully(), Charsets.UTF_8))
                .also { Log.i("PortraitCoach", "restored pending review snapshot") }
        } catch (error: Exception) {
            Log.w("PortraitCoach", "pending review snapshot could not be restored", error)
            null
        }
    }

    suspend fun clearPending() = withContext(Dispatchers.IO) {
        synchronized(pendingLock) {
            pendingFile.delete()
            File(context.filesDir, "reference-pending-preview.jpg").delete()
            File(context.filesDir, "reference-pending-preview.tmp").delete()
        }
    }
}
