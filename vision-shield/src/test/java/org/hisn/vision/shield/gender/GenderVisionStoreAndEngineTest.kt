package org.hisn.vision.shield.gender

import android.app.Activity
import android.content.Intent
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.VisionFilterStrategy
import org.hisn.vision.shield.ai.VisionBlurStyle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GenderVisionStoreAndEngineTest {

    @Before
    fun setUp() {
        GenderVisionController.resetForTest()
        ForegroundAppTracker.clearForTest()
    }

    @After
    fun tearDown() {
        GenderVisionController.resetForTest()
        ForegroundAppTracker.clearForTest()
    }

    @Test
    fun `engine supports universal apps and transitions overlay, consent, and active states`() {
        val context = RuntimeEnvironment.getApplication()
        val store = GenderVisionStore(context, "test_gender_store_1")
        var overlayGranted = false

        val engine = GenderVisionEngine(
            context = context,
            store = store,
            overlayPermissionReader = { overlayGranted },
            captureConsentIntentFactory = { Intent("test.capture.CONSENT") },
        )

        val initial = engine.syncWithSystemState()
        assertEquals(GenderVisionActivationMode.DISABLED, initial.activationMode)
        assertFalse(initial.isActive)

        // Request setup before overlay permission -> NEEDS_OVERLAY_PERMISSION
        val needsOverlay = engine.markDesiredEnabledForSetup()
        assertEquals(GenderVisionActivationMode.NEEDS_OVERLAY_PERMISSION, needsOverlay.activationMode)
        assertTrue(needsOverlay.strategy is VisionFilterStrategy.GenderBlur)

        // Grant overlay permission -> NEEDS_CAPTURE_CONSENT
        overlayGranted = true
        val needsConsent = engine.syncWithSystemState()
        assertEquals(GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT, needsConsent.activationMode)

        // Configure target and blur style
        engine.setTarget(GenderTarget.BOTH)
        engine.setBlurStyle(VisionBlurStyle.FULL_SCREEN)
        assertEquals(GenderTarget.BOTH, engine.state.value.target)
        assertEquals(VisionBlurStyle.FULL_SCREEN, engine.state.value.blurStyle)

        // Universal app scope: YouTube, TikTok, Gallery, local video players are all filtered unless excluded
        assertFalse(ForegroundAppTracker.isPackageExcluded(context, "com.google.android.youtube", VisionAppScope.AllApps))
        assertFalse(ForegroundAppTracker.isPackageExcluded(context, "com.zhiliaoapp.musically", VisionAppScope.AllApps))
        assertFalse(ForegroundAppTracker.isPackageExcluded(context, "com.google.android.apps.photos", VisionAppScope.AllApps))
        assertFalse(ForegroundAppTracker.isPackageExcluded(context, "org.videolan.vlc", VisionAppScope.AllApps))

        // Self & Quran apps are always excluded
        assertTrue(ForegroundAppTracker.isPackageExcluded(context, context.packageName, VisionAppScope.AllApps))
        assertTrue(ForegroundAppTracker.isPackageExcluded(context, "com.quran.labs.androidquran", VisionAppScope.AllApps))

        // User-excluded package is respected
        engine.updateAppScope(VisionAppScope.ExcludePackages(setOf("org.videolan.vlc")))
        assertTrue(
            ForegroundAppTracker.isPackageExcluded(
                context,
                "org.videolan.vlc",
                engine.state.value.appScope,
            ),
        )

        // Stop resets to DISABLED
        val stopped = engine.stopGenderShield()
        assertEquals(GenderVisionActivationMode.DISABLED, stopped.activationMode)
        assertFalse(stopped.isActive)
        assertEquals(VisionFilterStrategy.Off, stopped.strategy)

        // Canceled consent must not activate
        val canceled = GenderVisionController.startWithCaptureConsent(
            context = context,
            resultCode = Activity.RESULT_CANCELED,
            consentData = null,
            store = store,
        )
        assertEquals(GenderVisionActivationMode.DISABLED, canceled.activationMode)
    }
}
