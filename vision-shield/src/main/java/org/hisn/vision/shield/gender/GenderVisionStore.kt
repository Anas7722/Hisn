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

    @Synchronized
    fun getBlurAmountPx(): Int =
        prefs.getInt(KEY_BLUR_AMOUNT_PX, DEFAULT_BLUR_AMOUNT_PX)
            .coerceIn(MIN_BLUR_AMOUNT_PX, MAX_BLUR_AMOUNT_PX)

    @Synchronized
    fun setBlurAmountPx(amountPx: Int) {
        val clamped = amountPx.coerceIn(MIN_BLUR_AMOUNT_PX, MAX_BLUR_AMOUNT_PX)
        prefs.edit().putInt(KEY_BLUR_AMOUNT_PX, clamped).commit()
    }

    @Synchronized
    fun getStrictnessPercent(): Int =
        prefs.getInt(KEY_STRICTNESS_PERCENT, DEFAULT_STRICTNESS_PERCENT)
            .coerceIn(MIN_STRICTNESS_PERCENT, MAX_STRICTNESS_PERCENT)

    @Synchronized
    fun setStrictnessPercent(percent: Int) {
        val clamped = percent.coerceIn(MIN_STRICTNESS_PERCENT, MAX_STRICTNESS_PERCENT)
        prefs.edit().putInt(KEY_STRICTNESS_PERCENT, clamped).commit()
    }

    @Synchronized
    fun isGrayscaleBlurEnabled(): Boolean =
        prefs.getBoolean(KEY_GRAYSCALE_BLUR, DEFAULT_GRAYSCALE_BLUR)

    @Synchronized
    fun setGrayscaleBlurEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GRAYSCALE_BLUR, enabled).commit()
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_vision_gender_store"
        const val MIN_BLUR_AMOUNT_PX = 10
        const val MAX_BLUR_AMOUNT_PX = 40
        const val DEFAULT_BLUR_AMOUNT_PX = 20
        const val MIN_STRICTNESS_PERCENT = 0
        const val MAX_STRICTNESS_PERCENT = 100
        const val DEFAULT_STRICTNESS_PERCENT = 50
        const val DEFAULT_GRAYSCALE_BLUR = true

        private const val KEY_DESIRED_ENABLED = "desired_enabled"
        private const val KEY_TARGET = "gender_target"
        private const val KEY_BLUR_STYLE = "blur_style"
        private const val KEY_EXCLUDED_PACKAGES = "excluded_packages"
        private const val KEY_BLUR_AMOUNT_PX = "blur_amount_px"
        private const val KEY_STRICTNESS_PERCENT = "strictness_percent"
        private const val KEY_GRAYSCALE_BLUR = "grayscale_blur"

        fun strictnessToMinConfidence(strictnessPercent: Int): Float {
            val normalized = strictnessPercent.coerceIn(MIN_STRICTNESS_PERCENT, MAX_STRICTNESS_PERCENT) / 100f
            return 0.85f - normalized * 0.50f
        }
    }
}
