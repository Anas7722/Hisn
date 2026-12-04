package org.hisn.app

import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.hisn.app.ui.CompanionTabScreen
import org.hisn.app.ui.RecoveryTabScreen
import org.hisn.app.ui.TawbahFlowScreen
import org.hisn.app.ui.resolveLabel
import org.hisn.core.data.HisnRecoveryVault
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.data.repository.CompanionPairingStatus
import org.hisn.core.data.repository.GeneratedZeroKnowledgeSignal
import org.hisn.core.engine.SupportedApiRange
import org.hisn.core.engine.TierCapabilitiesProvider
import org.hisn.core.engine.cooldown.CompanionCooldownGate
import org.hisn.core.engine.cooldown.CompanionUnlockAttemptResult
import org.hisn.core.engine.cooldown.CooldownLockManager
import org.hisn.core.engine.cooldown.CooldownLockStatus
import org.hisn.core.engine.cooldown.CooldownProtectedAction
import org.hisn.core.engine.cooldown.SharedPrefsCompanionGateStore
import org.hisn.core.engine.lockdown.LockdownWindow
import org.hisn.core.engine.lockdown.ScheduledLockdownEngine
import org.hisn.core.engine.policy.FortressPolicyControllerProvider
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.policy.PolicyApplyResult
import org.hisn.core.engine.tamper.TamperDetector
import org.hisn.core.engine.tamper.TamperReport
import org.hisn.core.engine.vpn.VpnShieldController
import org.hisn.core.engine.vpn.VpnShieldState
import org.hisn.recovery.domain.BreathingPhase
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
import org.hisn.recovery.domain.TawbahFlowEngine
import org.hisn.recovery.domain.TawbahSessionState
import org.hisn.recovery.domain.TriggerInsightReport
import org.hisn.recovery.domain.TriggerLogEntry
import org.hisn.recovery.domain.companion.CompanionApprovalCodeGenerator
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.recovery.domain.companion.DecodedCompanionSignal
import org.hisn.vision.shield.GrayscaleActivationMode
import org.hisn.vision.shield.GrayscaleModeEngine
import org.hisn.vision.shield.GrayscaleShieldState
import java.time.LocalDate
import java.time.LocalTime

sealed interface SpikeFeedback {
    data object Applied : SpikeFeedback
    data class Partial(val appliedCount: Int, val failedCount: Int) : SpikeFeedback
    data object NotDeviceOwner : SpikeFeedback
    data object StandardFlavor : SpikeFeedback
    data object Failed : SpikeFeedback
}

enum class HisnTab {
    SHIELD,
    RECOVERY,
    COMPANION,
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tier = TierCapabilitiesProvider.current()
        val storage = LocalStorageConfig()
        val policyController = FortressPolicyControllerProvider.create()
        val cooldownManager = CooldownLockManager.create(applicationContext)
        val companionGate = CompanionCooldownGate(
            cooldownLockManager = cooldownManager,
            gateStore = SharedPrefsCompanionGateStore(applicationContext),
            challengeIdGenerator = { CompanionApprovalCodeGenerator.generateChallengeId() },
        )
        val grayscaleEngine = GrayscaleModeEngine(
            systemBackend = { enabled ->
                policyController.setSystemGrayscale(applicationContext, enabled) is PolicyApplyResult.Applied
            },
        )

