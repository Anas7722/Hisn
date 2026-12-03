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
     * @return `true` if applied natively by the system, `false` if system settings guidance is needed.
     */
    fun applySystemMonochrome(enabled: Boolean): Boolean
}

enum class GrayscaleActivationMode {
    DISABLED,
    SYSTEM_MONOCHROME_ACTIVE,
    NEEDS_SYSTEM_ACCESSIBILITY_SETUP,
}

data class GrayscaleShieldState(
    val strategy: VisionFilterStrategy = VisionFilterStrategy.Off,
    val appScope: VisionAppScope = VisionAppScope.AllApps,
    val activationMode: GrayscaleActivationMode = GrayscaleActivationMode.DISABLED,
    val isOfflineReady: Boolean = true,
) {
    /**
     * Strictly true ONLY when system-wide monochrome is actually active — never claims active
     * when Standard Mode still requires the user to enable Color Correction in Accessibility Settings.
     */
    val isGrayscaleEnabled: Boolean
        get() = strategy is VisionFilterStrategy.Grayscale &&
            activationMode == GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE
}

/**
 * Universal offline Grayscale Vision Shield engine (FR-06, ADR-004).
 * - Never restricted to a hardcoded app list; works on YouTube, TikTok, Gallery, local video players, etc.
 * - Zero disk writes, zero network calls, hardware-accelerated when backed by system Daltonizer (< 1% battery).
 */
class GrayscaleModeEngine(
    private val systemBackend: SystemGrayscaleBackend = SystemGrayscaleBackend { false },
    private val systemStateReader: () -> Boolean = { false },
) {
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<GrayscaleShieldState> = _state.asStateFlow()

    private fun initialState(): GrayscaleShieldState {
        val active = runCatching { systemStateReader() }.getOrDefault(false)
        return if (active) {
            GrayscaleShieldState(
                strategy = VisionFilterStrategy.Grayscale,
                activationMode = GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE,
            )
        } else {
            GrayscaleShieldState()
        }
    }

    /**
     * Synchronizes engine state with the actual Android system Daltonizer state (e.g., on `ON_RESUME`
     * after the user toggles Color Correction in Android Accessibility Settings).
     */
    fun syncWithSystemState(): GrayscaleShieldState {
        val active = runCatching { systemStateReader() }.getOrDefault(false)
        _state.update { current ->
            if (active) {
                current.copy(
                    strategy = VisionFilterStrategy.Grayscale,
                    activationMode = GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE,
                )
            } else if (current.activationMode == GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE) {
                current.copy(
                    strategy = VisionFilterStrategy.Off,
                    activationMode = GrayscaleActivationMode.DISABLED,
                )
            } else {
                current
            }
        }
        return _state.value
    }

    fun setGrayscaleEnabled(enabled: Boolean): GrayscaleShieldState {
        if (!enabled) {
            val disabledOk = systemBackend.applySystemMonochrome(false)
            if (disabledOk) {
                _state.update {
                    it.copy(
                        strategy = VisionFilterStrategy.Off,
                        activationMode = GrayscaleActivationMode.DISABLED,
                    )
                }
            } else {
                // Re-read real system state: never claim DISABLED if system Daltonizer is still active.
                val stillActive = runCatching { systemStateReader() }.getOrDefault(
                    _state.value.activationMode == GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE,
                )
                _state.update {
                    if (stillActive) {
                        it.copy(
                            strategy = VisionFilterStrategy.Grayscale,
                            activationMode = GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE,
                        )
                    } else {
                        it.copy(
                            strategy = VisionFilterStrategy.Off,
                            activationMode = GrayscaleActivationMode.DISABLED,
                        )
                    }
                }
            }
            return _state.value
        }

        val nativeApplied = systemBackend.applySystemMonochrome(true)
        if (nativeApplied) {
            _state.update {
                it.copy(
                    strategy = VisionFilterStrategy.Grayscale,
                    activationMode = GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE,
                )
            }
        } else {
            val alreadyActiveInSystem = runCatching { systemStateReader() }.getOrDefault(false)
            _state.update {
                if (alreadyActiveInSystem) {
                    it.copy(
                        strategy = VisionFilterStrategy.Grayscale,
                        activationMode = GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE,
                    )
                } else {
                    it.copy(
                        strategy = VisionFilterStrategy.Off,
                        activationMode = GrayscaleActivationMode.NEEDS_SYSTEM_ACCESSIBILITY_SETUP,
                    )
                }
            }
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
        if (!current.isGrayscaleEnabled) return false
        return current.appScope.shouldFilter(packageName)
    }

    /**
     * Returns a zero-saturation [ColorMatrix] for optional in-app grayscale rendering.
     */
    fun createGrayscaleColorMatrix(): ColorMatrix = ColorMatrix().apply {
        setSaturation(0f)
    }

    companion object {
        const val SETTING_DALTONIZER_ENABLED: String = "accessibility_display_daltonizer_enabled"
        const val SETTING_DALTONIZER_MODE: String = "accessibility_display_daltonizer"
        const val DALTONIZER_MONOCHROMACY: Int = 0

        fun isSystemDaltonizerMonochromeActive(context: Context): Boolean = runCatching {
            val resolver = context.applicationContext.contentResolver
            Settings.Secure.getInt(resolver, SETTING_DALTONIZER_ENABLED, 0) == 1 &&
                Settings.Secure.getInt(resolver, SETTING_DALTONIZER_MODE, -1) == DALTONIZER_MONOCHROMACY
        }.getOrDefault(false)

        fun accessibilitySettingsIntent(): Intent =
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
