package com.hisn.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Minimal optional AccessibilityService used STRICTLY as a WindowManager host
 * for TYPE_ACCESSIBILITY_OVERLAY so Android 12+ permits alpha = 1.0 (100% opaque
 * live-color mosaic shields).
 *
 * Privacy guarantee:
 * - canRetrieveWindowContent = false in XML config.
 * - Reads ZERO screen text, nodes, URLs, or accessibility events.
 */
class HisnAccessibilityOverlayService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately no-op: Hisn never reads window content or events.
    }

    override fun onInterrupt() {
        // Deliberately no-op.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeInstance === this) {
            activeInstance = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    fun windowManagerOrNull(): WindowManager? =
        try {
            getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        } catch (_: Throwable) {
            null
        }

    companion object {
        @Volatile var activeInstance: HisnAccessibilityOverlayService? = null
    }
}
