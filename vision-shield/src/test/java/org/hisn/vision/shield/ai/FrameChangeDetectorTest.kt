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
}
