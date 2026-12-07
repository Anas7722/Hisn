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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import org.hisn.app.ui.components.BadgeTone
import org.hisn.app.ui.components.HisnSectionCard
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.core.data.repository.CompanionPairingStatus
import org.hisn.core.data.repository.GeneratedZeroKnowledgeSignal
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.recovery.domain.companion.DecodedCompanionSignal

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompanionTabScreen(
    isDbReady: Boolean,
    vaultErrorRes: Int? = null,
    pairingStatus: CompanionPairingStatus,
    currentPairingCode: String?,
    lastGeneratedSignal: GeneratedZeroKnowledgeSignal?,
    lastDecodedSignal: DecodedCompanionSignal?,
    lastIssuedApprovalCode: String?,
    companionErrorRes: Int? = null,
    onRetryOpenVault: () -> Unit = {},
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
        HisnSectionCard(
            title = stringResource(R.string.card_companion_pairing_title),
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

    var pairingInput by remember { mutableStateOf("") }
    var incomingTokenInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (companionErrorRes != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = HisnBrandColors.CalmCoralContainer,
                border = BorderStroke(1.dp, HisnBrandColors.CalmCoralBorder),
            ) {
                Text(
                    text = stringResource(companionErrorRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.PureWhite,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
                )
            }
        }
        // 1. Pairing & Zero-Knowledge Approval Policy Card
        HisnSectionCard(
            title = stringResource(R.string.card_companion_pairing_title),
            badgeText = if (pairingStatus.isPaired) {
                stringResource(R.string.badge_paired)
            } else {
                stringResource(R.string.badge_unpaired)
            },
            badgeTone = if (pairingStatus.isPaired) BadgeTone.ACTIVE_TURQUOISE else BadgeTone.MUTED,
            isHighlighted = pairingStatus.isPaired,
        ) {
            Text(
                text = stringResource(R.string.companion_privacy_note),
                style = MaterialTheme.typography.bodySmall,
                color = HisnBrandColors.MutedText,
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
                color = if (pairingStatus.isPaired) HisnBrandColors.Turquoise else HisnBrandColors.PureWhite,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onGeneratePairing,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.Turquoise,
                        contentColor = HisnBrandColors.OnTurquoise,
                    ),
                ) {
                    Text(text = stringResource(R.string.companion_generate_pair_button))
                }
                if (pairingStatus.isPaired) {
                    OutlinedButton(
                        onClick = onUnpair,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, HisnBrandColors.CalmCoralBorder),
                    ) {
                        Text(
                            text = stringResource(R.string.companion_unpair_button),
                            color = HisnBrandColors.CalmCoral,
                        )
                    }
                }
            }

            if (!currentPairingCode.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = HisnBrandColors.DeepNavyElevated,
                    border = BorderStroke(1.dp, HisnBrandColors.PremiumGold.copy(alpha = 0.5f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.companion_pair_code_display_format,
                                currentPairingCode,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = HisnBrandColors.PureWhite,
                        )
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(currentPairingCode)) },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HisnBrandColors.PremiumGold),
                        ) {
                            Text(
                                text = stringResource(R.string.companion_copy_code_button),
                                color = HisnBrandColors.PremiumGold,
                            )
                        }
                    }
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
                    placeholder = {
                        Text(
                            text = stringResource(R.string.companion_paste_pair_hint),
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
                        onPairWithCode(pairingInput)
                        pairingInput = ""
                    },
                    enabled = pairingInput.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.PremiumGold,
                        contentColor = HisnBrandColors.OnGold,
                        disabledContainerColor = HisnBrandColors.DeepNavyElevated,
                        disabledContentColor = HisnBrandColors.MutedText.copy(alpha = 0.5f),
                    ),
                ) {
                    Text(text = stringResource(R.string.companion_pair_button))
                }
            }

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
                        text = stringResource(R.string.companion_require_approval_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = HisnBrandColors.PureWhite,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                    Switch(
                        checked = pairingStatus.requireApprovalForUnlock,
                        onCheckedChange = onToggleRequireApproval,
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

        // 2. Emit 69-byte E2EE Symbolic Signals with Live Packet Audit
        HisnSectionCard(
            title = stringResource(R.string.card_companion_signals_title),
            badgeText = stringResource(R.string.badge_audited_69b),
            badgeTone = BadgeTone.GOLD_ACCENT,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompanionSignalType.entries.forEach { signal ->
                    val accent = when (signal) {
                        CompanionSignalType.EMERGENCY_SOS,
                        CompanionSignalType.TAMPER_DETECTED,
                        -> HisnBrandColors.CalmCoral
                        CompanionSignalType.UNLOCK_APPROVAL_REQUEST -> HisnBrandColors.PremiumGold
                        CompanionSignalType.DUA_ENCOURAGEMENT -> HisnBrandColors.Turquoise
                    }
                    OutlinedButton(
                        onClick = { onEmitSignal(signal) },
                        enabled = pairingStatus.isPaired,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (pairingStatus.isPaired) accent else HisnBrandColors.CardBorder,
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = HisnBrandColors.DeepNavyElevated,
                        ),
                    ) {
                        Text(
                            text = stringResource(signal.labelRes()),
                            color = if (pairingStatus.isPaired) accent else HisnBrandColors.MutedText,
                        )
                    }
                }
            }

            if (lastGeneratedSignal != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = HisnBrandColors.DeepNavyElevated,
                    border = BorderStroke(1.dp, HisnBrandColors.Turquoise.copy(alpha = 0.5f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (lastGeneratedSignal.auditResult.passed) {
                            Text(
                                text = stringResource(
                                    R.string.companion_packet_audit_format,
                                    lastGeneratedSignal.auditResult.packetSizeBytes,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = HisnBrandColors.Turquoise,
                            )
                        }
                        if (lastGeneratedSignal.challengeId > 0) {
                            Text(
                                text = stringResource(
                                    R.string.companion_challenge_generated_format,
                                    lastGeneratedSignal.challengeId,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = HisnBrandColors.PremiumGold,
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.companion_generated_token_format,
                                context.getString(lastGeneratedSignal.signalType.labelRes()),
                                lastGeneratedSignal.encodedToken,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = HisnBrandColors.PureWhite,
                        )
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(lastGeneratedSignal.encodedToken))
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HisnBrandColors.Turquoise),
                        ) {
                            Text(
                                text = stringResource(R.string.companion_copy_token_button),
                                color = HisnBrandColors.Turquoise,
                            )
                        }
                    }
                }
            }
        }

        // 3. Companion Receiver: Decrypt incoming token & derive 6-digit approval code
        HisnSectionCard(
            title = stringResource(R.string.card_companion_decoder_title),
            badgeText = when {
                pairingStatus.requireApprovalForUnlock -> stringResource(R.string.badge_locked)
                lastDecodedSignal != null -> stringResource(R.string.badge_ready)
                else -> stringResource(R.string.badge_standby)
            },
            badgeTone = when {
                pairingStatus.requireApprovalForUnlock -> BadgeTone.GOLD_ACCENT
                lastDecodedSignal != null -> BadgeTone.ACTIVE_TURQUOISE
                else -> BadgeTone.MUTED
            },
        ) {
            if (pairingStatus.requireApprovalForUnlock) {
                Text(
                    text = stringResource(R.string.companion_decoder_locked_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.MutedText,
                )
            } else {
                OutlinedTextField(
                    value = incomingTokenInput,
                    onValueChange = { incomingTokenInput = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.companion_incoming_token_hint),
                            color = HisnBrandColors.MutedText,
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HisnBrandColors.Turquoise,
                        unfocusedBorderColor = HisnBrandColors.CardBorder,
                        focusedTextColor = HisnBrandColors.PureWhite,
                        unfocusedTextColor = HisnBrandColors.PureWhite,
                        cursorColor = HisnBrandColors.Turquoise,
                    ),
                )
                Button(
                    onClick = { onDecryptToken(incomingTokenInput) },
                    enabled = pairingStatus.isPaired && incomingTokenInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.Turquoise,
                        contentColor = HisnBrandColors.OnTurquoise,
                        disabledContainerColor = HisnBrandColors.DeepNavyElevated,
                        disabledContentColor = HisnBrandColors.MutedText.copy(alpha = 0.5f),
                    ),
                ) {
                    Text(text = stringResource(R.string.companion_decrypt_button))
                }

                if (lastDecodedSignal != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = HisnBrandColors.DeepNavyElevated,
                        border = BorderStroke(1.dp, HisnBrandColors.PremiumGold.copy(alpha = 0.5f)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.companion_decoded_result_format,
                                    context.getString(lastDecodedSignal.signalType.labelRes()),
                                    lastDecodedSignal.sequenceNumber,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = HisnBrandColors.PureWhite,
                            )
                            if (lastDecodedSignal.challengeId > 0 && lastIssuedApprovalCode != null) {
                                Text(
                                    text = stringResource(
                                        R.string.companion_issued_code_format,
                                        lastDecodedSignal.challengeId,
                                        lastIssuedApprovalCode,
                                    ),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = HisnBrandColors.PremiumGold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
