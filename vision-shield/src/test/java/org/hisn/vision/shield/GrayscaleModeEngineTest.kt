package org.hisn.vision.shield

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrayscaleModeEngineTest {

    @Test
    fun `Fortress backend activates system monochrome offline across any app and respects ExcludePackages`() {
        var backendValue = false
        val engine = GrayscaleModeEngine(
            systemBackend = { enabled ->
                backendValue = enabled
                true
            },
            systemStateReader = { backendValue },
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

        engine.updateAppScope(VisionAppScope.ExcludePackages(setOf("com.quran.labs.androidquran")))
        assertFalse(engine.shouldApplyToPackage("com.quran.labs.androidquran"))
        assertTrue(engine.shouldApplyToPackage("com.google.android.youtube"))

        val disabledState = engine.setGrayscaleEnabled(false)
        assertFalse(disabledState.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.DISABLED, disabledState.activationMode)
        assertFalse(backendValue)
        assertFalse(engine.shouldApplyToPackage("com.google.android.youtube"))
    }

    @Test
    fun `Standard mode honestly reports NEEDS_SYSTEM_ACCESSIBILITY_SETUP and syncs when enabled in system`() {
        var systemMonochromeActive = false
        val engine = GrayscaleModeEngine(
            systemBackend = { false },
            systemStateReader = { systemMonochromeActive },
        )

        val attempt = engine.setGrayscaleEnabled(true)
        assertFalse(attempt.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.NEEDS_SYSTEM_ACCESSIBILITY_SETUP, attempt.activationMode)

        // User enables Color Correction in Android Accessibility Settings and returns (ON_RESUME)
        systemMonochromeActive = true
        val synced = engine.syncWithSystemState()
        assertTrue(synced.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE, synced.activationMode)

        // If disabling fails while system is still monochrome, state must stay active (never lie)
        val failedDisable = engine.setGrayscaleEnabled(false)
        assertTrue(failedDisable.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE, failedDisable.activationMode)
    }

    @Test
    fun `initializes as active when system Daltonizer is already enabled on startup`() {
        val engine = GrayscaleModeEngine(
            systemBackend = { false },
            systemStateReader = { true },
        )
        assertTrue(engine.state.value.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE, engine.state.value.activationMode)
    }
}
