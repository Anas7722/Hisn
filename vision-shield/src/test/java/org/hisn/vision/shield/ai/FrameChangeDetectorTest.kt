package org.hisn.vision.shield.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FrameChangeDetectorTest {

    @Test
    fun `static frame triggers once and skips subsequent identical frames`() {
        val detector = FrameChangeDetector(meanLumaDeltaThreshold = 4.0f)
        val staticFrame = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        staticFrame.eraseColor(Color.DKGRAY)

        assertTrue(detector.hasSignificantChange(staticFrame))
        assertFalse(detector.hasSignificantChange(staticFrame))

        val changedFrame = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        changedFrame.eraseColor(Color.DKGRAY)
        for (y in 0 until 40) {
            for (x in 0 until 40) {
                changedFrame.setPixel(x, y, Color.WHITE)
            }
        }

        assertTrue(detector.hasSignificantChange(changedFrame))

        staticFrame.recycle()
        changedFrame.recycle()
    }

    @Test
    fun `changes strictly inside ignoredRegions do not cause self-occlusion flicker`() {
        val detector = FrameChangeDetector(meanLumaDeltaThreshold = 4.0f)
        val base = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.LTGRAY)
        }
        assertTrue(detector.hasSignificantChange(base))

        val masked = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.LTGRAY)
            for (y in 8 until 32) {
                for (x in 8 until 32) {
                    setPixel(x, y, Color.BLACK)
                }
            }
        }
        val ignored = listOf(NormalizedRect(0.10f, 0.10f, 0.55f, 0.55f))
        assertFalse(detector.hasSignificantChange(masked, ignoredRegions = ignored))

        // Changing outside ignored region DOES trigger update
        for (y in 40 until 64) {
            for (x in 40 until 64) {
                masked.setPixel(x, y, Color.DKGRAY)
            }
        }
        assertTrue(detector.hasSignificantChange(masked, ignoredRegions = ignored))

        base.recycle()
        masked.recycle()
    }
}
