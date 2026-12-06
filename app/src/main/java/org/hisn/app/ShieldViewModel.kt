package org.hisn.app

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.SystemClock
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.engine.TierCapabilitiesProvider
import org.hisn.core.engine.cooldown.ApprovalCodeVerifier
import org.hisn.core.engine.cooldown.CompanionCooldownGate
import org.hisn.core.engine.cooldown.CompanionUnlockAttemptResult
import org.hisn.core.engine.cooldown.CooldownLockManager
import org.hisn.core.engine.cooldown.CooldownLockStatus
import org.hisn.core.engine.cooldown.CooldownProtectedAction
import org.hisn.core.engine.cooldown.SharedPrefsCompanionGateStore
import org.hisn.core.engine.cooldown.SntpTimeVerifier
import org.hisn.core.engine.lockdown.LocalTimeOfDayProvider
import org.hisn.core.engine.lockdown.LockdownAlarmScheduler
import org.hisn.core.engine.lockdown.LockdownEnforcementResult
import org.hisn.core.engine.lockdown.LockdownWindow
import org.hisn.core.engine.lockdown.LockdownWindowStore
import org.hisn.core.engine.lockdown.NtpBackedTimeOfDayProvider
import org.hisn.core.engine.lockdown.ScheduledLockdownEngine
import org.hisn.core.engine.lockdown.SelectableAppInfo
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
import org.hisn.recovery.domain.companion.CompanionApprovalCodeGenerator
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
    val modificationWindowRemainingMinutes: Int = 0,
    val lockdownWindow: LockdownWindow = LockdownWindow(),
    val lockdownEnforcement: LockdownEnforcementResult = LockdownEnforcementResult(false, 0, false),
    val selectableApps: List<SelectableAppInfo> = emptyList(),
    val applyFeedback: SpikeFeedback? = null,
    val isApplyingPolicies: Boolean = false,
    val activeRescueSession: RescueSessionState? = null,
    val requireCompanionApproval: Boolean = false,
    val activeChallengeId: Int = 0,
    val cooldownUnlockMessageRes: Int? = null,
)

/**
 * MVI / StateFlow ViewModel for Hisn's Shield UI (ARCHITECTURE.md §1).
 * - Performs zero disk/IPC I/O on the Main Thread during initialization.
 * - Serializes all protection toggles and policy applications via [actionMutex] to prevent race conditions.
 * - Strictly gates protection-weakening actions (stop VPN, disable Grayscale, disable Lockdown,
 *   remove opted-in lockdown apps) behind [CooldownLockManager] unless an approved 15-minute
 *   monotonic modification window is active.
 */