        setContent {
            val scope = rememberCoroutineScope()
            val lifecycleOwner = LocalLifecycleOwner.current
            val vpnState by VpnShieldController.state.collectAsState()
            val grayscaleState by grayscaleEngine.state.collectAsState()

            var selectedTab by remember { mutableStateOf(HisnTab.SHIELD) }
            var phase2Container by remember { mutableStateOf<HisnRecoveryVault?>(null) }

            LaunchedEffect(Unit) {
                val container = withContext(Dispatchers.IO) {
                    HisnRecoveryVault.openEncrypted(
                        context = applicationContext,
                        config = storage,
                    )
                }
                phase2Container = container
            }

            DisposableEffect(Unit) {
                onDispose {
                    phase2Container?.close()
                }
            }

            val defaultPuritySummary = remember {
                PuritySummary(
                    window30Percent = 100,
                    window90Percent = 100,
                    cleanDaysIn30 = 0,
                    trackedDaysIn30 = 0,
                    cleanDaysIn90 = 0,
                    trackedDaysIn90 = 0,
                    totalUrgesOvercome = 0,
                    compassionTier = PurityCompassionTier.FRESH_START,
                )
            }
            val defaultTriggerInsights = remember {
                TriggerInsightReport(
                    totalEntries = 0,
                    urgesOvercomeCount = 0,
                    slipsCount = 0,
                    resistanceRatePercent = 100,
                    dominantTimeBucket = null,
                    dominantEmotion = null,
                    dominantSource = null,
                    recommendations = emptyList(),
                )
            }
            val defaultPairingStatus = remember {
                CompanionPairingStatus(
                    isPaired = false,
                    pairFingerprintHex = "",
                    requireApprovalForUnlock = false,
                    lastOutboundSequence = 0,
                    lastInboundSequence = 0,
                )
            }

            val puritySummary by remember(phase2Container) {
                phase2Container?.purityAndTriggerRepository?.observePuritySummary {
                    LocalDate.now().toEpochDay()
                } ?: flowOf(defaultPuritySummary)
            }.collectAsState(initial = defaultPuritySummary)

            val triggerInsights by remember(phase2Container) {
                phase2Container?.purityAndTriggerRepository?.observeTriggerInsights()
                    ?: flowOf(defaultTriggerInsights)
            }.collectAsState(initial = defaultTriggerInsights)

            val alternatives by remember(phase2Container) {
                phase2Container?.dopamineTawbahRepository?.observeAlternatives()
                    ?: flowOf(DopamineAlternativesEngine.defaultPresets())
            }.collectAsState(initial = DopamineAlternativesEngine.defaultPresets())

            val rescueTop3 by remember(phase2Container) {
                phase2Container?.dopamineTawbahRepository?.observeEmergencyRescueTop3()
                    ?: flowOf(DopamineAlternativesEngine.defaultPresets().take(3))
            }.collectAsState(initial = DopamineAlternativesEngine.defaultPresets().take(3))

            val pairingStatus by remember(phase2Container) {
                phase2Container?.companionRepository?.observeStatus()
                    ?: flowOf(defaultPairingStatus)
            }.collectAsState(initial = defaultPairingStatus)

            var policyStatus by remember {
                mutableStateOf(
                    FortressPolicyStatus(
                        isFortressFlavor = tier.deviceOwnerSupported,
                        isDeviceOwnerActive = false,
                        isSafeBootDisallowed = false,
                        isProfileIsolationEnforced = false,
                        sdkInt = Build.VERSION.SDK_INT,
                    ),
                )
            }
            var tamperReport by remember {
                mutableStateOf(TamperReport(emptySet(), 0, 0, Build.VERSION.SDK_INT))
            }
            var cooldownStatus by remember { mutableStateOf<CooldownLockStatus>(CooldownLockStatus.Idle) }
            var activeChallengeId by remember { mutableStateOf(0) }
            var cooldownUnlockMessageRes by remember { mutableStateOf<Int?>(null) }
            var lockdownWindow by remember { mutableStateOf(LockdownWindow()) }
            var isLockdownActiveNow by remember { mutableStateOf(false) }
            var applyFeedback by remember { mutableStateOf<SpikeFeedback?>(null) }
            var activeRescueSession by remember { mutableStateOf<RescueSessionState?>(null) }
            var activeTawbahSession by remember { mutableStateOf<TawbahSessionState?>(null) }
            var triggerSavedFeedback by remember { mutableStateOf(false) }

            var currentPairingCode by remember { mutableStateOf<String?>(null) }
            var lastGeneratedSignal by remember { mutableStateOf<GeneratedZeroKnowledgeSignal?>(null) }
            var lastDecodedSignal by remember { mutableStateOf<DecodedCompanionSignal?>(null) }
            var lastIssuedApprovalCode by remember { mutableStateOf<String?>(null) }
            var companionError by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(phase2Container, pairingStatus.isPaired) {
                val repo = phase2Container?.companionRepository ?: return@LaunchedEffect
                currentPairingCode = withContext(Dispatchers.IO) { repo.currentPairingCodeOrNull() }
                companionGate.setApprovalRequired(pairingStatus.requireApprovalForUnlock)
            }

            val vpnConsentLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                if (result.resultCode == Activity.RESULT_OK) {
                    VpnShieldController.startShield(applicationContext)
                }
            }

            fun startVpnShield() {
                val consent = VpnShieldController.prepareConsentIntent(applicationContext)
                if (consent != null) {
                    vpnConsentLauncher.launch(consent)
                } else {
                    VpnShieldController.startShield(applicationContext)
                }
            }

