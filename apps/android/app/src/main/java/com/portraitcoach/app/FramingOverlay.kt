package com.portraitcoach.app

import android.graphics.Matrix
import android.graphics.Path as NativePath
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.hypot

/** Union of torso, rounded limbs and head: stroke the exterior, never the centerline. */
private fun personContour(shape: PoseShape, width: Float, height: Float): Pair<NativePath, NativePath> {
    fun point(j: Joint) = shape.joints[j]?.let { Offset(it.x * width, it.y * height) }
    val outline = NativePath()
    val faceInterior = NativePath()
    fun add(part: NativePath) { outline.op(part, NativePath.Op.UNION) }
    val ls = point(Joint.LEFT_SHOULDER)
    val rs = point(Joint.RIGHT_SHOULDER)
    val lh = point(Joint.LEFT_HIP)
    val rh = point(Joint.RIGHT_HIP)
    val shoulderWidth = if (ls != null && rs != null) hypot(ls.x - rs.x, ls.y - rs.y) else width * .15f
    val radius = (shoulderWidth * .14f).coerceIn(width * .012f, width * .04f)
    fun capsule(a: Offset, b: Offset, r: Float) {
        val length = hypot(b.x - a.x, b.y - a.y)
        if (length < 1f) return
        val part = NativePath().apply {
            addRoundRect(RectF(-r, -r, length + r, r), r, r, NativePath.Direction.CW)
            transform(Matrix().apply {
                setRotate(Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat())
                postTranslate(a.x, a.y)
            })
        }
        add(part)
    }
    if (ls != null && rs != null && lh != null && rh != null) {
        add(NativePath().apply {
            moveTo(ls.x, ls.y); lineTo(rs.x, rs.y); lineTo(rh.x, rh.y); lineTo(lh.x, lh.y); close()
        })
    }
    limbChains.forEachIndexed { index, chain ->
        chain.zipWithNext().forEach { (start, end) ->
            val a = point(start)
            val b = point(end)
            if (a != null && b != null) capsule(a, b, radius * if (index >= 2) 1.35f else 1f)
        }
    }
    val nose = point(Joint.NOSE)
    if (nose != null) {
        val rx = (shoulderWidth * .29f).coerceIn(width * .025f, width * .12f)
        val ry = rx * 1.3f
        val cy = nose.y - ry * .15f
        if (ls != null && rs != null) capsule(Offset(nose.x, cy + ry * .7f),
            Offset((ls.x + rs.x) / 2, (ls.y + rs.y) / 2), radius * .9f)
        add(NativePath().apply { addOval(RectF(nose.x - rx, cy - ry, nose.x + rx, cy + ry), NativePath.Direction.CW) })
        faceInterior.addOval(RectF(nose.x - rx * .86f, cy - ry * .86f,
            nose.x + rx * .86f, cy + ry * .86f), NativePath.Direction.CW)
    }
    return outline to faceInterior
}

