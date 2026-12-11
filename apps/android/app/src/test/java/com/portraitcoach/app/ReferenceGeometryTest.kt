package com.portraitcoach.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 几何不变量：只验证可以在 JVM 上判定的规则，不代替真机画面对齐。
 * 覆盖裁剪重映射、等比适配、镜像一次性与线段裁剪边界（对应 docs/06 B1/B2）。
 */
class ReferenceGeometryTest {
    private val base = referenceShape(PracticeGuide())          // aspect 0.75 的通用站姿

    private fun reference() = ImportedReference(base, .75f)

    @Test fun fullFrameCropIsIdentity() {
        val cropped = reference().cropped(0f, 0f, 1f, 1f)
        base.joints.forEach { (joint, point) ->
            val other = cropped.shape.joints.getValue(joint)
            assertEquals(point.x, other.x, 1e-5f)
            assertEquals(point.y, other.y, 1e-5f)
        }
        assertEquals(.75f, cropped.aspectRatio, 1e-5f)
    }

    @Test fun cropRemapsCoordinatesAndUpdatesPixelAspect() {
        val cropped = reference().cropped(.2f, 0f, 1f, 1f)
        val shoulder = base.joints.getValue(Joint.LEFT_SHOULDER)
        val moved = cropped.shape.joints.getValue(Joint.LEFT_SHOULDER)
        assertEquals((shoulder.x - .2f) / .8f, moved.x, 1e-5f)
        assertEquals(shoulder.y, moved.y, 1e-5f)
        assertEquals(.75f * .8f, cropped.aspectRatio, 1e-5f)
    }

    @Test fun fitNeverStretchesThePoseHero() {
        val fitted = reference().fit(1.5f)
        fun width(shape: PoseShape) =
            shape.joints.getValue(Joint.LEFT_SHOULDER).x - shape.joints.getValue(Joint.RIGHT_SHOULDER).x
        fun height(shape: PoseShape) =
            shape.joints.getValue(Joint.LEFT_HIP).y - shape.joints.getValue(Joint.LEFT_SHOULDER).y
        // 像素宽高比乘以视图宽高比后应保持一致（不拉伸）。
        assertEquals(width(base) * .75f, width(fitted.shape) * 1.5f, 1e-5f)
        assertEquals(height(base), height(fitted.shape), 1e-5f)
    }

    @Test fun fittingToSquareViewportCompressesTheWiderAxisOnly() {
        val fitted = reference().fit(1f)
        fun dx(shape: PoseShape) =
            shape.joints.getValue(Joint.LEFT_SHOULDER).x - shape.joints.getValue(Joint.RIGHT_SHOULDER).x
        assertEquals(dx(base) * .75f, dx(fitted.shape), 1e-5f)
        assertEquals(base.joints.getValue(Joint.NOSE).y, fitted.shape.joints.getValue(Joint.NOSE).y, 1e-5f)
    }

    @Test fun mirrorIsInvolutiveAndSwapsSideSemantics() {
        val once = base.mirrored()
        val twice = once.mirrored()
        base.joints.forEach { (joint, point) ->
            val round = twice.joints.getValue(joint)
            assertEquals(point.x, round.x, 1e-5f)
            assertEquals(point.y, round.y, 1e-5f)
        }
        assertEquals(1f - base.joints.getValue(Joint.LEFT_WRIST).x, once.joints.getValue(Joint.RIGHT_WRIST).x, 1e-5f)
    }

    @Test fun lineCrossingTheCropEdgeIsClippedInsteadOfDropped() {
        val crossing = PersonLine(listOf(GuidePoint(.2f, .5f), GuidePoint(.8f, .5f)))
        val result = crossing.cropped(.5f, 0f, 1f, 1f)
        assertEquals(1, result.size)
        assertEquals(0f, result.single().points.first().x, 1e-5f)
        assertEquals(.6f, result.single().points.last().x, 1e-5f)
        assertTrue(result.single().points.all { it.x in 0f..1f })
    }

    @Test fun lineFullyOutsideTheCropDisappears() {
        val outside = PersonLine(listOf(GuidePoint(.05f, .5f), GuidePoint(.2f, .5f)))
        assertTrue(outside.cropped(.5f, 0f, 1f, 1f).isEmpty())
    }

    @Test fun sceneryTouchingTheCropIsDroppedNotClipped() {
        val scenery = listOf(
            SceneLine(listOf(GuidePoint(.1f, .5f), GuidePoint(.9f, .5f)), SceneDepth.BACKGROUND),
            SceneLine(listOf(GuidePoint(.6f, .2f), GuidePoint(.9f, .2f)), SceneDepth.FOREGROUND),
        )
        // 裁剪边界取 0.35，保证鼻、双肩、双髋都留在画面内，否则会被 ImportedReference 的
        // 「头、双肩和腰部必须可见」校验拒绝——这本身也是一条需要保留的约束。
        val cropped = ImportedReference(base, .75f, scenery).cropped(.35f, 0f, 1f, 1f)
        assertEquals(1, cropped.scenery.size)
        assertEquals(SceneDepth.FOREGROUND, cropped.scenery.single().depth)
        assertEquals((.6f - .35f) / .65f, cropped.scenery.single().points.first().x, 1e-5f)
        assertFalse(cropped.scenery.single().points.any { it.x < 0f })
    }
}
