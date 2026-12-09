package org.hisn.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.hisn.app.R
import org.hisn.app.ShieldUiState
import org.hisn.app.SpikeFeedback
import org.hisn.app.ui.components.BadgeTone
import org.hisn.app.ui.components.HisnChecklistRow
import org.hisn.app.ui.components.HisnMetricChip
import org.hisn.app.ui.components.HisnSectionCard
import org.hisn.app.ui.components.HisnShieldEmblem
import org.hisn.app.ui.components.HisnStatusPill
import org.hisn.app.ui.components.PurityScoreRing
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.core.engine.SupportedApiRange
import org.hisn.core.engine.cooldown.CooldownLockStatus
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.tamper.TamperReport
import org.hisn.core.engine.vpn.VpnShieldState
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.GrayscaleActivationMode
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.ai.VisionBlurStyle
import org.hisn.vision.shield.gender.GenderVisionActivationMode
import org.hisn.vision.shield.gender.GenderVisionShieldState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HisnHomeScreen(
    uiState: ShieldUiState,
    vpnState: VpnShieldState,
    purityPercentOverride: Int? = null,
    onStartRescue: () -> Unit,
    onToggleVpn: () -> Unit,
    onToggleGrayscale: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestStartGenderVision: () -> Unit = {},
    onStopGenderVision: () -> Unit = {},
    onSelectGenderTarget: (GenderTarget) -> Unit = {},
    onSelectVisionBlurStyle: (VisionBlurStyle) -> Unit = {},
    onSetVisionBlurAmountPx: (Int) -> Unit = {},
    onSetVisionStrictnessPercent: (Int) -> Unit = {},
    onSetVisionGrayscaleBlur: (Boolean) -> Unit = {},
    onToggleGenderExcludedApp: (String) -> Unit = {},
    onStartCooldown24h: () -> Unit,
    onCancelCooldown: () -> Unit,
    onExecuteApprovedCooldown: () -> Unit,
    onVerifyCompanionApprovalAndExecute: ((String) -> Unit)? = null,
    onToggleLockdown: () -> Unit,
    onToggleLockdownApp: (String) -> Unit,
    onApplyPolicies: () -> Unit,
    onRefreshStatus: () -> Unit,
    openLockdownAppsDialogSignal: Int = 0,
) {
    var showLockdownAppsDialog by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(openLockdownAppsDialogSignal) {
        if (openLockdownAppsDialogSignal > 0) {
            showLockdownAppsDialog = true
        }
    }

    if (showLockdownAppsDialog) {
        AlertDialog(
            onDismissRequest = { showLockdownAppsDialog = false },
            containerColor = HisnBrandColors.DeepNavy,
            titleContentColor = HisnBrandColors.PureWhite,
            textContentColor = HisnBrandColors.MutedText,
            title = {
                Text(
                    text = stringResource(R.string.lockdown_select_apps_title),
                    color = HisnBrandColors.PureWhite,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.lockdown_select_apps_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = HisnBrandColors.MutedText,
                    )
                    if (uiState.selectableApps.isEmpty()) {
                        Text(
                            text = stringResource(R.string.lockdown_no_selectable_apps),
                            style = MaterialTheme.typography.bodyMedium,
                            color = HisnBrandColors.PureWhite,
                        )
                    } else {
                        for (app in uiState.selectableApps) {
                            val selected = app.packageName in uiState.lockdownWindow.targetPackages
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = selected,
                                    onCheckedChange = { onToggleLockdownApp(app.packageName) },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = HisnBrandColors.Turquoise,
                                        uncheckedColor = HisnBrandColors.MutedText,
                                        checkmarkColor = HisnBrandColors.OnTurquoise,
                                    ),
                                )
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = HisnBrandColors.PureWhite,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLockdownAppsDialog = false }) {
                    Text(
                        text = stringResource(R.string.dialog_done_button),
                        color = HisnBrandColors.Turquoise,
                    )
                }
            },
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Luxury Deep-Navy Hero Header with Shield Emblem & Gold Purity Ring
        HisnHeroHeader(
            uiState = uiState,
            effectivePurityPercent = purityPercentOverride ?: uiState.purityPercent,
        )

        // 2. Calm 90-Second Emergency Rescue Banner
        EmergencyRescueBanner(onStartRescue = onStartRescue)

        // 3. Local VPN Network Shield Card
        HisnSectionCard(
            title = stringResource(R.string.card_vpn_title),
            badgeText = if (vpnState.isRunning) {
                stringResource(R.string.badge_active)
            } else {
                stringResource(R.string.badge_inactive)
            },
            badgeTone = if (vpnState.isRunning) BadgeTone.ACTIVE_TURQUOISE else BadgeTone.MUTED,
            isHighlighted = vpnState.isRunning,
        ) {
            Text(
                text = if (vpnState.isRunning) {
                    stringResource(R.string.vpn_status_active)
                } else {
                    stringResource(R.string.vpn_status_inactive)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (vpnState.isRunning) HisnBrandColors.PureWhite else HisnBrandColors.MutedText,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HisnMetricChip(
                    label = stringResource(R.string.metric_blocked_label),
                    value = vpnState.blockedProhibitedCount.toString(),
                    accentColor = HisnBrandColors.Turquoise,
                    modifier = Modifier.weight(1f),
                )
                HisnMetricChip(
                    label = stringResource(R.string.metric_doh_label),
                    value = vpnState.blockedDohCount.toString(),
                    accentColor = HisnBrandColors.PremiumGold,
                    modifier = Modifier.weight(1f),
                )
                HisnMetricChip(
                    label = stringResource(R.string.metric_safesearch_label),
                    value = vpnState.safeSearchEnforcedCount.toString(),
                    accentColor = HisnBrandColors.PureWhite,
                    modifier = Modifier.weight(1f),
                )
            }
            Button(
                onClick = onToggleVpn,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = if (vpnState.isRunning) {
                    ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.DeepNavyElevated,
                        contentColor = HisnBrandColors.PureWhite,
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.Turquoise,
                        contentColor = HisnBrandColors.OnTurquoise,
                    )
                },
            ) {
                Text(
                    text = if (vpnState.isRunning) {
                        stringResource(R.string.vpn_stop_button)
                    } else {
                        stringResource(R.string.vpn_start_button)
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        // 4. Universal Offline Targeted Media Grayscale Card (HaramBlur-style)
        val grayscaleBadgeTone = when (uiState.grayscaleState.activationMode) {
            GrayscaleActivationMode.ACTIVE_TARGETED_MEDIA_MASK -> BadgeTone.ACTIVE_TURQUOISE
            GrayscaleActivationMode.NEEDS_ACCESSIBILITY_SERVICE_PERMISSION -> BadgeTone.GOLD_ACCENT
            GrayscaleActivationMode.DISABLED -> BadgeTone.MUTED
        }
        HisnSectionCard(
            title = stringResource(R.string.card_grayscale_title),
            badgeText = if (uiState.grayscaleState.isGrayscaleEnabled) {
                stringResource(R.string.badge_active)
            } else {
                stringResource(R.string.badge_inactive)
            },
            badgeTone = grayscaleBadgeTone,
            isHighlighted = uiState.grayscaleState.isGrayscaleEnabled,
        ) {
            Text(
                text = stringResource(R.string.grayscale_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = HisnBrandColors.MutedText,
            )
            val grayscaleStatusText = when (uiState.grayscaleState.activationMode) {
                GrayscaleActivationMode.ACTIVE_TARGETED_MEDIA_MASK ->
                    stringResource(R.string.grayscale_status_media_mask_active)
                GrayscaleActivationMode.NEEDS_ACCESSIBILITY_SERVICE_PERMISSION ->
                    stringResource(R.string.grayscale_status_needs_setup)
                GrayscaleActivationMode.DISABLED ->
                    stringResource(R.string.grayscale_status_off)
            }
            Text(
                text = grayscaleStatusText,
                style = MaterialTheme.typography.bodyMedium,
                color = HisnBrandColors.PureWhite,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onToggleGrayscale,
                    shape = RoundedCornerShape(14.dp),
                    colors = if (uiState.grayscaleState.isGrayscaleEnabled) {
                        ButtonDefaults.buttonColors(
                            containerColor = HisnBrandColors.DeepNavyElevated,
                            contentColor = HisnBrandColors.PureWhite,
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = HisnBrandColors.Turquoise,
                            contentColor = HisnBrandColors.OnTurquoise,
                        )
                    },
                ) {
                    Text(
                        text = if (uiState.grayscaleState.isGrayscaleEnabled) {
                            stringResource(R.string.grayscale_disable_button)
                        } else {
                            stringResource(R.string.grayscale_enable_button)
                        },
                    )
                }
                if (uiState.grayscaleState.activationMode ==
                    GrayscaleActivationMode.NEEDS_ACCESSIBILITY_SERVICE_PERMISSION
                ) {
                    OutlinedButton(
                        onClick = onOpenAccessibilitySettings,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, HisnBrandColors.PremiumGold),
                    ) {
                        Text(
                            text = stringResource(R.string.grayscale_open_accessibility_button),
                            color = HisnBrandColors.PremiumGold,
                        )
                    }
                }
            }
        }

        // 4B. Universal On-Device Gender Vision Shield Card (Phase 3)
        GenderVisionShieldSection(
            genderState = uiState.genderVisionState,
            selectableApps = uiState.selectableApps,
            onRequestStart = onRequestStartGenderVision,
            onStop = onStopGenderVision,
            onSelectTarget = onSelectGenderTarget,
            onSelectBlurStyle = onSelectVisionBlurStyle,
            onSetBlurAmountPx = onSetVisionBlurAmountPx,
            onSetStrictnessPercent = onSetVisionStrictnessPercent,
            onSetGrayscaleBlur = onSetVisionGrayscaleBlur,
            onToggleExcludedApp = onToggleGenderExcludedApp,
        )

        // 5. Anti-Tamper Cooldown Lock Card
        var approvalCodeInput by remember { mutableStateOf("") }
        val cooldownTone = when (val cs = uiState.cooldownStatus) {
            CooldownLockStatus.Idle -> BadgeTone.MUTED
            is CooldownLockStatus.Locked -> if (cs.tamperDetected) BadgeTone.ALERT_CORAL else BadgeTone.GOLD_ACCENT
            is CooldownLockStatus.ReadyToApply -> BadgeTone.ACTIVE_TURQUOISE
        }
        val cooldownBadge = when (uiState.cooldownStatus) {
            CooldownLockStatus.Idle -> stringResource(R.string.badge_standby)
            is CooldownLockStatus.Locked -> stringResource(R.string.badge_locked)
            is CooldownLockStatus.ReadyToApply -> stringResource(R.string.badge_ready)
        }
        HisnSectionCard(
            title = stringResource(R.string.card_cooldown_title),
            badgeText = cooldownBadge,
            badgeTone = cooldownTone,
        ) {
            if (uiState.modificationWindowRemainingMinutes > 0) {
                Text(
                    text = stringResource(
                        R.string.cooldown_mod_window_active_format,
                        uiState.modificationWindowRemainingMinutes,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = HisnBrandColors.Turquoise,
                )
            }
            when (val cooldownStatus = uiState.cooldownStatus) {
                CooldownLockStatus.Idle -> {
                    Text(
                        text = stringResource(R.string.cooldown_idle_status),
                        style = MaterialTheme.typography.bodyMedium,
                        color = HisnBrandColors.MutedText,
                    )
                    OutlinedButton(
                        onClick = onStartCooldown24h,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                    ) {
                        Text(
                            text = stringResource(R.string.cooldown_start_24h_button),
                            color = HisnBrandColors.PureWhite,
                        )
                    }
                }
                is CooldownLockStatus.Locked -> {
                    val totalMinutes = cooldownStatus.remainingMillis / 60_000L
                    val hours = totalMinutes / 60L
                    val minutes = totalMinutes % 60L
                    Text(
                        text = stringResource(R.string.cooldown_locked_format, hours, minutes),
                        style = MaterialTheme.typography.bodyLarge,
                        color = HisnBrandColors.PremiumGold,
                    )
                    if (uiState.requireCompanionApproval && uiState.activeChallengeId > 0) {
                        Text(
                            text = stringResource(R.string.cooldown_challenge_format, uiState.activeChallengeId),
                            style = MaterialTheme.typography.bodySmall,
                            color = HisnBrandColors.Turquoise,
                        )
                    }
                    if (cooldownStatus.tamperDetected) {
                        Text(
                            text = stringResource(R.string.cooldown_tamper_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = HisnBrandColors.CalmCoral,
                        )
                    } else {
                        Button(
                            onClick = onCancelCooldown,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HisnBrandColors.Turquoise,
                                contentColor = HisnBrandColors.OnTurquoise,
                            ),
                        ) {
                            Text(text = stringResource(R.string.cooldown_cancel_button))
                        }
                    }
                }
                is CooldownLockStatus.ReadyToApply -> {
                    Text(
                        text = stringResource(R.string.cooldown_ready_status),
                        style = MaterialTheme.typography.bodyMedium,
                        color = HisnBrandColors.Turquoise,
                    )
                    if (uiState.requireCompanionApproval && uiState.activeChallengeId > 0) {
                        Text(
                            text = stringResource(R.string.cooldown_challenge_format, uiState.activeChallengeId),
                            style = MaterialTheme.typography.bodySmall,
                            color = HisnBrandColors.PremiumGold,
                        )
                        OutlinedTextField(
                            value = approvalCodeInput,
                            onValueChange = { approvalCodeInput = it },
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.cooldown_approval_code_label),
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
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                if (uiState.requireCompanionApproval && onVerifyCompanionApprovalAndExecute != null) {
                                    onVerifyCompanionApprovalAndExecute(approvalCodeInput)
                                } else {
                                    onExecuteApprovedCooldown()
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HisnBrandColors.PremiumGold,
                                contentColor = HisnBrandColors.OnGold,
                            ),
                        ) {
                            Text(
                                text = if (uiState.requireCompanionApproval) {
                                    stringResource(R.string.cooldown_verify_unlock_button)
                                } else {
                                    stringResource(R.string.cooldown_execute_button)
                                },
                            )
                        }
                        OutlinedButton(
                            onClick = onCancelCooldown,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, HisnBrandColors.Turquoise),
                        ) {
                            Text(
                                text = stringResource(R.string.cooldown_cancel_button),
                                color = HisnBrandColors.Turquoise,
                            )
                        }
                    }
                }
            }
            if (uiState.cooldownUnlockMessageRes != null) {
                Text(
                    text = stringResource(uiState.cooldownUnlockMessageRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.Turquoise,
                )
            }
        }

        // 6. Scheduled Dark-Hours Lockdown Card (Strict Opt-In)
        val selectedCount = uiState.lockdownWindow.targetPackages.size
        val lockdownTone = when {
            !uiState.lockdownWindow.enabled -> BadgeTone.MUTED
            uiState.lockdownEnforcement.isWindowActiveNow -> BadgeTone.ACTIVE_TURQUOISE
            else -> BadgeTone.GOLD_ACCENT
        }
        val lockdownBadge = when {
            !uiState.lockdownWindow.enabled -> stringResource(R.string.badge_inactive)
            uiState.lockdownEnforcement.isWindowActiveNow -> stringResource(R.string.badge_active)
            else -> stringResource(R.string.badge_scheduled)
        }
        HisnSectionCard(
            title = stringResource(R.string.card_lockdown_title),
            badgeText = lockdownBadge,
            badgeTone = lockdownTone,
            isHighlighted = uiState.lockdownEnforcement.isWindowActiveNow && uiState.lockdownWindow.enabled,
        ) {
            val lockdownText = when {
                !uiState.lockdownWindow.enabled -> stringResource(R.string.lockdown_disabled)
                selectedCount == 0 -> stringResource(R.string.lockdown_no_apps_selected)
                uiState.lockdownEnforcement.isWindowActiveNow &&
                    uiState.lockdownEnforcement.isEnforcedByDeviceOwner ->
                    stringResource(
                        R.string.lockdown_active_enforced_format,
                        uiState.lockdownEnforcement.suspendedPackagesCount,
                    )
                uiState.lockdownEnforcement.isWindowActiveNow ->
                    stringResource(R.string.lockdown_active_advisory)
                else -> stringResource(R.string.lockdown_scheduled_standby_format, selectedCount)
            }
            Text(
                text = lockdownText,
                style = MaterialTheme.typography.bodyMedium,
                color = if (uiState.lockdownWindow.enabled) HisnBrandColors.PureWhite else HisnBrandColors.MutedText,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onToggleLockdown,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                ) {
                    Text(
                        text = if (uiState.lockdownWindow.enabled) {
                            stringResource(R.string.lockdown_toggle_disable)
                        } else {
                            stringResource(R.string.lockdown_toggle_enable)
                        },
                        color = HisnBrandColors.PureWhite,
                    )
                }
                OutlinedButton(
                    onClick = { showLockdownAppsDialog = true },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HisnBrandColors.Turquoise.copy(alpha = 0.7f)),
                ) {
                    Text(
                        text = stringResource(R.string.lockdown_select_apps_button, selectedCount),
                        color = HisnBrandColors.Turquoise,
                    )
                }
            }
        }

        // 7. Fortress Policies & Tamper Detector Card
        FortressPolicySection(
            status = uiState.policyStatus,
            tamperReport = uiState.tamperReport,
            feedback = uiState.applyFeedback,
            isApplying = uiState.isApplyingPolicies,
            onApplyPolicies = onApplyPolicies,
            onRefreshStatus = onRefreshStatus,
        )

        // 8. Compact Privacy & Platform Footer Card
        HisnSystemFooter(uiState = uiState)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenderVisionShieldSection(
    genderState: GenderVisionShieldState,
    selectableApps: List<org.hisn.core.engine.lockdown.SelectableAppInfo>,
    onRequestStart: () -> Unit,
    onStop: () -> Unit,
    onSelectTarget: (GenderTarget) -> Unit,
    onSelectBlurStyle: (VisionBlurStyle) -> Unit,
    onSetBlurAmountPx: (Int) -> Unit,
    onSetStrictnessPercent: (Int) -> Unit,
    onSetGrayscaleBlur: (Boolean) -> Unit,
    onToggleExcludedApp: (String) -> Unit,
) {
    var showExcludedAppsDialog by remember { mutableStateOf(false) }
    var sliderBlurAmount by remember(genderState.blurAmountPx) {
        mutableFloatStateOf(genderState.blurAmountPx.toFloat())
    }
    var sliderStrictness by remember(genderState.strictnessPercent) {
        mutableFloatStateOf(genderState.strictnessPercent.toFloat())
    }
    val excludedSet = (genderState.appScope as? VisionAppScope.ExcludePackages)?.excluded.orEmpty()

    if (showExcludedAppsDialog) {
        AlertDialog(
            onDismissRequest = { showExcludedAppsDialog = false },
            containerColor = HisnBrandColors.DeepNavy,
            titleContentColor = HisnBrandColors.PureWhite,
            textContentColor = HisnBrandColors.MutedText,
            title = {
                Text(
                    text = stringResource(R.string.gender_vision_excluded_apps_title),
                    color = HisnBrandColors.PureWhite,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.gender_vision_excluded_apps_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = HisnBrandColors.MutedText,
                    )
                    if (selectableApps.isEmpty()) {
                        Text(
                            text = stringResource(R.string.lockdown_no_selectable_apps),
                            style = MaterialTheme.typography.bodyMedium,
                            color = HisnBrandColors.PureWhite,
                        )
                    } else {
                        for (app in selectableApps) {
                            val excluded = app.packageName in excludedSet
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = excluded,
                                    onCheckedChange = { onToggleExcludedApp(app.packageName) },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = HisnBrandColors.PremiumGold,
                                        uncheckedColor = HisnBrandColors.MutedText,
                                        checkmarkColor = HisnBrandColors.OnGold,
                                    ),
                                )
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = HisnBrandColors.PureWhite,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExcludedAppsDialog = false }) {
                    Text(
                        text = stringResource(R.string.dialog_done_button),
                        color = HisnBrandColors.Turquoise,
                    )
                }
            },
        )
    }

    val (badgeText, badgeTone) = when (genderState.activationMode) {
        GenderVisionActivationMode.ACTIVE_TARGETED_BLUR,
        GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR,
        -> stringResource(R.string.badge_active) to BadgeTone.ACTIVE_TURQUOISE
        GenderVisionActivationMode.NEEDS_OVERLAY_PERMISSION,
        GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT,
        -> stringResource(R.string.gender_vision_badge_setup) to BadgeTone.GOLD_ACCENT
        GenderVisionActivationMode.PAUSED_SCREEN_OFF,
        GenderVisionActivationMode.PAUSED_EXCLUDED_APP,
        GenderVisionActivationMode.PAUSED_SECURE_WINDOW,
        -> stringResource(R.string.gender_vision_badge_paused) to BadgeTone.GOLD_ACCENT
        GenderVisionActivationMode.DISABLED -> stringResource(R.string.badge_inactive) to BadgeTone.MUTED
    }

    val statusText = when (genderState.activationMode) {
        GenderVisionActivationMode.ACTIVE_TARGETED_BLUR ->
            stringResource(R.string.gender_vision_status_active_targeted)
        GenderVisionActivationMode.ACTIVE_FULL_SCREEN_BLUR ->
            stringResource(R.string.gender_vision_status_active_full)
        GenderVisionActivationMode.NEEDS_OVERLAY_PERMISSION ->
            stringResource(R.string.gender_vision_status_needs_overlay)
        GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT ->
            stringResource(R.string.gender_vision_status_needs_capture)
        GenderVisionActivationMode.PAUSED_SCREEN_OFF ->
            stringResource(R.string.gender_vision_status_paused_screen_off)
        GenderVisionActivationMode.PAUSED_EXCLUDED_APP ->
            stringResource(R.string.gender_vision_status_paused_excluded)
        GenderVisionActivationMode.PAUSED_SECURE_WINDOW ->
            stringResource(R.string.gender_vision_status_paused_secure)
        GenderVisionActivationMode.DISABLED ->
            stringResource(R.string.gender_vision_status_off)
    }

    HisnSectionCard(
        title = stringResource(R.string.card_gender_vision_title),
        badgeText = badgeText,
        badgeTone = badgeTone,
        isHighlighted = genderState.isActive,
    ) {
        Text(
            text = stringResource(R.string.gender_vision_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = HisnBrandColors.MutedText,
        )
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = if (genderState.isActive) HisnBrandColors.PureWhite else HisnBrandColors.MutedText,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HisnMetricChip(
                label = stringResource(R.string.gender_vision_metric_latency_label),
                value = stringResource(
                    R.string.gender_vision_metric_latency_format,
                    genderState.metrics.lastLatencyMs,
                ),
                accentColor = HisnBrandColors.Turquoise,
                modifier = Modifier.weight(1f),
            )
            HisnMetricChip(
                label = stringResource(R.string.gender_vision_metric_offline_label),
                value = stringResource(R.string.gender_vision_metric_offline_value),
                accentColor = HisnBrandColors.PremiumGold,
                modifier = Modifier.weight(1f),
            )
            HisnMetricChip(
                label = stringResource(R.string.gender_vision_metric_disk_label),
                value = stringResource(R.string.gender_vision_metric_disk_value),
                accentColor = HisnBrandColors.PureWhite,
                modifier = Modifier.weight(1f),
            )
        }

        Text(
            text = stringResource(R.string.gender_vision_target_label),
            style = MaterialTheme.typography.labelMedium,
            color = HisnBrandColors.MutedText,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val targets = listOf(
                GenderTarget.FEMALE to R.string.gender_vision_target_female,
                GenderTarget.MALE to R.string.gender_vision_target_male,
                GenderTarget.BOTH to R.string.gender_vision_target_both,
            )
            for ((target, labelRes) in targets) {
                val selected = genderState.target == target
                OutlinedButton(
                    onClick = { onSelectTarget(target) },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) HisnBrandColors.Turquoise else HisnBrandColors.CardBorder,
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (selected) HisnBrandColors.TurquoiseDim else HisnBrandColors.DeepNavyElevated,
                        contentColor = if (selected) HisnBrandColors.Turquoise else HisnBrandColors.PureWhite,
                    ),
                ) {
                    Text(text = stringResource(labelRes))
                }
            }
        }

        Text(
            text = stringResource(R.string.gender_vision_style_label),
            style = MaterialTheme.typography.labelMedium,
            color = HisnBrandColors.MutedText,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val styles = listOf(
                VisionBlurStyle.TARGETED_BOUNDING_BOX to R.string.gender_vision_style_targeted,
                VisionBlurStyle.FULL_SCREEN to R.string.gender_vision_style_fullscreen,
            )
            for ((style, labelRes) in styles) {
                val selected = genderState.blurStyle == style
                OutlinedButton(
                    onClick = { onSelectBlurStyle(style) },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) HisnBrandColors.PremiumGold else HisnBrandColors.CardBorder,
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (selected) HisnBrandColors.PremiumGoldDim else HisnBrandColors.DeepNavyElevated,
                        contentColor = if (selected) HisnBrandColors.PremiumGold else HisnBrandColors.PureWhite,
                    ),
                ) {
                    Text(text = stringResource(labelRes))
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(
                    R.string.gender_vision_blur_amount_format,
                    sliderBlurAmount.roundToInt(),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = HisnBrandColors.PureWhite,
            )
            Slider(
                value = sliderBlurAmount,
                onValueChange = { sliderBlurAmount = it },
                onValueChangeFinished = { onSetBlurAmountPx(sliderBlurAmount.roundToInt()) },
                valueRange = 10f..40f,
                steps = 5,
                colors = SliderDefaults.colors(
                    thumbColor = HisnBrandColors.Turquoise,
                    activeTrackColor = HisnBrandColors.Turquoise,
                    inactiveTrackColor = HisnBrandColors.CardBorder,
                ),
            )
            Text(
                text = stringResource(
                    R.string.gender_vision_strictness_format,
                    sliderStrictness.roundToInt(),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = HisnBrandColors.PureWhite,
            )
            Slider(
                value = sliderStrictness,
                onValueChange = { sliderStrictness = it },
                onValueChangeFinished = { onSetStrictnessPercent(sliderStrictness.roundToInt()) },
                valueRange = 0f..100f,
                steps = 9,
                colors = SliderDefaults.colors(
                    thumbColor = HisnBrandColors.PremiumGold,
                    activeTrackColor = HisnBrandColors.PremiumGold,
                    inactiveTrackColor = HisnBrandColors.CardBorder,
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.gender_vision_grayscale_blur_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = HisnBrandColors.PureWhite,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Switch(
                    checked = genderState.grayscaleBlur,
                    onCheckedChange = onSetGrayscaleBlur,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = HisnBrandColors.OnTurquoise,
                        checkedTrackColor = HisnBrandColors.Turquoise,
                        uncheckedThumbColor = HisnBrandColors.MutedText,
                        uncheckedTrackColor = HisnBrandColors.DeepNavyElevated,
                    ),
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!genderState.isActive) {
                val actionRes = when (genderState.activationMode) {
                    GenderVisionActivationMode.NEEDS_OVERLAY_PERMISSION ->
                        R.string.gender_vision_grant_overlay_button
                    GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT ->
                        R.string.gender_vision_grant_capture_button
                    else -> R.string.gender_vision_enable_button
                }
                Button(
                    onClick = onRequestStart,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.Turquoise,
                        contentColor = HisnBrandColors.OnTurquoise,
                    ),
                ) {
                    Text(text = stringResource(actionRes))
                }
            } else {
                Button(
                    onClick = onStop,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.DeepNavyElevated,
                        contentColor = HisnBrandColors.PureWhite,
                    ),
                ) {
                    Text(text = stringResource(R.string.gender_vision_stop_button))
                }
            }
            OutlinedButton(
                onClick = { showExcludedAppsDialog = true },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
            ) {
                Text(
                    text = stringResource(R.string.gender_vision_excluded_apps_button, excludedSet.size),
                    color = HisnBrandColors.MutedText,
                )
            }
        }
    }
}

