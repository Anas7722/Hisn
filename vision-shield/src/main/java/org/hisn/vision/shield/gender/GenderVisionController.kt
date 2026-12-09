package org.hisn.vision.shield.gender

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.VisionFilterStrategy
import org.hisn.vision.shield.ai.VisionBlurStyle
import java.lang.ref.WeakReference

/**
 * Coordinates lifecycle, permissions, live metrics, and service communication for
 * [HisnGenderVisionService] while keeping platform screen-capture APIs encapsulated inside `:vision-shield`.
 */
object GenderVisionController {

    private val _state = MutableStateFlow(GenderVisionShieldState())
    val state: StateFlow<GenderVisionShieldState> = _state.asStateFlow()

    @Volatile
    private var serviceRef: WeakReference<HisnGenderVisionService>? = null

    @Volatile
    private var totalLatencyMs: Long = 0L

    @Volatile
    private var activeConsentSession: Boolean = false

    internal fun attachService(service: HisnGenderVisionService) {
        serviceRef = WeakReference(service)
    }

    internal fun detachService(service: HisnGenderVisionService) {
        if (serviceRef?.get() === service) {
            serviceRef = null
        }
    }

    fun isOverlayPermissionGranted(context: Context): Boolean =
        Settings.canDrawOverlays(context.applicationContext)

    fun createOverlayPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.applicationContext.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createScreenCaptureConsentIntent(context: Context): Intent? {
        val manager = context.applicationContext
            .getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
    }

    fun startWithCaptureConsent(
        context: Context,
        resultCode: Int,
        consentData: Intent?,
        store: GenderVisionStore = GenderVisionStore(context.applicationContext),
        overlayPermissionChecker: () -> Boolean = { isOverlayPermissionGranted(context.applicationContext) },
    ): GenderVisionShieldState {
        val appContext = context.applicationContext
        if (resultCode != Activity.RESULT_OK || consentData == null) {
            return syncStateFromStore(appContext, store, overlayPermissionChecker)
        }
        if (!overlayPermissionChecker()) {
            store.setDesiredEnabled(true)
            return syncStateFromStore(appContext, store, overlayPermissionChecker)
        }

        store.setDesiredEnabled(true)
        activeConsentSession = true
        val serviceIntent = HisnGenderVisionService.createStartIntent(
            context = appContext,
            resultCode = resultCode,
            consentData = consentData,
        )
        ContextCompat.startForegroundService(appContext, serviceIntent)

        val target = store.getTarget()
        val blurStyle = store.getBlurStyle()
        val scope = store.getAppScope()
        val mode = when (blurStyle) {
            VisionBlurStyle.TARGETED_BOUNDING_BOX -> GenderVisionActivationMode.ACTIVE_TARGETED_BLUR
            VisionBlurStyle.FULL_SCREEN -> GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR
        }
        val updated = GenderVisionShieldState(
            strategy = VisionFilterStrategy.GenderBlur(target),
            target = target,
            blurStyle = blurStyle,
            blurAmountPx = store.getBlurAmountPx(),
            strictnessPercent = store.getStrictnessPercent(),
            grayscaleBlur = store.isGrayscaleBlurEnabled(),
            appScope = scope,
            activationMode = mode,
            metrics = _state.value.metrics,
            isOfflineReady = true,
        )
        _state.value = updated
        return updated
    }

    fun stopGenderShield(
        context: Context,
        store: GenderVisionStore = GenderVisionStore(context.applicationContext),
    ): GenderVisionShieldState {
        val appContext = context.applicationContext
        store.setDesiredEnabled(false)
        activeConsentSession = false
        appContext.stopService(Intent(appContext, HisnGenderVisionService::class.java))
        totalLatencyMs = 0L
        val updated = GenderVisionShieldState(
            strategy = VisionFilterStrategy.Off,
            target = store.getTarget(),
            blurStyle = store.getBlurStyle(),
            blurAmountPx = store.getBlurAmountPx(),
            strictnessPercent = store.getStrictnessPercent(),
            grayscaleBlur = store.isGrayscaleBlurEnabled(),
            appScope = store.getAppScope(),
            activationMode = GenderVisionActivationMode.DISABLED,
            metrics = GenderVisionMetrics(),
            isOfflineReady = true,
        )
        _state.value = updated
        return updated
    }

