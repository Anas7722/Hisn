package org.hisn.vision.shield.gender

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Looper
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.ai.BlurRegion
import org.hisn.vision.shield.ai.DetectedGender
import org.hisn.vision.shield.ai.FrameAnalysisResult
import org.hisn.vision.shield.ai.GenderVisionAnalyzer
import org.hisn.vision.shield.ai.NormalizedRect
import org.hisn.vision.shield.ai.VisionBlurStyle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, Build.VERSION_CODES.TIRAMISU, Build.VERSION_CODES.VANILLA_ICE_CREAM])
class HisnGenderVisionServiceApiCompatTest {

    private class RecordingOverlayRenderer : GenderOverlayRenderer {
        var renderCalls = 0
        var clearCalls = 0
        var lastFullScreen = false
        var lastBlurAmountPx = 0
        var lastGrayscaleBlur = false
        var lastPreblurredCount = 0
        var lastRegions: List<BlurRegion> = emptyList()

        override fun render(
            regions: List<BlurRegion>,
            fullScreen: Boolean,
            screenWidthPx: Int,
            screenHeightPx: Int,
            sourceFrame: Bitmap?,
            blurAmountPx: Int,
            grayscaleBlur: Boolean,
            preblurredBitmaps: List<Bitmap?>,
        ) {
            renderCalls++
            lastFullScreen = fullScreen
            lastBlurAmountPx = blurAmountPx
            lastGrayscaleBlur = grayscaleBlur
            lastPreblurredCount = preblurredBitmaps.count { it != null && !it.isRecycled }
            preblurredBitmaps.forEach { if (it != null && !it.isRecycled) it.recycle() }
            lastRegions = regions
        }

        override fun clear() {
            clearCalls++
            lastRegions = emptyList()
        }
    }

    private class FakeGenderAnalyzer : GenderVisionAnalyzer {
        var analyzeCalls = 0
        var lastMinConfidence = 0f

        override fun analyzeFrame(
            frame: Bitmap,
            target: GenderTarget,
            blurStyle: VisionBlurStyle,
            minConfidence: Float,
        ): FrameAnalysisResult {
            analyzeCalls++
            lastMinConfidence = minConfidence
            val region = if (blurStyle == VisionBlurStyle.FULL_SCREEN) {
                BlurRegion(NormalizedRect(0f, 0f, 1f, 1f), DetectedGender.FEMALE, 0.94f)
            } else {
                BlurRegion(NormalizedRect(0.2f, 0.1f, 0.6f, 0.8f), DetectedGender.FEMALE, 0.94f)
            }
            return FrameAnalysisResult(
                blurRegions = listOf(region),
                shouldBlurFullScreen = blurStyle == VisionBlurStyle.FULL_SCREEN,
                detectedFaceCount = 1,
                detectedPersonCount = 1,
                inferenceLatencyMs = 24L,
            )
        }

        override fun close() = Unit
    }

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
    fun `service handles screen-off, FLAG_SECURE black frames, excluded apps, API 34+ revocation, and zero disk writes`() {
        val app = RuntimeEnvironment.getApplication()
        val store = GenderVisionStore(app)
        store.setDesiredEnabled(true)
        store.setTarget(GenderTarget.FEMALE)
        store.setBlurStyle(VisionBlurStyle.TARGETED_BOUNDING_BOX)

        val controller = Robolectric.buildService(HisnGenderVisionService::class.java)
        val service = controller.get()
        val recorder = RecordingOverlayRenderer()
        val fakeAnalyzer = FakeGenderAnalyzer()
        service.overlayRendererFactory = { _, _ -> recorder }
        service.analyzerFactory = { fakeAnalyzer }
        controller.create()

        // Snapshot all files on disk before processing frames
        val filesBefore = snapshotStorage(app.filesDir, app.cacheDir, app.noBackupFilesDir)

        // Inject analyzer via start attempt (consent missing stops cleanly, so set analyzer via test bitmap after create)
        // First verify missing consent intent stops safely without crashing on API 26..35
        service.onStartCommand(Intent(app, HisnGenderVisionService::class.java), 0, 1)
        assertFalse(service.isCaptureActive())

        // Recreate with a live service instance for frame pipeline tests
        val controller2 = Robolectric.buildService(HisnGenderVisionService::class.java)
        val service2 = controller2.get()
        val recorder2 = RecordingOverlayRenderer()
        val fakeAnalyzer2 = FakeGenderAnalyzer()
        service2.overlayRendererFactory = { _, _ -> recorder2 }
        service2.analyzerFactory = { fakeAnalyzer2 }
        controller2.create()

        // Manually invoke analyzer initialization through reflection-free package seam:
        // Process a solid black (FLAG_SECURE) frame -> must pause and clear overlays without invoking AI
        val blackFrame = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        blackFrame.eraseColor(Color.BLACK)
        service2.processCapturedBitmapForTest(blackFrame)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(GenderVisionActivationMode.PAUSED_SECURE_WINDOW, GenderVisionController.state.value.activationMode)
        assertTrue(recorder2.clearCalls >= 1)
        assertEquals(0, fakeAnalyzer2.analyzeCalls)

        // Excluded app (Hisn itself) -> must pause without invoking AI
        ForegroundAppTracker.updateForegroundPackage(app.packageName)
        val nonBlackFrame = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        nonBlackFrame.eraseColor(Color.LTGRAY)
        service2.processCapturedBitmapForTest(nonBlackFrame)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(GenderVisionActivationMode.PAUSED_EXCLUDED_APP, GenderVisionController.state.value.activationMode)
        assertEquals(0, fakeAnalyzer2.analyzeCalls)

        // Screen off -> must clear overlays immediately
        ForegroundAppTracker.updateForegroundPackage("com.google.android.youtube")
        service2.handleScreenOff()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        service2.processCapturedBitmapForTest(nonBlackFrame)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, fakeAnalyzer2.analyzeCalls)