class ShieldViewModel(
    application: Application,
    private val policyController: FortressPolicyController = FortressPolicyControllerProvider.create(),
    private val cooldownManager: CooldownLockManager = CooldownLockManager.create(application),
    private val tamperStateStore: TamperStateStore = TamperStateStore(application),
    private val lockdownStore: LockdownWindowStore = LockdownWindowStore(application),
    private val grayscaleEngine: GrayscaleModeEngine = GrayscaleModeEngine.create(
        context = application,
        initializeSynchronously = false,
    ),
    private val lockdownTimeProvider: LocalTimeOfDayProvider = NtpBackedTimeOfDayProvider(SntpTimeVerifier()),
    private val elapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
    private val vpnRunningReader: () -> Boolean = { VpnShieldController.state.value.isRunning },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val companionGate: CompanionCooldownGate = CompanionCooldownGate(
        cooldownLockManager = cooldownManager,
        gateStore = SharedPrefsCompanionGateStore(application),
        challengeIdGenerator = { CompanionApprovalCodeGenerator.generateChallengeId() },
    ),
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application = application,
        policyController = FortressPolicyControllerProvider.create(),
    )

    private val appContext = application.applicationContext
    private val tier = TierCapabilitiesProvider.current()
    private val storage = LocalStorageConfig()
    private val actionMutex = Mutex()
    private var refreshJob: Job? = null

    @Volatile
    private var modificationWindowUntilElapsedMs: Long? = null

    @Volatile
    private var pendingRemovalPackage: String? = null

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
        ),
    )
    val uiState: StateFlow<ShieldUiState> = _uiState.asStateFlow()

    init {
        refreshAllStatuses()
    }

    fun refreshAllStatuses() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val snapshot = withContext(ioDispatcher) {
                collectSnapshot()
            }
            applySnapshot(snapshot)
        }
    }

    private fun collectSnapshot(): RefreshSnapshot {
        val status = policyController.inspectStatus(appContext)
        val vpnCurrentlyActive = vpnRunningReader()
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
            store = lockdownStore,
            timeProvider = lockdownTimeProvider,
        )
        LockdownAlarmScheduler.scheduleNextTransition(
            context = appContext,
            window = window,
            store = lockdownStore,
            timeProvider = lockdownTimeProvider,
        )
        val selectableApps = ScheduledLockdownEngine.listSelectableApps(appContext)
        val grayscale = grayscaleEngine.syncWithSystemState()
        val modWindowMin = computeModificationWindowRemainingMinutes()
        val requireApproval = companionGate.isApprovalRequired()
        val challengeId = if (requireApproval && cooldown !is CooldownLockStatus.Idle) {
            companionGate.getOrCreateChallengeIdIfNeeded()
        } else {
            0
        }
        return RefreshSnapshot(
            policyStatus = status,
            tamperReport = tamper,
            cooldownStatus = cooldown,
            modificationWindowRemainingMinutes = modWindowMin,
            lockdownWindow = window,
            lockdownEnforcement = enforcement,
            selectableApps = selectableApps,
            grayscaleState = grayscale,
            requireCompanionApproval = requireApproval,
            activeChallengeId = challengeId,
        )
    }

    private fun applySnapshot(snapshot: RefreshSnapshot) {
        _uiState.update {
            it.copy(
                policyStatus = snapshot.policyStatus,
                tamperReport = snapshot.tamperReport,
                cooldownStatus = snapshot.cooldownStatus,
                modificationWindowRemainingMinutes = snapshot.modificationWindowRemainingMinutes,
                lockdownWindow = snapshot.lockdownWindow,
                lockdownEnforcement = snapshot.lockdownEnforcement,
                selectableApps = snapshot.selectableApps,
                grayscaleState = snapshot.grayscaleState,
                requireCompanionApproval = snapshot.requireCompanionApproval,
                activeChallengeId = snapshot.activeChallengeId,
            )
        }
    }

    private fun isModificationWindowActive(): Boolean {
        val until = modificationWindowUntilElapsedMs ?: return false
        val now = elapsedMsProvider()
        if (now <= until) return true
        modificationWindowUntilElapsedMs = null
        return false
    }

    private fun computeModificationWindowRemainingMinutes(): Int {
        val until = modificationWindowUntilElapsedMs ?: return 0
        val remainingMs = until - elapsedMsProvider()
        if (remainingMs <= 0L) {
            modificationWindowUntilElapsedMs = null
            return 0
        }
        return ((remainingMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
    }

    /**
     * Enables VPN immediately (safe direction), or enforces [CooldownLockManager] when stopping VPN.
     */
    fun onToggleVpn(launchConsent: (Intent) -> Unit) {
        val isRunning = vpnRunningReader()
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
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    if (isModificationWindowActive()) {
                        tamperStateStore.setVpnExpectedActive(false)
                        VpnShieldController.stopShield(appContext)
                    } else {
                        val current = cooldownManager.inspectStatus()
                        if (current is CooldownLockStatus.ReadyToApply &&
                            current.action == CooldownProtectedAction.DISABLE_VPN
                        ) {
                            cooldownManager.consumeReadyUnlock()
                            tamperStateStore.setVpnExpectedActive(false)
                            VpnShieldController.stopShield(appContext)
                        } else {
                            cooldownManager.requestUnlock(
                                action = CooldownProtectedAction.DISABLE_VPN,
                                durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                            )
                        }
                    }
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onVpnConsentGranted() {
        startVpnAndRecordExpectation()
    }

    private fun startVpnAndRecordExpectation() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    tamperStateStore.setVpnExpectedActive(true)
                    VpnShieldController.startShield(appContext)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    /**
     * Enables HaramBlur-style targeted media Grayscale immediately (safe direction),
     * or enforces [CooldownLockManager] when disabling.
     */
    fun onToggleGrayscale() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    val currentlyActive = grayscaleEngine.state.value.isGrayscaleEnabled
                    if (!currentlyActive) {
                        grayscaleEngine.setGrayscaleEnabled(true)
                    } else if (isModificationWindowActive()) {
                        grayscaleEngine.setGrayscaleEnabled(false)
                    } else {
                        val current = cooldownManager.inspectStatus()
                        if (current is CooldownLockStatus.ReadyToApply &&
                            current.action == CooldownProtectedAction.DISABLE_GRAYSCALE
                        ) {
                            cooldownManager.consumeReadyUnlock()
                            grayscaleEngine.setGrayscaleEnabled(false)
                        } else {
                            cooldownManager.requestUnlock(
                                action = CooldownProtectedAction.DISABLE_GRAYSCALE,
                                durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                            )
                        }
                    }
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun openAccessibilitySettingsIntent(): Intent =
        GrayscaleModeEngine.accessibilitySettingsIntent()

    /**
     * Enables Scheduled Lockdown immediately (safe direction), or gates disabling behind CooldownLockManager.
     */
    fun onToggleLockdown() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    val currentWindow = lockdownStore.load()
                    if (!currentWindow.enabled) {
                        val next = currentWindow.copy(enabled = true)
                        lockdownStore.save(next)
                    } else if (isModificationWindowActive()) {
                        val next = currentWindow.copy(enabled = false)
                        lockdownStore.save(next)
                    } else {
                        val current = cooldownManager.inspectStatus()
                        if (current is CooldownLockStatus.ReadyToApply &&
                            current.action == CooldownProtectedAction.DISABLE_LOCKDOWN
                        ) {
                            cooldownManager.consumeReadyUnlock()
                            val next = currentWindow.copy(enabled = false)
                            lockdownStore.save(next)
                        } else {
                            cooldownManager.requestUnlock(
                                action = CooldownProtectedAction.DISABLE_LOCKDOWN,
                                durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                            )
                        }
                    }
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    /**
     * Opt-in management for apps targeted by Scheduled Dark-Hours Lockdown:
     * adding an app is immediate (safe direction); removing an app while lockdown is enabled
     * is gated behind [CooldownLockManager] unless the modification window is open.
     */
    fun onToggleLockdownApp(packageName: String) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    if (ScheduledLockdownEngine.isNeverSuspendablePackage(appContext, packageName)) {
                        return@withContext collectSnapshot()
                    }
                    val currentWindow = lockdownStore.load()
                    if (packageName !in currentWindow.targetPackages) {
                        val next = currentWindow.copy(
                            targetPackages = currentWindow.targetPackages + packageName,
                        )
                        lockdownStore.save(next)
                    } else if (!currentWindow.enabled || isModificationWindowActive()) {
                        val next = currentWindow.copy(
                            targetPackages = currentWindow.targetPackages - packageName,
                        )
                        lockdownStore.save(next)
                    } else {
                        val current = cooldownManager.inspectStatus()
                        if (current is CooldownLockStatus.ReadyToApply &&
                            current.action == CooldownProtectedAction.EDIT_BLOCKLIST
                        ) {
                            cooldownManager.consumeReadyUnlock()
                            pendingRemovalPackage = null
                            val next = currentWindow.copy(
                                targetPackages = currentWindow.targetPackages - packageName,
                            )
                            lockdownStore.save(next)
                        } else {
                            pendingRemovalPackage = packageName
                            cooldownManager.requestUnlock(
                                action = CooldownProtectedAction.EDIT_BLOCKLIST,
                                durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                            )
                        }
                    }
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun setRequireCompanionApproval(required: Boolean) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    companionGate.setApprovalRequired(required)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun enableGrayscaleFromRecovery() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    grayscaleEngine.setGrayscaleEnabled(true)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun enableLockdownFromRecovery() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    val current = lockdownStore.load()
                    if (!current.enabled) {
                        lockdownStore.save(current.copy(enabled = true))
                    }
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onStartCooldown24h() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    companionGate.requestUnlockWithChallenge(
                        action = CooldownProtectedAction.WEAKEN_SHIELD,
                        durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                    )
                    collectSnapshot()
                }
                _uiState.update { it.copy(cooldownUnlockMessageRes = null) }
                applySnapshot(snapshot)
            }
        }
    }

    fun onCancelCooldown() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    pendingRemovalPackage = null
                    companionGate.cancelPendingRequest()
                    collectSnapshot()
                }
                _uiState.update { it.copy(cooldownUnlockMessageRes = null) }
                applySnapshot(snapshot)
            }
        }
    }

    fun onVerifyAndExecuteApprovedCooldown(
        submittedCode: String?,
        verifier: ApprovalCodeVerifier,
    ) {
        viewModelScope.launch {
            actionMutex.withLock {
                val (messageRes, snapshot) = withContext(ioDispatcher) {
                    val result = companionGate.attemptCompleteUnlock(submittedCode, verifier)
                    val msg = when (result) {
                        is CompanionUnlockAttemptResult.Unlocked -> {
                            applyApprovedCooldownAction(result.action)
                            R.string.cooldown_unlock_success
                        }
                        is CompanionUnlockAttemptResult.CompanionApprovalRequired ->
                            R.string.cooldown_unlock_code_required
                        is CompanionUnlockAttemptResult.InvalidApprovalCode ->
                            R.string.cooldown_unlock_invalid_code
                        is CompanionUnlockAttemptResult.WaitingMonotonicCooldown,
                        CompanionUnlockAttemptResult.NoPendingUnlock,
                        -> null
                    }
                    msg to collectSnapshot()
                }
                _uiState.update { it.copy(cooldownUnlockMessageRes = messageRes) }
                applySnapshot(snapshot)
            }
        }
    }

    /**
     * Executes an approved cooldown unlock once waiting time reaches zero (FR-04).
     * Never wastes a completed cooldown on a no-op: general [CooldownProtectedAction.WEAKEN_SHIELD]
     * opens a 15-minute monotonic modification window to adjust protection cleanly.
     */
    fun onExecuteApprovedCooldown() {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    val approvedAction = cooldownManager.consumeReadyUnlock()
                    if (approvedAction != null) {
                        applyApprovedCooldownAction(approvedAction)
                    }
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    private fun applyApprovedCooldownAction(approvedAction: CooldownProtectedAction) {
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
            }
            CooldownProtectedAction.EDIT_BLOCKLIST -> {
                val pkgToRemove = pendingRemovalPackage
                pendingRemovalPackage = null
                if (pkgToRemove != null) {
                    val current = lockdownStore.load()
                    lockdownStore.save(
                        current.copy(targetPackages = current.targetPackages - pkgToRemove),
                    )
                } else {
                    modificationWindowUntilElapsedMs =
                        elapsedMsProvider() + MODIFICATION_WINDOW_MS
                }
            }
            CooldownProtectedAction.WEAKEN_SHIELD,
            CooldownProtectedAction.REQUEST_UNINSTALL,
            -> {
                modificationWindowUntilElapsedMs =
                    elapsedMsProvider() + MODIFICATION_WINDOW_MS
            }
        }
    }

    fun onApplyPolicies() {
        if (_uiState.value.isApplyingPolicies) return
        refreshJob?.cancel()
        _uiState.update { it.copy(isApplyingPolicies = true) }
        viewModelScope.launch {
            actionMutex.withLock {
                val (feedback, snapshot) = withContext(ioDispatcher) {
                    val result = policyController.applyPhase1FortressPolicies(
                        context = appContext,
                        lockDebugging = true,
                        enforceAlwaysOnVpn = true,
                    )
                    val fb = when (result) {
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
                    fb to collectSnapshot()
                }
                _uiState.update { it.copy(applyFeedback = feedback, isApplyingPolicies = false) }
                applySnapshot(snapshot)
            }
        }
    }

    // --- 90-Second Emergency Rescue Protocol ---

    fun onStartRescue(mode: RescueMode = RescueMode.BREATHING_4_7_8) {
        _uiState.update { it.copy(activeRescueSession = EmergencyRescueProtocol.start(mode)) }
    }

    fun onSwitchRescueMode(mode: RescueMode) {
        _uiState.update { state ->
            val current = state.activeRescueSession
            val next = if (current == null) {
                EmergencyRescueProtocol.start(mode)
            } else {
                EmergencyRescueProtocol.switchMode(current, mode)
            }
            state.copy(activeRescueSession = next)
        }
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
        val modificationWindowRemainingMinutes: Int,
        val lockdownWindow: LockdownWindow,
        val lockdownEnforcement: LockdownEnforcementResult,
        val selectableApps: List<SelectableAppInfo>,
        val grayscaleState: GrayscaleShieldState,
        val requireCompanionApproval: Boolean,
        val activeChallengeId: Int,
    )

    companion object {
        const val MODIFICATION_WINDOW_MS: Long = 15L * 60L * 1000L
    }
}