    fun syncStateFromStore(
        context: Context,
        store: GenderVisionStore = GenderVisionStore(context.applicationContext),
        overlayPermissionChecker: () -> Boolean = { isOverlayPermissionGranted(context.applicationContext) },
    ): GenderVisionShieldState {
        val appContext = context.applicationContext
        val desired = store.isDesiredEnabled()
        val target = store.getTarget()
        val blurStyle = store.getBlurStyle()
        val scope = store.getAppScope()
        val serviceRunning = serviceRef?.get()?.isCaptureActive() == true || activeConsentSession

        val mode = when {
            !desired -> GenderVisionActivationMode.DISABLED
            !overlayPermissionChecker() -> GenderVisionActivationMode.NEEDS_OVERLAY_PERMISSION
            serviceRunning -> {
                val currentMode = _state.value.activationMode
                if (currentMode == GenderVisionActivationMode.PAUSED_SCREEN_OFF ||
                    currentMode == GenderVisionActivationMode.PAUSED_EXCLUDED_APP ||
                    currentMode == GenderVisionActivationMode.PAUSED_SECURE_WINDOW
                ) {
                    currentMode
                } else if (blurStyle == VisionBlurStyle.FULL_SCREEN) {
                    GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR
                } else {
                    GenderVisionActivationMode.ACTIVE_TARGETED_BLUR
                }
            }
            else -> GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT
        }

        val strategy = if (desired && mode != GenderVisionActivationMode.DISABLED) {
            VisionFilterStrategy.GenderBlur(target)
        } else {
            VisionFilterStrategy.Off
        }

        val updated = GenderVisionShieldState(
            strategy = strategy,
            target = target,
            blurStyle = blurStyle,
            blurAmountPx = store.getBlurAmountPx(),
            strictnessPercent = store.getStrictnessPercent(),
            grayscaleBlur = store.isGrayscaleBlurEnabled(),
            appScope = scope,
            activationMode = mode,
            metrics = _state.value.metrics,
            isOfflineReady = true,
        )
        _state.value = updated
        return updated
    }

    internal fun notifyConfigurationUpdated(store: GenderVisionStore) {
        val target = store.getTarget()
        val blurStyle = store.getBlurStyle()
        val blurAmountPx = store.getBlurAmountPx()
        val strictnessPercent = store.getStrictnessPercent()
        val grayscaleBlur = store.isGrayscaleBlurEnabled()
        val scope = store.getAppScope()
        _state.update { current ->
            val updatedMode = when (current.activationMode) {
                GenderVisionActivationMode.ACTIVE_TARGETED_BLUR,
                GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR,
                -> if (blurStyle == VisionBlurStyle.FULL_SCREEN) {
                    GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR
                } else {
                    GenderVisionActivationMode.ACTIVE_TARGETED_BLUR
                }
                else -> current.activationMode
            }
            current.copy(
                strategy = if (store.isDesiredEnabled() && updatedMode != GenderVisionActivationMode.DISABLED) {
                    VisionFilterStrategy.GenderBlur(target)
                } else {
                    VisionFilterStrategy.Off
                },
                target = target,
                blurStyle = blurStyle,
                blurAmountPx = blurAmountPx,
                strictnessPercent = strictnessPercent,
                grayscaleBlur = grayscaleBlur,
                appScope = scope,
                activationMode = updatedMode,
            )
        }
        serviceRef?.get()?.onConfigurationChanged()
    }

    internal fun onServicePauseState(mode: GenderVisionActivationMode) {
        _state.update { current ->
            current.copy(
                activationMode = mode,
                metrics = current.metrics.copy(activeBlurredRegionCount = 0),
            )
        }
    }

    internal fun onServiceActiveFrameAnalyzed(
        blurStyle: VisionBlurStyle,
        latencyMs: Long,
        activeRegionCount: Int,
    ) {
        _state.update { current ->
            val newAnalyzed = current.metrics.framesAnalyzed + 1L
            totalLatencyMs += latencyMs.coerceAtLeast(0L)
            val avg = if (newAnalyzed > 0L) totalLatencyMs / newAnalyzed else 0L
            current.copy(
                activationMode = if (blurStyle == VisionBlurStyle.FULL_SCREEN) {
                    GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR
                } else {
                    GenderVisionActivationMode.ACTIVE_TARGETED_BLUR
                },
                metrics = current.metrics.copy(
                    lastLatencyMs = latencyMs.coerceAtLeast(0L),
                    averageLatencyMs = avg,
                    framesAnalyzed = newAnalyzed,
                    activeBlurredRegionCount = activeRegionCount,
                    zeroDiskWriteEnforced = true,
                ),
            )
        }
    }

    internal fun onServiceStaticFrameSkipped(blurStyle: VisionBlurStyle) {
        _state.update { current ->
            current.copy(
                activationMode = if (blurStyle == VisionBlurStyle.FULL_SCREEN) {
                    GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR
                } else {
                    GenderVisionActivationMode.ACTIVE_TARGETED_BLUR
                },
                metrics = current.metrics.copy(
                    framesSkippedStatic = current.metrics.framesSkippedStatic + 1L,
                ),
            )
        }
    }

    internal fun onProjectionRevoked(stillDesired: Boolean) {
        activeConsentSession = false
        totalLatencyMs = 0L
        _state.update { current ->
            current.copy(
                strategy = if (stillDesired) VisionFilterStrategy.GenderBlur(current.target) else VisionFilterStrategy.Off,
                activationMode = if (stillDesired) {
                    GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT
                } else {
                    GenderVisionActivationMode.DISABLED
                },
                metrics = current.metrics.copy(activeBlurredRegionCount = 0),
            )
        }
    }

    internal fun resetForTest() {
        serviceRef = null
        totalLatencyMs = 0L
        activeConsentSession = false
        _state.value = GenderVisionShieldState()
    }
}
