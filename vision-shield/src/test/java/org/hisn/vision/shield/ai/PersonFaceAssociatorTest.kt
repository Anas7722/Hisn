package org.hisn.vision.shield.ai

import org.hisn.vision.shield.GenderTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonFaceAssociatorTest {

    private val femaleFace = PersonFaceAssociator.ClassifiedFace(
        face = DetectedFace(NormalizedRect(0.20f, 0.15f, 0.30f, 0.25f), score = 0.92f),
        gender = PersonFaceAssociator.classifyGender(maleProb = 0.08f, femaleProb = 0.92f),
    )

    private val maleFace = PersonFaceAssociator.ClassifiedFace(
        face = DetectedFace(NormalizedRect(0.65f, 0.20f, 0.75f, 0.30f), score = 0.91f),
        gender = PersonFaceAssociator.classifyGender(maleProb = 0.90f, femaleProb = 0.10f),
    )

    private val femalePerson = DetectedPerson(
        box = NormalizedRect(0.12f, 0.10f, 0.38f, 0.85f),
        score = 0.85f,
    )

    private val malePerson = DetectedPerson(
        box = NormalizedRect(0.58f, 0.15f, 0.84f, 0.90f),
        score = 0.84f,
    )

    @Test
    fun `FEMALE target masks only female enclosing person and skips male`() {
        val result = PersonFaceAssociator.resolveBlurRegions(
            facesWithGender = listOf(femaleFace, maleFace),
            persons = listOf(femalePerson, malePerson),
            target = GenderTarget.FEMALE,
            blurStyle = VisionBlurStyle.TARGETED_BOUNDING_BOX,
        )

        assertFalse(result.shouldBlurFullScreen)
        assertEquals(1, result.blurRegions.size)
        assertEquals(DetectedGender.FEMALE, result.blurRegions.first().gender)
        assertTrue(result.blurRegions.first().box.containsCenterOf(femaleFace.face.box))
    }

    @Test
    fun `MALE target masks only male enclosing person and skips female`() {
        val result = PersonFaceAssociator.resolveBlurRegions(
            facesWithGender = listOf(femaleFace, maleFace),
            persons = listOf(femalePerson, malePerson),
            target = GenderTarget.MALE,
            blurStyle = VisionBlurStyle.TARGETED_BOUNDING_BOX,
        )

        assertFalse(result.shouldBlurFullScreen)
        assertEquals(1, result.blurRegions.size)
        assertEquals(DetectedGender.MALE, result.blurRegions.first().gender)
        assertTrue(result.blurRegions.first().box.containsCenterOf(maleFace.face.box))
    }

    @Test
    fun `BOTH target includes occluded person silhouettes alongside faces`() {
        val occludedPerson = DetectedPerson(NormalizedRect(0.40f, 0.30f, 0.52f, 0.80f), score = 0.78f)
        val result = PersonFaceAssociator.resolveBlurRegions(
            facesWithGender = listOf(femaleFace),
            persons = listOf(femalePerson, occludedPerson),
            target = GenderTarget.BOTH,
            blurStyle = VisionBlurStyle.TARGETED_BOUNDING_BOX,
        )

        assertEquals(2, result.blurRegions.size)
    }

    @Test
    fun `FULL_SCREEN style emits single normalized full-screen blur when match exists`() {
        val result = PersonFaceAssociator.resolveBlurRegions(
            facesWithGender = listOf(femaleFace),
            persons = listOf(femalePerson),
            target = GenderTarget.FEMALE,
            blurStyle = VisionBlurStyle.FULL_SCREEN,
        )

        assertTrue(result.shouldBlurFullScreen)
        assertEquals(1, result.blurRegions.size)
        assertEquals(NormalizedRect(0f, 0f, 1f, 1f), result.blurRegions.first().box)
    }

    @Test
    fun `FULL_SCREEN style stays unblurred when no target matches`() {
        val result = PersonFaceAssociator.resolveBlurRegions(
            facesWithGender = listOf(maleFace),
            persons = listOf(malePerson),
            target = GenderTarget.FEMALE,
            blurStyle = VisionBlurStyle.FULL_SCREEN,
        )

        assertFalse(result.shouldBlurFullScreen)
        assertTrue(result.blurRegions.isEmpty())
    }
}
