package org.hisn.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import org.hisn.app.ui.EmergencyRescueScreen
import org.hisn.app.ui.HisnHomeScreen
import org.hisn.core.engine.vpn.VpnShieldController
import org.hisn.recovery.domain.RescueMode

class MainActivity : ComponentActivity() {

    private val viewModel: ShieldViewModel by viewModels()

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

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (rescueSession != null) {
                        EmergencyRescueScreen(
                            state = rescueSession,
                            isStepSensorActive = isStepSensorActive,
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
                            onClose = { viewModel.onCloseRescueIfCompleted() },
                        )
                    } else {
                        HisnHomeScreen(
                            uiState = uiState,
                            vpnState = vpnState,
                            onStartRescue = { viewModel.onStartRescue(RescueMode.BREATHING_4_7_8) },
                            onToggleVpn = {
                                viewModel.onToggleVpn { consent -> vpnConsentLauncher.launch(consent) }
                            },
                            onToggleGrayscale = { viewModel.onToggleGrayscale() },
                            onOpenAccessibilitySettings = {
                                runCatching { startActivity(viewModel.openAccessibilitySettingsIntent()) }
                            },
                            onStartCooldown24h = { viewModel.onStartCooldown24h() },
                            onCancelCooldown = { viewModel.onCancelCooldown() },
                            onExecuteApprovedCooldown = { viewModel.onExecuteApprovedCooldown() },
                            onToggleLockdown = { viewModel.onToggleLockdown() },
                            onToggleLockdownApp = { pkg -> viewModel.onToggleLockdownApp(pkg) },
                            onApplyPolicies = { viewModel.onApplyPolicies() },
                            onRefreshStatus = { viewModel.refreshAllStatuses() },
                        )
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
