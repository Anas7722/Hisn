package org.hisn.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.hisn.app.ui.CompanionTabScreen
import org.hisn.app.ui.EmergencyRescueScreen
import org.hisn.app.ui.HisnHomeScreen
import org.hisn.app.ui.RecoveryTabScreen
import org.hisn.app.ui.TawbahFlowScreen
import org.hisn.app.ui.components.HisnShieldEmblem
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.app.ui.theme.HisnTheme
import org.hisn.core.data.HisnRecoveryVault
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.data.repository.CompanionPairingStatus
import org.hisn.core.data.repository.GeneratedZeroKnowledgeSignal
import org.hisn.core.engine.vpn.VpnShieldController
import org.hisn.recovery.domain.DopamineAlternativesEngine
import org.hisn.recovery.domain.GapClosureAction
import org.hisn.recovery.domain.ProactiveRecommendation
import org.hisn.recovery.domain.PurityCompassionTier
import org.hisn.recovery.domain.PuritySummary
import org.hisn.recovery.domain.RescueMode
import org.hisn.recovery.domain.TawbahFlowEngine
import org.hisn.recovery.domain.TawbahSessionState
import org.hisn.recovery.domain.TriggerInsightReport
import org.hisn.recovery.domain.TriggerLogEntry
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.recovery.domain.companion.DecodedCompanionSignal
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

enum class HisnTab {
    SHIELD,
    RECOVERY,
    COMPANION,
}

class MainActivity : ComponentActivity() {

    private val viewModel: ShieldViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        val arabicLocale = Locale("ar")
        Locale.setDefault(arabicLocale)
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(arabicLocale)
        config.setLayoutDirection(arabicLocale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val storage = LocalStorageConfig()
        val sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val stepDetectorSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        val activeStepSensor = stepDetectorSensor ?: stepCounterSensor
        val hasHardwareStepSensor = activeStepSensor != null

        setContent {
            val scope = rememberCoroutineScope()
            val lifecycleOwner = LocalLifecycleOwner.current
            val uiState by viewModel.uiState.collectAsState()
            val vpnState by VpnShieldController.state.collectAsState()

            var selectedTab by remember { mutableStateOf(HisnTab.SHIELD) }
            var phase2Container by remember { mutableStateOf<HisnRecoveryVault?>(null) }
            var activeTawbahSession by remember { mutableStateOf<TawbahSessionState?>(null) }
            var triggerSavedFeedback by remember { mutableStateOf(false) }

            var currentPairingCode by remember { mutableStateOf<String?>(null) }
            var lastGeneratedSignal by remember { mutableStateOf<GeneratedZeroKnowledgeSignal?>(null) }
            var lastDecodedSignal by remember { mutableStateOf<DecodedCompanionSignal?>(null) }
            var lastIssuedApprovalCode by remember { mutableStateOf<String?>(null) }
            var companionError by remember { mutableStateOf<String?>(null) }

            var hasActivityRecognitionPermission by remember {
                mutableStateOf(isActivityRecognitionGranted())
            }

            val activityPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                hasActivityRecognitionPermission = granted || isActivityRecognitionGranted()
            }

            val vpnConsentLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                if (result.resultCode == Activity.RESULT_OK) {
                    viewModel.onVpnConsentGranted()
                }
            }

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

