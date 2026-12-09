package org.hisn.vision.shield.gender

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.hisn.vision.shield.R
import org.hisn.vision.shield.ai.FrameChangeDetector
import org.hisn.vision.shield.ai.GenderVisionAnalyzer
import org.hisn.vision.shield.ai.LiteRtGenderVisionPipeline
import org.hisn.vision.shield.ai.NormalizedRect
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Screen-level offline foreground service for Universal Gender Vision Shield (`API 26–35`).
 *
 * Enforces:
 * - Android 10–15 (`API 29–35`) `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` start ordering.
 * - Android 14–15 (`API 34–35`) `MediaProjection.Callback` registration before `createVirtualDisplay`,
 *   single-use consent intent consumption, content resize, and `FLAG_SECURE`/visibility handling.
 * - Immediate capture & overlay halt on `Intent.ACTION_SCREEN_OFF`.
 * - Adaptive `2–5 FPS` motion capture and `0 FPS` static-screen AI inference skip.
 * - Strictly `Memory-Only` (`Zero-Disk-Write`) with immediate `Image.close()` and `Bitmap.recycle()`.
 */
class HisnGenderVisionService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var windowManager: WindowManager? = null
    private var overlayRenderer: GenderOverlayRenderer? = null
    private var store: GenderVisionStore? = null
    private var analyzer: GenderVisionAnalyzer? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val frameChangeDetector = FrameChangeDetector()
    private val framePacer = AdaptiveFramePacer()

    private var screenWidthPx: Int = 1080
    private var screenHeightPx: Int = 1920
    private var screenDensityDpi: Int = 320
    private var captureWidthPx: Int = 360
    private var captureHeightPx: Int = 640

    private var reusableCaptureBitmap: Bitmap? = null
    private var reusableRowBytes: ByteArray? = null
    private var reusableRowPixels: IntArray? = null
    private var screenReceiverRegistered = false

    @Volatile
    private var isScreenOff = false

    @Volatile
    private var isContentVisible = true

    @Volatile
    private var isCaptureRunning = false

    @Volatile
    private var activeMaskedRegions: List<NormalizedRect> = emptyList()

    internal var analyzerFactory: (Context) -> GenderVisionAnalyzer = { ctx ->
        LiteRtGenderVisionPipeline.create(ctx)
    }

    internal var overlayRendererFactory: (Context, WindowManager?) -> GenderOverlayRenderer = { ctx, wm ->
        WindowGenderOverlayRenderer(ctx, wm)
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> handleScreenOff()
                Intent.ACTION_SCREEN_ON -> handleScreenOn()
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            handleProjectionStopped()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            captureHandler?.post {
                recreateCaptureSurface(width, height)
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            isContentVisible = isVisible
            if (!isVisible) {
                mainHandler.post { overlayRenderer?.clear() }
                GenderVisionController.onServicePauseState(GenderVisionActivationMode.PAUSED_SECURE_WINDOW)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        overlayRenderer = overlayRendererFactory(this, windowManager)
        store = GenderVisionStore(applicationContext)
        updateDisplayMetrics()

        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenOff = powerManager?.isInteractive == false

        registerScreenStateReceiver()
        GenderVisionController.attachService(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCaptureAndSelf(clearDesired = true)
            return START_NOT_STICKY
        }

        val notification = buildForegroundNotification()
        startForegroundCompat(notification)

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val consentData = extractConsentIntent(intent)
        // Never retain or reuse single-use MediaProjection consent Intent on API 34+
        intent?.removeExtra(EXTRA_CONSENT_DATA)

        if (resultCode != Activity.RESULT_OK || consentData == null) {
            stopCaptureAndSelf(clearDesired = false)
            return START_NOT_STICKY
        }

        if (!GenderVisionController.isOverlayPermissionGranted(applicationContext)) {
            stopCaptureAndSelf(clearDesired = false)
            return START_NOT_STICKY
        }

        val started = startCapturePipeline(resultCode, consentData)
        if (!started) {
            val stillDesired = store?.isDesiredEnabled() == true
            stopCaptureAndSelf(clearDesired = false)
            GenderVisionController.onProjectionRevoked(stillDesired = stillDesired)
            return START_NOT_STICKY
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val wasRunning = isCaptureRunning
        GenderVisionController.detachService(this)
        unregisterScreenStateReceiver()
        releaseCaptureResources()
        mainHandler.post { overlayRenderer?.clear() }
        overlayRenderer?.clear()
        runCatching { analyzer?.close() }
        analyzer = null
        if (wasRunning) {
            val stillDesired = store?.isDesiredEnabled() == true
            GenderVisionController.onProjectionRevoked(stillDesired = stillDesired)
        }
        super.onDestroy()
    }

    internal fun isCaptureActive(): Boolean = isCaptureRunning

    internal fun onConfigurationChanged() {
        frameChangeDetector.reset()
        framePacer.reset()
        activeMaskedRegions = emptyList()
        mainHandler.post { overlayRenderer?.clear() }
    }

    private fun startForegroundCompat(notification: Notification) {
        ensureNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCapturePipeline(resultCode: Int, consentData: Intent): Boolean {
        releaseCaptureResources()
        updateDisplayMetrics()

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return false
        val projection = runCatching {
            manager.getMediaProjection(resultCode, consentData)
        }.getOrNull() ?: return false

        val thread = HandlerThread("HisnVisionCapture").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler

        if (analyzer == null) {
            analyzer = runCatching { analyzerFactory(applicationContext) }.getOrNull()
        }
        if (analyzer == null) {
            runCatching { projection.stop() }
            return false
        }

        mediaProjection = projection
        // Mandatory on Android 14+ (API 34+): register Callback BEFORE createVirtualDisplay
        projection.registerCallback(projectionCallback, handler)

        val reader = createImageReader(captureWidthPx, captureHeightPx, handler)
        imageReader = reader
        virtualDisplay = runCatching {
            projection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                captureWidthPx,
                captureHeightPx,
                screenDensityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        }.getOrNull()

        if (virtualDisplay == null) {
            releaseCaptureResources()
            return false
        }

        isCaptureRunning = true
        frameChangeDetector.reset()
        framePacer.reset()
        return true
    }

    private fun recreateCaptureSurface(newScreenW: Int, newScreenH: Int) {
        if (!isCaptureRunning) return
        screenWidthPx = newScreenW.coerceAtLeast(1)
        screenHeightPx = newScreenH.coerceAtLeast(1)
        val (cw, ch) = computeDownscaledDimensions(screenWidthPx, screenHeightPx)
        captureWidthPx = cw
        captureHeightPx = ch

        val handler = captureHandler ?: return
        val oldReader = imageReader
        val newReader = createImageReader(cw, ch, handler)
        imageReader = newReader
        runCatching { virtualDisplay?.resize(cw, ch, screenDensityDpi) }
        runCatching { virtualDisplay?.surface = newReader.surface }
        runCatching { oldReader?.close() }
        reusableCaptureBitmap?.recycle()
        reusableCaptureBitmap = null
        frameChangeDetector.reset()
    }

    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            onFrameAvailable(r)
        }, handler)
        return reader
    }

    private fun onFrameAvailable(reader: ImageReader) {
        val image: Image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        try {
            if (!isCaptureRunning || isScreenOff || !isContentVisible) return
            val nowElapsed = SystemClock.elapsedRealtime()
            if (!framePacer.shouldProcessFrame(nowElapsed)) return

            val bitmap = copyImageToReusableBitmap(image) ?: return
            processCapturedBitmap(bitmap)
        } catch (_: Throwable) {
            // Keep capture thread alive on transient surface/buffer errors.
        } finally {
            runCatching { image.close() }
        }
    }

    internal fun processCapturedBitmapForTest(bitmap: Bitmap) {
        processCapturedBitmap(bitmap)
    }

    internal fun setAnalyzerForTest(testAnalyzer: GenderVisionAnalyzer) {
        analyzer = testAnalyzer
    }

    private fun processCapturedBitmap(bitmap: Bitmap) {
        val currentStore = store ?: GenderVisionStore(applicationContext)
        if (!currentStore.isDesiredEnabled()) {
            activeMaskedRegions = emptyList()
            mainHandler.post { overlayRenderer?.clear() }
            return
        }

        if (isScreenOff) {
            activeMaskedRegions = emptyList()
            mainHandler.post { overlayRenderer?.clear() }
            GenderVisionController.onServicePauseState(GenderVisionActivationMode.PAUSED_SCREEN_OFF)
            return
        }

        val scope = currentStore.getAppScope()
        val foregroundPkg = ForegroundAppTracker.currentForegroundPackage()
        if (ForegroundAppTracker.isPackageExcluded(applicationContext, foregroundPkg, scope)) {
            activeMaskedRegions = emptyList()
            mainHandler.post { overlayRenderer?.clear() }
            GenderVisionController.onServicePauseState(GenderVisionActivationMode.PAUSED_EXCLUDED_APP)
            return
        }

        if (isSolidBlackFrame(bitmap)) {
            activeMaskedRegions = emptyList()
            mainHandler.post { overlayRenderer?.clear() }
            GenderVisionController.onServicePauseState(GenderVisionActivationMode.PAUSED_SECURE_WINDOW)
            return
        }

        val blurStyle = currentStore.getBlurStyle()
        val target = currentStore.getTarget()
        val blurAmountPx = currentStore.getBlurAmountPx()
        val strictnessPercent = currentStore.getStrictnessPercent()
        val grayscaleBlur = currentStore.isGrayscaleBlurEnabled()

        val hasChanged = frameChangeDetector.hasSignificantChange(bitmap, activeMaskedRegions)
        framePacer.recordFrameMotion(hasChanged)
        if (!hasChanged) {
            GenderVisionController.onServiceStaticFrameSkipped(blurStyle)
            return
        }

        val activeAnalyzer = analyzer ?: return
        val result = activeAnalyzer.analyzeFrame(
            frame = bitmap,
            target = target,
            blurStyle = blurStyle,
            minConfidence = GenderVisionStore.strictnessToMinConfidence(strictnessPercent),
        )
        activeMaskedRegions = result.blurRegions.map { it.box }

        val blurStartNs = System.nanoTime()
        val preblurredBitmaps: List<Bitmap?> = if (result.blurRegions.isEmpty()) {
            emptyList()
        } else if (result.shouldBlurFullScreen) {
            listOf(
                FastInMemoryBlurEngine.blurRegion(
                    source = bitmap,
                    normalizedBox = NormalizedRect(0f, 0f, 1f, 1f),
                    blurAmountPx = blurAmountPx,
                    grayscale = grayscaleBlur,
                ),
            )
        } else {
            result.blurRegions
                .take(WindowGenderOverlayRenderer.MAX_BLUR_OVERLAYS)
                .map { region ->
                    FastInMemoryBlurEngine.blurRegion(
                        source = bitmap,
                        normalizedBox = region.box,
                        blurAmountPx = blurAmountPx,
                        grayscale = grayscaleBlur,
                    )
                }
        }
        val blurElapsedMs = ((System.nanoTime() - blurStartNs) / 1_000_000L).coerceAtLeast(0L)

        val sw = screenWidthPx
        val sh = screenHeightPx
        val posted = mainHandler.post {
            if (isScreenOff || !isContentVisible || overlayRenderer == null) {
                activeMaskedRegions = emptyList()
                preblurredBitmaps.forEach { patch ->
                    if (patch != null && !patch.isRecycled) patch.recycle()
                }
                overlayRenderer?.clear()
            } else {
                overlayRenderer?.render(
                    regions = result.blurRegions,
                    fullScreen = result.shouldBlurFullScreen,
                    screenWidthPx = sw,
                    screenHeightPx = sh,
                    blurAmountPx = blurAmountPx,
                    grayscaleBlur = grayscaleBlur,
                    preblurredBitmaps = preblurredBitmaps,
                )
            }
        }
        if (!posted) {
            preblurredBitmaps.forEach { patch ->
                if (patch != null && !patch.isRecycled) patch.recycle()
            }
        }

        GenderVisionController.onServiceActiveFrameAnalyzed(
            blurStyle = blurStyle,
            latencyMs = result.inferenceLatencyMs + blurElapsedMs,
            activeRegionCount = result.blurRegions.size,
        )
    }

    private fun copyImageToReusableBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val pixelStride = plane.pixelStride.coerceAtLeast(4)
        val rowStride = plane.rowStride
        val buffer: ByteBuffer = plane.buffer
        buffer.rewind()

        val bitmap = reusableCaptureBitmap?.takeIf {
            !it.isRecycled && it.width == width && it.height == height
        } ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            reusableCaptureBitmap?.recycle()
            reusableCaptureBitmap = it
        }

        val rowPadding = rowStride - pixelStride * width
        if (rowPadding == 0 && buffer.remaining() >= width * height * 4) {
            bitmap.copyPixelsFromBuffer(buffer)
            return bitmap
        }

        val rowBytesCount = width * pixelStride
        val rowBytes = reusableRowBytes?.takeIf { it.size >= rowBytesCount }
            ?: ByteArray(rowBytesCount).also { reusableRowBytes = it }
        val rowPixels = reusableRowPixels?.takeIf { it.size >= width }
            ?: IntArray(width).also { reusableRowPixels = it }

        val bufLimit = buffer.limit()
        for (y in 0 until height) {
            val rowOffset = y * rowStride
            if (rowOffset + rowBytesCount > bufLimit) break
            buffer.position(rowOffset)
            buffer.get(rowBytes, 0, rowBytesCount)
            for (x in 0 until width) {
                val base = x * pixelStride
                val r = rowBytes[base].toInt() and 0xFF
                val g = rowBytes[base + 1].toInt() and 0xFF
                val b = rowBytes[base + 2].toInt() and 0xFF
                val a = rowBytes[base + 3].toInt() and 0xFF
                rowPixels[x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            bitmap.setPixels(rowPixels, 0, width, 0, y, width, 1)
        }
        return bitmap
    }

    private fun isSolidBlackFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        for (gy in 0 until 6) {
            val y = ((gy + 0.5f) * h / 6f).toInt().coerceIn(0, h - 1)
            for (gx in 0 until 6) {
                val x = ((gx + 0.5f) * w / 6f).toInt().coerceIn(0, w - 1)
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (r > 3 || g > 3 || b > 3) return false
            }
        }
        return true
    }

    internal fun handleScreenOff() {
        isScreenOff = true
        activeMaskedRegions = emptyList()
        frameChangeDetector.reset()
        framePacer.reset()
        mainHandler.post { overlayRenderer?.clear() }
        overlayRenderer?.clear()
        if (isCaptureRunning) {
            GenderVisionController.onServicePauseState(GenderVisionActivationMode.PAUSED_SCREEN_OFF)
        }
    }

    internal fun handleScreenOn() {
        isScreenOff = false
        activeMaskedRegions = emptyList()
        frameChangeDetector.reset()
        framePacer.reset()
    }

    internal fun handleProjectionStopped() {
        val stillDesired = store?.isDesiredEnabled() == true
        stopCaptureAndSelf(clearDesired = !stillDesired)
        GenderVisionController.onProjectionRevoked(stillDesired = stillDesired)
    }

    private fun stopCaptureAndSelf(clearDesired: Boolean) {
        if (clearDesired) {
            store?.setDesiredEnabled(false)
        }
        releaseCaptureResources()
        mainHandler.post { overlayRenderer?.clear() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseCaptureResources() {
        isCaptureRunning = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
        reusableCaptureBitmap?.recycle()
        reusableCaptureBitmap = null
    }

    private fun updateDisplayMetrics() {
        val metrics = resources.displayMetrics
        screenDensityDpi = metrics.densityDpi.coerceAtLeast(160)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager?.currentWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                screenWidthPx = bounds.width()
                screenHeightPx = bounds.height()
            } else {
                screenWidthPx = metrics.widthPixels.coerceAtLeast(1)
                screenHeightPx = metrics.heightPixels.coerceAtLeast(1)
            }
        } else {
            val realMetrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager?.defaultDisplay?.getRealMetrics(realMetrics)
            if (realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0) {
                screenWidthPx = realMetrics.widthPixels
                screenHeightPx = realMetrics.heightPixels
                screenDensityDpi = realMetrics.densityDpi.coerceAtLeast(160)
            } else {
                screenWidthPx = metrics.widthPixels.coerceAtLeast(1)
                screenHeightPx = metrics.heightPixels.coerceAtLeast(1)
            }
        }
        val (cw, ch) = computeDownscaledDimensions(screenWidthPx, screenHeightPx)
        captureWidthPx = cw
        captureHeightPx = ch
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.hisn_gender_vision_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildForegroundNotification(): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentIntent = if (launchIntent != null) {
            PendingIntent.getActivity(this, 0, launchIntent, pendingFlags)
        } else {
            null
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.hisn_gender_vision_notif_title))
            .setContentText(getString(R.string.hisn_gender_vision_notif_text))
            .setOngoing(true)
            .setSilent(true)
            .apply {
                if (contentIntent != null) setContentIntent(contentIntent)
            }
            .build()
    }

    private fun extractConsentIntent(intent: Intent?): Intent? {
        if (intent == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_CONSENT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_CONSENT_DATA)
        }
    }

    private fun registerScreenStateReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun unregisterScreenStateReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { unregisterReceiver(screenReceiver) }
        screenReceiverRegistered = false
    }

    companion object {
        private const val CHANNEL_ID = "hisn_gender_vision_shield"
        private const val NOTIFICATION_ID = 3042
        private const val VIRTUAL_DISPLAY_NAME = "HisnGenderVisionDisplay"
        private const val SHORT_EDGE_PX = 360

        const val ACTION_STOP = "org.hisn.vision.shield.gender.ACTION_STOP"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_CONSENT_DATA = "extra_consent_data"

        fun createStartIntent(
            context: Context,
            resultCode: Int,
            consentData: Intent,
        ): Intent = Intent(context.applicationContext, HisnGenderVisionService::class.java).apply {
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_CONSENT_DATA, consentData)
        }

        internal fun computeDownscaledDimensions(screenW: Int, screenH: Int): Pair<Int, Int> {
            val safeW = screenW.coerceAtLeast(1)
            val safeH = screenH.coerceAtLeast(1)
            val shortEdge = min(safeW, safeH)
            val scale = SHORT_EDGE_PX.toFloat() / shortEdge.toFloat()
            val targetW = max(64, ((safeW * scale).toInt() / 2) * 2)
            val targetH = max(64, ((safeH * scale).toInt() / 2) * 2)
            return targetW to targetH
        }
    }
}
