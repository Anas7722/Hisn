package org.hisn.vision.shield.gender

import android.content.Context
import android.content.SharedPreferences
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.ai.VisionBlurStyle

/**
 * Synchronous `.commit()` store for Gender Vision Shield configuration (FR-06, ADR-004).
 */
class GenderVisionStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @Synchronized
    fun isDesiredEnabled(): Boolean = prefs.getBoolean(KEY_DESIRED_ENABLED, false)

    @Synchronized
    fun setDesiredEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DESIRED_ENABLED, enabled).commit()
    }

    @Synchronized
    fun getTarget(): GenderTarget {
        val raw = prefs.getString(KEY_TARGET, GenderTarget.FEMALE.name)
        return runCatching { GenderTarget.valueOf(raw.orEmpty()) }.getOrDefault(GenderTarget.FEMALE)
    }

    @Synchronized
    fun setTarget(target: GenderTarget) {
        prefs.edit().putString(KEY_TARGET, target.name).commit()
    }

    @Synchronized
    fun getBlurStyle(): VisionBlurStyle {
        val raw = prefs.getString(KEY_BLUR_STYLE, VisionBlurStyle.TARGETED_BOUNDING_BOX.name)
        return runCatching { VisionBlurStyle.valueOf(raw.orEmpty()) }
            .getOrDefault(VisionBlurStyle.TARGETED_BOUNDING_BOX)
    }

    @Synchronized
    fun setBlurStyle(style: VisionBlurStyle) {
        prefs.edit().putString(KEY_BLUR_STYLE, style.name).commit()
    }

    @Synchronized
    fun getExcludedPackages(): Set<String> =
        prefs.getStringSet(KEY_EXCLUDED_PACKAGES, emptySet())?.toSet() ?: emptySet()

    @Synchronized
    fun setExcludedPackages(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_EXCLUDED_PACKAGES, packages.toSet()).commit()
    }

    @Synchronized
    fun getAppScope(): VisionAppScope {
        val excluded = getExcludedPackages()
        return if (excluded.isEmpty()) VisionAppScope.AllApps else VisionAppScope.ExcludePackages(excluded)
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_vision_gender_store"
        private const val KEY_DESIRED_ENABLED = "desired_enabled"
        private const val KEY_TARGET = "gender_target"
        private const val KEY_BLUR_STYLE = "blur_style"
        private const val KEY_EXCLUDED_PACKAGES = "excluded_packages"
    }
}
