package org.hisn.app.ui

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
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TawbahFlowEngine
import org.hisn.recovery.domain.TawbahSessionState
import org.hisn.recovery.domain.TawbahStep

@Composable
fun TawbahFlowScreen(
    state: TawbahSessionState,
    onAcknowledgeIdentity: () -> Unit,
    onConfirmRepentance: (Boolean) -> Unit,
    onSelectGap: (SecurityGapType) -> Unit,
    onCompleteFlow: () -> Unit,
    onCancel: () -> Unit,
) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.tawbah_screen_title),
                style = MaterialTheme.typography.headlineSmall,
            )

            when (state.currentStep) {
                TawbahStep.SEPARATE_SIN_FROM_IDENTITY -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.tawbah_step_1_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(R.string.tawbah_step_1_body),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Button(onClick = onAcknowledgeIdentity) {
                                Text(text = stringResource(R.string.tawbah_continue_button))
                            }
                        }
                    }
                }

                TawbahStep.RENEW_REPENTANCE_AND_WUDU -> {
                    var prayed by remember { mutableStateOf(state.prayedTwoRakaat) }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.tawbah_step_2_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(R.string.tawbah_step_2_body),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(checked = prayed, onCheckedChange = { prayed = it })
                                Text(
                                    text = stringResource(R.string.tawbah_prayed_checkbox),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Button(onClick = { onConfirmRepentance(prayed) }) {
                                Text(text = stringResource(R.string.tawbah_step_next_button))
                            }
                        }
                    }
                }

                TawbahStep.IDENTIFY_SECURITY_GAP -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.tawbah_step_3_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            SecurityGapType.entries.forEach { gap ->
                                OutlinedButton(
                                    onClick = { onSelectGap(gap) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(text = stringResource(gap.labelRes()))
                                }
                            }
                        }
                    }
                }

                TawbahStep.GAP_CLOSURE_COMMITMENT -> {
                    val gap = state.selectedGap
                    val closure = state.recommendedClosure ?: gap?.let { TawbahFlowEngine.recommendedClosureFor(it) }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.tawbah_step_4_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (gap != null) {
                                Text(
                                    text = stringResource(gap.labelRes()),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (closure != null) {
                                Text(
                                    text = stringResource(closure.labelRes()),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                            Button(
                                onClick = onCompleteFlow,
                                enabled = gap != null,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(text = stringResource(R.string.tawbah_complete_button))
                            }
                        }
                    }
                }
            }

            OutlinedButton(onClick = onCancel) {
                Text(text = stringResource(R.string.tawbah_cancel_button))
            }
        }
    }
}
