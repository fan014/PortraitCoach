package com.portraitcoach.app

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.AtomicFile
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions

class ReferenceImporter(private val context: Context) {
    private val file get() = AtomicFile(File(context.filesDir, "reference-pose.json"))
    suspend fun analyze(uri: Uri, attribution: ReferenceAttribution = ReferenceAttribution.localImport()): ImportedReference = withContext(Dispatchers.IO) {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            require(info.size.width.toLong() * info.size.height <= 80_000_000) { "图片过大，请先缩小后再导入" }
            val scale = minOf(1f, 1280f / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val detector = PoseDetection.getClient(PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build())
        try {
            val pose = Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)))
            val ids = mapOf(Joint.NOSE to PoseLandmark.NOSE,
                Joint.LEFT_SHOULDER to PoseLandmark.LEFT_SHOULDER, Joint.RIGHT_SHOULDER to PoseLandmark.RIGHT_SHOULDER,
                Joint.LEFT_ELBOW to PoseLandmark.LEFT_ELBOW, Joint.RIGHT_ELBOW to PoseLandmark.RIGHT_ELBOW,
                Joint.LEFT_WRIST to PoseLandmark.LEFT_WRIST, Joint.RIGHT_WRIST to PoseLandmark.RIGHT_WRIST,
                Joint.LEFT_HIP to PoseLandmark.LEFT_HIP, Joint.RIGHT_HIP to PoseLandmark.RIGHT_HIP,
                Joint.LEFT_KNEE to PoseLandmark.LEFT_KNEE, Joint.RIGHT_KNEE to PoseLandmark.RIGHT_KNEE,
                Joint.LEFT_ANKLE to PoseLandmark.LEFT_ANKLE, Joint.RIGHT_ANKLE to PoseLandmark.RIGHT_ANKLE)
            val points = ids.mapNotNull { (joint, id) ->
                val landmark = pose.getPoseLandmark(id) ?: return@mapNotNull null
                if (landmark.inFrameLikelihood < .6f || !landmark.inFrameLikelihood.isFinite()) return@mapNotNull null
                val p = GuidePoint(landmark.position.x / bitmap.width, landmark.position.y / bitmap.height)
                if (p.x !in 0f..1f || p.y !in 0f..1f) return@mapNotNull null
                joint to p
            }.toMap()
            val reference = ImportedReference(PoseShape(points), bitmap.width.toFloat() / bitmap.height,
                attribution = attribution).also {
                require(it.template.height >= .2f) { "人物太小，请选择人物更清楚的样图" }
            }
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
                val anchors = listOf(Joint.LEFT_SHOULDER, Joint.RIGHT_SHOULDER, Joint.LEFT_HIP, Joint.RIGHT_HIP).mapNotNull { points[it] }
                reference.copy(personLines = PersonTracing.extractPeople(
                    mask.width, mask.height, confidence, gray, anchors, maxPeople = 6,
                ).filter { !it.detail })
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (_: Exception) { reference } // Review explicitly labels approximate fallback.
            finally { segmenter.close() }
        } finally { detector.close(); bitmap.recycle() }
    }
    suspend fun save(reference: ImportedReference) = withContext(Dispatchers.IO) {
        val joints = JSONObject()
        reference.shape.joints.forEach { (joint, point) ->
            joints.put(joint.name, JSONObject().put("x", point.x).put("y", point.y))
        }
        val scenery = JSONArray()
        reference.scenery.forEach { line ->
            val points = JSONArray()
            line.points.forEach { points.put(JSONObject().put("x", it.x).put("y", it.y)) }
            scenery.put(JSONObject().put("depth", line.depth.name).put("points", points))
        }
        val person = JSONArray()
        reference.personLines.forEach { line ->
            val points = JSONArray()
            line.points.forEach { points.put(JSONObject().put("x",it.x).put("y",it.y)) }
            person.put(JSONObject().put("closed",line.closed).put("detail",line.detail).put("points",points))
        }
        val attribution = JSONObject()
            .put("origin", reference.attribution.origin.name)
            .put("platform", reference.attribution.platform)
            .put("author", reference.attribution.author)
            .put("title", reference.attribution.title)
            .put("source_url", reference.attribution.sourceUrl)
        val data = JSONObject().put("version", 5).put("ai_generated",reference.aiGenerated).put("aspect", reference.aspectRatio)
            .put("joints", joints).put("scenery", scenery).put("person",person)
            .put("attribution", attribution).toString()
        val atomic = file
        val stream = atomic.startWrite()
        try { stream.write(data.toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
        catch (error: Exception) { atomic.failWrite(stream); throw error }
    }
    suspend fun load(): ImportedReference? = withContext(Dispatchers.IO) {
        try {
            val data = JSONObject(String(file.readFully(), Charsets.UTF_8))
            require(data.getInt("version") in 1..5)
            val points = data.getJSONObject("joints")
            val joints = points.keys().asSequence().associate { key ->
                val point = points.getJSONObject(key)
                Joint.valueOf(key) to GuidePoint(point.getDouble("x").toFloat(), point.getDouble("y").toFloat())
            }
            val lines = data.optJSONArray("scenery") ?: JSONArray()
            val scenery = (0 until lines.length()).map { index ->
                val line = lines.getJSONObject(index)
                val points = line.getJSONArray("points")
                SceneLine((0 until points.length()).map { i ->
                    val p = points.getJSONObject(i)
                    GuidePoint(p.getDouble("x").toFloat(), p.getDouble("y").toFloat())
                }, SceneDepth.valueOf(line.getString("depth")))
            }
            val person = data.optJSONArray("person") ?: JSONArray()
            val personLines = (0 until person.length()).map { index ->
                val line = person.getJSONObject(index)
                val coords = line.getJSONArray("points")
                PersonLine((0 until coords.length()).map { i ->
                    val p = coords.getJSONObject(i)
                    GuidePoint(p.getDouble("x").toFloat(),p.getDouble("y").toFloat())
                },line.getBoolean("closed"),line.getBoolean("detail"))
            }
            val aiGenerated=data.optBoolean("ai_generated")
            val attr = data.optJSONObject("attribution")
            val attribution = if (attr != null) {
                ReferenceAttribution(
                    origin = runCatching { ReferenceOrigin.valueOf(attr.optString("origin")) }.getOrDefault(ReferenceOrigin.LOCAL_IMPORT),
                    platform = attr.optString("platform").takeUnless { it.isBlank() || it == "null" },
                    author = attr.optString("author").takeUnless { it.isBlank() || it == "null" },
                    title = attr.optString("title").takeUnless { it.isBlank() || it == "null" },
                    sourceUrl = attr.optString("source_url").takeUnless { it.isBlank() || it == "null" },
                )
            } else ReferenceAttribution.localImport()
            ImportedReference(PoseShape(joints), data.getDouble("aspect").toFloat(), scenery,
                if(aiGenerated) personLines else personLines.filter { !it.detail },aiGenerated, attribution)
        } catch (_: Exception) { null }
    }
}
