package org.hisn.app

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.engine.TierCapabilitiesProvider
import org.hisn.core.engine.cooldown.CooldownLockManager
import org.hisn.core.engine.cooldown.CooldownLockStatus
import org.hisn.core.engine.cooldown.CooldownProtectedAction
import org.hisn.core.engine.lockdown.LockdownEnforcementResult
import org.hisn.core.engine.lockdown.LockdownWindow
import org.hisn.core.engine.lockdown.LockdownWindowStore
import org.hisn.core.engine.lockdown.ScheduledLockdownEngine
import org.hisn.core.engine.policy.FortressPolicyController
import org.hisn.core.engine.policy.FortressPolicyControllerProvider
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.policy.PolicyApplyResult
import org.hisn.core.engine.tamper.TamperDetector
import org.hisn.core.engine.tamper.TamperReport
import org.hisn.core.engine.tamper.TamperStateStore
import org.hisn.core.engine.vpn.VpnShieldController
import org.hisn.recovery.domain.EmergencyRescueProtocol
import org.hisn.recovery.domain.PurityScoreCalculator
import org.hisn.recovery.domain.RescueMode
import org.hisn.recovery.domain.RescueSessionState
import org.hisn.vision.shield.GrayscaleModeEngine
import org.hisn.vision.shield.GrayscaleShieldState

sealed interface SpikeFeedback {
    data object Applied : SpikeFeedback
    data class Partial(
        val appliedCount: Int,
        val failedCount: Int,
        val failureDetails: String,
    ) : SpikeFeedback
    data object NotDeviceOwner : SpikeFeedback
    data object StandardFlavor : SpikeFeedback
    data class Failed(val reason: String) : SpikeFeedback
}

data class ShieldUiState(
    val isFortress: Boolean,
    val sdkInt: Int,
    val isZeroCloud: Boolean,
    val purityPercent: Int,
    val policyStatus: FortressPolicyStatus,
    val tamperReport: TamperReport,
    val grayscaleState: GrayscaleShieldState,
    val cooldownStatus: CooldownLockStatus = CooldownLockStatus.Idle,
    val lockdownWindow: LockdownWindow = LockdownWindow(),
    val lockdownEnforcement: LockdownEnforcementResult = LockdownEnforcementResult(false, 0, false),
    val applyFeedback: SpikeFeedback? = null,
    val isApplyingPolicies: Boolean = false,
    val activeRescueSession: RescueSessionState? = null,
)

/**
 * MVI / StateFlow ViewModel for Hisn's Shield UI (ARCHITECTURE.md §1).
 * - Survives configuration changes / screen rotation without losing rescue timer, cooldown, or feedback.
 * - Serializes refresh vs policy-apply jobs to prevent race conditions.
 * - Strictly gates protection-weakening actions (stop VPN, disable Grayscale, disable Lockdown)
 *   behind [CooldownLockManager].
 */