            fun refreshAllStatusesAsync() {
                scope.launch {
                    val (status, tamper, cooldown, lockdownNow) = withContext(Dispatchers.IO) {
                        val s = policyController.inspectStatus(applicationContext)
                        val t = TamperDetector.inspectDevice(
                            context = applicationContext,
                            policyStatus = s,
                            lastRecordedBootCount = null,
                            vpnExpectedActive = vpnState.isRunning,
                            vpnCurrentlyActive = vpnState.isRunning,
                        )
                        val c = cooldownManager.inspectStatus()
                        if (c is CooldownLockStatus.ReadyToApply && companionGate.isApprovalRequired()) {
                            activeChallengeId = companionGate.getOrCreateChallengeIdIfNeeded()
                        } else {
                            activeChallengeId = if (companionGate.isApprovalRequired()) {
                                companionGate.getOrCreateChallengeIdIfNeeded()
                            } else {
                                0
                            }
                        }
                        val l = ScheduledLockdownEngine.isLockdownActive(lockdownWindow)
                        Quadruple(s, t, c, l)
                    }
                    policyStatus = status
                    tamperReport = tamper
                    cooldownStatus = cooldown
                    isLockdownActiveNow = lockdownNow
                }
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        refreshAllStatusesAsync()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            LaunchedEffect(activeRescueSession?.mode, activeRescueSession?.isCompleted) {
                val session = activeRescueSession ?: return@LaunchedEffect
                if (session.isCompleted) return@LaunchedEffect
                while (true) {
                    delay(1_000L)
                    val current = activeRescueSession ?: break
                    if (current.isCompleted) break
                    activeRescueSession = EmergencyRescueProtocol.tickSecond(current)
                }
            }

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val rescue = activeRescueSession
                    val tawbah = activeTawbahSession
                    when {
                        rescue != null -> {
                            EmergencyRescueScreen(
                                state = rescue,
                                topAlternatives = rescueTop3,
                                onSelectMode = { mode ->
                                    activeRescueSession = EmergencyRescueProtocol.start(mode)
                                },
                                onLogStep = {
                                    activeRescueSession = EmergencyRescueProtocol.recordSteps(rescue, 1)
                                },
                                onMarkAlternativeUsed = { altId ->
                                    val repo = phase2Container?.dopamineTawbahRepository ?: return@EmergencyRescueScreen
                                    scope.launch(Dispatchers.IO) {
                                        repo.markAlternativeUsed(altId)
                                    }
                                },
                                onClose = { activeRescueSession = null },
                            )
                        }

                        tawbah != null -> {
                            TawbahFlowScreen(
                                state = tawbah,
                                onAcknowledgeIdentity = {
                                    activeTawbahSession = TawbahFlowEngine.acknowledgeIdentitySeparation(tawbah)
                                },
                                onConfirmRepentance = { prayed ->
                                    activeTawbahSession = TawbahFlowEngine.confirmRepentanceReminder(tawbah, prayed)
                                },
                                onSelectGap = { gap ->
                                    activeTawbahSession = TawbahFlowEngine.selectSecurityGap(tawbah, gap)
                                },
                                onCompleteFlow = {
                                    val repo = phase2Container?.dopamineTawbahRepository ?: return@TawbahFlowScreen
                                    val action = tawbah.recommendedClosure
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            repo.completeTawbahSession(
                                                epochDay = LocalDate.now().toEpochDay(),
                                                state = tawbah,
                                            )
                                        }
                                        activeTawbahSession = null
                                        when (action) {
                                            GapClosureAction.ENABLE_DARK_HOURS_LOCKDOWN -> {
                                                val next = lockdownWindow.copy(enabled = true)
                                                lockdownWindow = next
                                                isLockdownActiveNow = ScheduledLockdownEngine.isLockdownActive(next)
                                            }
                                            GapClosureAction.ENABLE_GRAYSCALE_SHIELD -> {
                                                withContext(Dispatchers.IO) {
                                                    grayscaleEngine.setGrayscaleEnabled(true)
                                                }
                                                refreshAllStatusesAsync()
                                            }
                                            GapClosureAction.ACTIVATE_NETWORK_SHIELD -> {
                                                if (!vpnState.isRunning) startVpnShield()
                                            }
                                            GapClosureAction.STRENGTHEN_COOLDOWN_LOCK -> {
                                                selectedTab = HisnTab.SHIELD
                                            }
                                            GapClosureAction.USE_RESCUE_AND_REST -> {
                                                activeRescueSession = EmergencyRescueProtocol.start(RescueMode.BREATHING_4_7_8)
                                            }
                                            GapClosureAction.ADD_DOPAMINE_ALTERNATIVE, null -> {
                                                selectedTab = HisnTab.RECOVERY
                                            }
                                        }
                                    }
                                },
                                onCancel = { activeTawbahSession = null },
                            )
                        }

