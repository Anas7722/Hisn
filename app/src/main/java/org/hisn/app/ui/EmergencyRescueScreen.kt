package org.hisn.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.recovery.domain.BreathingPhase
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.RescueMode
import org.hisn.recovery.domain.RescueSessionState

@Composable
fun EmergencyRescueScreen(
    state: RescueSessionState,
    isStepSensorActive: Boolean,
    topAlternatives: List<DopamineAlternativeItem> = emptyList(),
    onSelectMode: (RescueMode) -> Unit,
    onLogFallbackStep: () -> Unit,
    onMarkAlternativeUsed: (Long) -> Unit = {},
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    // Prevent impulsive early exit before completing the 90s / 40-step wave breaker (FR-07).
    BackHandler(enabled = !state.isCompleted) {
        // Intentionally absorbed until rescue protocol completes.
    }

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
                if (isStepSensorActive) {
                    Text(
                        text = stringResource(R.string.rescue_steps_sensor_active),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // Also show interactive fallback after 10s with 0 steps so an unresponsive OEM sensor never traps user.
                    if (state.elapsedSeconds >= 10 && state.stepsCompleted == 0) {
                        Button(onClick = onLogFallbackStep) {
                            Text(text = stringResource(R.string.rescue_add_step_button))
                        }
                    }
                } else {
                    Button(onClick = onLogFallbackStep) {
                        Text(text = stringResource(R.string.rescue_add_step_button))
                    }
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

            if (state.isCompleted) {
                Button(onClick = onClose) {
                    Text(text = stringResource(R.string.rescue_close_button))
                }
            } else {
                Text(
                    text = stringResource(R.string.rescue_locked_until_complete),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
