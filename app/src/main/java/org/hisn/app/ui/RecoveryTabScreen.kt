package org.hisn.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.ProactiveRecommendation
import org.hisn.recovery.domain.PuritySummary
import org.hisn.recovery.domain.TriggerEmotion
import org.hisn.recovery.domain.TriggerInsightReport
import org.hisn.recovery.domain.TriggerOutcome
import org.hisn.recovery.domain.TriggerSourceCategory

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecoveryTabScreen(
    isDbReady: Boolean,
    puritySummary: PuritySummary,
    triggerInsights: TriggerInsightReport,
    alternatives: List<DopamineAlternativeItem>,
    triggerSavedFeedbackVisible: Boolean,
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

    if (!isDbReady) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.recovery_db_loading),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
            )
        }
        return
    }

    // 1. Compassionate Rolling Purity Score (FR-08)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_purity_rolling_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = stringResource(
                    R.string.purity_30_90_format,
                    puritySummary.window30Percent,
                    puritySummary.cleanDaysIn30,
                    puritySummary.trackedDaysIn30,
                    puritySummary.window90Percent,
                    puritySummary.cleanDaysIn90,
                    puritySummary.trackedDaysIn90,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(
                    R.string.purity_urges_overcome_format,
                    puritySummary.totalUrgesOvercome,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(puritySummary.compassionTier.labelRes()),
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onRecordCleanDay) {
                    Text(text = stringResource(R.string.purity_log_clean_day_button))
                }
                OutlinedButton(onClick = onRecordUrgeOvercome) {
                    Text(text = stringResource(R.string.purity_log_urge_button))
                }
            }
            OutlinedButton(
                onClick = onStartTawbahFlow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = stringResource(R.string.purity_open_tawbah_button))
            }
        }
    }

    // 2. Local Trigger Map (<5s check-in) & Proactive Recommendations (FR-09)
    var selectedEmotion by remember { mutableStateOf(TriggerEmotion.BOREDOM) }
    var selectedSource by remember { mutableStateOf(TriggerSourceCategory.SHORT_VIDEO_FEED) }
    var selectedOutcome by remember { mutableStateOf(TriggerOutcome.URGE_OVERCOME) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_trigger_map_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = stringResource(R.string.trigger_map_subtitle),
                style = MaterialTheme.typography.bodySmall,
            )
            if (triggerInsights.totalEntries > 0) {
                Text(
                    text = stringResource(
                        R.string.trigger_insights_summary_format,
                        triggerInsights.totalEntries,
                        triggerInsights.resistanceRatePercent,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Text(
                text = stringResource(R.string.trigger_emotion_label),
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TriggerEmotion.entries.forEach { emotion ->
                    FilterChip(
                        selected = selectedEmotion == emotion,
                        onClick = { selectedEmotion = emotion },
                        label = { Text(text = stringResource(emotion.labelRes())) },
                    )
                }
            }

            Text(
                text = stringResource(R.string.trigger_source_label),
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TriggerSourceCategory.entries.forEach { source ->
                    FilterChip(
                        selected = selectedSource == source,
                        onClick = { selectedSource = source },
                        label = { Text(text = stringResource(source.labelRes())) },
                    )
                }
            }

            Text(
                text = stringResource(R.string.trigger_outcome_label),
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TriggerOutcome.entries.forEach { outcome ->
                    FilterChip(
                        selected = selectedOutcome == outcome,
                        onClick = { selectedOutcome = outcome },
                        label = { Text(text = stringResource(outcome.labelRes())) },
                    )
                }
            }

            Button(
                onClick = {
                    onSaveTrigger(selectedEmotion, selectedSource, selectedOutcome)
                },
            ) {
                Text(text = stringResource(R.string.trigger_save_button))
            }

            if (triggerSavedFeedbackVisible) {
                Text(
                    text = stringResource(R.string.trigger_saved_feedback),
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (triggerInsights.recommendations.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.trigger_recommendations_title),
                    style = MaterialTheme.typography.labelMedium,
                )
                triggerInsights.recommendations.forEach { recommendation ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(recommendation.labelRes()),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        OutlinedButton(onClick = { onApplyRecommendation(recommendation) }) {
                            Text(text = stringResource(R.string.trigger_apply_action_button))
                        }
                    }
                }
            }
        }
    }

    // 3. Personal Dopamine Alternatives (FR-10)
    var customInput by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_dopamine_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = stringResource(R.string.dopamine_subtitle),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = customInput,
                    onValueChange = { customInput = it },
                    placeholder = { Text(text = stringResource(R.string.dopamine_custom_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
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
                ) {
                    Text(text = stringResource(R.string.dopamine_add_button))
                }
            }

            alternatives.forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = item.resolveLabel { resId -> context.getString(resId) },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (item.usageCount > 0) {
                            Text(
                                text = stringResource(R.string.dopamine_used_count_format, item.usageCount),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (item.isCustom) {
                        TextButton(onClick = { onDeleteCustomAlternative(item.id) }) {
                            Text(text = stringResource(R.string.dopamine_delete_button))
                        }
                    }
                    Switch(
                        checked = item.isActive,
                        onCheckedChange = { checked -> onToggleAlternative(item.id, checked) },
                    )
                }
            }
        }
    }
}
