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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.app.ShieldUiState
import org.hisn.app.SpikeFeedback
import org.hisn.core.engine.SupportedApiRange
import org.hisn.core.engine.cooldown.CooldownLockStatus
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.tamper.TamperReport
import org.hisn.core.engine.vpn.VpnShieldState
import org.hisn.vision.shield.GrayscaleActivationMode

@Composable
fun HisnHomeScreen(
    uiState: ShieldUiState,
    vpnState: VpnShieldState,
    onStartRescue: () -> Unit,
    onToggleVpn: () -> Unit,
    onToggleGrayscale: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onStartCooldown24h: () -> Unit,
    onCancelCooldown: () -> Unit,
    onExecuteApprovedCooldown: () -> Unit,
    onToggleLockdown: () -> Unit,
    onApplyPolicies: () -> Unit,
    onRefreshStatus: () -> Unit,
) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                text = stringResource(R.string.home_subtitle),
                style = MaterialTheme.typography.bodyMedium,
            )

            // 1. 90-Second Emergency Rescue Banner
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.rescue_banner_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.rescue_banner_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = onStartRescue,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(text = stringResource(R.string.rescue_open_button))
                    }
                }
            }

            // 2. Local VPN Network Shield Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.card_vpn_title),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = if (vpnState.isRunning) {
                            stringResource(R.string.vpn_status_active)
                        } else {
                            stringResource(R.string.vpn_status_inactive)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(
                            R.string.vpn_stats_format,
                            vpnState.blockedProhibitedCount,
                            vpnState.blockedDohCount,
                            vpnState.safeSearchEnforcedCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = onToggleVpn) {
                        Text(
                            text = if (vpnState.isRunning) {
                                stringResource(R.string.vpn_stop_button)
                            } else {
                                stringResource(R.string.vpn_start_button)
                            },
                        )
                    }
                }
            }

            // 3. Universal Offline Grayscale Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.card_grayscale_title),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = stringResource(R.string.grayscale_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val grayscaleStatusText = when (uiState.grayscaleState.activationMode) {
                        GrayscaleActivationMode.SYSTEM_MONOCHROME_ACTIVE ->
                            stringResource(R.string.grayscale_status_system)
                        GrayscaleActivationMode.NEEDS_SYSTEM_ACCESSIBILITY_SETUP ->
                            stringResource(R.string.grayscale_status_needs_setup)
                        GrayscaleActivationMode.DISABLED ->
                            stringResource(R.string.grayscale_status_off)
                    }
                    Text(text = grayscaleStatusText, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onToggleGrayscale) {
                            Text(
                                text = if (uiState.grayscaleState.isGrayscaleEnabled) {
                                    stringResource(R.string.grayscale_disable_button)
                                } else {
                                    stringResource(R.string.grayscale_enable_button)
                                },
                            )
                        }
                        if (uiState.grayscaleState.activationMode ==
                            GrayscaleActivationMode.NEEDS_SYSTEM_ACCESSIBILITY_SETUP
                        ) {
                            OutlinedButton(onClick = onOpenAccessibilitySettings) {
                                Text(text = stringResource(R.string.grayscale_open_accessibility_button))
                            }
                        }
                    }
                }
            }

            // 4. Anti-Tamper Cooldown Lock Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.card_cooldown_title),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    when (val cooldownStatus = uiState.cooldownStatus) {
                        CooldownLockStatus.Idle -> {
                            Text(
                                text = stringResource(R.string.cooldown_idle_status),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            OutlinedButton(onClick = onStartCooldown24h) {
                                Text(text = stringResource(R.string.cooldown_start_24h_button))
                            }
                        }
                        is CooldownLockStatus.Locked -> {
                            val totalMinutes = cooldownStatus.remainingMillis / 60_000L
                            val hours = totalMinutes / 60L
                            val minutes = totalMinutes % 60L
                            Text(
                                text = stringResource(R.string.cooldown_locked_format, hours, minutes),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (cooldownStatus.tamperDetected) {
                                Text(
                                    text = stringResource(R.string.cooldown_tamper_warning),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            } else {
                                Button(onClick = onCancelCooldown) {
                                    Text(text = stringResource(R.string.cooldown_cancel_button))
                                }
                            }
                        }
                        is CooldownLockStatus.ReadyToApply -> {
                            Text(
                                text = stringResource(R.string.cooldown_ready_status),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = onExecuteApprovedCooldown) {
                                    Text(text = stringResource(R.string.cooldown_execute_button))
                                }
                                OutlinedButton(onClick = onCancelCooldown) {
                                    Text(text = stringResource(R.string.cooldown_cancel_button))
                                }
                            }
                        }
                    }
                }
            }

            // 5. Scheduled Dark-Hours Lockdown Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.card_lockdown_title),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val lockdownText = when {
                        !uiState.lockdownWindow.enabled -> stringResource(R.string.lockdown_disabled)
                        uiState.lockdownEnforcement.isWindowActiveNow &&
                            uiState.lockdownEnforcement.isEnforcedByDeviceOwner ->
                            stringResource(
                                R.string.lockdown_active_enforced_format,
                                uiState.lockdownEnforcement.suspendedPackagesCount,
                            )
                        uiState.lockdownEnforcement.isWindowActiveNow ->
                            stringResource(R.string.lockdown_active_advisory)
                        else -> stringResource(R.string.lockdown_scheduled_standby)
                    }
                    Text(text = lockdownText, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onToggleLockdown) {
                        Text(
                            text = if (uiState.lockdownWindow.enabled) {
                                stringResource(R.string.lockdown_toggle_disable)
                            } else {
                                stringResource(R.string.lockdown_toggle_enable)
                            },
                        )
                    }
                }
            }

            // 6. Fortress Policies & Tamper Detector Card
            FortressPolicyCard(
                status = uiState.policyStatus,
                tamperReport = uiState.tamperReport,
                feedback = uiState.applyFeedback,
                isApplying = uiState.isApplyingPolicies,
                onApplyPolicies = onApplyPolicies,
                onRefreshStatus = onRefreshStatus,
            )

            // 7. System Info Cards
            InfoCard(
                title = stringResource(R.string.card_tier_title),
                value = if (uiState.isFortress) {
                    stringResource(R.string.tier_fortress_label)
                } else {
                    stringResource(R.string.tier_standard_label)
                },
            )

            val apiText = if (SupportedApiRange.isSupported(uiState.sdkInt)) {
                stringResource(R.string.api_supported_format, uiState.sdkInt)
            } else {
                stringResource(R.string.api_unsupported_format, uiState.sdkInt)
            }
            InfoCard(title = stringResource(R.string.card_api_title), value = apiText)

            if (uiState.isZeroCloud) {
                InfoCard(
                    title = stringResource(R.string.card_privacy_title),
                    value = stringResource(R.string.privacy_zero_cloud_label),
                )
            }

            InfoCard(
                title = stringResource(R.string.card_purity_title),
                value = stringResource(R.string.purity_score_format, uiState.purityPercent),
            )
        }
    }
}

