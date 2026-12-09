package org.hisn.vision.shield.gender

import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.VisionFilterStrategy
import org.hisn.vision.shield.ai.VisionBlurStyle

enum class GenderVisionActivationMode {
    DISABLED,
    NEEDS_OVERLAY_PERMISSION,
    NEEDS_CAPTURE_CONSENT,
    ACTIVE_TARGETED_BLUR,
    ACTIVE_FULL_SCREEN_BLUR,
    PAUSED_SCREEN_OFF,
    PAUSED_EXCLUDED_APP,
    PAUSED_SECURE_WINDOW,
}

data class GenderVisionMetrics(
    val lastLatencyMs: Long = 0L,
    val averageLatencyMs: Long = 0L,
    val framesAnalyzed: Long = 0L,
    val framesSkippedStatic: Long = 0L,
    val activeBlurredRegionCount: Int = 0,
    val zeroDiskWriteEnforced: Boolean = true,
)

data class GenderVisionShieldState(
    val strategy: VisionFilterStrategy = VisionFilterStrategy.Off,
    val target: GenderTarget = GenderTarget.FEMALE,
    val blurStyle: VisionBlurStyle = VisionBlurStyle.TARGETED_BOUNDING_BOX,
    val blurAmountPx: Int = GenderVisionStore.DEFAULT_BLUR_AMOUNT_PX,
    val strictnessPercent: Int = GenderVisionStore.DEFAULT_STRICTNESS_PERCENT,
    val grayscaleBlur: Boolean = GenderVisionStore.DEFAULT_GRAYSCALE_BLUR,
    val appScope: VisionAppScope = VisionAppScope.AllApps,
    val activationMode: GenderVisionActivationMode = GenderVisionActivationMode.DISABLED,
    val metrics: GenderVisionMetrics = GenderVisionMetrics(),
    val isOfflineReady: Boolean = true,
) {
    /**
     * True whenever the Gender Vision Shield session is active (including temporary pauses for
     * screen-off, excluded apps, or FLAG_SECURE banking windows) so cooldown locks cannot be bypassed.
     */
    val isActive: Boolean
        get() = strategy is VisionFilterStrategy.GenderBlur && (
            activationMode == GenderVisionActivationMode.ACTIVE_TARGETED_BLUR ||
                activationMode == GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR ||
                activationMode == GenderVisionActivationMode.PAUSED_SCREEN_OFF ||
                activationMode == GenderVisionActivationMode.PAUSED_EXCLUDED_APP ||
                activationMode == GenderVisionActivationMode.PAUSED_SECURE_WINDOW
            )

    val isActivelyFiltering: Boolean
        get() = activationMode == GenderVisionActivationMode.ACTIVE_TARGETED_BLUR ||
            activationMode == GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR
}