                        else -> {
                            Scaffold(
                                bottomBar = {
                                    NavigationBar {
                                        HisnTab.entries.forEach { tab ->
                                            val selected = selectedTab == tab
                                            val labelRes = when (tab) {
                                                HisnTab.SHIELD -> R.string.nav_tab_shield
                                                HisnTab.RECOVERY -> R.string.nav_tab_recovery
                                                HisnTab.COMPANION -> R.string.nav_tab_companion
                                            }
                                            NavigationBarItem(
                                                selected = selected,
                                                onClick = { selectedTab = tab },
                                                icon = {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(if (selected) 10.dp else 7.dp)
                                                            .clip(CircleShape)
                                                            .background(
                                                                if (selected) {
                                                                    MaterialTheme.colorScheme.primary
                                                                } else {
                                                                    MaterialTheme.colorScheme.outline
                                                                },
                                                            ),
                                                    )
                                                },
                                                label = { Text(text = stringResource(labelRes)) },
                                            )
                                        }
                                    }
                                },
                            ) { innerPadding ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(innerPadding)
                                        .verticalScroll(rememberScrollState())
                                        .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.app_name),
                                        style = MaterialTheme.typography.headlineMedium,
                                    )
                                    Text(
                                        text = stringResource(R.string.home_subtitle),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )

                                    when (selectedTab) {
                                        HisnTab.SHIELD -> {
                                            HisnShieldTabContent(
                                                isFortress = tier.deviceOwnerSupported,
                                                sdkInt = Build.VERSION.SDK_INT,
                                                isZeroCloud = !storage.cloudSyncEnabled && !storage.analyticsEnabled,
                                                purityPercent = puritySummary.window30Percent,
                                                policyStatus = policyStatus,
                                                tamperReport = tamperReport,
                                                vpnState = vpnState,
                                                grayscaleState = grayscaleState,
                                                cooldownStatus = cooldownStatus,
                                                requireCompanionApproval = pairingStatus.requireApprovalForUnlock,
                                                activeChallengeId = activeChallengeId,
                                                cooldownUnlockMessageRes = cooldownUnlockMessageRes,
                                                lockdownWindow = lockdownWindow,
                                                isLockdownActiveNow = isLockdownActiveNow,
                                                applyFeedback = applyFeedback,
                                                onStartRescue = {
                                                    activeRescueSession =
                                                        EmergencyRescueProtocol.start(RescueMode.BREATHING_4_7_8)
                                                },
                                                onToggleVpn = {
                                                    if (vpnState.isRunning) {
                                                        VpnShieldController.stopShield(applicationContext)
                                                    } else {
                                                        startVpnShield()
                                                    }
                                                },
                                                onToggleGrayscale = {
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            grayscaleEngine.setGrayscaleEnabled(
                                                                !grayscaleState.isGrayscaleEnabled,
                                                            )
                                                        }
                                                        refreshAllStatusesAsync()
                                                    }
                                                },
                                                onStartCooldown24h = {
                                                    scope.launch {
                                                        cooldownUnlockMessageRes = null
                                                        cooldownStatus = withContext(Dispatchers.IO) {
                                                            companionGate.requestUnlockWithChallenge(
                                                                action = CooldownProtectedAction.WEAKEN_SHIELD,
                                                                durationHours = CooldownLockManager.MIN_COOLDOWN_HOURS,
                                                            )
                                                        }
                                                        activeChallengeId = withContext(Dispatchers.IO) {
                                                            companionGate.getOrCreateChallengeIdIfNeeded()
                                                        }
                                                    }
                                                },
                                                onVerifyAndApplyUnlock = { submittedCode ->
                                                    val repo = phase2Container?.companionRepository
                                                    scope.launch {
                                                        val result = withContext(Dispatchers.IO) {
                                                            companionGate.attemptCompleteUnlock(submittedCode) { challengeId, code ->
                                                                repo?.verifyApprovalCode(challengeId, code) == true
                                                            }
                                                        }
                                                        when (result) {
                                                            is CompanionUnlockAttemptResult.Unlocked -> {
                                                                cooldownUnlockMessageRes = R.string.cooldown_unlock_success
                                                                cooldownStatus = CooldownLockStatus.Idle
                                                                activeChallengeId = 0
                                                            }
                                                            is CompanionUnlockAttemptResult.CompanionApprovalRequired -> {
                                                                activeChallengeId = result.challengeId
                                                                cooldownUnlockMessageRes =
                                                                    R.string.cooldown_unlock_code_required
                                                            }
                                                            is CompanionUnlockAttemptResult.InvalidApprovalCode -> {
                                                                activeChallengeId = result.challengeId
                                                                cooldownUnlockMessageRes =
                                                                    R.string.cooldown_unlock_invalid_code
                                                            }
                                                            is CompanionUnlockAttemptResult.WaitingMonotonicCooldown -> {
                                                                cooldownStatus = result.status
                                                            }
                                                            CompanionUnlockAttemptResult.NoPendingUnlock -> {
                                                                cooldownStatus = CooldownLockStatus.Idle
                                                            }
                                                        }
                                                    }
                                                },
                                                onCancelCooldown = {
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            companionGate.cancelPendingRequest()
                                                        }
                                                        cooldownStatus = CooldownLockStatus.Idle
                                                        activeChallengeId = 0
                                                        cooldownUnlockMessageRes = null
                                                    }
                                                },
                                                onToggleLockdown = {
                                                    val next = lockdownWindow.copy(enabled = !lockdownWindow.enabled)
                                                    lockdownWindow = next
                                                    isLockdownActiveNow = ScheduledLockdownEngine.isLockdownActive(next)
                                                },
                                                onApplyPolicies = {
                                                    scope.launch {
                                                        val result = withContext(Dispatchers.IO) {
                                                            policyController.applyPhase1FortressPolicies(
                                                                context = applicationContext,
                                                                lockDebugging = false,
                                                                enforceAlwaysOnVpn = true,
                                                            )
                                                        }
                                                        applyFeedback = when (result) {
                                                            is PolicyApplyResult.Applied -> SpikeFeedback.Applied
                                                            is PolicyApplyResult.PartialFailure -> SpikeFeedback.Partial(
                                                                appliedCount = result.appliedRestrictions.size,
                                                                failedCount = result.failedRestrictions.size,
                                                            )
                                                            PolicyApplyResult.NotDeviceOwner -> SpikeFeedback.NotDeviceOwner
                                                            PolicyApplyResult.NotSupportedInStandardFlavor -> SpikeFeedback.StandardFlavor
                                                            is PolicyApplyResult.Failed -> SpikeFeedback.Failed
                                                        }
                                                        refreshAllStatusesAsync()
                                                    }
                                                },
                                                onRefreshStatus = { refreshAllStatusesAsync() },
                                            )
                                        }

                                        HisnTab.RECOVERY -> {
                                            RecoveryTabScreen(
                                                isDbReady = phase2Container != null,
                                                puritySummary = puritySummary,
                                                triggerInsights = triggerInsights,
                                                alternatives = alternatives,
                                                triggerSavedFeedbackVisible = triggerSavedFeedback,
                                                onRecordCleanDay = {
                                                    val repo = phase2Container?.purityAndTriggerRepository ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.recordCleanDay(LocalDate.now().toEpochDay())
                                                    }
                                                },
                                                onRecordUrgeOvercome = {
                                                    val repo = phase2Container?.purityAndTriggerRepository ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.recordUrgeOvercome(LocalDate.now().toEpochDay())
                                                    }
                                                },
                                                onStartTawbahFlow = {
                                                    activeTawbahSession = TawbahFlowEngine.start()
                                                },
                                                onSaveTrigger = { emotion, source, outcome ->
                                                    val repo = phase2Container?.purityAndTriggerRepository ?: return@RecoveryTabScreen
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            repo.logTrigger(
                                                                TriggerLogEntry(
                                                                    epochDay = LocalDate.now().toEpochDay(),
                                                                    hourOfDay = LocalTime.now().hour,
                                                                    emotion = emotion,
                                                                    source = source,
                                                                    outcome = outcome,
                                                                ),
                                                            )
                                                        }
                                                        triggerSavedFeedback = true
                                                    }
                                                },
                                                onApplyRecommendation = { rec ->
                                                    when (rec) {
                                                        ProactiveRecommendation.ENABLE_DARK_HOURS_LOCKDOWN -> {
                                                            val next = lockdownWindow.copy(enabled = true)
                                                            lockdownWindow = next
                                                            isLockdownActiveNow = ScheduledLockdownEngine.isLockdownActive(next)
                                                            selectedTab = HisnTab.SHIELD
                                                        }
                                                        ProactiveRecommendation.ENABLE_GRAYSCALE_SHIELD -> {
                                                            scope.launch {
                                                                withContext(Dispatchers.IO) {
                                                                    grayscaleEngine.setGrayscaleEnabled(true)
                                                                }
                                                                refreshAllStatusesAsync()
                                                                selectedTab = HisnTab.SHIELD
                                                            }
                                                        }
                                                        ProactiveRecommendation.STRENGTHEN_NETWORK_SHIELD -> {
                                                            if (!vpnState.isRunning) startVpnShield()
                                                            selectedTab = HisnTab.SHIELD
                                                        }
                                                        ProactiveRecommendation.USE_RESCUE_BREATHING_90S -> {
                                                            activeRescueSession = EmergencyRescueProtocol.start(
                                                                RescueMode.BREATHING_4_7_8,
                                                            )
                                                        }
                                                        ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES -> {
                                                            // Already on Recovery tab
                                                        }
                                                    }
                                                },
                                                onAddCustomAlternative = { title ->
                                                    val repo = phase2Container?.dopamineTawbahRepository ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.addCustomAlternative(title)
                                                    }
                                                },
                                                onToggleAlternative = { id, active ->
                                                    val repo = phase2Container?.dopamineTawbahRepository ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.toggleAlternative(id, active)
                                                    }
                                                },
                                                onDeleteCustomAlternative = { id ->
                                                    val repo = phase2Container?.dopamineTawbahRepository ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.deleteCustomAlternative(id)
                                                    }
                                                },
                                            )
                                        }

                                        HisnTab.COMPANION -> {
                                            CompanionTabScreen(
                                                isDbReady = phase2Container != null,
                                                pairingStatus = pairingStatus,
                                                currentPairingCode = currentPairingCode,
                                                lastGeneratedSignal = lastGeneratedSignal,
                                                lastDecodedSignal = lastDecodedSignal,
                                                lastIssuedApprovalCode = lastIssuedApprovalCode,
                                                companionError = companionError,
                                                onGeneratePairing = {
                                                    val repo = phase2Container?.companionRepository ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        companionError = null
                                                        val code = withContext(Dispatchers.IO) { repo.generateNewPairing() }
                                                        currentPairingCode = code
                                                    }
                                                },
                                                onPairWithCode = { code ->
                                                    val repo = phase2Container?.companionRepository ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        val result = withContext(Dispatchers.IO) {
                                                            runCatching { repo.pairWithCode(code) }
                                                        }
                                                        result.onSuccess {
                                                            companionError = null
                                                            currentPairingCode = withContext(Dispatchers.IO) {
                                                                repo.currentPairingCodeOrNull()
                                                            }
                                                        }.onFailure { err ->
                                                            companionError = err.message ?: err.javaClass.simpleName
                                                        }
                                                    }
                                                },
                                                onUnpair = {
                                                    val repo = phase2Container?.companionRepository ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) { repo.unpair() }
                                                        currentPairingCode = null
                                                        lastGeneratedSignal = null
                                                        lastDecodedSignal = null
                                                        lastIssuedApprovalCode = null
                                                        companionError = null
                                                    }
                                                },
                                                onToggleRequireApproval = { required ->
                                                    val repo = phase2Container?.companionRepository ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            repo.setRequireApprovalForUnlock(required)
                                                            companionGate.setApprovalRequired(required)
                                                        }
                                                    }
                                                },
                                                onEmitSignal = { signalType ->
                                                    val repo = phase2Container?.companionRepository ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        val result = withContext(Dispatchers.IO) {
                                                            runCatching {
                                                                val challenge =
                                                                    if (signalType == CompanionSignalType.UNLOCK_APPROVAL_REQUEST &&
                                                                        activeChallengeId > 0
                                                                    ) {
                                                                        activeChallengeId
                                                                    } else {
                                                                        0
                                                                    }
                                                                repo.emitSymbolicSignal(signalType, challenge)
                                                            }
                                                        }
                                                        result.onSuccess { signal ->
                                                            companionError = null
                                                            lastGeneratedSignal = signal
                                                        }.onFailure { err ->
                                                            companionError = err.message ?: err.javaClass.simpleName
                                                        }
                                                    }
                                                },
                                                onDecryptToken = { token ->
                                                    val repo = phase2Container?.companionRepository ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        val result = withContext(Dispatchers.IO) {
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
                                                            companionError = null
                                                            lastDecodedSignal = decoded
                                                            lastIssuedApprovalCode = approval
                                                        }.onFailure { err ->
                                                            companionError = err.message ?: err.javaClass.simpleName
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun HisnShieldTabContent(
    isFortress: Boolean,
    sdkInt: Int,
    isZeroCloud: Boolean,
    purityPercent: Int,
    policyStatus: FortressPolicyStatus,
    tamperReport: TamperReport,
    vpnState: VpnShieldState,
    grayscaleState: GrayscaleShieldState,
    cooldownStatus: CooldownLockStatus,
    requireCompanionApproval: Boolean,
    activeChallengeId: Int,
    cooldownUnlockMessageRes: Int?,
    lockdownWindow: LockdownWindow,
    isLockdownActiveNow: Boolean,
    applyFeedback: SpikeFeedback?,
    onStartRescue: () -> Unit,
    onToggleVpn: () -> Unit,
    onToggleGrayscale: () -> Unit,
    onStartCooldown24h: () -> Unit,
    onVerifyAndApplyUnlock: (String) -> Unit,
    onCancelCooldown: () -> Unit,
    onToggleLockdown: () -> Unit,
    onApplyPolicies: () -> Unit,
    onRefreshStatus: () -> Unit,
) {
    // 1. 90-Second Emergency Rescue Banner
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.rescue_banner_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.rescue_banner_subtitle),
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = onStartRescue,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text(text = stringResource(R.string.rescue_open_button))
            }
        }
    }

    // 2. Local VPN Network Shield Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_vpn_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = if (vpnState.isRunning) {
                    stringResource(R.string.vpn_status_active)
                } else {
                    stringResource(R.string.vpn_status_inactive)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(
                    R.string.vpn_stats_format,
                    vpnState.blockedProhibitedCount,
                    vpnState.blockedDohCount,
                    vpnState.safeSearchEnforcedCount,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onToggleVpn) {
                Text(
                    text = if (vpnState.isRunning) {
                        stringResource(R.string.vpn_stop_button)
                    } else {
                        stringResource(R.string.vpn_start_button)
                    },
                )
            }
        }
    }

    // 3. Universal Offline Grayscale Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_grayscale_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = stringResource(R.string.grayscale_subtitle),
                style = MaterialTheme.typography.bodySmall,
            )
            val grayscaleStatusText = when (grayscaleState.activationMode) {
                GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE ->
                    stringResource(R.string.grayscale_status_system)
                GrayscaleActivationMode.STANDARD_COLOR_MATRIX_FALLBACK ->
                    stringResource(R.string.grayscale_status_fallback)
                GrayscaleActivationMode.DISABLED ->
                    stringResource(R.string.grayscale_status_off)
            }
            Text(text = grayscaleStatusText, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onToggleGrayscale) {
                Text(
                    text = if (grayscaleState.isGrayscaleEnabled) {
                        stringResource(R.string.grayscale_disable_button)
                    } else {
                        stringResource(R.string.grayscale_enable_button)
                    },
                )
            }
        }
    }

    // 4. Anti-Tamper Cooldown Lock Card (with optional Companion Approval Code)
    var approvalCodeInput by remember { mutableStateOf("") }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_cooldown_title),
                style = MaterialTheme.typography.labelLarge,
            )
            when (cooldownStatus) {
                CooldownLockStatus.Idle -> {
                    Text(
                        text = stringResource(R.string.cooldown_idle_status),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = onStartCooldown24h) {
                        Text(text = stringResource(R.string.cooldown_start_24h_button))
                    }
                }
                is CooldownLockStatus.Locked -> {
                    val totalMinutes = cooldownStatus.remainingMillis / 60_000L
                    val hours = totalMinutes / 60L
                    val minutes = totalMinutes % 60L
                    Text(
                        text = stringResource(R.string.cooldown_locked_format, hours, minutes),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (requireCompanionApproval && activeChallengeId > 0) {
                        Text(
                            text = stringResource(R.string.cooldown_challenge_format, activeChallengeId),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (cooldownStatus.tamperDetected) {
                        Text(
                            text = stringResource(R.string.cooldown_tamper_warning),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(onClick = onCancelCooldown) {
                        Text(text = stringResource(R.string.cooldown_cancel_button))
                    }
                }
                is CooldownLockStatus.ReadyToApply -> {
                    Text(
                        text = stringResource(R.string.cooldown_ready_status),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (requireCompanionApproval && activeChallengeId > 0) {
                        Text(
                            text = stringResource(R.string.cooldown_challenge_format, activeChallengeId),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = approvalCodeInput,
                            onValueChange = { approvalCodeInput = it },
                            placeholder = { Text(text = stringResource(R.string.cooldown_approval_code_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onVerifyAndApplyUnlock(approvalCodeInput) }) {
                            Text(text = stringResource(R.string.cooldown_verify_unlock_button))
                        }
                        OutlinedButton(onClick = onCancelCooldown) {
                            Text(text = stringResource(R.string.cooldown_cancel_button))
                        }
                    }
                }
            }
            if (cooldownUnlockMessageRes != null) {
                Text(
                    text = stringResource(cooldownUnlockMessageRes),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    // 5. Scheduled Dark-Hours Lockdown Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_lockdown_title),
                style = MaterialTheme.typography.labelLarge,
            )
            val lockdownText = when {
                !lockdownWindow.enabled -> stringResource(R.string.lockdown_disabled)
                isLockdownActiveNow -> stringResource(R.string.lockdown_active_now)
                else -> stringResource(R.string.lockdown_scheduled_standby)
            }
            Text(text = lockdownText, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onToggleLockdown) {
                Text(
                    text = if (lockdownWindow.enabled) {
                        stringResource(R.string.lockdown_toggle_disable)
                    } else {
                        stringResource(R.string.lockdown_toggle_enable)
                    },
                )
            }
        }
    }

    // 6. Fortress Policies & Tamper Detector Card
    FortressPolicyCard(
        status = policyStatus,
        tamperReport = tamperReport,
        feedback = applyFeedback,
        onApplyPolicies = onApplyPolicies,
        onRefreshStatus = onRefreshStatus,
    )

    // 7. System Info Cards
    InfoCard(
        title = stringResource(R.string.card_tier_title),
        value = if (isFortress) {
            stringResource(R.string.tier_fortress_label)
        } else {
            stringResource(R.string.tier_standard_label)
        },
    )

    val apiText = if (SupportedApiRange.isSupported(sdkInt)) {
        stringResource(R.string.api_supported_format, sdkInt)
    } else {
        stringResource(R.string.api_unsupported_format, sdkInt)
    }
    InfoCard(title = stringResource(R.string.card_api_title), value = apiText)

    if (isZeroCloud) {
        InfoCard(
            title = stringResource(R.string.card_privacy_title),
            value = stringResource(R.string.privacy_zero_cloud_label),
        )
    }

    InfoCard(
        title = stringResource(R.string.card_purity_title),
        value = stringResource(R.string.purity_score_format, purityPercent),
    )
}

@Composable
private fun EmergencyRescueScreen(
    state: RescueSessionState,
    topAlternatives: List<DopamineAlternativeItem>,
    onSelectMode: (RescueMode) -> Unit,
    onLogStep: () -> Unit,
    onMarkAlternativeUsed: (Long) -> Unit,
    onClose: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.rescue_screen_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = stringResource(R.string.rescue_remaining_format, state.remainingSeconds),
                style = MaterialTheme.typography.displaySmall,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onSelectMode(RescueMode.BREATHING_4_7_8) }) {
                    Text(text = stringResource(R.string.rescue_mode_breathing))
                }
                OutlinedButton(onClick = { onSelectMode(RescueMode.PHYSICAL_40_STEPS) }) {
                    Text(text = stringResource(R.string.rescue_mode_steps))
                }
            }

            if (state.isCompleted) {
                Text(
                    text = stringResource(R.string.rescue_completed_message),
                    style = MaterialTheme.typography.titleMedium,
                )
            } else if (state.mode == RescueMode.BREATHING_4_7_8) {
                val phaseText = when (state.breathingPhase) {
                    BreathingPhase.INHALE -> stringResource(
                        R.string.rescue_phase_inhale,
                        state.breathingPhaseRemainingSeconds,
                    )
                    BreathingPhase.HOLD -> stringResource(
                        R.string.rescue_phase_hold,
                        state.breathingPhaseRemainingSeconds,
                    )
                    BreathingPhase.EXHALE -> stringResource(
                        R.string.rescue_phase_exhale,
                        state.breathingPhaseRemainingSeconds,
                    )
                }
                Text(text = phaseText, style = MaterialTheme.typography.headlineMedium)
            } else {
                Text(
                    text = stringResource(
                        R.string.rescue_steps_progress_format,
                        state.stepsCompleted,
                        state.targetSteps,
                    ),
                    style = MaterialTheme.typography.titleLarge,
                )
                Button(onClick = onLogStep) {
                    Text(text = stringResource(R.string.rescue_add_step_button))
                }
            }

            if (topAlternatives.isNotEmpty()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.rescue_alternatives_title),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        topAlternatives.forEach { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = item.resolveLabel { resId -> context.getString(resId) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                OutlinedButton(onClick = { onMarkAlternativeUsed(item.id) }) {
                                    Text(text = stringResource(R.string.rescue_alternative_used_button))
                                }
                            }
                        }
                    }
                }
            }

            OutlinedButton(onClick = onClose) {
                Text(text = stringResource(R.string.rescue_close_button))
            }
        }
    }
}

