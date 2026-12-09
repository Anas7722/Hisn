package org.hisn.vision.shield.gender

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import org.hisn.vision.shield.ai.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.VANILLA_ICE_CREAM])
class FastInMemoryBlurEngineTest {

    @Test
    fun `blurRegion returns valid grayscale gaussian blurred bitmap and respects intensity`() {
        val w = 120
        val h = 120
        val checkerboard = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val color = if (((x / 10) + (y / 10)) % 2 == 0) {
                    Color.rgb(255, 40, 40)
                } else {
                    Color.rgb(20, 40, 230)
                }
                checkerboard.setPixel(x, y, color)
            }
        }

        val fullBox = NormalizedRect(0f, 0f, 1f, 1f)
        val lightGray = FastInMemoryBlurEngine.blurRegion(
            source = checkerboard,
            normalizedBox = fullBox,
            blurAmountPx = GenderVisionStore.MIN_BLUR_AMOUNT_PX,
            grayscale = true,
        )
        val heavyGray = FastInMemoryBlurEngine.blurRegion(
            source = checkerboard,
            normalizedBox = fullBox,
            blurAmountPx = GenderVisionStore.MAX_BLUR_AMOUNT_PX,
            grayscale = true,
        )
        val targetedColor = FastInMemoryBlurEngine.blurRegion(
            source = checkerboard,
            normalizedBox = NormalizedRect(0.2f, 0.25f, 0.8f, 0.75f),
            blurAmountPx = 20,
            grayscale = false,
        )

        assertNotNull(lightGray)
        assertNotNull(heavyGray)
        assertNotNull(targetedColor)
        assertFalse(lightGray!!.isRecycled)
        assertFalse(heavyGray!!.isRecycled)
        assertFalse(targetedColor!!.isRecycled)

        // Every pixel in grayscale mode must have R == G == B
        for (y in 0 until lightGray.height) {
            for (x in 0 until lightGray.width) {
                val px = lightGray.getPixel(x, y)
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                assertEquals(r, g)
                assertEquals(g, b)
            }
        }

        // Higher blur intensity must smooth contrast more (strictly lower luma variance)
        val lightVariance = computeLumaVariance(lightGray)
        val heavyVariance = computeLumaVariance(heavyGray)
        assertTrue(
            "Expected heavyVariance ($heavyVariance) < lightVariance ($lightVariance)",
            heavyVariance < lightVariance,
        )

        checkerboard.recycle()
        lightGray.recycle()
        heavyGray.recycle()
        targetedColor.recycle()
    }

    @Test
    fun `blurRegion handles degenerate and recycled inputs safely`() {
        val valid = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        assertNull(
            FastInMemoryBlurEngine.blurRegion(
                source = valid,
                normalizedBox = NormalizedRect(0.5f, 0.5f, 0.5f, 0.5f),
                blurAmountPx = 20,
                grayscale = true,
            ),
        )
        valid.recycle()
        assertNull(
            FastInMemoryBlurEngine.blurRegion(
                source = valid,
                normalizedBox = NormalizedRect(0f, 0f, 1f, 1f),
                blurAmountPx = 20,
                grayscale = true,
            ),
        )
    }

    private fun computeLumaVariance(bitmap: Bitmap): Double {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val lumas = DoubleArray(pixels.size) { i ->
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            (0.2126 * r + 0.7152 * g + 0.0722 * b)
        }
        val mean = lumas.average()
        return lumas.sumOf { (it - mean).pow(2) } / lumas.size
    }
}