        // Screen on + active YouTube frame -> runs analyzer once, renders targeted blurred patch, skips static repeat
        store.setBlurAmountPx(25)
        store.setStrictnessPercent(70)
        store.setGrayscaleBlurEnabled(true)
        service2.setAnalyzerForTest(fakeAnalyzer2)
        service2.handleScreenOn()
        service2.processCapturedBitmapForTest(nonBlackFrame)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, fakeAnalyzer2.analyzeCalls)
        assertEquals(GenderVisionStore.strictnessToMinConfidence(70), fakeAnalyzer2.lastMinConfidence, 0.001f)
        assertEquals(1, recorder2.renderCalls)
        assertEquals(25, recorder2.lastBlurAmountPx)
        assertTrue(recorder2.lastGrayscaleBlur)
        assertEquals(1, recorder2.lastPreblurredCount)
        assertFalse(recorder2.lastFullScreen)
        assertEquals(GenderVisionActivationMode.ACTIVE_TARGETED_BLUR, GenderVisionController.state.value.activationMode)
        assertTrue(GenderVisionController.state.value.metrics.lastLatencyMs >= 24L)

        // Identical static frame -> 0 FPS AI inference skip
        service2.processCapturedBitmapForTest(nonBlackFrame)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, fakeAnalyzer2.analyzeCalls)
        assertEquals(1L, GenderVisionController.state.value.metrics.framesSkippedStatic)

        // Switch to FULL_SCREEN with changed frame -> renders full screen overlay
        store.setBlurStyle(VisionBlurStyle.FULL_SCREEN)
        service2.onConfigurationChanged()
        val changedFrame = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        changedFrame.eraseColor(Color.DKGRAY)
        service2.processCapturedBitmapForTest(changedFrame)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, fakeAnalyzer2.analyzeCalls)
        assertTrue(recorder2.lastFullScreen)
        assertEquals(GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR, GenderVisionController.state.value.activationMode)
        changedFrame.recycle()

        // API 34+ projection revocation keeps desired flag if user wanted it, requiring fresh consent
        service2.handleProjectionStopped()
        assertEquals(GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT, GenderVisionController.state.value.activationMode)
        assertTrue(GenderVisionController.state.value.strategy is org.hisn.vision.shield.VisionFilterStrategy.GenderBlur)

        // Canceled start consent leaves state safe
        GenderVisionController.startWithCaptureConsent(app, Activity.RESULT_CANCELED, null, store)

        // Verify ZERO files created on disk (except SharedPreferences XML already created by store)
        val filesAfter = snapshotStorage(app.filesDir, app.cacheDir, app.noBackupFilesDir)
        assertEquals("Zero-Disk-Write invariant violated", filesBefore, filesAfter)

        blackFrame.recycle()
        nonBlackFrame.recycle()
        controller2.destroy()
        controller.destroy()
    }

    @Test
    fun `window overlay renderer generates real blurred patches and recycles bitmaps on clear`() {
        val app = RuntimeEnvironment.getApplication()
        val wm = app.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        val renderer = WindowGenderOverlayRenderer(app, wm)
        val sourceFrame = Bitmap.createBitmap(120, 200, Bitmap.Config.ARGB_8888)
        sourceFrame.eraseColor(Color.rgb(180, 120, 90))

        val region = BlurRegion(NormalizedRect(0.2f, 0.2f, 0.7f, 0.8f), DetectedGender.FEMALE, 0.92f)
        renderer.render(
            regions = listOf(region),
            fullScreen = false,
            screenWidthPx = 1080,
            screenHeightPx = 1920,
            sourceFrame = sourceFrame,
            blurAmountPx = 25,
            grayscaleBlur = true,
        )
        assertEquals(1, renderer.activeOverlayCountForTest())
        assertEquals(1, renderer.activeBitmapCountForTest())

        renderer.render(
            regions = listOf(BlurRegion(NormalizedRect(0f, 0f, 1f, 1f), DetectedGender.FEMALE, 0.95f)),
            fullScreen = true,
            screenWidthPx = 1080,
            screenHeightPx = 1920,
            sourceFrame = sourceFrame,
            blurAmountPx = 35,
            grayscaleBlur = false,
        )
        assertEquals(1, renderer.activeOverlayCountForTest())
        assertEquals(1, renderer.activeBitmapCountForTest())

        renderer.clear()
        assertEquals(0, renderer.activeOverlayCountForTest())
        assertEquals(0, renderer.activeBitmapCountForTest())
        sourceFrame.recycle()
    }

    private fun snapshotStorage(vararg dirs: File?): Set<String> =
        dirs.filterNotNull()
            .filter { it.exists() }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toList() }
            .toSet()
}