@Composable
private fun HisnHeroHeader(
    uiState: ShieldUiState,
    effectivePurityPercent: Int,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (uiState.isFortress) {
                HisnBrandColors.PremiumGold.copy(alpha = 0.45f)
            } else {
                HisnBrandColors.Turquoise.copy(alpha = 0.40f)
            },
        ),
        colors = CardDefaults.cardColors(containerColor = HisnBrandColors.DeepNavy),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            HisnBrandColors.DeepNavyElevated,
                            HisnBrandColors.DeepNavy,
                        ),
                    ),
                )
                .padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    HisnShieldEmblem(size = 48.dp, isFortress = uiState.isFortress)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineMedium,
                            color = HisnBrandColors.PureWhite,
                        )
                        Text(
                            text = stringResource(R.string.home_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = HisnBrandColors.MutedText,
                        )
                    }
                    PurityScoreRing(
                        percent = effectivePurityPercent,
                        label = stringResource(R.string.purity_score_format, effectivePurityPercent),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HisnStatusPill(
                        text = if (uiState.isFortress) {
                            stringResource(R.string.tier_fortress_short)
                        } else {
                            stringResource(R.string.tier_standard_label)
                        },
                        tone = if (uiState.isFortress) BadgeTone.GOLD_ACCENT else BadgeTone.ACTIVE_TURQUOISE,
                    )
                    if (uiState.isZeroCloud) {
                        HisnStatusPill(
                            text = stringResource(R.string.privacy_zero_cloud_short),
                            tone = BadgeTone.ACTIVE_TURQUOISE,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmergencyRescueBanner(onStartRescue: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = HisnBrandColors.CalmCoralContainer),
        border = BorderStroke(1.dp, HisnBrandColors.CalmCoralBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.rescue_banner_title),
                style = MaterialTheme.typography.titleMedium,
                color = HisnBrandColors.PureWhite,
            )
            Text(
                text = stringResource(R.string.rescue_banner_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = HisnBrandColors.MutedText,
            )
            Button(
                onClick = onStartRescue,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HisnBrandColors.CalmCoral,
                    contentColor = HisnBrandColors.PureWhite,
                ),
            ) {
                Text(
                    text = stringResource(R.string.rescue_open_button),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun FortressPolicySection(
    status: FortressPolicyStatus,
    tamperReport: TamperReport,
    feedback: SpikeFeedback?,
    isApplying: Boolean,
    onApplyPolicies: () -> Unit,
    onRefreshStatus: () -> Unit,
) {
    val tone = when {
        tamperReport.isTampered -> BadgeTone.ALERT_CORAL
        status.isFullPhase1Hardened -> BadgeTone.GOLD_ACCENT
        status.isDeviceOwnerActive -> BadgeTone.ACTIVE_TURQUOISE
        else -> BadgeTone.MUTED
    }
    val badgeText = when {
        tamperReport.isTampered -> stringResource(R.string.badge_alert)
        status.isFullPhase1Hardened -> stringResource(R.string.badge_hardened)
        status.isDeviceOwnerActive -> stringResource(R.string.badge_active)
        else -> stringResource(R.string.badge_standby)
    }

    HisnSectionCard(
        title = stringResource(R.string.card_spike_title),
        badgeText = badgeText,
        badgeTone = tone,
        isHighlighted = status.isFullPhase1Hardened,
    ) {
        if (!status.isFortressFlavor) {
            Text(
                text = stringResource(R.string.spike_standard_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = HisnBrandColors.MutedText,
            )
        } else {
            HisnChecklistRow(
                text = if (status.isDeviceOwnerActive) {
                    stringResource(R.string.spike_owner_active)
                } else {
                    stringResource(R.string.spike_owner_inactive)
                },
                isActive = status.isDeviceOwnerActive,
            )
            HisnChecklistRow(
                text = if (status.isSafeBootDisallowed) {
                    stringResource(R.string.spike_safe_boot_locked)
                } else {
                    stringResource(R.string.spike_safe_boot_unlocked)
                },
                isActive = status.isSafeBootDisallowed,
            )
            HisnChecklistRow(
                text = if (status.isProfileIsolationEnforced) {
                    stringResource(R.string.spike_profile_locked)
                } else {
                    stringResource(R.string.spike_profile_unlocked)
                },
                isActive = status.isProfileIsolationEnforced,
            )
            HisnChecklistRow(
                text = if (status.isUninstallBlocked) {
                    stringResource(R.string.fortress_uninstall_locked)
                } else {
                    stringResource(R.string.fortress_uninstall_unlocked)
                },
                isActive = status.isUninstallBlocked,
            )
            HisnChecklistRow(
                text = if (status.isDateTimeConfigDisallowed) {
                    stringResource(R.string.fortress_datetime_locked)
                } else {
                    stringResource(R.string.fortress_datetime_unlocked)
                },
                isActive = status.isDateTimeConfigDisallowed,
            )
            HisnChecklistRow(
                text = if (tamperReport.isTampered) {
                    stringResource(R.string.tamper_alert_format, tamperReport.events.size)
                } else {
                    stringResource(R.string.tamper_clean_status)
                },
                isActive = !tamperReport.isTampered,
                isAlert = tamperReport.isTampered,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onApplyPolicies,
                    enabled = status.isDeviceOwnerActive && !isApplying,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HisnBrandColors.PremiumGold,
                        contentColor = HisnBrandColors.OnGold,
                        disabledContainerColor = HisnBrandColors.DeepNavyElevated,
                        disabledContentColor = HisnBrandColors.MutedText.copy(alpha = 0.6f),
                    ),
                ) {
                    Text(text = stringResource(R.string.spike_apply_button))
                }
                OutlinedButton(
                    onClick = onRefreshStatus,
                    enabled = !isApplying,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
                ) {
                    Text(
                        text = stringResource(R.string.spike_refresh_button),
                        color = HisnBrandColors.PureWhite,
                    )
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
                is SpikeFeedback.Failed -> stringResource(
                    R.string.spike_failed_feedback,
                    feedback.reason,
                )
                null -> null
            }
            if (feedbackText != null) {
                Text(
                    text = feedbackText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (feedback is SpikeFeedback.Failed || feedback is SpikeFeedback.Partial) {
                        HisnBrandColors.CalmCoral
                    } else {
                        HisnBrandColors.Turquoise
                    },
                )
            }
        }
    }
}

@Composable
private fun HisnSystemFooter(uiState: ShieldUiState) {
    val apiText = if (SupportedApiRange.isSupported(uiState.sdkInt)) {
        stringResource(R.string.api_supported_format, uiState.sdkInt)
    } else {
        stringResource(R.string.api_unsupported_format, uiState.sdkInt)
    }
    HisnSectionCard(
        title = stringResource(R.string.card_privacy_title),
        badgeText = stringResource(R.string.card_api_title),
        badgeTone = BadgeTone.MUTED,
    ) {
        Text(
            text = stringResource(R.string.privacy_zero_cloud_label),
            style = MaterialTheme.typography.bodyMedium,
            color = HisnBrandColors.PureWhite,
        )
        Text(
            text = apiText,
            style = MaterialTheme.typography.bodySmall,
            color = HisnBrandColors.MutedText,
        )
    }
}
