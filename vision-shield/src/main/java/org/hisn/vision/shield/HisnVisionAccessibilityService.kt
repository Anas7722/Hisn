package org.hisn.vision.shield

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import org.hisn.vision.shield.gender.ForegroundAppTracker

/**
 * HaramBlur-style AccessibilityService for targeted media masking (Option 1A, ADR-004).
 *
 * - Draws non-blocking neutral-gray frosted overlays strictly over detected media items
 *   ([MediaBoundsDetector]) via `TYPE_ACCESSIBILITY_OVERLAY` (no `SYSTEM_ALERT_WINDOW` needed).
 * - Never writes any pixels or frames to disk (`Zero-Disk-Write`).
 * - Immediately clears all overlays and suspends inspection on `Intent.ACTION_SCREEN_OFF`
 *   to satisfy `AGENTS.md` §3 battery and screen-off invariants.
 */
class HisnVisionAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeOverlayViews = mutableListOf<View>()
    private var windowManager: WindowManager? = null
    private var screenOffReceiverRegistered = false

    @Volatile
    private var isScreenOff = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOff = true
                    mainHandler.post { clearOverlays() }
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenOff = false
                    mainHandler.post { refreshActiveWindowOverlays() }
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenOff = powerManager?.isInteractive == false
        registerScreenStateReceiver()
        VisionOverlayCoordinator.attach(this)
        refreshActiveWindowOverlays()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
            ?: runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        ForegroundAppTracker.updateForegroundPackage(pkg)
        if (isScreenOff) {
            clearOverlays()
            return
        }
        refreshOverlaysForPackage(pkg)
    }

    override fun onInterrupt() {
        clearOverlays()
    }

    override fun onDestroy() {
        VisionOverlayCoordinator.detach(this)
        unregisterScreenStateReceiver()
        clearOverlays()
        super.onDestroy()
    }

    fun refreshActiveWindowOverlays() {
        val pkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        refreshOverlaysForPackage(pkg)
    }

    internal fun refreshOverlaysForPackage(activePackage: String?) {
        if (isScreenOff) {
            clearOverlays()
            return
        }
        val store = GrayscaleShieldStore(applicationContext)
        if (!store.isDesiredEnabled()) {
            clearOverlays()
            return
        }
        val pkg = activePackage?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == applicationContext.packageName) {
            clearOverlays()
            return
        }
        if (pkg in GrayscaleModeEngine.ALWAYS_EXCLUDED_PACKAGES || pkg in store.getExcludedPackages()) {
            clearOverlays()
            return
        }
        if (isEnabledInputMethod(pkg)) {
            clearOverlays()
            return
        }

        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (root == null) {
            clearOverlays()
            return
        }

        val metrics = resources.displayMetrics
        val rects = MediaBoundsDetector.extractMediaRectsFromHierarchy(
            root = root,
            density = metrics.density,
            screenWidthPx = metrics.widthPixels,
            screenHeightPx = metrics.heightPixels,
        )
        renderOverlays(rects)
    }

    private fun isEnabledInputMethod(packageName: String): Boolean {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
        return runCatching {
            imm.enabledInputMethodList.any { it.packageName == packageName }
        }.getOrDefault(false)
    }

    private fun renderOverlays(rects: List<MediaOverlayRect>) {
        val wm = windowManager ?: return
        clearOverlays()
        if (rects.isEmpty()) return

        for (rect in rects) {
            val view = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 12f * resources.displayMetrics.density
                    setColor(Color.argb(232, 118, 118, 118))
                }
            }
            val params = WindowManager.LayoutParams(
                rect.width,
                rect.height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = rect.left
                y = rect.top
            }
            val added = runCatching { wm.addView(view, params) }.isSuccess
            if (added) {
                activeOverlayViews += view
            }
        }
    }

    internal fun clearOverlays() {
        val wm = windowManager ?: return
        for (view in activeOverlayViews) {
            runCatching { wm.removeViewImmediate(view) }
        }
        activeOverlayViews.clear()
    }

    internal fun activeOverlayCountForTest(): Int = activeOverlayViews.size

    private fun registerScreenStateReceiver() {
        if (screenOffReceiverRegistered) return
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
        screenOffReceiverRegistered = true
    }

    private fun unregisterScreenStateReceiver() {
        if (!screenOffReceiverRegistered) return
        runCatching { unregisterReceiver(screenReceiver) }
        screenOffReceiverRegistered = false
    }
}
