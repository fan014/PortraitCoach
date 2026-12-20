package com.portraitcoach.app

import org.junit.Assert.*
import org.junit.Test

class ImportedReferenceTest {
    private val original = referenceShape(PracticeGuide())
    @Test fun importedBentArmReplacesGenericReference() {
        val bent = PoseShape(original.joints + (Joint.LEFT_WRIST to GuidePoint(.7f, .2f)))
        val reference = ImportedReference(bent, .75f)
        val guide = PracticeGuide(reference = reference)
        assertEquals(bent, referenceShape(guide))
        assertEquals("我的样图", guide.template.title)
        assertFalse(guide.template.checkNeutralArms)
    }
    @Test fun fitPreservesPixelAspectInsteadOfStretching() {
        val reference = ImportedReference(original, .75f)
        val fitted = reference.fit(1.5f)
        val a = original.joints.getValue(Joint.LEFT_SHOULDER)
        val b = original.joints.getValue(Joint.RIGHT_SHOULDER)
        val fa = fitted.shape.joints.getValue(Joint.LEFT_SHOULDER)
        val fb = fitted.shape.joints.getValue(Joint.RIGHT_SHOULDER)
        assertEquals((a.x - b.x) * .75f, (fa.x - fb.x) * 1.5f, .0001f)
        assertEquals(a.y, fa.y, .0001f)
    }
    @Test fun mirrorChangesSideSemanticsAndKeepsCustomPose() {
        val reference = ImportedReference(original, .75f)
        val mirrored = referenceShape(PracticeGuide(reference = reference).mirror())
        assertEquals(original.joints.getValue(Joint.LEFT_WRIST).mirrored(), mirrored.joints.getValue(Joint.RIGHT_WRIST))
    }
    @Test(expected = IllegalArgumentException::class)
    fun missingJointIsRejectedInsteadOfInvented() {
        ImportedReference(PoseShape(original.joints - Joint.RIGHT_SHOULDER), .75f)
    }
    @Test(expected = IllegalArgumentException::class)
    fun invalidCoordinateIsRejected() {
        ImportedReference(PoseShape(original.joints + (Joint.NOSE to GuidePoint(Float.NaN, .2f))), .75f)
    }
    @Test fun selectingBuiltInLeavesImportedMode() {
        val reference = ImportedReference(original, .75f)
        assertNull(PracticeGuide(reference = reference).select(1).reference)
    }
    @Test fun sameAspectDoesNotMovePose() {
        val reference = ImportedReference(original, .75f)
        reference.fit(.75f).shape.joints.forEach { (joint, point) ->
            assertEquals(original.joints.getValue(joint).x, point.x, .0001f)
            assertEquals(original.joints.getValue(joint).y, point.y, .0001f)
        }
    }
    @Test fun seatedReferenceDoesNotInventMissingLegs() {
        val seated = ImportedReference(PoseShape(original.joints - Joint.RIGHT_ANKLE - Joint.LEFT_ANKLE), .75f)
        assertFalse(seated.fullBody)
        assertFalse(referenceShape(PracticeGuide(reference=seated)).joints.containsKey(Joint.LEFT_ANKLE))
    }
    @Test fun screenshotCropRestoresOriginalPhotoCoordinates() {
        val screenshot = ImportedReference(PoseShape(original.joints.mapValues { (_,p) ->
            GuidePoint(.1f+p.x*.8f,.2f+p.y*.6f)
        }), .5625f, listOf(SceneLine(listOf(GuidePoint(.2f,.3f),GuidePoint(.8f,.6f)),SceneDepth.BACKGROUND)))
        val crop = screenshot.cropped(.1f,.2f,.9f,.8f)
        original.joints.forEach { (j,p) ->
            assertEquals(p.x,crop.shape.joints.getValue(j).x,.0001f)
            assertEquals(p.y,crop.shape.joints.getValue(j).y,.0001f)
        }
        assertEquals(.75f,crop.aspectRatio,.0001f)
        assertEquals(.125f,crop.scenery.single().points.first().x,.0001f)
        val fitted=crop.fit(1.5f)
        assertEquals(.3125f,fitted.scenery.single().points.first().x,.0001f)
    }
    @Test(expected=IllegalArgumentException::class)
    fun cropCannotRemoveHead() { ImportedReference(original,.75f).cropped(0f,.4f,1f,1f) }
    @Test fun adviceRespectsAvailableZoom() {
        val reference=ImportedReference(original,.75f)
        assertTrue(reference.lensAdvice(1f,1.5f).contains("1.5×"))
        val scenes=listOf(SceneLine(listOf(GuidePoint(0f,0f),GuidePoint(1f,1f)),SceneDepth.FOREGROUND),
            SceneLine(listOf(GuidePoint(0f,.5f),GuidePoint(1f,.5f)),SceneDepth.BACKGROUND))
        val advice=reference.copy(scenery=scenes).lensAdvice(.6f,5f)
        assertTrue(advice.contains("1.0×"))
        assertTrue(advice.contains("非实测景深"))
    }
    @Test fun socialPrivateAttributionSurvivesGeometryAndDeniesCloudUploadAndOfflinePack() {
        val attribution = ReferenceAttribution.socialPrivate("小红书", null, "乌镇西栅拍照", "https://www.xiaohongshu.com/explore/63b12814000000001f0010ca")
        val reference = ImportedReference(original, .75f, attribution = attribution)
        val used = reference.fit(1.5f).cropped(0f, 0f, 1f, 1f)
        assertEquals(ReferenceOrigin.SOCIAL_PRIVATE, used.attribution.origin)
        assertEquals("小红书", used.attribution.platform)
        assertEquals("https://www.xiaohongshu.com/explore/63b12814000000001f0010ca", used.attribution.sourceUrl)
        assertFalse(used.attribution.cloudUploadAllowed)
        assertFalse(used.attribution.offlinePackAllowed)
        assertFalse(used.attribution.publicLibraryAllowed)
        assertTrue(used.attribution.displayLine().contains("作者：见原帖"))
        assertTrue(used.attribution.displayLine().contains("不上传"))
    }
    @Test fun localImportNeverUploadsOrPublishesAndVerifiedRemoteMayUseConfiguredCloudAction() {
        val local = ReferenceAttribution.localImport()
        assertFalse(local.cloudUploadAllowed)
        assertTrue(local.isPrivate)
        val remote = ReferenceAttribution.verifiedRemote("授权样图", "作者甲", "https://example.com/ref")
        assertTrue(remote.cloudUploadAllowed)
        assertTrue(remote.publicLibraryAllowed)
        assertTrue(remote.offlinePackAllowed)
    }
}
