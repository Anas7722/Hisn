package org.hisn.app

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.engine.SupportedApiRange
import org.hisn.core.engine.TierCapabilitiesProvider
import org.hisn.core.engine.policy.FortressPolicyControllerProvider
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.policy.PolicyApplyResult
import org.hisn.recovery.domain.PurityScoreCalculator

sealed interface SpikeFeedback {
    data object Applied : SpikeFeedback
    data class Partial(val appliedCount: Int, val failedCount: Int) : SpikeFeedback
    data object NotDeviceOwner : SpikeFeedback
    data object StandardFlavor : SpikeFeedback
    data object Failed : SpikeFeedback
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tier = TierCapabilitiesProvider.current()
        val storage = LocalStorageConfig()
        val policyController = FortressPolicyControllerProvider.create()
        val puritySample = PurityScoreCalculator.calculatePercentage(
            cleanDays = PurityScoreCalculator.DEFAULT_WINDOW_DAYS,
            windowDays = PurityScoreCalculator.DEFAULT_WINDOW_DAYS,
        )
        setContent {
            val scope = rememberCoroutineScope()
            val lifecycleOwner = LocalLifecycleOwner.current
            var policyStatus by remember {
                mutableStateOf(
                    FortressPolicyStatus(
                        isFortressFlavor = tier.deviceOwnerSupported,
                        isDeviceOwnerActive = false,
                        isSafeBootDisallowed = false,
                        isProfileIsolationEnforced = false,
                        sdkInt = Build.VERSION.SDK_INT,
                    ),
                )
            }
            var applyFeedback by remember { mutableStateOf<SpikeFeedback?>(null) }

            fun refreshPolicyStatusAsync() {
                scope.launch {
                    policyStatus = withContext(Dispatchers.IO) {
                        policyController.inspectStatus(applicationContext)
                    }
                }
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        refreshPolicyStatusAsync()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    HisnHomeScreen(
                        isFortress = tier.deviceOwnerSupported,
                        sdkInt = Build.VERSION.SDK_INT,
                        isZeroCloud = !storage.cloudSyncEnabled && !storage.analyticsEnabled,
                        purityPercent = puritySample,
                        policyStatus = policyStatus,
                        applyFeedback = applyFeedback,
                        onApplyPolicies = {
                            scope.launch {
                                val (result, refreshed) = withContext(Dispatchers.IO) {
                                    val r = policyController.applyPhase0SpikePolicies(applicationContext)
                                    val s = policyController.inspectStatus(applicationContext)
                                    r to s
                                }
                                applyFeedback = when (result) {
                                    is PolicyApplyResult.Applied -> SpikeFeedback.Applied
                                    is PolicyApplyResult.PartialFailure -> SpikeFeedback.Partial(
                                        appliedCount = result.appliedRestrictions.size,
                                        failedCount = result.failedRestrictions.size,
                                    )
                                    PolicyApplyResult.NotDeviceOwner -> SpikeFeedback.NotDeviceOwner
                                    PolicyApplyResult.NotSupportedInStandardFlavor -> SpikeFeedback.StandardFlavor
                                    is PolicyApplyResult.Failed -> SpikeFeedback.Failed
                                }
                                policyStatus = refreshed
                            }
                        },
                        onRefreshStatus = { refreshPolicyStatusAsync() },
                    )
                }
            }
        }
    }
}

@Composable
fun HisnHomeScreen(
    isFortress: Boolean,
    sdkInt: Int,
    isZeroCloud: Boolean,
    purityPercent: Int,
    policyStatus: FortressPolicyStatus,
    applyFeedback: SpikeFeedback?,
    onApplyPolicies: () -> Unit,
    onRefreshStatus: () -> Unit,
) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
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

            InfoCard(
                title = stringResource(R.string.card_tier_title),
                value = if (isFortress) {
                    stringResource(R.string.tier_fortress_label)
                } else {
                    stringResource(R.string.tier_standard_label)
                },
            )

            val apiText = if (SupportedApiRange.isSupported(sdkInt)) {
                stringResource(R.string.api_supported_format, sdkInt)
            } else {
                stringResource(R.string.api_unsupported_format, sdkInt)
            }
            InfoCard(
                title = stringResource(R.string.card_api_title),
                value = apiText,
            )

            FortressSpikeCard(
                status = policyStatus,
                feedback = applyFeedback,
                onApplyPolicies = onApplyPolicies,
                onRefreshStatus = onRefreshStatus,
            )

            if (isZeroCloud) {
                InfoCard(
                    title = stringResource(R.string.card_privacy_title),
                    value = stringResource(R.string.privacy_zero_cloud_label),
                )
            }

            InfoCard(
                title = stringResource(R.string.card_purity_title),
                value = stringResource(R.string.purity_score_format, purityPercent),
            )
        }
    }
}

@Composable
private fun FortressSpikeCard(
    status: FortressPolicyStatus,
    feedback: SpikeFeedback?,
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onApplyPolicies,
                        enabled = status.isDeviceOwnerActive,
                    ) {
                        Text(text = stringResource(R.string.spike_apply_button))
                    }
                    OutlinedButton(onClick = onRefreshStatus) {
                        Text(text = stringResource(R.string.spike_refresh_button))
                    }
                }
                val feedbackText = when (feedback) {
                    SpikeFeedback.Applied -> stringResource(R.string.spike_applied_feedback)
                    is SpikeFeedback.Partial -> stringResource(
                        R.string.spike_partial_feedback,
                        feedback.appliedCount,
                        feedback.failedCount,
                    )
                    SpikeFeedback.NotDeviceOwner -> stringResource(R.string.spike_not_owner_feedback)
                    SpikeFeedback.StandardFlavor -> stringResource(R.string.spike_standard_notice)
                    SpikeFeedback.Failed -> stringResource(R.string.spike_failed_feedback)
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
