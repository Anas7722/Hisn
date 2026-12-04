package org.hisn.core.engine.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class VpnShieldState(
    val isRunning: Boolean = false,
    val blockedProhibitedCount: Long = 0L,
    val blockedDohCount: Long = 0L,
    val safeSearchEnforcedCount: Long = 0L,
) {
    val totalFilteredCount: Long
        get() = blockedProhibitedCount + blockedDohCount + safeSearchEnforcedCount
}

/**
 * Facade for `:app` to interact with [HisnVpnService] without referencing `android.net.VpnService` directly
 * (AGENTS.md module boundary rule).
 */
object VpnShieldController {
    private val _state = MutableStateFlow(VpnShieldState())
    val state: StateFlow<VpnShieldState> = _state.asStateFlow()

    /**
     * Returns an [Intent] if user VPN consent is still needed, or `null` if already authorized.
     */
    fun prepareConsentIntent(context: Context): Intent? =
        VpnService.prepare(context.applicationContext)

    fun startShield(context: Context) {
        val appContext = context.applicationContext
        val intent = Intent(appContext, HisnVpnService::class.java).apply {
            action = HisnVpnService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.startForegroundService(intent)
        } else {
            appContext.startService(intent)
        }
    }

    /**
     * Stops [HisnVpnService] safely from either foreground or background on Android 8.0-15
     * (API 26-35) without calling `startService()` (which throws [IllegalStateException] in background).
     */
    fun stopShield(context: Context) {
        val appContext = context.applicationContext
        HisnVpnService.requestStopIfRunning()
        appContext.stopService(Intent(appContext, HisnVpnService::class.java))
    }

    internal fun setRunning(running: Boolean) {
        _state.update { it.copy(isRunning = running) }
    }

    internal fun recordDecision(decision: FilterDecision) {
        when (decision) {
            FilterDecision.BlockProhibited -> _state.update {
                it.copy(blockedProhibitedCount = it.blockedProhibitedCount + 1)
            }
            FilterDecision.BlockDoHBypass -> _state.update {
                it.copy(blockedDohCount = it.blockedDohCount + 1)
            }
            is FilterDecision.EnforceSafeSearch -> _state.update {
                it.copy(safeSearchEnforcedCount = it.safeSearchEnforcedCount + 1)
            }
            FilterDecision.Allow -> Unit
        }
    }

    internal fun resetForTest() {
        _state.value = VpnShieldState()
    }
}
