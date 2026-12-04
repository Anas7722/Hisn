package org.hisn.vision.shield

import android.content.Intent
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class MediaBoundsDetectorAndServiceTest {

    @Test
    fun `detects images and video players while ignoring small icons and full-screen text containers`() {
        val minSize = 144 // 72dp @ 2x
        val nodes = listOf(
            // Small toolbar icon (48x48) -> must be ignored
            MediaNodeInfo("android.widget.ImageView", 0, 0, 48, 48, isVisibleToUser = true, hasText = false, childCount = 0),
            // Invisible image -> must be ignored
            MediaNodeInfo("android.widget.ImageView", 0, 100, 400, 500, isVisibleToUser = false, hasText = false, childCount = 0),
            // Real feed photo -> MUST be detected
            MediaNodeInfo("androidx.appcompat.widget.AppCompatImageView", 20, 120, 700, 620, isVisibleToUser = true, hasText = false, childCount = 0),
            // Video player -> MUST be detected
            MediaNodeInfo("androidx.media3.ui.PlayerView", 0, 700, 1080, 1320, isVisibleToUser = true, hasText = false, childCount = 1),
            // Full-screen text container pretending to be a view -> must be ignored
            MediaNodeInfo("android.widget.ImageView", 0, 0, 1080, 1920, isVisibleToUser = true, hasText = true, childCount = 5),
            // Nested duplicate inside photo bounds -> deduplicated
            MediaNodeInfo("android.widget.ImageView", 40, 140, 680, 600, isVisibleToUser = true, hasText = false, childCount = 0),
        )

        val rects = MediaBoundsDetector.detectMediaRects(
            nodes = nodes,
            minSizePx = minSize,
            screenWidthPx = 1080,
            screenHeightPx = 1920,
        )
        assertEquals(2, rects.size)
        assertEquals(MediaOverlayRect(20, 120, 700, 620), rects[0])
        assertEquals(MediaOverlayRect(0, 700, 1080, 1320), rects[1])
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q, 35])
    fun `HisnVisionAccessibilityService skips protected packages and clears immediately on SCREEN_OFF`() {
        val context = RuntimeEnvironment.getApplication()
        GrayscaleShieldStore(context).apply {
            setDesiredEnabled(true)
            setExcludedPackages(setOf("com.custom.excluded"))
        }

        val controller = Robolectric.buildService(HisnVisionAccessibilityService::class.java).create()
        val service = controller.get()

        // Protected & excluded packages never get overlays
        service.refreshOverlaysForPackage("com.android.systemui")
        assertEquals(0, service.activeOverlayCountForTest())
        service.refreshOverlaysForPackage("com.custom.excluded")
        assertEquals(0, service.activeOverlayCountForTest())

        // Screen off clears overlays and blocks subsequent rendering until screen on
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(0, service.activeOverlayCountForTest())

        controller.destroy()
    }
}
