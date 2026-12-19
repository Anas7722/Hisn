package com.hisn.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.unit.dp
import com.hisn.app.HisnSettingsState

private val classLabels = listOf(
    "وجه أنثوي",
    "وجه ذكري",
    "شعر / رأس",
    "مناطق مكشوفة",
    "محتوى إباحي / NSFW",
    "رسوم / مانغا غير لائقة",
)

@Composable
fun SettingsScreen(
    settings: HisnSettingsState,
    onSettingsChange: (HisnSettingsState) -> Unit,
    onClearCache: () -> Unit,
) {
    var domainInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("إعدادات الحماية والمتصفح", style = MaterialTheme.typography.titleLarge)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("وضع القراءة / المطالعة", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "يوقف الاستدلال (0 NPU) ويبقي الصور مطموسة.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Switch(
                checked = settings.readingMode,
                onCheckedChange = { onSettingsChange(settings.copy(readingMode = it)) }
            )
        }

        HorizontalDivider()

        Text("شدة الطمس: ${settings.blurRadiusPx} px", style = MaterialTheme.typography.bodyLarge)
        Slider(
            value = settings.blurRadiusPx.toFloat(),
            onValueChange = { onSettingsChange(settings.copy(blurRadiusPx = it.toInt())) },
            valueRange = 8f..48f
        )

        Text(
            "عتبة الثقة للكشف: ${"%.2f".format(settings.scoreThreshold)}",
            style = MaterialTheme.typography.bodyLarge
        )
        Slider(
            value = settings.scoreThreshold,
            onValueChange = { onSettingsChange(settings.copy(scoreThreshold = it)) },
            valueRange = 0.20f..0.85f
        )

        HorizontalDivider()

        Text("الفئات المفعّلة للطمس", style = MaterialTheme.typography.titleMedium)
        classLabels.forEachIndexed { index, label ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = settings.isClassEnabled(index),
                    onCheckedChange = { checked ->
                        onSettingsChange(settings.withClassToggled(index, checked))
                    }
                )
            }
        }

        HorizontalDivider()

        Text("المواقع المستثناة", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = domainInput,
                onValueChange = { domainInput = it },
                singleLine = true,
                modifier = Modifier.weight(1f),
                label = { Text("مثال: example.com") }
            )
            Button(onClick = {
                val clean = domainInput.trim().lowercase().removePrefix("www.")
                if (clean.isNotEmpty()) {
                    onSettingsChange(settings.copy(excludedDomains = settings.excludedDomains + clean))
                    domainInput = ""
                }
            }) {
                Text("إضافة")
            }
        }

        settings.excludedDomains.sorted().forEach { domain ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(domain, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = {
                    onSettingsChange(settings.copy(excludedDomains = settings.excludedDomains - domain))
                }) {
                    Text("حذف")
                }
            }
        }

        HorizontalDivider()

        Button(
            onClick = onClearCache,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("مسح ذاكرة بصمات الصور (dHash Cache)")
        }
    }
}