@Composable
fun FramingOverlay(modifier: Modifier, guide: PracticeGuide, observation: PoseObservation?,
                   now: Long, automatic: Boolean, aligned: Boolean, focus: Offset?,
                   displayPose: DisplayPose? = null, appearance: OutlineAppearance = OutlineAppearance()) {
    Canvas(modifier) {
        val actual = if (automatic) displayPose?.shape else null
        val detected = actual?.let { personContour(it, size.width, size.height) }
        val effect = when(appearance.style) {
            OutlineStyle.DASHED -> PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),4.dp.toPx()))
            OutlineStyle.DOTTED -> PathEffect.dashPathEffect(floatArrayOf(.1.dp.toPx(),3.5.dp.toPx()))
            OutlineStyle.SOLID -> null
        }
        fun ink(path: Path, detail: Boolean = false) {
            if(detail && !appearance.details) return
            val alpha=appearance.opacity * if(detail) .7f else 1f
            val width=appearance.width.dp.toPx() * if(detail) .7f else 1f
            val stroke=Stroke(width,cap=StrokeCap.Round,join=StrokeJoin.Round,pathEffect=if(detail) null else effect)
            // Narrow counter-colour halo stays readable over both light and dark clothing.
            drawPath(path,(if(appearance.white) Color.Black else Color.White).copy(alpha=alpha*.45f),
                style=Stroke(width+.8.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round,pathEffect=if(detail) null else effect))
            drawPath(path,(if(appearance.white) Color.White else Color.Black).copy(alpha=alpha),style=stroke)
        }
        fun linePath(points: List<GuidePoint>, closed: Boolean=false): Path = Path().apply {
            points.forEachIndexed { i, original ->
                val p=if(guide.mirrored) original.mirrored() else original
                if(i==0) moveTo(p.x*size.width,p.y*size.height) else lineTo(p.x*size.width,p.y*size.height)
            }
            if(closed) close()
        }
        guide.reference?.let { reference ->
            val targetParts = personContour(referenceShape(guide), size.width, size.height)
            val target = targetParts.first.asComposePath()
            reference.scenery.forEach { line ->
                val path = Path()
                line.points.forEachIndexed { i, original ->
                    val p = if (guide.mirrored) original.mirrored() else original
                    if (i == 0) path.moveTo(p.x*size.width,p.y*size.height)
                    else path.lineTo(p.x*size.width,p.y*size.height)
                }
                fun sceneryOutline() {
                    if(line.depth==SceneDepth.BODY_DETAIL) ink(path,true) else {
                        drawPath(path,Color(0xFF17201C).copy(alpha=appearance.opacity),style=Stroke(3.dp.toPx()))
                        drawPath(path,(if(line.depth == SceneDepth.FOREGROUND) Color(0xFFFFDDA6) else Color(0xFFBAD9EF)).copy(alpha=appearance.opacity),style=Stroke(1.5.dp.toPx()))
                    }
                }
                clipPath(targetParts.second.asComposePath(),ClipOp.Difference) {
                    if (detected != null) clipPath(detected.second.asComposePath(),ClipOp.Difference) { sceneryOutline() }
                    else sceneryOutline()
                }
            }
            fun targetOutline() {
                val traced=reference.personLines
                if(traced.any { !it.detail }) {
                    traced.forEach { line ->
                        val path=linePath(line.points,line.closed)
                        if(line.detail) clipPath(targetParts.second.asComposePath(),ClipOp.Difference) { ink(path,true) }
                        else ink(path)
                    }
                } else clipPath(targetParts.second.asComposePath(), ClipOp.Difference) {
                    ink(target)
                }
            }
            // Keep the real face clear even when the reference pose is elsewhere in the frame.
            if (detected != null) clipPath(detected.second.asComposePath(), ClipOp.Difference) { targetOutline() }
            else targetOutline()
        }
        // A second skeleton-generated body would obscure the accurate imported silhouette.
        if (guide.reference == null) detected?.let { (outline, face) ->
            clipPath(face.asComposePath(), ClipOp.Difference) {
                drawPath(outline.asComposePath(), (if (aligned && observation?.visibleBounds(now) != null) Color(0xFFBDEBD5) else Color(0xFFFFD180)).copy(alpha = (displayPose?.opacity ?: 1f)*appearance.opacity),
                    style = Stroke(appearance.width.dp.toPx(),pathEffect=effect))
            }
        }
        focus?.let {
            val radius = 24.dp.toPx()
            drawRect(Color.White, Offset(it.x - radius, it.y - radius), Size(radius * 2, radius * 2),
                style = Stroke(1.dp.toPx()))
        }
    }
}

fun PoseObservation.visibleBounds(now: Long): SubjectBox? {
    val bounds = box ?: return null
    if (error || !bounds.valid || !confidence.isFinite() || confidence < .6f || now - deliveredAt !in 0..500) return null
    // Add side breathing room, keeping the display padding separate from guidance geometry.
    val margin = (bounds.right - bounds.left) * .12f
    return bounds.copy(left = bounds.left - margin, right = bounds.right + margin)
}
