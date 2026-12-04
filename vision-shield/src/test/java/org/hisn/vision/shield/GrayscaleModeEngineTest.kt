package org.hisn.vision.shield

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class GrayscaleModeEngineTest {

    @Test
    fun `activates targeted media grayscale across any app when AccessibilityService is enabled`() {
        var serviceEnabled = true
        var changeCallbacks = 0
        val engine = GrayscaleModeEngine(
            accessibilityEnabledReader = { serviceEnabled },
            onConfigurationChanged = { changeCallbacks++ },
        )

        val enabledState = engine.setGrayscaleEnabled(true)
        assertTrue(enabledState.isGrayscaleEnabled)
        assertTrue(enabledState.isOfflineReady)
        assertEquals(GrayscaleActivationMode.ACTIVE_TARGETED_MEDIA_MASK, enabledState.activationMode)
        assertEquals(1, changeCallbacks)

        // Works universally on YouTube, TikTok, local video player, gallery, or any arbitrary app
        assertTrue(engine.shouldApplyToPackage("com.google.android.youtube"))
        assertTrue(engine.shouldApplyToPackage("com.zhiliaoapp.musically"))
        assertTrue(engine.shouldApplyToPackage("com.android.gallery3d"))
        assertTrue(engine.shouldApplyToPackage("org.videolan.vlc"))
        assertTrue(engine.shouldApplyToPackage("com.any.offline.player"))

        // Always excludes Hisn, SystemUI, Dialer, and Quran apps when excluded
        assertFalse(engine.shouldApplyToPackage("com.android.systemui"))
        assertFalse(engine.shouldApplyToPackage("com.quran.labs.androidquran"))
        engine.updateAppScope(VisionAppScope.ExcludePackages(setOf("org.videolan.vlc")))
        assertFalse(engine.shouldApplyToPackage("org.videolan.vlc"))
        assertTrue(engine.shouldApplyToPackage("com.google.android.youtube"))

        val disabledState = engine.setGrayscaleEnabled(false)
        assertFalse(disabledState.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.DISABLED, disabledState.activationMode)
        assertFalse(engine.shouldApplyToPackage("com.google.android.youtube"))
    }

    @Test
    fun `reports NEEDS_ACCESSIBILITY_SERVICE_PERMISSION until user enables AccessibilityService`() {
        var serviceEnabled = false
        val engine = GrayscaleModeEngine(
            accessibilityEnabledReader = { serviceEnabled },
            onConfigurationChanged = {},
        )

        val attempt = engine.setGrayscaleEnabled(true)
        assertFalse(attempt.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.NEEDS_ACCESSIBILITY_SERVICE_PERMISSION, attempt.activationMode)

        // User enables HisnVisionAccessibilityService in Android Settings and returns (ON_RESUME)
        serviceEnabled = true
        val synced = engine.syncWithSystemState()
        assertTrue(synced.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.ACTIVE_TARGETED_MEDIA_MASK, synced.activationMode)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `persists desired toggle and reads ENABLED_ACCESSIBILITY_SERVICES via Robolectric`() {
        val context = RuntimeEnvironment.getApplication()
        val store = GrayscaleShieldStore(context, "test_grayscale_store")
        store.setDesiredEnabled(true)

        val component = "${context.packageName}/${HisnVisionAccessibilityService::class.java.name}"
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            component,
        )
        assertTrue(GrayscaleModeEngine.isAccessibilityServiceEnabled(context))

        val engine = GrayscaleModeEngine(
            store = store,
            accessibilityEnabledReader = { GrayscaleModeEngine.isAccessibilityServiceEnabled(context) },
            onConfigurationChanged = {},
        )
        assertTrue(engine.state.value.isGrayscaleEnabled)
        assertEquals(GrayscaleActivationMode.ACTIVE_TARGETED_MEDIA_MASK, engine.state.value.activationMode)
    }
}