@Composable
private fun FortressPolicyCard(
    status: FortressPolicyStatus,
    tamperReport: TamperReport,
    feedback: SpikeFeedback?,
    onApplyPolicies: () -> Unit,
    onRefreshStatus: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_spike_title),
                style = MaterialTheme.typography.labelLarge,
            )
            if (!status.isFortressFlavor) {
                Text(
                    text = stringResource(R.string.spike_standard_notice),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    text = if (status.isDeviceOwnerActive) {
                        stringResource(R.string.spike_owner_active)
                    } else {
                        stringResource(R.string.spike_owner_inactive)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isSafeBootDisallowed) {
                        stringResource(R.string.spike_safe_boot_locked)
                    } else {
                        stringResource(R.string.spike_safe_boot_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isProfileIsolationEnforced) {
                        stringResource(R.string.spike_profile_locked)
                    } else {
                        stringResource(R.string.spike_profile_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isUninstallBlocked) {
                        stringResource(R.string.fortress_uninstall_locked)
                    } else {
                        stringResource(R.string.fortress_uninstall_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isDateTimeConfigDisallowed) {
                        stringResource(R.string.fortress_datetime_locked)
                    } else {
                        stringResource(R.string.fortress_datetime_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (tamperReport.isTampered) {
                        stringResource(R.string.tamper_alert_format, tamperReport.events.size)
                    } else {
                        stringResource(R.string.tamper_clean_status)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onApplyPolicies,
                        enabled = status.isDeviceOwnerActive,
                    ) {
                        Text(text = stringResource(R.string.spike_apply_button))
                    }
                    OutlinedButton(onClick = onRefreshStatus) {
                        Text(text = stringResource(R.string.spike_refresh_button))
                    }
                }
                val feedbackText = when (feedback) {
                    SpikeFeedback.Applied -> stringResource(R.string.spike_applied_feedback)
                    is SpikeFeedback.Partial -> stringResource(
                        R.string.spike_partial_feedback,
                        feedback.appliedCount,
                        feedback.failedCount,
                    )
                    SpikeFeedback.NotDeviceOwner -> stringResource(R.string.spike_not_owner_feedback)
                    SpikeFeedback.StandardFlavor -> stringResource(R.string.spike_standard_notice)
                    SpikeFeedback.Failed -> stringResource(R.string.spike_failed_feedback)
                    null -> null
                }
                if (feedbackText != null) {
                    Text(
                        text = feedbackText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    value: String,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.labelLarge)
            Text(text = value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
