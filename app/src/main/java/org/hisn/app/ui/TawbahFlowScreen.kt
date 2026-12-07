package org.hisn.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.app.ui.components.BadgeTone
import org.hisn.app.ui.components.HisnSectionCard
import org.hisn.app.ui.components.HisnShieldEmblem
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TawbahFlowEngine
import org.hisn.recovery.domain.TawbahSessionState
import org.hisn.recovery.domain.TawbahStep

@Composable
fun TawbahFlowScreen(
    state: TawbahSessionState,
    tawbahErrorRes: Int? = null,
    onAcknowledgeIdentity: () -> Unit,
    onConfirmRepentance: (Boolean) -> Unit,
    onSelectGap: (SecurityGapType) -> Unit,
    onGoBack: () -> Unit = {},
    onCompleteFlow: () -> Unit,
    onCancel: () -> Unit,
) {
    Scaffold(
        containerColor = HisnBrandColors.MidnightBackground,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HisnShieldEmblem(size = 42.dp, isFortress = true)
                Text(
                    text = stringResource(R.string.tawbah_screen_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = HisnBrandColors.PureWhite,
                    modifier = Modifier.weight(1f),
                )
            }

            // 4-step compassionate progress indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val activeIndex = state.currentStep.ordinal
                TawbahStep.entries.forEachIndexed { index, _ ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                when {
                                    index < activeIndex -> HisnBrandColors.Turquoise
                                    index == activeIndex -> HisnBrandColors.PremiumGold
                                    else -> HisnBrandColors.CardBorder
                                },
                            ),
                    )
                }
            }

            when (state.currentStep) {
                TawbahStep.SEPARATE_SIN_FROM_IDENTITY -> {
                    HisnSectionCard(
                        title = stringResource(R.string.tawbah_step_1_title),
                        badgeText = "1 / 4",
                        badgeTone = BadgeTone.GOLD_ACCENT,
                        isHighlighted = true,
                    ) {
                        Text(
                            text = stringResource(R.string.tawbah_step_1_body),
                            style = MaterialTheme.typography.bodyLarge,
                            color = HisnBrandColors.PureWhite,
                        )
                        Button(
                            onClick = onAcknowledgeIdentity,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HisnBrandColors.Turquoise,
                                contentColor = HisnBrandColors.OnTurquoise,
                            ),
                        ) {
                            Text(text = stringResource(R.string.tawbah_continue_button))
                        }
                    }
                }

                TawbahStep.RENEW_REPENTANCE_AND_WUDU -> {
                    var prayed by remember(state.currentStep, state.prayedTwoRakaat) {
                        mutableStateOf(state.prayedTwoRakaat)
                    }
                    HisnSectionCard(
                        title = stringResource(R.string.tawbah_step_2_title),
                        badgeText = "2 / 4",
                        badgeTone = BadgeTone.GOLD_ACCENT,
                        isHighlighted = true,
                    ) {
                        Text(
                            text = stringResource(R.string.tawbah_step_2_body),
                            style = MaterialTheme.typography.bodyLarge,
                            color = HisnBrandColors.PureWhite,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(
                                checked = prayed,
                                onCheckedChange = { prayed = it },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = HisnBrandColors.Turquoise,
                                    uncheckedColor = HisnBrandColors.MutedText,
                                    checkmarkColor = HisnBrandColors.OnTurquoise,
                                ),
                            )
                            Text(
                                text = stringResource(R.string.tawbah_prayed_checkbox),
                                style = MaterialTheme.typography.bodyMedium,
                                color = HisnBrandColors.PureWhite,
                            )
                        }
                        Button(
                            onClick = { onConfirmRepentance(prayed) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HisnBrandColors.Turquoise,
                                contentColor = HisnBrandColors.OnTurquoise,
                            ),
                        ) {
                            Text(text = stringResource(R.string.tawbah_step_next_button))
                        }
                    }
                }

                TawbahStep.IDENTIFY_SECURITY_GAP -> {
                    HisnSectionCard(
                        title = stringResource(R.string.tawbah_step_3_title),
                        badgeText = "3 / 4",
                        badgeTone = BadgeTone.ACTIVE_TURQUOISE,
                        isHighlighted = true,
                    ) {
                        SecurityGapType.entries.forEach { gap ->
                            OutlinedButton(
                                onClick = { onSelectGap(gap) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = HisnBrandColors.DeepNavyElevated,
                                ),
                            ) {
                                Text(
                                    text = stringResource(gap.labelRes()),
                                    color = HisnBrandColors.PureWhite,
                                )
                            }
                        }
                    }
                }

                TawbahStep.GAP_CLOSURE_COMMITMENT -> {
                    val gap = state.selectedGap
                    val closure = state.recommendedClosure ?: gap?.let { TawbahFlowEngine.recommendedClosureFor(it) }
                    HisnSectionCard(
                        title = stringResource(R.string.tawbah_step_4_title),
                        badgeText = "4 / 4",
                        badgeTone = BadgeTone.ACTIVE_TURQUOISE,
                        isHighlighted = true,
                    ) {
                        if (gap != null) {
                            Text(
                                text = stringResource(gap.labelRes()),
                                style = MaterialTheme.typography.bodyMedium,
                                color = HisnBrandColors.MutedText,
                            )
                        }
                        if (closure != null) {
                            Text(
                                text = stringResource(closure.labelRes()),
                                style = MaterialTheme.typography.titleMedium,
                                color = HisnBrandColors.PremiumGold,
                            )
                        }
                        Button(
                            onClick = onCompleteFlow,
                            enabled = gap != null,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HisnBrandColors.Turquoise,
                                contentColor = HisnBrandColors.OnTurquoise,
                            ),
                        ) {
                            Text(text = stringResource(R.string.tawbah_complete_button))
                        }
                    }
                }
            }

            if (tawbahErrorRes != null) {
                Text(
                    text = stringResource(tawbahErrorRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.CalmCoral,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.currentStep != TawbahStep.SEPARATE_SIN_FROM_IDENTITY) {
                    OutlinedButton(
                        onClick = onGoBack,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                    ) {
                        Text(
                            text = stringResource(R.string.tawbah_back_button),
                            color = HisnBrandColors.PureWhite,
                        )
                    }
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                ) {
                    Text(
                        text = stringResource(R.string.tawbah_cancel_button),
                        color = HisnBrandColors.MutedText,
                    )
                }
            }
        }
    }
}
