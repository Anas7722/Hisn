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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.core.data.repository.CompanionPairingStatus
import org.hisn.core.data.repository.GeneratedZeroKnowledgeSignal
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.recovery.domain.companion.DecodedCompanionSignal

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompanionTabScreen(
    isDbReady: Boolean,
    pairingStatus: CompanionPairingStatus,
    currentPairingCode: String?,
    lastGeneratedSignal: GeneratedZeroKnowledgeSignal?,
    lastDecodedSignal: DecodedCompanionSignal?,
    lastIssuedApprovalCode: String?,
    companionError: String?,
    onGeneratePairing: () -> Unit,
    onPairWithCode: (String) -> Unit,
    onUnpair: () -> Unit,
    onToggleRequireApproval: (Boolean) -> Unit,
    onEmitSignal: (CompanionSignalType) -> Unit,
    onDecryptToken: (String) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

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

    var pairingInput by remember { mutableStateOf("") }
    var incomingTokenInput by remember { mutableStateOf("") }

    // 1. Pairing & Zero-Knowledge Approval Policy Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_companion_pairing_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = stringResource(R.string.companion_privacy_note),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = if (pairingStatus.isPaired) {
                    stringResource(
                        R.string.companion_paired_status_format,
                        pairingStatus.pairFingerprintHex,
                    )
                } else {
                    stringResource(R.string.companion_unpaired_status)
                },
                style = MaterialTheme.typography.bodyMedium,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onGeneratePairing) {
                    Text(text = stringResource(R.string.companion_generate_pair_button))
                }
                if (pairingStatus.isPaired) {
                    OutlinedButton(onClick = onUnpair) {
                        Text(text = stringResource(R.string.companion_unpair_button))
                    }
                }
            }

            if (!currentPairingCode.isNullOrBlank()) {
                Text(
                    text = stringResource(
                        R.string.companion_pair_code_display_format,
                        currentPairingCode,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = { clipboard.setText(AnnotatedString(currentPairingCode)) },
                ) {
                    Text(text = stringResource(R.string.companion_copy_code_button))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = pairingInput,
                    onValueChange = { pairingInput = it },
                    placeholder = { Text(text = stringResource(R.string.companion_paste_pair_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        onPairWithCode(pairingInput)
                        pairingInput = ""
                    },
                    enabled = pairingInput.isNotBlank(),
                ) {
                    Text(text = stringResource(R.string.companion_pair_button))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.companion_require_approval_label),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Switch(
                    checked = pairingStatus.requireApprovalForUnlock,
                    onCheckedChange = onToggleRequireApproval,
                )
            }
        }
    }

    // 2. Emit 69-byte E2EE Symbolic Signals with Live Packet Audit
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_companion_signals_title),
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompanionSignalType.entries.forEach { signal ->
                    OutlinedButton(
                        onClick = { onEmitSignal(signal) },
                        enabled = pairingStatus.isPaired,
                    ) {
                        Text(text = stringResource(signal.labelRes()))
                    }
                }
            }

            if (lastGeneratedSignal != null) {
                if (lastGeneratedSignal.auditResult.passed) {
                    Text(
                        text = stringResource(
                            R.string.companion_packet_audit_format,
                            lastGeneratedSignal.auditResult.packetSizeBytes,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (lastGeneratedSignal.challengeId > 0) {
                    Text(
                        text = stringResource(
                            R.string.companion_challenge_generated_format,
                            lastGeneratedSignal.challengeId,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text(
                    text = stringResource(
                        R.string.companion_generated_token_format,
                        context.getString(lastGeneratedSignal.signalType.labelRes()),
                        lastGeneratedSignal.encodedToken,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(lastGeneratedSignal.encodedToken))
                    },
                ) {
                    Text(text = stringResource(R.string.companion_copy_token_button))
                }
            }
        }
    }

    // 3. Companion Receiver: Decrypt incoming token & derive 6-digit approval code
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_companion_decoder_title),
                style = MaterialTheme.typography.labelLarge,
            )
            OutlinedTextField(
                value = incomingTokenInput,
                onValueChange = { incomingTokenInput = it },
                placeholder = { Text(text = stringResource(R.string.companion_incoming_token_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onDecryptToken(incomingTokenInput) },
                enabled = pairingStatus.isPaired && incomingTokenInput.isNotBlank(),
            ) {
                Text(text = stringResource(R.string.companion_decrypt_button))
            }

            if (lastDecodedSignal != null) {
                Text(
                    text = stringResource(
                        R.string.companion_decoded_result_format,
                        context.getString(lastDecodedSignal.signalType.labelRes()),
                        lastDecodedSignal.sequenceNumber,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (lastDecodedSignal.challengeId > 0 && lastIssuedApprovalCode != null) {
                    Text(
                        text = stringResource(
                            R.string.companion_issued_code_format,
                            lastDecodedSignal.challengeId,
                            lastIssuedApprovalCode,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }

            if (companionError != null) {
                Text(
                    text = stringResource(R.string.companion_error_format, companionError),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