            LaunchedEffect(phase2Container, pairingStatus.isPaired) {
                val repo = phase2Container?.companionRepository ?: return@LaunchedEffect
                currentPairingCode = withContext(Dispatchers.IO) { repo.currentPairingCodeOrNull() }
                viewModel.setRequireCompanionApproval(pairingStatus.requireApprovalForUnlock)
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        hasActivityRecognitionPermission = isActivityRecognitionGranted()
                        viewModel.refreshAllStatuses()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            val rescueSession = uiState.activeRescueSession
            LaunchedEffect(rescueSession?.mode, rescueSession?.isCompleted) {
                val session = rescueSession ?: return@LaunchedEffect
                if (session.isCompleted) return@LaunchedEffect
                while (true) {
                    delay(1_000L)
                    val current = viewModel.uiState.value.activeRescueSession ?: break
                    if (current.isCompleted) break
                    viewModel.onTickRescueSecond()
                }
            }

            val isStepSensorActive = hasHardwareStepSensor && hasActivityRecognitionPermission

            // Register hardware step sensor ONLY when both sensor and ACTIVITY_RECOGNITION (API 29+) are granted.
            DisposableEffect(rescueSession?.mode, rescueSession?.isCompleted, activeStepSensor, isStepSensorActive) {
                val shouldListen = rescueSession != null &&
                    !rescueSession.isCompleted &&
                    rescueSession.mode == RescueMode.PHYSICAL_40_STEPS &&
                    sensorManager != null &&
                    activeStepSensor != null &&
                    isStepSensorActive

                if (!shouldListen) {
                    onDispose { }
                } else {
                    var baselineCounter: Float? = null
                    val listener = object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent?) {
                            val e = event ?: return
                            when (e.sensor.type) {
                                Sensor.TYPE_STEP_DETECTOR -> {
                                    val steps = e.values.size.coerceAtLeast(1)
                                    viewModel.onRecordRescueSteps(steps)
                                }
                                Sensor.TYPE_STEP_COUNTER -> {
                                    val total = e.values.firstOrNull() ?: return
                                    val prev = baselineCounter
                                    baselineCounter = total
                                    if (prev != null) {
                                        val delta = (total - prev).toInt()
                                        if (delta > 0) viewModel.onRecordRescueSteps(delta)
                                    }
                                }
                            }
                        }

                        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                    }
                    sensorManager!!.registerListener(listener, activeStepSensor, SensorManager.SENSOR_DELAY_UI)
                    onDispose {
                        sensorManager.unregisterListener(listener)
                    }
                }
            }

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                HisnTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = HisnBrandColors.MidnightBackground,
                    ) {
                        val tawbah = activeTawbahSession
                    when {
                        rescueSession != null -> {
                            EmergencyRescueScreen(
                                state = rescueSession,
                                isStepSensorActive = isStepSensorActive,
                                topAlternatives = rescueTop3,
                                onSelectMode = { mode ->
                                    if (mode == RescueMode.PHYSICAL_40_STEPS &&
                                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                        hasHardwareStepSensor &&
                                        !hasActivityRecognitionPermission
                                    ) {
                                        activityPermissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                                    }
                                    viewModel.onSwitchRescueMode(mode)
                                },
                                onLogFallbackStep = { viewModel.onRecordRescueSteps(1) },
                                onMarkAlternativeUsed = { altId ->
                                    val repo = phase2Container?.dopamineTawbahRepository ?: return@EmergencyRescueScreen
                                    scope.launch(Dispatchers.IO) {
                                        repo.markAlternativeUsed(altId)
                                    }
                                },
                                onClose = { viewModel.onCloseRescueIfCompleted() },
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
                                                viewModel.enableLockdownFromRecovery()
                                                selectedTab = HisnTab.SHIELD
                                            }
                                            GapClosureAction.ENABLE_GRAYSCALE_SHIELD -> {
                                                viewModel.enableGrayscaleFromRecovery()
                                                selectedTab = HisnTab.SHIELD
                                            }
                                            GapClosureAction.ACTIVATE_NETWORK_SHIELD -> {
                                                if (!vpnState.isRunning) {
                                                    viewModel.onToggleVpn { consent ->
                                                        vpnConsentLauncher.launch(consent)
                                                    }
                                                }
                                                selectedTab = HisnTab.SHIELD
                                            }
                                            GapClosureAction.STRENGTHEN_COOLDOWN_LOCK -> {
                                                selectedTab = HisnTab.SHIELD
                                            }
                                            GapClosureAction.USE_RESCUE_AND_REST -> {
                                                viewModel.onStartRescue(RescueMode.BREATHING_4_7_8)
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
                                containerColor = HisnBrandColors.MidnightBackground,
                                bottomBar = {
                                    NavigationBar(
                                        containerColor = HisnBrandColors.DeepNavy,
                                        contentColor = HisnBrandColors.PureWhite,
                                    ) {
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
                                                                    HisnBrandColors.Turquoise
                                                                } else {
                                                                    HisnBrandColors.MutedText.copy(alpha = 0.55f)
                                                                },
                                                            ),
                                                    )
                                                },
                                                label = { Text(text = stringResource(labelRes)) },
                                                colors = NavigationBarItemDefaults.colors(
                                                    selectedIconColor = HisnBrandColors.Turquoise,
                                                    selectedTextColor = HisnBrandColors.Turquoise,
                                                    indicatorColor = HisnBrandColors.TurquoiseDim,
                                                    unselectedIconColor = HisnBrandColors.MutedText,
                                                    unselectedTextColor = HisnBrandColors.MutedText,
                                                ),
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
                                        .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 28.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    if (selectedTab != HisnTab.SHIELD) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            HisnShieldEmblem(
                                                size = 38.dp,
                                                isFortress = uiState.isFortress,
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = stringResource(
                                                        if (selectedTab == HisnTab.RECOVERY) {
                                                            R.string.nav_tab_recovery
                                                        } else {
                                                            R.string.nav_tab_companion
                                                        },
                                                    ),
                                                    style = MaterialTheme.typography.headlineSmall,
                                                    color = HisnBrandColors.PureWhite,
                                                )
                                                Text(
                                                    text = stringResource(R.string.home_subtitle),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = HisnBrandColors.MutedText,
                                                )
                                            }
                                        }
                                    }

                                    when (selectedTab) {
                                        HisnTab.SHIELD -> {
                                            HisnHomeScreen(
                                                uiState = uiState,
                                                vpnState = vpnState,
                                                purityPercentOverride = puritySummary.window30Percent,
                                                onStartRescue = {
                                                    viewModel.onStartRescue(RescueMode.BREATHING_4_7_8)
                                                },
                                                onToggleVpn = {
                                                    viewModel.onToggleVpn { consent ->
                                                        vpnConsentLauncher.launch(consent)
                                                    }
                                                },
                                                onToggleGrayscale = { viewModel.onToggleGrayscale() },
                                                onOpenAccessibilitySettings = {
                                                    runCatching {
                                                        startActivity(viewModel.openAccessibilitySettingsIntent())
                                                    }
                                                },
                                                onStartCooldown24h = { viewModel.onStartCooldown24h() },
                                                onCancelCooldown = { viewModel.onCancelCooldown() },
                                                onExecuteApprovedCooldown = { viewModel.onExecuteApprovedCooldown() },
                                                onVerifyCompanionApprovalAndExecute = { code ->
                                                    val repo = phase2Container?.companionRepository
                                                    viewModel.onVerifyAndExecuteApprovedCooldown(code) { cId, submitted ->
                                                        repo?.verifyApprovalCode(cId, submitted) == true
                                                    }
                                                },
                                                onToggleLockdown = { viewModel.onToggleLockdown() },
                                                onToggleLockdownApp = { pkg -> viewModel.onToggleLockdownApp(pkg) },
                                                onApplyPolicies = { viewModel.onApplyPolicies() },
                                                onRefreshStatus = { viewModel.refreshAllStatuses() },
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
                                                    val repo = phase2Container?.purityAndTriggerRepository
                                                        ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.recordCleanDay(LocalDate.now().toEpochDay())
                                                    }
                                                },
                                                onRecordUrgeOvercome = {
                                                    val repo = phase2Container?.purityAndTriggerRepository
                                                        ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.recordUrgeOvercome(LocalDate.now().toEpochDay())
                                                    }
                                                },
                                                onStartTawbahFlow = {
                                                    activeTawbahSession = TawbahFlowEngine.start()
                                                },
                                                onSaveTrigger = { emotion, source, outcome ->
                                                    val repo = phase2Container?.purityAndTriggerRepository
                                                        ?: return@RecoveryTabScreen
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
                                                            viewModel.enableLockdownFromRecovery()
                                                            selectedTab = HisnTab.SHIELD
                                                        }
                                                        ProactiveRecommendation.ENABLE_GRAYSCALE_SHIELD -> {
                                                            viewModel.enableGrayscaleFromRecovery()
                                                            selectedTab = HisnTab.SHIELD
                                                        }
                                                        ProactiveRecommendation.STRENGTHEN_NETWORK_SHIELD -> {
                                                            if (!vpnState.isRunning) {
                                                                viewModel.onToggleVpn { consent ->
                                                                    vpnConsentLauncher.launch(consent)
                                                                }
                                                            }
                                                            selectedTab = HisnTab.SHIELD
                                                        }
                                                        ProactiveRecommendation.USE_RESCUE_BREATHING_90S -> {
                                                            viewModel.onStartRescue(RescueMode.BREATHING_4_7_8)
                                                        }
                                                        ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES -> Unit
                                                    }
                                                },
                                                onAddCustomAlternative = { title ->
                                                    val repo = phase2Container?.dopamineTawbahRepository
                                                        ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.addCustomAlternative(title)
                                                    }
                                                },
                                                onToggleAlternative = { id, active ->
                                                    val repo = phase2Container?.dopamineTawbahRepository
                                                        ?: return@RecoveryTabScreen
                                                    scope.launch(Dispatchers.IO) {
                                                        repo.toggleAlternative(id, active)
                                                    }
                                                },
                                                onDeleteCustomAlternative = { id ->
                                                    val repo = phase2Container?.dopamineTawbahRepository
                                                        ?: return@RecoveryTabScreen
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
                                                    val repo = phase2Container?.companionRepository
                                                        ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        companionError = null
                                                        val code = withContext(Dispatchers.IO) {
                                                            repo.generateNewPairing()
                                                        }
                                                        currentPairingCode = code
                                                    }
                                                },
                                                onPairWithCode = { code ->
                                                    val repo = phase2Container?.companionRepository
                                                        ?: return@CompanionTabScreen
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
                                                    val repo = phase2Container?.companionRepository
                                                        ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) { repo.unpair() }
                                                        viewModel.setRequireCompanionApproval(false)
                                                        currentPairingCode = null
                                                        lastGeneratedSignal = null
                                                        lastDecodedSignal = null
                                                        lastIssuedApprovalCode = null
                                                        companionError = null
                                                    }
                                                },
                                                onToggleRequireApproval = { required ->
                                                    val repo = phase2Container?.companionRepository
                                                        ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            repo.setRequireApprovalForUnlock(required)
                                                        }
                                                        viewModel.setRequireCompanionApproval(required)
                                                    }
                                                },
                                                onEmitSignal = { signalType ->
                                                    val repo = phase2Container?.companionRepository
                                                        ?: return@CompanionTabScreen
                                                    scope.launch {
                                                        val result = withContext(Dispatchers.IO) {
                                                            runCatching {
                                                                val challenge =
                                                                    if (signalType == CompanionSignalType.UNLOCK_APPROVAL_REQUEST &&
                                                                        uiState.activeChallengeId > 0
                                                                    ) {
                                                                        uiState.activeChallengeId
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
                                                    val repo = phase2Container?.companionRepository
                                                        ?: return@CompanionTabScreen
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

    private fun isActivityRecognitionGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACTIVITY_RECOGNITION,
        ) == PackageManager.PERMISSION_GRANTED
    }
}
