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
import kotlinx.coroutines.delay
import org.hisn.app.ui.CompanionTabScreen
import org.hisn.app.ui.EmergencyRescueScreen
import org.hisn.app.ui.HisnHomeScreen
import org.hisn.app.ui.RecoveryTabScreen
import org.hisn.app.ui.TawbahFlowScreen
import org.hisn.app.ui.components.HisnShieldEmblem
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.app.ui.theme.HisnTheme
import org.hisn.core.engine.vpn.VpnShieldController
import org.hisn.recovery.domain.RescueMode
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: ShieldViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        val arabicLocale = Locale("ar")
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(arabicLocale)
        config.setLayoutDirection(arabicLocale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val stepDetectorSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        val activeStepSensor = stepDetectorSensor ?: stepCounterSensor
        val hasHardwareStepSensor = activeStepSensor != null

        setContent {
            val lifecycleOwner = LocalLifecycleOwner.current
            val uiState by viewModel.uiState.collectAsState()
            val phase2State by viewModel.phase2State.collectAsState()
            val vpnState by VpnShieldController.state.collectAsState()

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

            val overlayPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) {
                viewModel.refreshAllStatuses()
            }

            val screenCaptureConsentLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                viewModel.onScreenCaptureConsentResult(result.resultCode, result.data)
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
                        val tawbah = phase2State.activeTawbahSession
                    when {
                        rescueSession != null -> {
                            EmergencyRescueScreen(
                                state = rescueSession,
                                isStepSensorActive = isStepSensorActive,
                                topAlternatives = phase2State.rescueTop3,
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
                                onMarkAlternativeUsed = { altId -> viewModel.onMarkAlternativeUsed(altId) },
                                onClose = { viewModel.onCloseRescueIfCompleted() },
                            )
                        }

                        tawbah != null -> {
                            TawbahFlowScreen(
                                state = tawbah,
                                tawbahErrorRes = phase2State.tawbahErrorRes,
                                onAcknowledgeIdentity = { viewModel.onAcknowledgeTawbahIdentity() },
                                onConfirmRepentance = { prayed -> viewModel.onConfirmTawbahRepentance(prayed) },
                                onSelectGap = { gap -> viewModel.onSelectTawbahGap(gap) },
                                onGoBack = { viewModel.onGoBackTawbahStep() },
                                onCompleteFlow = {
                                    viewModel.onCompleteTawbahFlow { consent ->
                                        vpnConsentLauncher.launch(consent)
                                    }
                                },
                                onCancel = { viewModel.onCancelTawbahFlow() },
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
                                            val selected = phase2State.selectedTab == tab
                                            val labelRes = when (tab) {
                                                HisnTab.SHIELD -> R.string.nav_tab_shield
                                                HisnTab.RECOVERY -> R.string.nav_tab_recovery
                                                HisnTab.COMPANION -> R.string.nav_tab_companion
                                            }
                                            NavigationBarItem(
                                                selected = selected,
                                                onClick = { viewModel.onSelectTab(tab) },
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
                                    if (phase2State.selectedTab != HisnTab.SHIELD) {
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
                                                        if (phase2State.selectedTab == HisnTab.RECOVERY) {
                                                            R.string.nav_tab_recovery
                                                        } else {
                                                            R.string.nav_tab_companion
                                                        },
                                                    ),
                                                    style = MaterialTheme.typography.headlineSmall,
                                                    color = HisnBrandColors.PureWhite,
                                                )
                                                Text(
                                                    text = stringResource(
                                                        if (phase2State.selectedTab == HisnTab.RECOVERY) {
                                                            R.string.nav_recovery_subtitle
                                                        } else {
                                                            R.string.nav_companion_subtitle
                                                        },
                                                    ),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = HisnBrandColors.MutedText,
                                                )
                                            }
                                        }
                                    }

                                    when (phase2State.selectedTab) {
                                        HisnTab.SHIELD -> {
                                            HisnHomeScreen(
                                                uiState = uiState,
                                                vpnState = vpnState,
                                                purityPercentOverride = phase2State.puritySummary.window30Percent,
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
                                                onRequestStartGenderVision = {
                                                    viewModel.onRequestStartGenderVision(
                                                        launchOverlayPermission = { intent ->
                                                            runCatching { overlayPermissionLauncher.launch(intent) }
                                                        },
                                                        launchCaptureConsent = { intent ->
                                                            runCatching { screenCaptureConsentLauncher.launch(intent) }
                                                        },
                                                    )
                                                },
                                                onStopGenderVision = { viewModel.onStopGenderVision() },
                                                onSelectGenderTarget = { target -> viewModel.onSelectGenderTarget(target) },
                                                onSelectVisionBlurStyle = { style -> viewModel.onSelectVisionBlurStyle(style) },
                                                onSetVisionBlurAmountPx = { amount -> viewModel.onSetVisionBlurAmountPx(amount) },
                                                onSetVisionStrictnessPercent = { percent ->
                                                    viewModel.onSetVisionStrictnessPercent(percent)
                                                },
                                                onSetVisionGrayscaleBlur = { enabled ->
                                                    viewModel.onSetVisionGrayscaleBlur(enabled)
                                                },
                                                onToggleGenderExcludedApp = { pkg -> viewModel.onToggleGenderExcludedApp(pkg) },
                                                onStartCooldown24h = { viewModel.onStartCooldown24h() },
                                                onCancelCooldown = { viewModel.onCancelCooldown() },
                                                onExecuteApprovedCooldown = { viewModel.onExecuteApprovedCooldown() },
                                                onVerifyCompanionApprovalAndExecute = { code ->
                                                    viewModel.onVerifyAndExecuteApprovedCooldown(code)
                                                },
                                                onToggleLockdown = { viewModel.onToggleLockdown() },
                                                onToggleLockdownApp = { pkg -> viewModel.onToggleLockdownApp(pkg) },
                                                onApplyPolicies = { viewModel.onApplyPolicies() },
                                                onRefreshStatus = { viewModel.refreshAllStatuses() },
                                                openLockdownAppsDialogSignal = phase2State.openLockdownAppsDialogSignal,
                                            )
                                        }

                                        HisnTab.RECOVERY -> {
                                            RecoveryTabScreen(
                                                isDbReady = phase2State.isDbReady,
                                                vaultErrorRes = phase2State.vaultErrorRes,
                                                puritySummary = phase2State.puritySummary,
                                                purityFeedbackRes = phase2State.purityFeedbackRes,
                                                triggerInsights = phase2State.triggerInsights,
                                                alternatives = phase2State.alternatives,
                                                triggerSavedFeedbackVisible = phase2State.triggerSavedFeedbackVisible,
                                                dopamineErrorRes = phase2State.dopamineErrorRes,
                                                scrollToDopamineSignal = phase2State.scrollToDopamineSignal,
                                                onRetryOpenVault = { viewModel.retryOpenRecoveryVault() },
                                                onRecordCleanDay = { viewModel.onRecordCleanDay() },
                                                onRecordUrgeOvercome = { viewModel.onRecordUrgeOvercome() },
                                                onStartTawbahFlow = { viewModel.onStartTawbahFlow() },
                                                onSaveTrigger = { emotion, source, outcome ->
                                                    viewModel.onSaveTrigger(emotion, source, outcome)
                                                },
                                                onApplyRecommendation = { rec ->
                                                    viewModel.onApplyRecommendation(rec) { consent ->
                                                        vpnConsentLauncher.launch(consent)
                                                    }
                                                },
                                                onAddCustomAlternative = { title ->
                                                    viewModel.onAddCustomAlternative(title)
                                                },
                                                onToggleAlternative = { id, active ->
                                                    viewModel.onToggleAlternative(id, active)
                                                },
                                                onDeleteCustomAlternative = { id ->
                                                    viewModel.onDeleteCustomAlternative(id)
                                                },
                                            )
                                        }

                                        HisnTab.COMPANION -> {
                                            CompanionTabScreen(
                                                isDbReady = phase2State.isDbReady,
                                                vaultErrorRes = phase2State.vaultErrorRes,
                                                pairingStatus = phase2State.pairingStatus,
                                                currentPairingCode = phase2State.currentPairingCode,
                                                lastGeneratedSignal = phase2State.lastGeneratedSignal,
                                                lastDecodedSignal = phase2State.lastDecodedSignal,
                                                lastIssuedApprovalCode = phase2State.lastIssuedApprovalCode,
                                                companionErrorRes = phase2State.companionErrorRes,
                                                onRetryOpenVault = { viewModel.retryOpenRecoveryVault() },
                                                onGeneratePairing = { viewModel.onGenerateCompanionPairing() },
                                                onPairWithCode = { code -> viewModel.onPairWithCode(code) },
                                                onUnpair = { viewModel.onUnpairCompanion() },
                                                onToggleRequireApproval = { required ->
                                                    viewModel.onToggleRequireCompanionApproval(required)
                                                },
                                                onEmitSignal = { signalType ->
                                                    viewModel.onEmitCompanionSignal(signalType)
                                                },
                                                onDecryptToken = { token ->
                                                    viewModel.onDecryptCompanionToken(token)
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
