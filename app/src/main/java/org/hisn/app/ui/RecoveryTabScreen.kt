package org.hisn.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.app.ui.components.BadgeTone
import org.hisn.app.ui.components.HisnMetricChip
import org.hisn.app.ui.components.HisnSectionCard
import org.hisn.app.ui.components.PurityScoreRing
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.ProactiveRecommendation
import org.hisn.recovery.domain.PuritySummary
import org.hisn.recovery.domain.TriggerEmotion
import org.hisn.recovery.domain.TriggerInsightReport
import org.hisn.recovery.domain.TriggerOutcome
import org.hisn.recovery.domain.TriggerSourceCategory

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun RecoveryTabScreen(
    isDbReady: Boolean,
    vaultErrorRes: Int? = null,
    puritySummary: PuritySummary,
    purityFeedbackRes: Int? = null,
    triggerInsights: TriggerInsightReport,
    alternatives: List<DopamineAlternativeItem>,
    triggerSavedFeedbackVisible: Boolean,
    dopamineErrorRes: Int? = null,
    scrollToDopamineSignal: Int = 0,
    onRetryOpenVault: () -> Unit = {},
    onRecordCleanDay: () -> Unit,
    onRecordUrgeOvercome: () -> Unit,
    onStartTawbahFlow: () -> Unit,
    onSaveTrigger: (TriggerEmotion, TriggerSourceCategory, TriggerOutcome) -> Unit,
    onApplyRecommendation: (ProactiveRecommendation) -> Unit,
    onAddCustomAlternative: (String) -> Unit,
    onToggleAlternative: (Long, Boolean) -> Unit,
    onDeleteCustomAlternative: (Long) -> Unit,
) {
    val context = LocalContext.current
    val dopamineBringIntoView = remember { BringIntoViewRequester() }

    LaunchedEffect(scrollToDopamineSignal) {
        if (scrollToDopamineSignal > 0 && isDbReady) {
            dopamineBringIntoView.bringIntoView()
        }
    }

    if (!isDbReady) {
        HisnSectionCard(
            title = stringResource(R.string.card_purity_rolling_title),
            badgeText = if (vaultErrorRes != null) {
                stringResource(R.string.badge_alert)
            } else {
                stringResource(R.string.badge_standby)
            },
            badgeTone = if (vaultErrorRes != null) BadgeTone.ALERT_CORAL else BadgeTone.MUTED,
        ) {
            Text(
                text = stringResource(vaultErrorRes ?: R.string.recovery_db_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = if (vaultErrorRes != null) HisnBrandColors.CalmCoral else HisnBrandColors.MutedText,
            )
            if (vaultErrorRes != null) {
                OutlinedButton(
                    onClick = onRetryOpenVault,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HisnBrandColors.Turquoise),
                ) {
                    Text(
                        text = stringResource(R.string.spike_refresh_button),
                        color = HisnBrandColors.Turquoise,
                    )
                }
            }
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Compassionate Rolling Purity Score (FR-08)
        HisnSectionCard(
            title = stringResource(R.string.card_purity_rolling_title),
            badgeText = stringResource(R.string.privacy_zero_cloud_short),
            badgeTone = BadgeTone.GOLD_ACCENT,
            isHighlighted = true,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PurityScoreRing(
                        percent = puritySummary.window30Percent,
                        label = stringResource(R.string.purity_score_format, puritySummary.window30Percent),
                        size = 84.dp,
                    )
                    Text(
                        text = stringResource(R.string.purity_30d_ring_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = HisnBrandColors.PureWhite,
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PurityScoreRing(
                        percent = puritySummary.window90Percent,
                        label = stringResource(R.string.purity_score_format, puritySummary.window90Percent),
                        size = 84.dp,
                    )
                    Text(
                        text = stringResource(R.string.purity_90d_ring_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = HisnBrandColors.PureWhite,
                    )
                }
            }
            Text(
                text = stringResource(
                    R.string.purity_30_90_format,
                    puritySummary.cleanDaysIn30,
                    puritySummary.trackedDaysIn30,
                    puritySummary.cleanDaysIn90,
                    puritySummary.trackedDaysIn90,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = HisnBrandColors.PureWhite,
            )
            Text(
                text = stringResource(
                    R.string.purity_urges_overcome_format,
                    puritySummary.totalUrgesOvercome,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = HisnBrandColors.Turquoise,
            )
            Text(
                text = stringResource(puritySummary.compassionTier.labelRes()),
                style = MaterialTheme.typography.bodySmall,
                color = HisnBrandColors.MutedText,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onRecordCleanDay,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.Turquoise,
                        contentColor = HisnBrandColors.OnTurquoise,
                    ),
                ) {
                    Text(text = stringResource(R.string.purity_log_clean_day_button))
                }
                if (purityFeedbackRes != null) {
                Text(
                    text = stringResource(purityFeedbackRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.Turquoise,
                )
            }
            OutlinedButton(
                    onClick = onRecordUrgeOvercome,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HisnBrandColors.Turquoise),
                ) {
                    Text(
                        text = stringResource(R.string.purity_log_urge_button),
                        color = HisnBrandColors.Turquoise,
                    )
                }
            }
            if (purityFeedbackRes != null) {
                Text(
                    text = stringResource(purityFeedbackRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.Turquoise,
                )
            }
            OutlinedButton(
                onClick = onStartTawbahFlow,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, HisnBrandColors.PremiumGold),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = HisnBrandColors.PremiumGoldDim,
                ),
            ) {
                Text(
                    text = stringResource(R.string.purity_open_tawbah_button),
                    color = HisnBrandColors.PremiumGold,
                )
            }
        }

        // 2. Local Trigger Map (<5s check-in) & Proactive Recommendations (FR-09)
        var selectedEmotion by remember { mutableStateOf(TriggerEmotion.BOREDOM) }
        var selectedSource by remember { mutableStateOf(TriggerSourceCategory.SHORT_VIDEO_FEED) }
        var selectedOutcome by remember { mutableStateOf(TriggerOutcome.URGE_OVERCOME) }

        val chipColors = FilterChipDefaults.filterChipColors(
            containerColor = HisnBrandColors.DeepNavyElevated,
            labelColor = HisnBrandColors.MutedText,
            selectedContainerColor = HisnBrandColors.TurquoiseDim,
            selectedLabelColor = HisnBrandColors.Turquoise,
        )

        HisnSectionCard(
            title = stringResource(R.string.card_trigger_map_title),
            badgeText = if (triggerInsights.totalEntries > 0) {
                stringResource(R.string.badge_active)
            } else {
                stringResource(R.string.badge_ready)
            },
            badgeTone = if (triggerInsights.totalEntries > 0) BadgeTone.ACTIVE_TURQUOISE else BadgeTone.MUTED,
        ) {
            Text(
                text = stringResource(R.string.trigger_map_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = HisnBrandColors.MutedText,
            )
            if (triggerInsights.totalEntries > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HisnMetricChip(
                        label = stringResource(R.string.trigger_logged_count_label),
                        value = triggerInsights.totalEntries.toString(),
                        accentColor = HisnBrandColors.PureWhite,
                        modifier = Modifier.weight(1f),
                    )
                    HisnMetricChip(
                        label = stringResource(R.string.outcome_urge_overcome),
                        value = "${triggerInsights.resistanceRatePercent}%",
                        accentColor = HisnBrandColors.Turquoise,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Text(
                text = stringResource(R.string.trigger_emotion_label),
                style = MaterialTheme.typography.labelMedium,
                color = HisnBrandColors.PureWhite,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TriggerEmotion.entries.forEach { emotion ->
                    val isSelected = selectedEmotion == emotion
                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedEmotion = emotion },
                        label = { Text(text = stringResource(emotion.labelRes())) },
                        colors = chipColors,
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = HisnBrandColors.CardBorder,
                            selectedBorderColor = HisnBrandColors.Turquoise,
                        ),
                    )
                }
            }

            Text(
                text = stringResource(R.string.trigger_source_label),
                style = MaterialTheme.typography.labelMedium,
                color = HisnBrandColors.PureWhite,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TriggerSourceCategory.entries.forEach { source ->
                    val isSelected = selectedSource == source
                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedSource = source },
                        label = { Text(text = stringResource(source.labelRes())) },
                        colors = chipColors,
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = HisnBrandColors.CardBorder,
                            selectedBorderColor = HisnBrandColors.Turquoise,
                        ),
                    )
                }
            }

            Text(
                text = stringResource(R.string.trigger_outcome_label),
                style = MaterialTheme.typography.labelMedium,
                color = HisnBrandColors.PureWhite,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TriggerOutcome.entries.forEach { outcome ->
                    val isSelected = selectedOutcome == outcome
                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedOutcome = outcome },
                        label = { Text(text = stringResource(outcome.labelRes())) },
                        colors = chipColors,
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = HisnBrandColors.CardBorder,
                            selectedBorderColor = HisnBrandColors.Turquoise,
                        ),
                    )
                }
            }

            Button(
                onClick = {
                    onSaveTrigger(selectedEmotion, selectedSource, selectedOutcome)
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HisnBrandColors.Turquoise,
                    contentColor = HisnBrandColors.OnTurquoise,
                ),
            ) {
                Text(text = stringResource(R.string.trigger_save_button))
            }

            if (triggerSavedFeedbackVisible) {
                Text(
                    text = stringResource(R.string.trigger_saved_feedback),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.Turquoise,
                )
            }

            if (triggerInsights.recommendations.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.trigger_recommendations_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = HisnBrandColors.PremiumGold,
                )
                triggerInsights.recommendations.forEach { recommendation ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = HisnBrandColors.DeepNavyElevated,
                        border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(recommendation.labelRes()),
                                style = MaterialTheme.typography.bodySmall,
                                color = HisnBrandColors.PureWhite,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                            )
                            if (purityFeedbackRes != null) {
                Text(
                    text = stringResource(purityFeedbackRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.Turquoise,
                )
            }
            OutlinedButton(
                                onClick = { onApplyRecommendation(recommendation) },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, HisnBrandColors.Turquoise),
                            ) {
                                Text(
                                    text = stringResource(R.string.trigger_apply_action_button),
                                    color = HisnBrandColors.Turquoise,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Personal Dopamine Alternatives (FR-10)
        var customInput by remember { mutableStateOf("") }

        HisnSectionCard(
            title = stringResource(R.string.card_dopamine_title),
            badgeText = alternatives.count { it.isActive }.toString(),
            badgeTone = BadgeTone.GOLD_ACCENT,
            modifier = Modifier.bringIntoViewRequester(dopamineBringIntoView),
        ) {
            Text(
                text = stringResource(R.string.dopamine_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = HisnBrandColors.MutedText,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = customInput,
                    onValueChange = { customInput = it.take(120) },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.dopamine_custom_hint),
                            color = HisnBrandColors.MutedText,
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HisnBrandColors.Turquoise,
                        unfocusedBorderColor = HisnBrandColors.CardBorder,
                        focusedTextColor = HisnBrandColors.PureWhite,
                        unfocusedTextColor = HisnBrandColors.PureWhite,
                        cursorColor = HisnBrandColors.Turquoise,
                    ),
                )
                Button(
                    onClick = {
                        val trimmed = customInput.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddCustomAlternative(trimmed)
                            customInput = ""
                        }
                    },
                    enabled = customInput.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.PremiumGold,
                        contentColor = HisnBrandColors.OnGold,
                        disabledContainerColor = HisnBrandColors.DeepNavyElevated,
                        disabledContentColor = HisnBrandColors.MutedText.copy(alpha = 0.5f),
                    ),
                ) {
                    Text(text = stringResource(R.string.dopamine_add_button))
                }
            }
            if (dopamineErrorRes != null) {
                Text(
                    text = stringResource(dopamineErrorRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.CalmCoral,
                )
            }

            alternatives.forEach { item ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = HisnBrandColors.DeepNavyElevated,
                    border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        ) {
                            Text(
                                text = item.resolveLabel { resId -> context.getString(resId) },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (item.isActive) HisnBrandColors.PureWhite else HisnBrandColors.MutedText,
                            )
                            if (item.usageCount > 0) {
                                Text(
                                    text = stringResource(R.string.dopamine_used_count_format, item.usageCount),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = HisnBrandColors.PremiumGold,
                                )
                            }
                        }
                        if (item.isCustom) {
                            TextButton(onClick = { onDeleteCustomAlternative(item.id) }) {
                                Text(
                                    text = stringResource(R.string.dopamine_delete_button),
                                    color = HisnBrandColors.CalmCoral,
                                )
                            }
                        }
                        Switch(
                            checked = item.isActive,
                            onCheckedChange = { checked -> onToggleAlternative(item.id, checked) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = HisnBrandColors.OnTurquoise,
                                checkedTrackColor = HisnBrandColors.Turquoise,
                                uncheckedThumbColor = HisnBrandColors.MutedText,
                                uncheckedTrackColor = HisnBrandColors.DeepNavy,
                                uncheckedBorderColor = HisnBrandColors.CardBorder,
                            ),
                        )
                    }
                }
            }
        }
    }
}
