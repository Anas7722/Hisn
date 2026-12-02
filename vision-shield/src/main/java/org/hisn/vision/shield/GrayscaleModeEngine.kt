package org.hisn.vision.shield

import android.content.Context
import android.content.Intent
import android.graphics.ColorMatrix
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Backend abstraction allowing Fortress Mode (Device Owner Daltonizer) or Standard Mode
 * to apply system-level monochrome without coupling `:vision-shield` to `DevicePolicyManager`.
 */
fun interface SystemGrayscaleBackend {
    /**
     * Attempts to enable or disable system-wide hardware monochrome (Daltonizer).
     * @return `true` if applied natively by the system, `false` if fallback/guided setup is needed.
     */
    fun applySystemMonochrome(enabled: Boolean): Boolean
}

enum class GrayscaleActivationMode {
    DISABLED,
    SYSTEM_MONOCHROME_ACTIVE,
    STANDARD_COLOR_MATRIX_FALLBACK,
}

data class GrayscaleShieldState(
    val strategy: VisionFilterStrategy = VisionFilterStrategy.Off,
    val appScope: VisionAppScope = VisionAppScope.AllApps,
    val activationMode: GrayscaleActivationMode = GrayscaleActivationMode.DISABLED,
    val isOfflineReady: Boolean = true,
) {
    val isGrayscaleEnabled: Boolean
        get() = strategy is VisionFilterStrategy.Grayscale
}

/**
 * Universal offline Grayscale Vision Shield engine (FR-06, ADR-004).
 * - Never restricted to a hardcoded app list; works on YouTube, TikTok, Gallery, local video players, etc.
 * - Zero disk writes, zero network calls, hardware-accelerated when backed by system Daltonizer (< 1% battery).
 */
class GrayscaleModeEngine(
    private val systemBackend: SystemGrayscaleBackend = SystemGrayscaleBackend { false },
) {
    private val _state = MutableStateFlow(GrayscaleShieldState())
    val state: StateFlow<GrayscaleShieldState> = _state.asStateFlow()

    fun setGrayscaleEnabled(enabled: Boolean): GrayscaleShieldState {
        if (!enabled) {
            systemBackend.applySystemMonochrome(false)
            _state.update {
                it.copy(
                    strategy = VisionFilterStrategy.Off,
                    activationMode = GrayscaleActivationMode.DISABLED,
                )
            }
            return _state.value
        }

        val nativeApplied = systemBackend.applySystemMonochrome(true)
        val mode = if (nativeApplied) {
            GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE
        } else {
            GrayscaleActivationMode.STANDARD_COLOR_MATRIX_FALLBACK
        }

        _state.update {
            it.copy(
                strategy = VisionFilterStrategy.Grayscale,
                activationMode = mode,
            )
        }
        return _state.value
    }

    fun updateAppScope(scope: VisionAppScope) {
        _state.update { it.copy(appScope = scope) }
    }

    /**
     * Evaluates whether a foreground app package should have grayscale active.
     * Supports any installed or system app (YouTube, TikTok, Gallery, local video player, etc.).
     */
    fun shouldApplyToPackage(packageName: String): Boolean {
        val current = _state.value
        if (current.strategy !is VisionFilterStrategy.Grayscale) return false
        return current.appScope.shouldFilter(packageName)
    }

    /**
     * Returns a zero-saturation [ColorMatrix] for lightweight Standard Mode grayscale rendering.
     */
    fun createGrayscaleColorMatrix(): ColorMatrix = ColorMatrix().apply {
        setSaturation(0f)
    }

    companion object {
        fun isSystemDaltonizerMonochromeActive(context: Context): Boolean = runCatching {
            val resolver = context.applicationContext.contentResolver
            Settings.Secure.getInt(resolver, "accessibility_display_daltonizer_enabled", 0) == 1 &&
                Settings.Secure.getInt(resolver, "accessibility_display_daltonizer", -1) == 0
        }.getOrDefault(false)

        fun accessibilitySettingsIntent(): Intent =
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
