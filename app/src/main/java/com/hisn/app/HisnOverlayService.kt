package com.hisn.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File

/**
 * System-wide MediaProjection ForegroundService (Phase 3).
 *
 * Hot-path guarantees:
 * - Interim documented fallback (per AGENTS.md): ImageReader uses
 *   USAGE_GPU_SAMPLED_IMAGE | USAGE_CPU_READ_OFTEN until Vulkan Compute Level 0
 *   zero-copy binding is wired directly to the GPU buffer.
 * - Zero Bitmap, zero Canvas, and zero per-frame FloatArray allocations.
 * - Fixed pre-allocated View pool transformed via translation/scale (no View re-layout).
 */
class HisnOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var windowManager: WindowManager? = null
    private var overlayRoot: FrameLayout? = null
    private val blurViews = ArrayList<View>(OVERLAY_POOL_SIZE)
    private val mosaicCellsPool = ArrayList<Array<ColorDrawable>>(OVERLAY_POOL_SIZE)

    private var nativeEngine: HisnNative? = null
    private val packedBoxes = FloatArray(BOX_BUFFER_SIZE)
    private val mosaicColors = IntArray(HisnNative.MAX_OVERLAY_BOXES * HisnNative.MOSAIC_CELLS)
    private val uiSnapshotBoxes = FloatArray(BOX_BUFFER_SIZE)
    private val uiSnapshotColors = IntArray(OVERLAY_POOL_SIZE * HisnNative.MOSAIC_CELLS)
    private var uiSnapshotCount = 0
    private val uiSnapshotLock = Any()

    @Volatile private var pendingSceneCut = false
    @Volatile private var isCleaningUp = false
    private var processedFrames = 0L
    private var drawUpdates = 0L
    private var lastDrawnRectCount = 0

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_READING_MODE -> {
                val enabled = intent.getBooleanExtra(EXTRA_READING_MODE, false)
                readingMode = enabled
                nativeEngine?.updateSettings(
                    readingMode = enabled,
                    scoreThreshold = 0.45f,
                    enabledMask = 0x3F
                )
                if (enabled) {
                    mainHandler.post { hideAllOverlayViews() }
                }
                return START_NOT_STICKY
            }
            ACTION_RESET_TRACKER -> {
                pendingSceneCut = true
                nativeEngine?.resetTracker()
                mainHandler.post { hideAllOverlayViews() }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (running) {
                    return START_NOT_STICKY
                }
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                readingMode = intent.getBooleanExtra(EXTRA_READING_MODE, false)

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    lastError = "لم يتم منح إذن التقاط الشاشة"
                    // Satisfy Android's startForegroundService() contract before stopSelf().
                    try {
                        startForegroundProjection()
                    } catch (_: SecurityException) {
                        startForeground(NOTIFICATION_ID, buildOverlayNotification())
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundProjection()
                startCapturePipeline(resultCode, resultData)
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    private fun buildOverlayNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("حصن — الوضع الشامل نشط")
            .setContentText("معالجة محلية بالكامل (0 سحابة)")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .build()

    private fun startForegroundProjection() {
        startForeground(
            NOTIFICATION_ID,
            buildOverlayNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )
    }

    private fun startCapturePipeline(resultCode: Int, resultData: Intent) {
        try {
            lastError = null
            isCleaningUp = false

            val metrics = resources.displayMetrics
            val screenW = metrics.widthPixels.coerceAtLeast(1)
            val screenH = metrics.heightPixels.coerceAtLeast(1)
            val densityDpi = metrics.densityDpi.coerceAtLeast(1)

            // Cap capture dimension to reduce bandwidth while preserving aspect ratio.
            val maxDim = 720
            val scale = minOf(1f, maxDim.toFloat() / maxOf(screenW, screenH).toFloat())
            val capW = (screenW * scale).toInt().coerceAtLeast(64)
            val capH = (screenH * scale).toInt().coerceAtLeast(64)
            captureWidth = capW
            captureHeight = capH

            val projectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = projectionManager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                lastError = "تعذّر إنشاء MediaProjection"
                stopSelf()
                return
            }
            mediaProjection = projection
            projection.registerCallback(projectionCallback, mainHandler)

            val a11yWm = HisnAccessibilityOverlayService.activeInstance?.windowManagerOrNull()
            if (a11yWm != null || Settings.canDrawOverlays(this)) {
                setupOverlayPool(screenW, screenH)
            } else {
                usingAccessibilityOverlay = false
                lastError = "إذن العرض فوق التطبيقات غير ممنوح (سيعمل التحليل بدون رسم الطمس)"
            }

            val thread = HandlerThread("HisnOverlayCapture")
            thread.start()
            val handler = Handler(thread.looper)
            captureThread = thread
            captureHandler = handler

            // Documented interim fallback (per AGENTS.md) while Vulkan Compute Level 0
            // zero-copy GPU binding is pending: add CPU_READ_OFTEN so C++ can lock and
            // downsample/preprocess the AHardwareBuffer directly without Kotlin Bitmaps.
            val reader = ImageReader.newInstance(
                capW,
                capH,
                PixelFormat.RGBA_8888,
                3,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_CPU_READ_OFTEN
            )
            imageReader = reader

            handler.post {
                val engine = HisnNative(inputSize = 320)
                val modelFile = File(
                    getExternalFilesDir(null),
                    "yolo11n_android_litert_optimized.tflite"
                )
                engine.initialize(if (modelFile.exists()) modelFile.absolutePath else "")
                engine.updateSettings(
                    readingMode = readingMode,
                    scoreThreshold = 0.45f,
                    enabledMask = 0x3F
                )
                nativeEngine = engine
                activeBackend = engine.activeBackend()
                statusNote = FALLBACK_STATUS_NOTE
            }

            reader.setOnImageAvailableListener({ ir ->
                processLatestImage(ir, screenW, screenH)
            }, handler)

            virtualDisplay = projection.createVirtualDisplay(
                "HisnOverlayDisplay",
                capW,
                capH,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
            running = true
        } catch (t: Throwable) {
            lastError = t.message ?: t::class.java.simpleName
            stopSelf()
        }
    }

    private fun processLatestImage(reader: ImageReader, screenW: Int, screenH: Int) {
        if (isCleaningUp) return
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        val t0 = System.nanoTime()
        var boxCount = 0
        try {
            val hb = image.hardwareBuffer
            if (hb != null) {
                try {
                    val engine = nativeEngine
                    if (engine != null) {
                        if (!engine.isModelLoaded()) {
                            val modelFile = File(
                                getExternalFilesDir(null),
                                "yolo11n_android_litert_optimized.tflite"
                            )
                            if (modelFile.exists()) {
                                engine.initialize(modelFile.absolutePath)
                                activeBackend = engine.activeBackend()
                            }
                        }
                        val forceCut = pendingSceneCut
                        pendingSceneCut = false
                        boxCount = engine.processOverlayHardwareBufferWithMosaic(
                            buffer = hb,
                            width = image.width,
                            height = image.height,
                            readingMode = readingMode,
                            forceSceneCut = forceCut,
                            outBoxes = packedBoxes,
                            outMosaicArgb = mosaicColors
                        )
                        detectorRuns = engine.overlayDetectorRuns()
                        trackedFrames = engine.overlayTrackedFrames()
                        activeTracks = engine.overlayActiveTracks()
                        level0Skipped = engine.overlayLevel0Skipped()
                        lastTrackerMs = engine.overlayLastTrackerMs()
                        statusNote = FALLBACK_STATUS_NOTE
                    }
                } finally {
                    hb.close()
                }
            }
        } finally {
            image.close()
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000f
        lastFrameMs = elapsedMs
        activeBoxes = boxCount
        processedFrames += 1L
        if (processedFrames == 1L || processedFrames % LOG_INTERVAL_FRAMES == 0L) {
            Log.i(
                LOG_TAG,
                "frame=$processedFrames det=$detectorRuns tracked=$trackedFrames skip=$level0Skipped boxes=$boxCount ms=${"%.2f".format(elapsedMs)}"
            )
        }

        // Reuse pre-allocated snapshot buffers (zero per-frame heap allocations).
        if (overlayRoot != null) {
            synchronized(uiSnapshotLock) {
                uiSnapshotCount = boxCount
                if (boxCount > 0) {
                    System.arraycopy(
                        packedBoxes,
                        0,
                        uiSnapshotBoxes,
                        0,
                        boxCount * HisnNative.OVERLAY_BOX_STRIDE
                    )
                    val copyBoxes = minOf(boxCount, OVERLAY_POOL_SIZE)
                    System.arraycopy(
                        mosaicColors,
                        0,
                        uiSnapshotColors,
                        0,
                        copyBoxes * HisnNative.MOSAIC_CELLS
                    )
                }
            }
            mainHandler.post { updateOverlayPool(screenW, screenH) }
        }
    }

    private fun setupOverlayPool(screenW: Int, screenH: Int) {
        val a11yWm = HisnAccessibilityOverlayService.activeInstance?.windowManagerOrNull()
        val useA11y = a11yWm != null
        val wm = a11yWm ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        windowManager = wm
        usingAccessibilityOverlay = useA11y

        // Force LTR coordinate space regardless of device RTL locale (e.g. ar_MA) so
        // translationX = r.left always maps directly from the physical left screen edge.
        val root = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            visibility = View.VISIBLE
            alpha = 1f
        }
        blurViews.clear()
        mosaicCellsPool.clear()
        for (i in 0 until OVERLAY_POOL_SIZE) {
            // Pre-allocate an 8x8 LayerDrawable of ColorDrawables with exact integer
            // boundaries so live per-box mosaic colors update via cells[c].color = argb
            // (zero Bitmap, zero Canvas, zero per-frame allocations, zero View re-layout).
            val cells = Array(HisnNative.MOSAIC_CELLS) { ColorDrawable(FALLBACK_MOSAIC_COLOR) }
            val layerDrawable = LayerDrawable(cells)
            for (row in 0 until HisnNative.MOSAIC_GRID) {
                val top = row * BASE_VIEW_PX / HisnNative.MOSAIC_GRID
                val bottom = BASE_VIEW_PX - (row + 1) * BASE_VIEW_PX / HisnNative.MOSAIC_GRID
                for (col in 0 until HisnNative.MOSAIC_GRID) {
                    val left = col * BASE_VIEW_PX / HisnNative.MOSAIC_GRID
                    val right = BASE_VIEW_PX - (col + 1) * BASE_VIEW_PX / HisnNative.MOSAIC_GRID
                    layerDrawable.setLayerInset(
                        row * HisnNative.MOSAIC_GRID + col,
                        left,
                        top,
                        right,
                        bottom
                    )
                }
            }
            mosaicCellsPool.add(cells)

            val view = View(this).apply {
                visibility = View.GONE
                alpha = 1f
                pivotX = 0f
                pivotY = 0f
                background = layerDrawable
            }
            val lp = FrameLayout.LayoutParams(BASE_VIEW_PX, BASE_VIEW_PX).apply {
                gravity = Gravity.TOP or Gravity.LEFT
            }
            root.addView(view, lp)
            blurViews.add(view)
        }

        val windowType = if (useA11y) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

        val params = WindowManager.LayoutParams(
            screenW,
            screenH,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            alpha = 1f
        }

        try {
            wm.addView(root, params)
            overlayRoot = root
        } catch (t: Throwable) {
            if (useA11y && Settings.canDrawOverlays(this)) {
                // Fall back gracefully if the AccessibilityService disconnected mid-attach.
                val fallbackWm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                windowManager = fallbackWm
                usingAccessibilityOverlay = false
                params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                fallbackWm.addView(root, params)
                overlayRoot = root
            } else {
                usingAccessibilityOverlay = false
                throw t
            }
        }
    }

    private fun updateOverlayPool(screenW: Int, screenH: Int) {
        if (blurViews.isEmpty()) return
        val rects = synchronized(uiSnapshotLock) {
            OverlayBoxPoolPolicy.computeOverlayRects(
                packed = uiSnapshotBoxes,
                count = uiSnapshotCount,
                viewportWidth = screenW,
                viewportHeight = screenH,
                stride = HisnNative.OVERLAY_BOX_STRIDE,
                maxBoxes = OVERLAY_POOL_SIZE
            )
        }
        for (i in 0 until OVERLAY_POOL_SIZE) {
            val view = blurViews[i]
            if (i < rects.size) {
                val r = rects[i]
                view.translationX = r.left
                view.translationY = r.top
                view.scaleX = (r.width / BASE_VIEW_PX).coerceAtLeast(0.01f)
                view.scaleY = (r.height / BASE_VIEW_PX).coerceAtLeast(0.01f)
                val cells = mosaicCellsPool[i]
                val colorBase = r.sourceIndex * HisnNative.MOSAIC_CELLS
                synchronized(uiSnapshotLock) {
                    if (colorBase >= 0 && colorBase + HisnNative.MOSAIC_CELLS <= uiSnapshotColors.size) {
                        for (c in 0 until HisnNative.MOSAIC_CELLS) {
                            val argb = uiSnapshotColors[colorBase + c]
                            val nextColor = if (argb != 0) argb else FALLBACK_MOSAIC_COLOR
                            if (cells[c].color != nextColor) {
                                cells[c].color = nextColor
                            }
                        }
                    }
                }
                if (view.visibility != View.VISIBLE) {
                    view.visibility = View.VISIBLE
                }
                view.invalidate()
            } else if (view.visibility != View.GONE) {
                view.visibility = View.GONE
            }
        }
        drawUpdates += 1L
        val transitionToVisible = lastDrawnRectCount == 0 && rects.isNotEmpty()
        lastDrawnRectCount = rects.size
        if (transitionToVisible || drawUpdates % LOG_INTERVAL_FRAMES == 0L) {
            val firstRect = rects.firstOrNull()
            val r0x1 = synchronized(uiSnapshotLock) { uiSnapshotBoxes[0] }
            val r0y1 = synchronized(uiSnapshotLock) { uiSnapshotBoxes[1] }
            val r0x2 = synchronized(uiSnapshotLock) { uiSnapshotBoxes[2] }
            val r0y2 = synchronized(uiSnapshotLock) { uiSnapshotBoxes[3] }
            Log.i(
                LOG_TAG,
                "draw rects=${rects.size} raw0=(${"%.2f".format(r0x1)},${"%.2f".format(r0y1)},${"%.2f".format(r0x2)},${"%.2f".format(r0y2)}) rect0=$firstRect vis0=${blurViews[0].visibility} sz0=${blurViews[0].width}x${blurViews[0].height} root=${overlayRoot?.width}x${overlayRoot?.height} screen=${screenW}x${screenH}"
            )
        }
    }

    private fun hideAllOverlayViews() {
        for (i in 0 until blurViews.size) {
            if (blurViews[i].visibility != View.GONE) {
                blurViews[i].visibility = View.GONE
            }
        }
        activeBoxes = 0
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "حصن — الوضع الشامل",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "إشعار خدمة حماية الشاشة المحلية"
        }
        nm.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        isCleaningUp = true
        running = false

        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Throwable) {
        }
        mediaProjection = null

        val thread = captureThread
        val handler = captureHandler
        captureThread = null
        captureHandler = null
        if (handler != null) {
            handler.post {
                try {
                    nativeEngine?.close()
                } catch (_: Throwable) {
                }
                nativeEngine = null
                thread?.quitSafely()
            }
        } else {
            try {
                nativeEngine?.close()
            } catch (_: Throwable) {
            }
            nativeEngine = null
            thread?.quitSafely()
        }

        val root = overlayRoot
        overlayRoot = null
        blurViews.clear()
        mosaicCellsPool.clear()
        if (root != null) {
            try {
                windowManager?.removeViewImmediate(root)
            } catch (_: Throwable) {
            }
        }
        windowManager = null

        activeBoxes = 0
        activeTracks = 0
        usingAccessibilityOverlay = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.hisn.app.action.OVERLAY_START"
        const val ACTION_STOP = "com.hisn.app.action.OVERLAY_STOP"
        const val ACTION_SET_READING_MODE = "com.hisn.app.action.OVERLAY_SET_READING_MODE"
        const val ACTION_RESET_TRACKER = "com.hisn.app.action.OVERLAY_RESET_TRACKER"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_READING_MODE = "reading_mode"

        private const val LOG_TAG = "HisnOverlay"
        private const val LOG_INTERVAL_FRAMES = 30L
        private const val FALLBACK_STATUS_NOTE =
            "مسار احتياطي مباشر (AHardwareBuffer CPU_READ -> C++ LiteRT)"
        private const val CHANNEL_ID = "hisn_overlay_channel"
        private const val NOTIFICATION_ID = 3001
        private const val OVERLAY_POOL_SIZE = 16
        private const val BASE_VIEW_PX = 100
        private const val FALLBACK_MOSAIC_COLOR = 0xFF1E232A.toInt()
        private const val BOX_BUFFER_SIZE = HisnNative.MAX_OVERLAY_BOXES * HisnNative.OVERLAY_BOX_STRIDE

        @Volatile var running: Boolean = false
        @Volatile var usingAccessibilityOverlay: Boolean = false
        @Volatile var readingMode: Boolean = false
        @Volatile var lastError: String? = null
        @Volatile var statusNote: String? = null
        @Volatile var activeBoxes: Int = 0
        @Volatile var lastFrameMs: Float = 0f
        @Volatile var captureWidth: Int = 0
        @Volatile var captureHeight: Int = 0
        @Volatile var detectorRuns: Long = 0L
        @Volatile var trackedFrames: Long = 0L
        @Volatile var activeTracks: Int = 0
        @Volatile var level0Skipped: Long = 0L
        @Volatile var lastTrackerMs: Float = 0f
        @Volatile var activeBackend: String = "None"
    }
}
