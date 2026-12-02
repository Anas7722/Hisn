package org.hisn.app

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.engine.SupportedApiRange
import org.hisn.core.engine.TierCapabilitiesProvider
import org.hisn.recovery.domain.PurityScoreCalculator

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tier = TierCapabilitiesProvider.current()
        val storage = LocalStorageConfig()
        val puritySample = PurityScoreCalculator.calculatePercentage(
            cleanDays = PurityScoreCalculator.DEFAULT_WINDOW_DAYS,
            windowDays = PurityScoreCalculator.DEFAULT_WINDOW_DAYS,
        )
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    HisnHomeScreen(
                        isFortress = tier.deviceOwnerSupported,
                        sdkInt = Build.VERSION.SDK_INT,
                        isZeroCloud = !storage.cloudSyncEnabled && !storage.analyticsEnabled,
                        purityPercent = puritySample,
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
) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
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
