package org.hisn.vision.shield.gender

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.StateFlow
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.ai.VisionBlurStyle

/**
 * Public facade used by `:app` to configure and control the Universal Gender Vision Shield
 * (ADR-004, FR-06) without exposing platform screen-capture types outside `:vision-shield`.
 */
class GenderVisionEngine(
    private val context: Context,
    private val store: GenderVisionStore = GenderVisionStore(context.applicationContext),
    private val overlayPermissionReader: () -> Boolean = {
        GenderVisionController.isOverlayPermissionGranted(context.applicationContext)
    },
    private val captureConsentIntentFactory: () -> Intent? = {
        GenderVisionController.createScreenCaptureConsentIntent(context.applicationContext)
    },
) {
    private val appContext = context.applicationContext

    val state: StateFlow<GenderVisionShieldState> = GenderVisionController.state

    fun syncWithSystemState(): GenderVisionShieldState =
        GenderVisionController.syncStateFromStore(appContext, store, overlayPermissionReader)

    fun isOverlayPermissionGranted(): Boolean = overlayPermissionReader()

    fun createOverlayPermissionIntent(): Intent =
        GenderVisionController.createOverlayPermissionIntent(appContext)

    fun createScreenCaptureConsentIntent(): Intent? = captureConsentIntentFactory()

    fun startWithCaptureConsent(resultCode: Int, data: Intent?): GenderVisionShieldState =
        GenderVisionController.startWithCaptureConsent(appContext, resultCode, data, store, overlayPermissionReader)

    fun stopGenderShield(): GenderVisionShieldState =
        GenderVisionController.stopGenderShield(appContext, store)

    fun setTarget(target: GenderTarget): GenderVisionShieldState {
        store.setTarget(target)
        GenderVisionController.notifyConfigurationUpdated(store)
        return state.value
    }

    fun setBlurStyle(style: VisionBlurStyle): GenderVisionShieldState {
        store.setBlurStyle(style)
        GenderVisionController.notifyConfigurationUpdated(store)
        return state.value
    }

    fun setBlurAmountPx(amountPx: Int): GenderVisionShieldState {
        store.setBlurAmountPx(amountPx)
        GenderVisionController.notifyConfigurationUpdated(store)
        return state.value
    }

    fun setStrictnessPercent(percent: Int): GenderVisionShieldState {
        store.setStrictnessPercent(percent)
        GenderVisionController.notifyConfigurationUpdated(store)
        return state.value
    }

    fun setGrayscaleBlur(enabled: Boolean): GenderVisionShieldState {
        store.setGrayscaleBlurEnabled(enabled)
        GenderVisionController.notifyConfigurationUpdated(store)
        return state.value
    }

    fun updateAppScope(scope: VisionAppScope): GenderVisionShieldState {
        val excluded = if (scope is VisionAppScope.ExcludePackages) scope.excluded else emptySet()
        store.setExcludedPackages(excluded)
        GenderVisionController.notifyConfigurationUpdated(store)
        return state.value
    }

    fun markDesiredEnabledForSetup(): GenderVisionShieldState {
        store.setDesiredEnabled(true)
        return syncWithSystemState()
    }

    companion object {
        fun create(context: Context): GenderVisionEngine =
            GenderVisionEngine(context = context.applicationContext)
    }
}
