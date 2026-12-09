package org.hisn.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.hisn.core.data.HisnRecoveryVault
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.data.repository.CompanionPairingStatus
import org.hisn.core.data.repository.DopamineTawbahRepository
import org.hisn.core.data.repository.GeneratedZeroKnowledgeSignal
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
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.DopamineAlternativesEngine
import org.hisn.recovery.domain.EmergencyRescueProtocol
import org.hisn.recovery.domain.GapClosureAction
import org.hisn.recovery.domain.ProactiveRecommendation
import org.hisn.recovery.domain.PurityCompassionTier
import org.hisn.recovery.domain.PurityScoreCalculator
import org.hisn.recovery.domain.PuritySummary
import org.hisn.recovery.domain.RescueMode
import org.hisn.recovery.domain.RescueSessionState
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TawbahFlowEngine
import org.hisn.recovery.domain.TawbahSessionState
import org.hisn.recovery.domain.TriggerEmotion
import org.hisn.recovery.domain.TriggerInsightReport
import org.hisn.recovery.domain.TriggerLogEntry
import org.hisn.recovery.domain.TriggerOutcome
import org.hisn.recovery.domain.TriggerSourceCategory
import org.hisn.recovery.domain.companion.CompanionApprovalCodeGenerator
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.recovery.domain.companion.DecodedCompanionSignal
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.GrayscaleModeEngine
import org.hisn.vision.shield.GrayscaleShieldState
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.ai.VisionBlurStyle
import org.hisn.vision.shield.gender.GenderVisionEngine
import org.hisn.vision.shield.gender.GenderVisionShieldState
import java.time.LocalDate
import java.time.LocalTime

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

enum class HisnTab {
    SHIELD,
    RECOVERY,
    COMPANION,
}

data class Phase2UiState(
    val selectedTab: HisnTab = HisnTab.SHIELD,
    val isDbReady: Boolean = false,
    val vaultErrorRes: Int? = null,
    val puritySummary: PuritySummary = PuritySummary(
        window30Percent = 100,
        window90Percent = 100,
        cleanDaysIn30 = 0,
        trackedDaysIn30 = 0,
        cleanDaysIn90 = 0,
        trackedDaysIn90 = 0,
        totalUrgesOvercome = 0,
        compassionTier = PurityCompassionTier.FRESH_START,
    ),
    val purityFeedbackRes: Int? = null,
    val triggerInsights: TriggerInsightReport = TriggerInsightReport(
        totalEntries = 0,
        urgesOvercomeCount = 0,
        slipsCount = 0,
        resistanceRatePercent = 100,
        dominantTimeBucket = null,
        dominantEmotion = null,
        dominantSource = null,
        recommendations = emptyList(),
    ),
    val alternatives: List<DopamineAlternativeItem> = DopamineAlternativesEngine.defaultPresets(),
    val rescueTop3: List<DopamineAlternativeItem> = DopamineAlternativesEngine.defaultPresets().take(3),
    val triggerSavedFeedbackVisible: Boolean = false,
    val dopamineErrorRes: Int? = null,
    val activeTawbahSession: TawbahSessionState? = null,
    val tawbahErrorRes: Int? = null,
    val pairingStatus: CompanionPairingStatus = CompanionPairingStatus(
        isPaired = false,
        pairFingerprintHex = "",
        requireApprovalForUnlock = false,
        lastOutboundSequence = 0,
        lastInboundSequence = 0,
    ),
    val currentPairingCode: String? = null,
    val lastGeneratedSignal: GeneratedZeroKnowledgeSignal? = null,
    val lastDecodedSignal: DecodedCompanionSignal? = null,
    val lastIssuedApprovalCode: String? = null,
    val companionErrorRes: Int? = null,
    val scrollToDopamineSignal: Int = 0,
    val openLockdownAppsDialogSignal: Int = 0,
)