class ShieldViewModel(
    application: Application,
    private val policyController: FortressPolicyController = FortressPolicyControllerProvider.create(),
    private val cooldownManager: CooldownLockManager = CooldownLockManager.create(application),
    private val tamperStateStore: TamperStateStore = TamperStateStore(application),
    private val lockdownStore: LockdownWindowStore = LockdownWindowStore(application),
    private val grayscaleEngine: GrayscaleModeEngine = GrayscaleModeEngine(
        systemBackend = { enabled ->
            policyController.setSystemGrayscale(application, enabled) is PolicyApplyResult.Applied
        },
        systemStateReader = { GrayscaleModeEngine.isSystemDaltonizerMonochromeActive(application) },
    ),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application = application,
        policyController = FortressPolicyControllerProvider.create(),
    )

    private val appContext = application.applicationContext
    private val tier = TierCapabilitiesProvider.current()
    private val storage = LocalStorageConfig()
    private var refreshJob: Job? = null

    private val _uiState = MutableStateFlow(
        ShieldUiState(
            isFortress = tier.deviceOwnerSupported,
            sdkInt = Build.VERSION.SDK_INT,
            isZeroCloud = !storage.cloudSyncEnabled && !storage.analyticsEnabled,
            purityPercent = PurityScoreCalculator.calculatePercentage(
                cleanDays = PurityScoreCalculator.DEFAULT_WINDOW_DAYS,
                windowDays = PurityScoreCalculator.DEFAULT_WINDOW_DAYS,
            ),
            policyStatus = FortressPolicyStatus(
                isFortressFlavor = tier.deviceOwnerSupported,
                isDeviceOwnerActive = false,
                isSafeBootDisallowed = false,
                isProfileIsolationEnforced = false,
                sdkInt = Build.VERSION.SDK_INT,
            ),
            tamperReport = TamperReport(emptySet(), 0, 0, Build.VERSION.SDK_INT),
            grayscaleState = grayscaleEngine.state.value,
            lockdownWindow = lockdownStore.load(),
        ),
    )
    val uiState: StateFlow<ShieldUiState> = _uiState.asStateFlow()

    fun refreshAllStatuses() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val snapshot = withContext(ioDispatcher) {
                val status = policyController.inspectStatus(appContext)
                val vpnCurrentlyActive = VpnShieldController.state.value.isRunning
                val tamper = TamperDetector.inspectDevice(
                    context = appContext,
                    policyStatus = status,
                    vpnCurrentlyActive = vpnCurrentlyActive,
                    stateStore = tamperStateStore,
                )
                val cooldown = cooldownManager.inspectStatus()
                val window = lockdownStore.load()
                val enforcement = ScheduledLockdownEngine.enforceNow(
                    context = appContext,
                    window = window,
                    policyController = policyController,
                )
                val grayscale = grayscaleEngine.syncWithSystemState()
                RefreshSnapshot(status, tamper, cooldown, window, enforcement, grayscale)
            }
            _uiState.update {
                it.copy(
                    policyStatus = snapshot.policyStatus,
                    tamperReport = snapshot.tamperReport,
                    cooldownStatus = snapshot.cooldownStatus,
                    lockdownWindow = snapshot.lockdownWindow,
                    lockdownEnforcement = snapshot.lockdownEnforcement,
                    grayscaleState = snapshot.grayscaleState,
                )
            }
        }
    }

    /**
     * Enables VPN immediately (safe direction), or enforces [CooldownLockManager] when stopping VPN.
     * Returns an [Intent] if user VPN consent is still needed.
     */
    fun onToggleVpn(launchConsent: (Intent) -> Unit) {
        val isRunning = VpnShieldController.state.value.isRunning
        if (!isRunning) {
            val consent = VpnShieldController.prepareConsentIntent(appContext)
            if (consent != null) {
                launchConsent(consent)
            } else {
                startVpnAndRecordExpectation()
            }
            return
        }

        // Weakening direction: strictly gated by CooldownLockManager (FR-04).
        viewModelScope.launch {
            val newStatus = withContext(ioDispatcher) {
                val current = cooldownManager.inspectStatus()
                if (current is CooldownLockStatus.ReadyToApply &&
                    current.action == CooldownProtectedAction.DISABLE_VPN
                ) {
                    cooldownManager.consumeReadyUnlock()
                    tamperStateStore.setVpnExpectedActive(false)
                    VpnShieldController.stopShield(appContext)
                    cooldownManager.inspectStatus()
                } else {
                    cooldownManager.requestUnlock(
                        action = CooldownProtectedAction.DISABLE_VPN,
                        durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                    )
                }
            }
            _uiState.update { it.copy(cooldownStatus = newStatus) }
            refreshAllStatuses()
        }
    }

    fun onVpnConsentGranted() {
        startVpnAndRecordExpectation()
    }

    private fun startVpnAndRecordExpectation() {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                tamperStateStore.setVpnExpectedActive(true)
            }
            VpnShieldController.startShield(appContext)
            refreshAllStatuses()
        }
    }

    /**
     * Enables Grayscale immediately (safe direction), or enforces [CooldownLockManager] when disabling.
     */
    fun onToggleGrayscale() {
        val isEnabled = _uiState.value.grayscaleState.isGrayscaleEnabled
        viewModelScope.launch {
            if (!isEnabled) {
                val updated = withContext(ioDispatcher) {
                    grayscaleEngine.setGrayscaleEnabled(true)
                }
                _uiState.update { it.copy(grayscaleState = updated) }
                refreshAllStatuses()
            } else {
                val newStatus = withContext(ioDispatcher) {
                    val current = cooldownManager.inspectStatus()
                    if (current is CooldownLockStatus.ReadyToApply &&
                        current.action == CooldownProtectedAction.DISABLE_GRAYSCALE
                    ) {
                        cooldownManager.consumeReadyUnlock()
                        grayscaleEngine.setGrayscaleEnabled(false)
                        cooldownManager.inspectStatus()
                    } else {
                        cooldownManager.requestUnlock(
                            action = CooldownProtectedAction.DISABLE_GRAYSCALE,
                            durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                        )
                    }
                }
                _uiState.update {
                    it.copy(
                        cooldownStatus = newStatus,
                        grayscaleState = grayscaleEngine.state.value,
                    )
                }
                refreshAllStatuses()
            }
        }
    }

    fun openAccessibilitySettingsIntent(): Intent =
        GrayscaleModeEngine.accessibilitySettingsIntent()

    /**
     * Enables Scheduled Lockdown immediately (safe direction), or gates disabling behind CooldownLockManager.
     */
    fun onToggleLockdown() {
        val currentWindow = _uiState.value.lockdownWindow
        viewModelScope.launch {
            if (!currentWindow.enabled) {
                val next = currentWindow.copy(enabled = true)
                val enforcement = withContext(ioDispatcher) {
                    lockdownStore.save(next)
                    ScheduledLockdownEngine.enforceNow(appContext, next, policyController)
                }
                _uiState.update {
                    it.copy(lockdownWindow = next, lockdownEnforcement = enforcement)
                }
            } else {
                val newStatus = withContext(ioDispatcher) {
                    val current = cooldownManager.inspectStatus()
                    if (current is CooldownLockStatus.ReadyToApply &&
                        current.action == CooldownProtectedAction.DISABLE_LOCKDOWN
                    ) {
                        cooldownManager.consumeReadyUnlock()
                        val next = currentWindow.copy(enabled = false)
                        lockdownStore.save(next)
                        ScheduledLockdownEngine.enforceNow(appContext, next, policyController)
                        cooldownManager.inspectStatus()
                    } else {
                        cooldownManager.requestUnlock(
                            action = CooldownProtectedAction.DISABLE_LOCKDOWN,
                            durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                        )
                    }
                }
                _uiState.update { it.copy(cooldownStatus = newStatus) }
                refreshAllStatuses()
            }
        }
    }

    fun onStartCooldown24h() {
        viewModelScope.launch {
            val status = withContext(ioDispatcher) {
                cooldownManager.requestUnlock(
                    action = CooldownProtectedAction.WEAKEN_SHIELD,
                    durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                )
            }
            _uiState.update { it.copy(cooldownStatus = status) }
        }
    }

    fun onCancelCooldown() {
        viewModelScope.launch {
            val status = withContext(ioDispatcher) {
                cooldownManager.cancelPendingRequest()
                cooldownManager.inspectStatus()
            }
            _uiState.update { it.copy(cooldownStatus = status) }
        }
    }

    /**
     * Executes an approved cooldown unlock once waiting time reaches zero (FR-04).
     */
    fun onExecuteApprovedCooldown() {
        viewModelScope.launch {
            val updatedStatus = withContext(ioDispatcher) {
                val approvedAction = cooldownManager.consumeReadyUnlock() ?: return@withContext cooldownManager.inspectStatus()
                when (approvedAction) {
                    CooldownProtectedAction.DISABLE_VPN -> {
                        tamperStateStore.setVpnExpectedActive(false)
                        VpnShieldController.stopShield(appContext)
                    }
                    CooldownProtectedAction.DISABLE_GRAYSCALE -> {
                        grayscaleEngine.setGrayscaleEnabled(false)
                    }
                    CooldownProtectedAction.DISABLE_LOCKDOWN -> {
                        val next = lockdownStore.load().copy(enabled = false)
                        lockdownStore.save(next)
                        ScheduledLockdownEngine.enforceNow(appContext, next, policyController)
                    }
                    CooldownProtectedAction.WEAKEN_SHIELD,
                    CooldownProtectedAction.EDIT_BLOCKLIST,
                    CooldownProtectedAction.REQUEST_UNINSTALL,
                    -> Unit
                }
                cooldownManager.inspectStatus()
            }
            _uiState.update { it.copy(cooldownStatus = updatedStatus) }
            refreshAllStatuses()
        }
    }

    fun onApplyPolicies() {
        if (_uiState.value.isApplyingPolicies) return
        refreshJob?.cancel()
        _uiState.update { it.copy(isApplyingPolicies = true) }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                policyController.applyPhase1FortressPolicies(
                    context = appContext,
                    lockDebugging = true,
                    enforceAlwaysOnVpn = true,
                )
            }
            val feedback = when (result) {
                is PolicyApplyResult.Applied -> SpikeFeedback.Applied
                is PolicyApplyResult.PartialFailure -> SpikeFeedback.Partial(
                    appliedCount = result.appliedRestrictions.size,
                    failedCount = result.failedRestrictions.size,
                    failureDetails = result.failedRestrictions.entries.joinToString(", ") { (k, v) -> "$k ($v)" },
                )
                PolicyApplyResult.NotDeviceOwner -> SpikeFeedback.NotDeviceOwner
                PolicyApplyResult.NotSupportedInStandardFlavor -> SpikeFeedback.StandardFlavor
                is PolicyApplyResult.Failed -> SpikeFeedback.Failed(result.reason)
            }
            _uiState.update { it.copy(applyFeedback = feedback, isApplyingPolicies = false) }
            refreshAllStatuses()
        }
    }

    // --- 90-Second Emergency Rescue Protocol ---

    fun onStartRescue(mode: RescueMode = RescueMode.BREATHING_4_7_8) {
        _uiState.update { it.copy(activeRescueSession = EmergencyRescueProtocol.start(mode)) }
    }

    fun onTickRescueSecond() {
        _uiState.update { state ->
            val current = state.activeRescueSession ?: return@update state
            if (current.isCompleted) state
            else state.copy(activeRescueSession = EmergencyRescueProtocol.tickSecond(current))
        }
    }

    fun onRecordRescueSteps(deltaSteps: Int = 1) {
        _uiState.update { state ->
            val current = state.activeRescueSession ?: return@update state
            state.copy(activeRescueSession = EmergencyRescueProtocol.recordSteps(current, deltaSteps))
        }
    }

    fun onCloseRescueIfCompleted() {
        _uiState.update { state ->
            val current = state.activeRescueSession ?: return@update state
            if (current.isCompleted) state.copy(activeRescueSession = null) else state
        }
    }

    private data class RefreshSnapshot(
        val policyStatus: FortressPolicyStatus,
        val tamperReport: TamperReport,
        val cooldownStatus: CooldownLockStatus,
        val lockdownWindow: LockdownWindow,
        val lockdownEnforcement: LockdownEnforcementResult,
        val grayscaleState: GrayscaleShieldState,
    )
}
