package com.portraitcoach.app

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.view.PreviewView
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.util.concurrent.Executor

/** Invoked and completed on the main executor; ML Kit runs inference asynchronously. */
class PoseAnalyzer(private val preview: PreviewView, private val executor: Executor,
                   private val result: (PoseObservation) -> Unit) : ImageAnalysis.Analyzer {
    private val detector = PoseDetection.getClient(PoseDetectorOptions.Builder()
        .setDetectorMode(PoseDetectorOptions.STREAM_MODE).build())
    private var closed = false
    private var busy = false
    private var lastStart = -100L

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class,
        androidx.camera.view.TransformExperimental::class)
    override fun analyze(frame: ImageProxy) {
        val timestamp = SystemClock.elapsedRealtime()
        if (closed || busy || timestamp - lastStart < 100) { frame.close(); return }
        val image = frame.image
        val target = preview.outputTransform
        if (image == null || target == null || preview.width == 0 || preview.height == 0) {
            frame.close(); return
        }
        busy = true
        lastStart = timestamp
        try {
            val width = preview.width.toFloat()
            val height = preview.height.toFloat()
            val source = ImageProxyTransformFactory().apply {
                isUsingCropRect = false
                isUsingRotationDegrees = false
            }.getOutputTransform(frame)
            val transform = CoordinateTransform(source, target)
            detector.process(InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees))
                .addOnSuccessListener(executor) { pose ->
                    if (!closed) {
                        try {
                            val required = listOf(PoseLandmark.NOSE, PoseLandmark.LEFT_SHOULDER,
                                PoseLandmark.RIGHT_SHOULDER, PoseLandmark.LEFT_HIP, PoseLandmark.RIGHT_HIP,
                                PoseLandmark.LEFT_ANKLE, PoseLandmark.RIGHT_ANKLE)
                                .mapNotNull { pose.getPoseLandmark(it) }
                            if (required.size != 7) {
                                result(PoseObservation(timestamp, null, 0f))
                            } else {
                                val points = required.map { landmark ->
                                    val raw = uprightToBuffer(landmark.position.x, landmark.position.y,
                                        frame.width, frame.height, frame.imageInfo.rotationDegrees)
                                    val coordinates = floatArrayOf(raw.x, raw.y)
                                    transform.mapPoints(coordinates)
                                    GuidePoint(coordinates[0] / width, coordinates[1] / height)
                                }
                                // Full-body estimate from visible nose/ankles, with modest head/foot padding.
                                val top = points.minOf { it.y }
                                val bottom = points.maxOf { it.y }
                                val padding = (bottom - top) * .07f
                                val box = SubjectBox(points.minOf { it.x }, top - padding,
                                    points.maxOf { it.x }, bottom + padding * .4f)
                                val confidence = required.minOf { it.inFrameLikelihood }
                                val ids = mapOf(
                                    Joint.NOSE to PoseLandmark.NOSE,
                                    Joint.LEFT_EYE to PoseLandmark.LEFT_EYE, Joint.RIGHT_EYE to PoseLandmark.RIGHT_EYE,
                                    Joint.LEFT_EAR to PoseLandmark.LEFT_EAR, Joint.RIGHT_EAR to PoseLandmark.RIGHT_EAR,
                                    Joint.LEFT_SHOULDER to PoseLandmark.LEFT_SHOULDER, Joint.RIGHT_SHOULDER to PoseLandmark.RIGHT_SHOULDER,
                                    Joint.LEFT_ELBOW to PoseLandmark.LEFT_ELBOW, Joint.RIGHT_ELBOW to PoseLandmark.RIGHT_ELBOW,
                                    Joint.LEFT_WRIST to PoseLandmark.LEFT_WRIST, Joint.RIGHT_WRIST to PoseLandmark.RIGHT_WRIST,
                                    Joint.LEFT_HIP to PoseLandmark.LEFT_HIP, Joint.RIGHT_HIP to PoseLandmark.RIGHT_HIP,
                                    Joint.LEFT_KNEE to PoseLandmark.LEFT_KNEE, Joint.RIGHT_KNEE to PoseLandmark.RIGHT_KNEE,
                                    Joint.LEFT_ANKLE to PoseLandmark.LEFT_ANKLE, Joint.RIGHT_ANKLE to PoseLandmark.RIGHT_ANKLE)
                                val joints = ids.mapNotNull { (joint, id) ->
                                    val landmark = pose.getPoseLandmark(id) ?: return@mapNotNull null
                                    if (!landmark.inFrameLikelihood.isFinite() || landmark.inFrameLikelihood < .6f) return@mapNotNull null
                                    val raw = uprightToBuffer(landmark.position.x, landmark.position.y,
                                        frame.width, frame.height, frame.imageInfo.rotationDegrees)
                                    val coordinates = floatArrayOf(raw.x, raw.y)
                                    transform.mapPoints(coordinates)
                                    val point = GuidePoint(coordinates[0] / width, coordinates[1] / height)
                                    if (point.x !in 0f..1f || point.y !in 0f..1f) null else joint to point
                                }.toMap()
                                result(PoseObservation(timestamp, box, confidence,
                                    if (confidence >= .6f) points else emptyList(), shape = PoseShape(joints)))
                            }
                        } catch (_: Exception) {
                            result(PoseObservation(timestamp, null, 0f, error = true))
                        }
                    }
                }
                .addOnFailureListener(executor) {
                    if (!closed) result(PoseObservation(timestamp, null, 0f, error = true))
                }
                .addOnCompleteListener(executor) {
                    frame.close()
                    busy = false
                    if (closed) detector.close()
                }
        } catch (_: Exception) {
            frame.close()
            busy = false
            if (!closed) result(PoseObservation(timestamp, null, 0f, error = true))
        }
    }

    fun close() {
        closed = true
        if (!busy) detector.close()
    }
}
