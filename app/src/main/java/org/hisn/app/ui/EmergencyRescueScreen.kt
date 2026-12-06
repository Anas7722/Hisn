package org.hisn.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.app.ui.components.BadgeTone
import org.hisn.app.ui.components.HisnSectionCard
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.recovery.domain.BreathingPhase
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.EmergencyRescueProtocol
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

    val targetScale = when {
        state.isCompleted -> 1.0f
        state.mode == RescueMode.PHYSICAL_40_STEPS ->
            0.72f + 0.28f * (state.stepsCompleted.toFloat() / state.targetSteps.coerceAtLeast(1))
        state.breathingPhase == BreathingPhase.INHALE -> 1.0f
        state.breathingPhase == BreathingPhase.HOLD -> 0.96f
        else -> 0.72f
    }
    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(durationMillis = 850),
        label = "rescueHaloScale",
    )

    val progressFraction = when {
        state.isCompleted -> 1f
        state.mode == RescueMode.PHYSICAL_40_STEPS ->
            (state.stepsCompleted.toFloat() / state.targetSteps.coerceAtLeast(1)).coerceIn(0f, 1f)
        else ->
            (state.elapsedSeconds.toFloat() / EmergencyRescueProtocol.RESCUE_DURATION_SECONDS).coerceIn(0f, 1f)
    }
    val animatedProgress by animateFloatAsState(
        targetValue = progressFraction,
        animationSpec = tween(durationMillis = 500),
        label = "rescueProgress",
    )

    val haloAccent = when {
        state.isCompleted -> HisnBrandColors.PremiumGold
        state.mode == RescueMode.BREATHING_4_7_8 && state.breathingPhase == BreathingPhase.HOLD ->
            HisnBrandColors.PremiumGold
        else -> HisnBrandColors.Turquoise
    }

    Scaffold(
        containerColor = HisnBrandColors.MidnightBackground,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(
                text = stringResource(R.string.rescue_screen_title),
                style = MaterialTheme.typography.headlineSmall,
                color = HisnBrandColors.PureWhite,
                textAlign = TextAlign.Center,
            )

            // Segmented Mode Selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val isBreathing = state.mode == RescueMode.BREATHING_4_7_8
                OutlinedButton(
                    onClick = { onSelectMode(RescueMode.BREATHING_4_7_8) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isBreathing) HisnBrandColors.Turquoise else HisnBrandColors.CardBorder,
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isBreathing) HisnBrandColors.TurquoiseDim else HisnBrandColors.DeepNavy,
                        contentColor = if (isBreathing) HisnBrandColors.Turquoise else HisnBrandColors.MutedText,
                    ),
                ) {
                    Text(text = stringResource(R.string.rescue_mode_breathing))
                }
                OutlinedButton(
                    onClick = { onSelectMode(RescueMode.PHYSICAL_40_STEPS) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        1.dp,
                        if (!isBreathing) HisnBrandColors.PremiumGold else HisnBrandColors.CardBorder,
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (!isBreathing) HisnBrandColors.PremiumGoldDim else HisnBrandColors.DeepNavy,
                        contentColor = if (!isBreathing) HisnBrandColors.PremiumGold else HisnBrandColors.MutedText,
                    ),
                ) {
                    Text(text = stringResource(R.string.rescue_mode_steps))
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Animated Breathing / Steps Sanctuary Ring
            Box(
                modifier = Modifier.size(220.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(220.dp)) {
                    val strokePx = 10.dp.toPx()
                    val radius = (size.minDimension / 2f) * animatedScale
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                haloAccent.copy(alpha = 0.24f),
                                HisnBrandColors.DeepNavy.copy(alpha = 0.05f),
                            ),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                    val inset = strokePx / 2f
                    val arcSize = Size(size.width - strokePx, size.height - strokePx)
                    drawArc(
                        color = HisnBrandColors.CardBorder,
                        startAngle = -90f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = haloAccent,
                        startAngle = -90f,
                        sweepAngle = animatedProgress * 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (state.mode == RescueMode.PHYSICAL_40_STEPS && !state.isCompleted) {
                        Text(
                            text = "${state.stepsCompleted} / ${state.targetSteps}",
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                            color = HisnBrandColors.PremiumGold,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.rescue_remaining_format, state.remainingSeconds),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (state.isCompleted) HisnBrandColors.PremiumGold else HisnBrandColors.PureWhite,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            if (state.isCompleted) {
                Text(
                    text = stringResource(R.string.rescue_completed_message),
                    style = MaterialTheme.typography.titleLarge,
                    color = HisnBrandColors.PremiumGold,
                    textAlign = TextAlign.Center,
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
                Text(
                    text = phaseText,
                    style = MaterialTheme.typography.headlineSmall,
                    color = haloAccent,
                    textAlign = TextAlign.Center,
                )
            } else {
                Text(
                    text = stringResource(
                        R.string.rescue_steps_progress_format,
                        state.stepsCompleted,
                        state.targetSteps,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = HisnBrandColors.PureWhite,
                )
                if (isStepSensorActive) {
                    Text(
                        text = stringResource(R.string.rescue_steps_sensor_active),
                        style = MaterialTheme.typography.bodyMedium,
                        color = HisnBrandColors.MutedText,
                        textAlign = TextAlign.Center,
                    )
                    // Keep 10s fallback interactive so an unresponsive OEM step sensor never traps user.
                    if (state.elapsedSeconds >= 10 && state.stepsCompleted == 0) {
                        Button(
                            onClick = onLogFallbackStep,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HisnBrandColors.PremiumGold,
                                contentColor = HisnBrandColors.OnGold,
                            ),
                        ) {
                            Text(text = stringResource(R.string.rescue_add_step_button))
                        }
                    }
                } else {
                    Button(
                        onClick = onLogFallbackStep,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HisnBrandColors.PremiumGold,
                            contentColor = HisnBrandColors.OnGold,
                        ),
                    ) {
                        Text(text = stringResource(R.string.rescue_add_step_button))
                    }
                }
            }

            if (topAlternatives.isNotEmpty()) {
                HisnSectionCard(
                    title = stringResource(R.string.rescue_alternatives_title),
                    badgeText = stringResource(R.string.badge_ready),
                    badgeTone = BadgeTone.GOLD_ACCENT,
                ) {
                    topAlternatives.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.resolveLabel { resId -> context.getString(resId) },
                                style = MaterialTheme.typography.bodyMedium,
                                color = HisnBrandColors.PureWhite,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                            )
                            OutlinedButton(
                                onClick = { onMarkAlternativeUsed(item.id) },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, HisnBrandColors.Turquoise),
                            ) {
                                Text(
                                    text = stringResource(R.string.rescue_alternative_used_button),
                                    color = HisnBrandColors.Turquoise,
                                )
                            }
                        }
                    }
                }
            }

            if (!state.isCompleted) {
                Text(
                    text = stringResource(R.string.rescue_locked_until_complete),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.MutedText,
                    textAlign = TextAlign.Center,
                )
            }

            Button(
                onClick = onClose,
                enabled = state.isCompleted,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HisnBrandColors.Turquoise,
                    contentColor = HisnBrandColors.OnTurquoise,
                    disabledContainerColor = HisnBrandColors.DeepNavy,
                    disabledContentColor = HisnBrandColors.MutedText.copy(alpha = 0.5f),
                ),
            ) {
                Text(
                    text = stringResource(R.string.rescue_close_button),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
