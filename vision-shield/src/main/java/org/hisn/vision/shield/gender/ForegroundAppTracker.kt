package org.hisn.vision.shield.gender

import android.content.Context
import android.view.inputmethod.InputMethodManager
import org.hisn.vision.shield.GrayscaleModeEngine
import org.hisn.vision.shield.VisionAppScope

/**
 * Lightweight in-memory tracker for the active foreground app package reported by
 * [org.hisn.vision.shield.HisnVisionAccessibilityService] (zero disk writes, zero logging).
 */
object ForegroundAppTracker {
    @Volatile
    private var currentPackage: String? = null

    fun updateForegroundPackage(packageName: String?) {
        val cleaned = packageName?.trim()
        if (!cleaned.isNullOrEmpty()) {
            currentPackage = cleaned
        }
    }

    fun currentForegroundPackage(): String? = currentPackage

    fun clearForTest() {
        currentPackage = null
    }

    fun isActiveInputMethod(context: Context, packageName: String): Boolean {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
        return runCatching {
            imm.enabledInputMethodList.any { it.packageName == packageName }
        }.getOrDefault(false)
    }

    fun isPackageExcluded(
        context: Context,
        packageName: String?,
        appScope: VisionAppScope,
    ): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return false
        if (pkg == context.applicationContext.packageName) return true
        if (pkg in GrayscaleModeEngine.ALWAYS_EXCLUDED_PACKAGES) return true
        if (isActiveInputMethod(context, pkg)) return true
        return !appScope.shouldFilter(pkg)
    }
}
