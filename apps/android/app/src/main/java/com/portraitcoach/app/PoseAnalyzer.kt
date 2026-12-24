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
                            val coreLandmarks = listOf(PoseLandmark.NOSE, PoseLandmark.LEFT_SHOULDER,
                                PoseLandmark.RIGHT_SHOULDER, PoseLandmark.LEFT_HIP, PoseLandmark.RIGHT_HIP)
                                .mapNotNull { pose.getPoseLandmark(it) }
                            if (coreLandmarks.size != 5) {
                                result(PoseObservation(timestamp, null, 0f,
                                    deliveredAt = SystemClock.elapsedRealtime()))
                            } else {
                                fun toGuide(landmark: com.google.mlkit.vision.pose.PoseLandmark): GuidePoint {
                                    val raw = uprightToBuffer(landmark.position.x, landmark.position.y,
                                        frame.width, frame.height, frame.imageInfo.rotationDegrees)
                                    val coordinates = floatArrayOf(raw.x, raw.y)
                                    transform.mapPoints(coordinates)
                                    return GuidePoint(coordinates[0] / width, coordinates[1] / height)
                                }
                                val corePoints = coreLandmarks.map(::toGuide)
                                val ankleLandmarks = listOfNotNull(
                                    pose.getPoseLandmark(PoseLandmark.LEFT_ANKLE),
                                    pose.getPoseLandmark(PoseLandmark.RIGHT_ANKLE),
                                )
                                // Ankles are optional so half-body/seated references can still get
                                // action guidance. The composition box only extends to the feet
                                // when both ankles are actually visible.
                                val framingPoints = if (ankleLandmarks.size == 2)
                                    corePoints + ankleLandmarks.map(::toGuide) else corePoints
                                val top = framingPoints.minOf { it.y }
                                val bottom = framingPoints.maxOf { it.y }
                                val padding = (bottom - top) * .07f
                                val box = SubjectBox(framingPoints.minOf { it.x }, top - padding,
                                    framingPoints.maxOf { it.x }, bottom + padding * .4f)
                                val confidence = coreLandmarks.minOf { it.inFrameLikelihood }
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
                                    val point = toGuide(landmark)
                                    if (point.x !in 0f..1f || point.y !in 0f..1f) null else joint to point
                                }.toMap()
                                result(PoseObservation(timestamp, box, confidence,
                                    if (confidence >= .6f) corePoints else emptyList(), shape = PoseShape(joints),
                                    deliveredAt = SystemClock.elapsedRealtime()))
                            }
                        } catch (_: Exception) {
                            result(PoseObservation(timestamp, null, 0f, error = true,
                                deliveredAt = SystemClock.elapsedRealtime()))
                        }
                    }
                }
                .addOnFailureListener(executor) {
                    if (!closed) result(PoseObservation(timestamp, null, 0f, error = true,
                        deliveredAt = SystemClock.elapsedRealtime()))
                }
                .addOnCompleteListener(executor) {
                    frame.close()
                    busy = false
                    if (closed) detector.close()
                }
        } catch (_: Exception) {
            frame.close()
            busy = false
            if (!closed) result(PoseObservation(timestamp, null, 0f, error = true,
                deliveredAt = SystemClock.elapsedRealtime()))
        }
    }

    fun close() {
        closed = true
        if (!busy) detector.close()
    }
}
