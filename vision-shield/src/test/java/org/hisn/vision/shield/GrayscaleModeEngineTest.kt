package org.hisn.vision.shield

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrayscaleModeEngineTest {

    @Test
    fun `Fortress backend activates system monochrome offline across any app`() {
        var backendValue = false
        val engine = GrayscaleModeEngine(
            systemBackend = { enabled ->
                backendValue = enabled
                true
            },
        )

        val enabledState = engine.setGrayscaleEnabled(true)
        assertTrue(enabledState.isGrayscaleEnabled)
        assertTrue(enabledState.isOfflineReady)
        assertEquals(GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE, enabledState.activationMode)
        assertTrue(backendValue)

        // Works universally on YouTube, TikTok, local video player, gallery, or any arbitrary app
        assertTrue(engine.shouldApplyToPackage("com.google.android.youtube"))
        assertTrue(engine.shouldApplyToPackage("com.zhiliaoapp.musically"))
        assertTrue(engine.shouldApplyToPackage("com.android.gallery3d"))
        assertTrue(engine.shouldApplyToPackage("org.videolan.vlc"))
        assertTrue(engine.shouldApplyToPackage("com.any.offline.player"))

        val disabledState = engine.setGrayscaleEnabled(false)
        assertFalse(disabledState.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.DISABLED, disabledState.activationMode)
        assertFalse(backendValue)
        assertFalse(engine.shouldApplyToPackage("com.google.android.youtube"))
    }

    @Test
    fun `Standard mode falls back cleanly to ColorMatrix mode and respects ExcludePackages scope`() {
        val engine = GrayscaleModeEngine(systemBackend = { false })
        engine.updateAppScope(VisionAppScope.ExcludePackages(setOf("com.quran.labs.androidquran")))

        val state = engine.setGrayscaleEnabled(true)
        assertEquals(GrayscaleActivationMode.STANDARD_COLOR_MATRIX_FALLBACK, state.activationMode)

        assertFalse(engine.shouldApplyToPackage("com.quran.labs.androidquran"))
        assertTrue(engine.shouldApplyToPackage("com.google.android.youtube"))
        assertTrue(engine.shouldApplyToPackage("com.android.gallery3d"))
    }
}