@Composable
private fun FortressPolicyCard(
    status: FortressPolicyStatus,
    tamperReport: TamperReport,
    feedback: SpikeFeedback?,
    isApplying: Boolean,
    onApplyPolicies: () -> Unit,
    onRefreshStatus: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.card_spike_title),
                style = MaterialTheme.typography.labelLarge,
            )
            if (!status.isFortressFlavor) {
                Text(
                    text = stringResource(R.string.spike_standard_notice),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    text = if (status.isDeviceOwnerActive) {
                        stringResource(R.string.spike_owner_active)
                    } else {
                        stringResource(R.string.spike_owner_inactive)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isSafeBootDisallowed) {
                        stringResource(R.string.spike_safe_boot_locked)
                    } else {
                        stringResource(R.string.spike_safe_boot_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isProfileIsolationEnforced) {
                        stringResource(R.string.spike_profile_locked)
                    } else {
                        stringResource(R.string.spike_profile_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isUninstallBlocked) {
                        stringResource(R.string.fortress_uninstall_locked)
                    } else {
                        stringResource(R.string.fortress_uninstall_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (status.isDateTimeConfigDisallowed) {
                        stringResource(R.string.fortress_datetime_locked)
                    } else {
                        stringResource(R.string.fortress_datetime_unlocked)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (tamperReport.isTampered) {
                        stringResource(R.string.tamper_alert_format, tamperReport.events.size)
                    } else {
                        stringResource(R.string.tamper_clean_status)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onApplyPolicies,
                        enabled = status.isDeviceOwnerActive && !isApplying,
                    ) {
                        Text(text = stringResource(R.string.spike_apply_button))
                    }
                    OutlinedButton(onClick = onRefreshStatus, enabled = !isApplying) {
                        Text(text = stringResource(R.string.spike_refresh_button))
                    }
                }
                val feedbackText = when (feedback) {
                    SpikeFeedback.Applied -> stringResource(R.string.spike_applied_feedback)
                    is SpikeFeedback.Partial -> stringResource(
                        R.string.spike_partial_feedback,
                        feedback.appliedCount,
                        feedback.failedCount,
                        feedback.failureDetails,
                    )
                    SpikeFeedback.NotDeviceOwner -> stringResource(R.string.spike_not_owner_feedback)
                    SpikeFeedback.StandardFlavor -> stringResource(R.string.spike_standard_notice)
                    is SpikeFeedback.Failed -> stringResource(R.string.spike_failed_feedback, feedback.reason)
                    null -> null
                }
                if (feedbackText != null) {
                    Text(
                        text = feedbackText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    value: String,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.labelLarge)
            Text(text = value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
