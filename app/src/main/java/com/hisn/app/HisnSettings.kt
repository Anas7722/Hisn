package com.hisn.app

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent user settings for Phase 2 embedded browser and detection engine.
 * Stored locally via SharedPreferences; nothing leaves the device.
 */
data class HisnSettingsState(
    val enabledMask: Int = DEFAULT_ENABLED_MASK,
    val blurRadiusPx: Int = 24,
    val scoreThreshold: Float = 0.45f,
    val readingMode: Boolean = false,
    val excludedDomains: Set<String> = emptySet(),
) {
    fun isClassEnabled(index: Int): Boolean = ((enabledMask shr index) and 1) != 0

    fun withClassToggled(index: Int, enabled: Boolean): HisnSettingsState {
        val bit = 1 shl index
        val next = if (enabled) enabledMask or bit else enabledMask and bit.inv()
        return copy(enabledMask = next)
    }

    companion object {
        const val CLASS_COUNT = 6
        const val DEFAULT_ENABLED_MASK = (1 shl CLASS_COUNT) - 1 // all 6 enabled
    }
}

class HisnSettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("hisn_settings", Context.MODE_PRIVATE)

    fun load(): HisnSettingsState {
        val domains = prefs.getStringSet(KEY_EXCLUDED_DOMAINS, emptySet())
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

        return HisnSettingsState(
            enabledMask = prefs.getInt(KEY_ENABLED_MASK, HisnSettingsState.DEFAULT_ENABLED_MASK),
            blurRadiusPx = prefs.getInt(KEY_BLUR_RADIUS, 24).coerceIn(8, 48),
            scoreThreshold = prefs.getFloat(KEY_SCORE_THRESHOLD, 0.45f).coerceIn(0.20f, 0.85f),
            readingMode = prefs.getBoolean(KEY_READING_MODE, false),
            excludedDomains = domains,
        )
    }

    fun save(state: HisnSettingsState) {
        prefs.edit()
            .putInt(KEY_ENABLED_MASK, state.enabledMask)
            .putInt(KEY_BLUR_RADIUS, state.blurRadiusPx.coerceIn(8, 48))
            .putFloat(KEY_SCORE_THRESHOLD, state.scoreThreshold.coerceIn(0.20f, 0.85f))
            .putBoolean(KEY_READING_MODE, state.readingMode)
            .putStringSet(KEY_EXCLUDED_DOMAINS, state.excludedDomains)
            .apply()
    }

    private companion object {
        const val KEY_ENABLED_MASK = "enabled_mask"
        const val KEY_BLUR_RADIUS = "blur_radius_px"
        const val KEY_SCORE_THRESHOLD = "score_threshold"
        const val KEY_READING_MODE = "reading_mode"
        const val KEY_EXCLUDED_DOMAINS = "excluded_domains"
    }
}