data class ShieldUiState(
    val isFortress: Boolean,
    val sdkInt: Int,
    val isZeroCloud: Boolean,
    val purityPercent: Int,
    val policyStatus: FortressPolicyStatus,
    val tamperReport: TamperReport,
    val grayscaleState: GrayscaleShieldState,
    val genderVisionState: GenderVisionShieldState = GenderVisionShieldState(),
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
    private val genderVisionEngine: GenderVisionEngine = GenderVisionEngine.create(application),
    private val lockdownTimeProvider: LocalTimeOfDayProvider = NtpBackedTimeOfDayProvider(SntpTimeVerifier()),
    private val elapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
    private val vpnRunningReader: () -> Boolean = { VpnShieldController.state.value.isRunning },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val companionGate: CompanionCooldownGate = CompanionCooldownGate(
        cooldownLockManager = cooldownManager,
        gateStore = SharedPrefsCompanionGateStore(application),
        challengeIdGenerator = { CompanionApprovalCodeGenerator.generateChallengeId() },
    ),
    private val vaultOpener: (suspend (Context, LocalStorageConfig) -> HisnRecoveryVault)? = { ctx, cfg ->
        HisnRecoveryVault.openEncrypted(ctx, cfg)
    },
    private val todayEpochDayProvider: () -> Long = { LocalDate.now().toEpochDay() },
    private val currentHourProvider: () -> Int = { LocalTime.now().hour },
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
    private var vaultOpenJob: Job? = null
    private val vaultObservers = mutableListOf<Job>()
    private var feedbackResetJob: Job? = null

    @Volatile
    private var recoveryVault: HisnRecoveryVault? = null

    @Volatile
    private var modificationWindowUntilElapsedMs: Long? = null

    @Volatile
    private var pendingRemovalPackage: String? = null

    @Volatile
    private var pendingGenderTarget: GenderTarget? = null

    @Volatile
    private var pendingGenderExcludedPackage: String? = null

    private val _phase2State = MutableStateFlow(Phase2UiState())
    val phase2State: StateFlow<Phase2UiState> = _phase2State.asStateFlow()

    private val _dayRefreshSignal = MutableStateFlow(0L)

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
            genderVisionState = genderVisionEngine.state.value,
        ),
    )
    val uiState: StateFlow<ShieldUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            genderVisionEngine.state.collect { gvState ->
                _uiState.update { it.copy(genderVisionState = gvState) }
            }
        }
        refreshAllStatuses()
        openRecoveryVault()
    }

    fun retryOpenRecoveryVault() {
        openRecoveryVault()
    }

    private fun openRecoveryVault() {
        val opener = vaultOpener ?: return
        if (recoveryVault != null) return
        vaultOpenJob?.cancel()
        vaultOpenJob = viewModelScope.launch {
            _phase2State.update { it.copy(vaultErrorRes = null) }
            val result = withContext(ioDispatcher) {
                runCatching { opener(appContext, storage) }
            }
            result.onSuccess { vault ->
                recoveryVault = vault
                _phase2State.update { it.copy(isDbReady = true, vaultErrorRes = null) }
                attachVaultObservers(vault)
            }.onFailure {
                _phase2State.update { it.copy(isDbReady = false, vaultErrorRes = R.string.recovery_db_error) }
            }
        }
    }

    private fun attachVaultObservers(vault: HisnRecoveryVault) {
        vaultObservers.forEach { it.cancel() }
        vaultObservers.clear()

        vaultObservers += viewModelScope.launch {
            vault.purityAndTriggerRepository
                .observePuritySummary(
                    todayEpochDayProvider = todayEpochDayProvider,
                    dayChangeSignal = kotlinx.coroutines.flow.flow {
                        _dayRefreshSignal.collect { emit(Unit) }
                    },
                )
                .collect { summary ->
                    _phase2State.update { it.copy(puritySummary = summary) }
                }
        }
        vaultObservers += viewModelScope.launch {
            vault.purityAndTriggerRepository
                .observeTriggerInsights()
                .collect { report ->
                    _phase2State.update { it.copy(triggerInsights = report) }
                }
        }
        vaultObservers += viewModelScope.launch {
            vault.dopamineTawbahRepository
                .observeAlternatives()
                .collect { items ->
                    _phase2State.update { it.copy(alternatives = items) }
                }
        }
        vaultObservers += viewModelScope.launch {
            vault.dopamineTawbahRepository
                .observeEmergencyRescueTop3()
                .collect { top3 ->
                    _phase2State.update { it.copy(rescueTop3 = top3) }
                }
        }
        vaultObservers += viewModelScope.launch {
            vault.companionRepository
                .observeStatus()
                .collect { status ->
                    val pairingCode = withContext(ioDispatcher) {
                        runCatching { vault.companionRepository.currentPairingCodeOrNull() }.getOrNull()
                    }
                    syncCompanionGateRequirement(status.requireApprovalForUnlock)
                    _phase2State.update {
                        it.copy(
                            pairingStatus = status,
                            currentPairingCode = pairingCode,
                        )
                    }
                }
        }
    }

    private fun syncCompanionGateRequirement(required: Boolean) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    if (required) {
                        companionGate.setApprovalRequired(true)
                    } else if (companionGate.isApprovalRequired()) {
                        // Only turn off the gate when trusted DB state is unpaired/disabled and cooldown isn't locked
                        companionGate.tryDisableApproval(allowBypassCooldown = isModificationWindowActive())
                    }
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    override fun onCleared() {
        vaultOpenJob?.cancel()
        vaultObservers.forEach { it.cancel() }
        vaultObservers.clear()
        recoveryVault?.close()
        recoveryVault = null
        super.onCleared()
    }

    fun refreshAllStatuses() {
        _dayRefreshSignal.update { it + 1L }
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
        val genderVision = genderVisionEngine.syncWithSystemState()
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
            genderVisionState = genderVision,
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
                genderVisionState = snapshot.genderVisionState,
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

    private fun executeWeakeningOrGateCooldown(
        action: CooldownProtectedAction,
        onBeforeRequestCooldown: () -> Unit = {},
        performWeakening: () -> Unit,
    ): Int? {
        if (isModificationWindowActive()) {
            performWeakening()
            return null
        }
        val current = cooldownManager.inspectStatus()
        if (current is CooldownLockStatus.ReadyToApply &&
            current.action == action &&
            !companionGate.isApprovalRequired()
        ) {
            cooldownManager.consumeReadyUnlock()
            performWeakening()
            return null
        }
        if (current is CooldownLockStatus.ReadyToApply && companionGate.isApprovalRequired()) {
            return R.string.cooldown_unlock_code_required
        }
        onBeforeRequestCooldown()
        cooldownManager.requestUnlock(
            action = action,
            durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
        )
        return null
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
                val (msgRes, snapshot) = withContext(ioDispatcher) {
                    val msg = executeWeakeningOrGateCooldown(CooldownProtectedAction.DISABLE_VPN) {
                        tamperStateStore.setVpnExpectedActive(false)
                        VpnShieldController.stopShield(appContext)
                    }
                    msg to collectSnapshot()
                }
                if (msgRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = msgRes) }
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
                val (msgRes, snapshot) = withContext(ioDispatcher) {
                    val currentlyActive = grayscaleEngine.state.value.isGrayscaleEnabled
                    val msg = if (!currentlyActive) {
                        grayscaleEngine.setGrayscaleEnabled(true)
                        null
                    } else {
                        executeWeakeningOrGateCooldown(CooldownProtectedAction.DISABLE_GRAYSCALE) {
                            grayscaleEngine.setGrayscaleEnabled(false)
                        }
                    }
                    msg to collectSnapshot()
                }
                if (msgRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = msgRes) }
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun openAccessibilitySettingsIntent(): Intent =
        GrayscaleModeEngine.accessibilitySettingsIntent()

    // --- Universal Gender Vision Shield (Phase 3, FR-06, ADR-004) ---

    fun onRequestStartGenderVision(
        launchOverlayPermission: (Intent) -> Unit,
        launchCaptureConsent: (Intent) -> Unit,
    ) {
        viewModelScope.launch {
            actionMutex.withLock {
                val (overlayIntent, consentIntent, snapshot) = withContext(ioDispatcher) {
                    genderVisionEngine.markDesiredEnabledForSetup()
                    val overlay = if (!genderVisionEngine.isOverlayPermissionGranted()) {
                        genderVisionEngine.createOverlayPermissionIntent()
                    } else {
                        null
                    }
                    val consent = if (overlay == null) {
                        genderVisionEngine.createScreenCaptureConsentIntent()
                    } else {
                        null
                    }
                    Triple(overlay, consent, collectSnapshot())
                }
                applySnapshot(snapshot)
                if (overlayIntent != null) {
                    launchOverlayPermission(overlayIntent)
                } else if (consentIntent != null) {
                    launchCaptureConsent(consentIntent)
                }
            }
        }
    }

    fun onScreenCaptureConsentResult(resultCode: Int, data: Intent?) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    genderVisionEngine.startWithCaptureConsent(resultCode, data)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onStopGenderVision() {
        viewModelScope.launch {
            actionMutex.withLock {
                val (msgRes, snapshot) = withContext(ioDispatcher) {
                    val current = genderVisionEngine.state.value
                    val msg = if (!current.isActive) {
                        pendingGenderTarget = null
                        pendingGenderExcludedPackage = null
                        genderVisionEngine.stopGenderShield()
                        null
                    } else {
                        executeWeakeningOrGateCooldown(
                            action = CooldownProtectedAction.DISABLE_GENDER_VISION,
                            onBeforeRequestCooldown = {
                                pendingGenderTarget = null
                                pendingGenderExcludedPackage = null
                            },
                        ) {
                            genderVisionEngine.stopGenderShield()
                        }
                    }
                    msg to collectSnapshot()
                }
                if (msgRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = msgRes) }
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onSelectGenderTarget(target: GenderTarget) {
        viewModelScope.launch {
            actionMutex.withLock {
                val (msgRes, snapshot) = withContext(ioDispatcher) {
                    val current = genderVisionEngine.state.value
                    val isNarrowingFromBoth = current.isActive &&
                        current.target == GenderTarget.BOTH &&
                        target != GenderTarget.BOTH
                    val msg = if (!isNarrowingFromBoth) {
                        genderVisionEngine.setTarget(target)
                        null
                    } else {
                        executeWeakeningOrGateCooldown(
                            action = CooldownProtectedAction.DISABLE_GENDER_VISION,
                            onBeforeRequestCooldown = {
                                pendingGenderTarget = target
                                pendingGenderExcludedPackage = null
                            },
                        ) {
                            pendingGenderTarget = null
                            genderVisionEngine.setTarget(target)
                        }
                    }
                    msg to collectSnapshot()
                }
                if (msgRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = msgRes) }
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onSelectVisionBlurStyle(style: VisionBlurStyle) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    genderVisionEngine.setBlurStyle(style)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onSetVisionBlurAmountPx(amountPx: Int) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    genderVisionEngine.setBlurAmountPx(amountPx)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onSetVisionStrictnessPercent(percent: Int) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    genderVisionEngine.setStrictnessPercent(percent)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onSetVisionGrayscaleBlur(enabled: Boolean) {
        viewModelScope.launch {
            actionMutex.withLock {
                val snapshot = withContext(ioDispatcher) {
                    genderVisionEngine.setGrayscaleBlur(enabled)
                    collectSnapshot()
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun onToggleGenderExcludedApp(packageName: String) {
        viewModelScope.launch {
            actionMutex.withLock {
                val (msgRes, snapshot) = withContext(ioDispatcher) {
                    val current = genderVisionEngine.state.value
                    val excluded = (current.appScope as? VisionAppScope.ExcludePackages)
                        ?.excluded
                        .orEmpty()
                    val msg = if (packageName in excluded) {
                        val updated = excluded - packageName
                        genderVisionEngine.updateAppScope(
                            if (updated.isEmpty()) VisionAppScope.AllApps else VisionAppScope.ExcludePackages(updated),
                        )
                        null
                    } else if (!current.isActive) {
                        genderVisionEngine.updateAppScope(VisionAppScope.ExcludePackages(excluded + packageName))
                        null
                    } else {
                        executeWeakeningOrGateCooldown(
                            action = CooldownProtectedAction.DISABLE_GENDER_VISION,
                            onBeforeRequestCooldown = {
                                pendingGenderExcludedPackage = packageName
                                pendingGenderTarget = null
                            },
                        ) {
                            pendingGenderExcludedPackage = null
                            genderVisionEngine.updateAppScope(VisionAppScope.ExcludePackages(excluded + packageName))
                        }
                    }
                    msg to collectSnapshot()
                }
                if (msgRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = msgRes) }
                }
                applySnapshot(snapshot)
            }
        }
    }

    /**
     * Enables Scheduled Lockdown immediately (safe direction), or gates disabling behind CooldownLockManager.
     */
    fun onToggleLockdown() {
        viewModelScope.launch {
            actionMutex.withLock {
                val (msgRes, snapshot) = withContext(ioDispatcher) {
                    val currentWindow = lockdownStore.load()
                    val msg = if (!currentWindow.enabled) {
                        lockdownStore.save(currentWindow.copy(enabled = true))
                        null
                    } else {
                        executeWeakeningOrGateCooldown(CooldownProtectedAction.DISABLE_LOCKDOWN) {
                            lockdownStore.save(currentWindow.copy(enabled = false))
                        }
                    }
                    msg to collectSnapshot()
                }
                if (msgRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = msgRes) }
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
                val (msgRes, snapshot) = withContext(ioDispatcher) {
                    if (ScheduledLockdownEngine.isNeverSuspendablePackage(appContext, packageName)) {
                        return@withContext null to collectSnapshot()
                    }
                    val currentWindow = lockdownStore.load()
                    val msg = if (packageName !in currentWindow.targetPackages) {
                        lockdownStore.save(
                            currentWindow.copy(targetPackages = currentWindow.targetPackages + packageName),
                        )
                        null
                    } else if (!currentWindow.enabled) {
                        lockdownStore.save(
                            currentWindow.copy(targetPackages = currentWindow.targetPackages - packageName),
                        )
                        null
                    } else {
                        executeWeakeningOrGateCooldown(
                            action = CooldownProtectedAction.EDIT_BLOCKLIST,
                            onBeforeRequestCooldown = { pendingRemovalPackage = packageName },
                        ) {
                            pendingRemovalPackage = null
                            lockdownStore.save(
                                currentWindow.copy(targetPackages = currentWindow.targetPackages - packageName),
                            )
                        }
                    }
                    msg to collectSnapshot()
                }
                if (msgRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = msgRes) }
                }
                applySnapshot(snapshot)
            }
        }
    }

    fun setRequireCompanionApproval(required: Boolean) {
        onToggleRequireCompanionApproval(required)
    }

    fun onToggleRequireCompanionApproval(required: Boolean) {
        viewModelScope.launch {
            actionMutex.withLock {
                val (errorRes, snapshot) = withContext(ioDispatcher) {
                    val vault = recoveryVault
                    if (required) {
                        vault?.companionRepository?.setRequireApprovalForUnlock(true)
                        companionGate.setApprovalRequired(true)
                        null to collectSnapshot()
                    } else if (!companionGate.isApprovalRequired() || isModificationWindowActive()) {
                        vault?.companionRepository?.setRequireApprovalForUnlock(false)
                        companionGate.tryDisableApproval(allowBypassCooldown = true)
                        null to collectSnapshot()
                    } else {
                        companionGate.requestUnlockWithChallenge(
                            action = CooldownProtectedAction.WEAKEN_SHIELD,
                            durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                        )
                        R.string.companion_disable_requires_cooldown to collectSnapshot()
                    }
                }
                _phase2State.update { it.copy(companionErrorRes = errorRes) }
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
                    pendingGenderTarget = null
                    pendingGenderExcludedPackage = null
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
        verifier: ApprovalCodeVerifier? = null,
    ) {
        viewModelScope.launch {
            actionMutex.withLock {
                val effectiveVerifier = verifier ?: ApprovalCodeVerifier { challengeId, code ->
                    recoveryVault?.companionRepository?.verifyApprovalCode(challengeId, code) == true
                }
                val (messageRes, snapshot) = withContext(ioDispatcher) {
                    val result = companionGate.attemptCompleteUnlock(submittedCode, effectiveVerifier)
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
     * Never bypasses Silent Companion 6-digit verification when companion approval is required.
     */
    fun onExecuteApprovedCooldown() {
        viewModelScope.launch {
            actionMutex.withLock {
                val (messageRes, snapshot) = withContext(ioDispatcher) {
                    if (companionGate.isApprovalRequired()) {
                        R.string.cooldown_unlock_code_required to collectSnapshot()
                    } else {
                        val approvedAction = cooldownManager.consumeReadyUnlock()
                        if (approvedAction != null) {
                            applyApprovedCooldownAction(approvedAction)
                        }
                        null to collectSnapshot()
                    }
                }
                if (messageRes != null) {
                    _uiState.update { it.copy(cooldownUnlockMessageRes = messageRes) }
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
            CooldownProtectedAction.DISABLE_GENDER_VISION -> {
                val exclPkg = pendingGenderExcludedPackage
                val targetOverride = pendingGenderTarget
                pendingGenderExcludedPackage = null
                pendingGenderTarget = null
                when {
                    exclPkg != null -> {
                        val currentExcluded = (genderVisionEngine.state.value.appScope as? VisionAppScope.ExcludePackages)
                            ?.excluded
                            .orEmpty()
                        genderVisionEngine.updateAppScope(VisionAppScope.ExcludePackages(currentExcluded + exclPkg))
                    }
                    targetOverride != null -> {
                        genderVisionEngine.setTarget(targetOverride)
                    }
                    else -> {
                        genderVisionEngine.stopGenderShield()
                    }
                }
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

    // --- Phase 2 Navigation, Recovery, Tawbah & Silent Companion Actions ---

    fun onSelectTab(tab: HisnTab) {
        _phase2State.update {
            it.copy(
                selectedTab = tab,
                triggerSavedFeedbackVisible = false,
                purityFeedbackRes = null,
                dopamineErrorRes = null,
            )
        }
    }

    fun onRecordCleanDay() {
        val repo = recoveryVault?.purityAndTriggerRepository ?: return
        viewModelScope.launch {
            val isClean = withContext(ioDispatcher) {
                repo.recordCleanDay(todayEpochDayProvider())
            }
            _phase2State.update {
                it.copy(
                    purityFeedbackRes = if (isClean) {
                        R.string.purity_clean_day_saved
                    } else {
                        R.string.purity_day_already_slipped
                    },
                )
            }
        }
    }

    fun onRecordUrgeOvercome() {
        val repo = recoveryVault?.purityAndTriggerRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            repo.recordUrgeOvercome(todayEpochDayProvider())
        }
    }

    fun onSaveTrigger(
        emotion: TriggerEmotion,
        source: TriggerSourceCategory,
        outcome: TriggerOutcome,
    ) {
        val repo = recoveryVault?.purityAndTriggerRepository ?: return
        viewModelScope.launch {
            withContext(ioDispatcher) {
                repo.logTrigger(
                    TriggerLogEntry(
                        epochDay = todayEpochDayProvider(),
                        hourOfDay = currentHourProvider(),
                        emotion = emotion,
                        source = source,
                        outcome = outcome,
                    ),
                )
            }
            _phase2State.update { it.copy(triggerSavedFeedbackVisible = true) }
            feedbackResetJob?.cancel()
            feedbackResetJob = viewModelScope.launch {
                delay(3_500L)
                _phase2State.update { it.copy(triggerSavedFeedbackVisible = false) }
            }
        }
    }

    fun onApplyRecommendation(
        recommendation: ProactiveRecommendation,
        launchVpnConsent: (Intent) -> Unit,
    ) {
        when (recommendation) {
            ProactiveRecommendation.ENABLE_DARK_HOURS_LOCKDOWN -> {
                enableLockdownFromRecovery()
                val shouldOpenAppPicker = _uiState.value.lockdownWindow.targetPackages.isEmpty()
                _phase2State.update {
                    it.copy(
                        selectedTab = HisnTab.SHIELD,
                        openLockdownAppsDialogSignal = if (shouldOpenAppPicker) {
                            it.openLockdownAppsDialogSignal + 1
                        } else {
                            it.openLockdownAppsDialogSignal
                        },
                    )
                }
            }
            ProactiveRecommendation.ENABLE_GRAYSCALE_SHIELD -> {
                enableGrayscaleFromRecovery()
                _phase2State.update { it.copy(selectedTab = HisnTab.SHIELD) }
            }
            ProactiveRecommendation.STRENGTHEN_NETWORK_SHIELD -> {
                if (!vpnRunningReader()) {
                    onToggleVpn(launchVpnConsent)
                }
                _phase2State.update { it.copy(selectedTab = HisnTab.SHIELD) }
            }
            ProactiveRecommendation.USE_RESCUE_BREATHING_90S -> {
                onStartRescue(RescueMode.BREATHING_4_7_8)
            }
            ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES -> {
                _phase2State.update {
                    it.copy(scrollToDopamineSignal = it.scrollToDopamineSignal + 1)
                }
            }
        }
    }

    fun onAddCustomAlternative(title: String) {
        val repo = recoveryVault?.dopamineTawbahRepository ?: return
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching { repo.addCustomAlternative(title) }
            }
            _phase2State.update {
                it.copy(
                    dopamineErrorRes = if (result.isFailure) R.string.dopamine_invalid_input_error else null,
                )
            }
        }
    }

    fun onToggleAlternative(id: Long, isActive: Boolean) {
        val repo = recoveryVault?.dopamineTawbahRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            repo.toggleAlternative(id, isActive)
        }
    }

    fun onDeleteCustomAlternative(id: Long) {
        val repo = recoveryVault?.dopamineTawbahRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            repo.deleteCustomAlternative(id)
        }
    }

    fun onMarkAlternativeUsed(id: Long) {
        val repo = recoveryVault?.dopamineTawbahRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            repo.markAlternativeUsed(id)
        }
    }

    fun onStartTawbahFlow() {
        _phase2State.update {
            it.copy(
                activeTawbahSession = TawbahFlowEngine.start(),
                tawbahErrorRes = null,
            )
        }
    }

    fun onAcknowledgeTawbahIdentity() {
        _phase2State.update { state ->
            val current = state.activeTawbahSession ?: return@update state
            state.copy(activeTawbahSession = TawbahFlowEngine.acknowledgeIdentitySeparation(current))
        }
    }

    fun onConfirmTawbahRepentance(prayedTwoRakaat: Boolean) {
        _phase2State.update { state ->
            val current = state.activeTawbahSession ?: return@update state
            state.copy(activeTawbahSession = TawbahFlowEngine.confirmRepentanceReminder(current, prayedTwoRakaat))
        }
    }

    fun onSelectTawbahGap(gap: SecurityGapType) {
        _phase2State.update { state ->
            val current = state.activeTawbahSession ?: return@update state
            state.copy(activeTawbahSession = TawbahFlowEngine.selectSecurityGap(current, gap))
        }
    }

    fun onGoBackTawbahStep() {
        _phase2State.update { state ->
            val current = state.activeTawbahSession ?: return@update state
            state.copy(activeTawbahSession = TawbahFlowEngine.goBack(current))
        }
    }

    fun onCancelTawbahFlow() {
        _phase2State.update { it.copy(activeTawbahSession = null, tawbahErrorRes = null) }
    }

    fun onCompleteTawbahFlow(launchVpnConsent: (Intent) -> Unit) {
        val repo = recoveryVault?.dopamineTawbahRepository ?: return
        val session = _phase2State.value.activeTawbahSession ?: return
        val action = session.recommendedClosure
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    repo.completeTawbahSession(
                        epochDay = todayEpochDayProvider(),
                        state = session,
                    )
                }
            }
            if (result.isFailure) {
                _phase2State.update { it.copy(tawbahErrorRes = R.string.tawbah_save_error) }
                return@launch
            }
            _phase2State.update { it.copy(activeTawbahSession = null, tawbahErrorRes = null) }
            when (action) {
                GapClosureAction.ENABLE_DARK_HOURS_LOCKDOWN -> {
                    enableLockdownFromRecovery()
                    val shouldOpenAppPicker = _uiState.value.lockdownWindow.targetPackages.isEmpty()
                    _phase2State.update {
                        it.copy(
                            selectedTab = HisnTab.SHIELD,
                            openLockdownAppsDialogSignal = if (shouldOpenAppPicker) {
                                it.openLockdownAppsDialogSignal + 1
                            } else {
                                it.openLockdownAppsDialogSignal
                            },
                        )
                    }
                }
                GapClosureAction.ENABLE_GRAYSCALE_SHIELD -> {
                    enableGrayscaleFromRecovery()
                    _phase2State.update { it.copy(selectedTab = HisnTab.SHIELD) }
                }
                GapClosureAction.ACTIVATE_NETWORK_SHIELD -> {
                    if (!vpnRunningReader()) {
                        onToggleVpn(launchVpnConsent)
                    }
                    _phase2State.update { it.copy(selectedTab = HisnTab.SHIELD) }
                }
                GapClosureAction.STRENGTHEN_COOLDOWN_LOCK -> {
                    if (_uiState.value.cooldownStatus is CooldownLockStatus.Idle) {
                        onStartCooldown24h()
                    }
                    _phase2State.update { it.copy(selectedTab = HisnTab.SHIELD) }
                }
                GapClosureAction.USE_RESCUE_AND_REST -> {
                    onStartRescue(RescueMode.BREATHING_4_7_8)
                }
                GapClosureAction.ADD_DOPAMINE_ALTERNATIVE, null -> {
                    _phase2State.update {
                        it.copy(
                            selectedTab = HisnTab.RECOVERY,
                            scrollToDopamineSignal = it.scrollToDopamineSignal + 1,
                        )
                    }
                }
            }
        }
    }

    fun onGenerateCompanionPairing() {
        val repo = recoveryVault?.companionRepository ?: return
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching { repo.generateNewPairing() }
            }
            result.onSuccess { code ->
                _phase2State.update {
                    it.copy(
                        currentPairingCode = code,
                        companionErrorRes = null,
                    )
                }
            }.onFailure { err ->
                _phase2State.update { it.copy(companionErrorRes = mapCompanionError(err)) }
            }
        }
    }

    fun onPairWithCode(code: String) {
        val repo = recoveryVault?.companionRepository ?: return
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching { repo.pairWithCode(code) }
            }
            result.onSuccess {
                val refreshedCode = withContext(ioDispatcher) {
                    runCatching { repo.currentPairingCodeOrNull() }.getOrNull()
                }
                _phase2State.update {
                    it.copy(
                        currentPairingCode = refreshedCode,
                        companionErrorRes = null,
                    )
                }
            }.onFailure {
                _phase2State.update { it.copy(companionErrorRes = R.string.companion_error_invalid_pairing_code) }
            }
        }
    }

    fun onUnpairCompanion() {
        val repo = recoveryVault?.companionRepository ?: return
        viewModelScope.launch {
            actionMutex.withLock {
                val (allowed, snapshot) = withContext(ioDispatcher) {
                    if (companionGate.isApprovalRequired() && !isModificationWindowActive()) {
                        companionGate.requestUnlockWithChallenge(
                            action = CooldownProtectedAction.WEAKEN_SHIELD,
                            durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                        )
                        false to collectSnapshot()
                    } else {
                        repo.unpair()
                        companionGate.tryDisableApproval(allowBypassCooldown = true)
                        true to collectSnapshot()
                    }
                }
                applySnapshot(snapshot)
                if (allowed) {
                    _phase2State.update {
                        it.copy(
                            currentPairingCode = null,
                            lastGeneratedSignal = null,
                            lastDecodedSignal = null,
                            lastIssuedApprovalCode = null,
                            companionErrorRes = null,
                        )
                    }
                } else {
                    _phase2State.update {
                        it.copy(companionErrorRes = R.string.companion_disable_requires_cooldown)
                    }
                }
            }
        }
    }

    fun onEmitCompanionSignal(signalType: CompanionSignalType) {
        val repo = recoveryVault?.companionRepository ?: return
        viewModelScope.launch {
            val activeChallenge = _uiState.value.activeChallengeId
            val result = withContext(ioDispatcher) {
                runCatching {
                    val challenge = if (signalType == CompanionSignalType.UNLOCK_APPROVAL_REQUEST &&
                        activeChallenge > 0
                    ) {
                        activeChallenge
                    } else {
                        0
                    }
                    repo.emitSymbolicSignal(signalType, challenge)
                }
            }
            result.onSuccess { signal ->
                _phase2State.update {
                    it.copy(
                        lastGeneratedSignal = signal,
                        companionErrorRes = null,
                    )
                }
            }.onFailure { err ->
                _phase2State.update { it.copy(companionErrorRes = mapCompanionError(err)) }
            }
        }
    }

    fun onDecryptCompanionToken(token: String) {
        val repo = recoveryVault?.companionRepository ?: return
        if (_phase2State.value.pairingStatus.requireApprovalForUnlock) {
            _phase2State.update {
                it.copy(companionErrorRes = R.string.companion_decoder_locked_notice)
            }
            return
        }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val decoded = repo.decryptIncomingToken(token)
                    val approval = if (decoded.challengeId > 0) {
                        repo.deriveApprovalCodeForCompanion(decoded.challengeId)
                    } else {
                        null
                    }
                    decoded to approval
                }
            }
            result.onSuccess { (decoded, approval) ->
                _phase2State.update {
                    it.copy(
                        lastDecodedSignal = decoded,
                        lastIssuedApprovalCode = approval,
                        companionErrorRes = null,
                    )
                }
            }.onFailure { err ->
                _phase2State.update { it.copy(companionErrorRes = mapCompanionError(err)) }
            }
        }
    }

    private fun mapCompanionError(err: Throwable): Int {
        val msg = err.message.orEmpty()
        return when {
            msg.contains("not paired", ignoreCase = true) -> R.string.companion_error_not_paired
            msg.contains("pairing code", ignoreCase = true) -> R.string.companion_error_invalid_pairing_code
            msg.contains("token", ignoreCase = true) ||
                msg.contains("Packet", ignoreCase = true) ||
                msg.contains("sequence", ignoreCase = true) ||
                msg.contains("fingerprint", ignoreCase = true) ||
                msg.contains("Reflected", ignoreCase = true) ||
                err is javax.crypto.AEADBadTagException -> R.string.companion_error_invalid_token
            else -> R.string.companion_error_generic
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
        val genderVisionState: GenderVisionShieldState,
        val requireCompanionApproval: Boolean,
        val activeChallengeId: Int,
    )

    companion object {
        const val MODIFICATION_WINDOW_MS: Long = 15L * 60L * 1000L
    }
}
