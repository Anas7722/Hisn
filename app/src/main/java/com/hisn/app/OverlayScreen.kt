package com.hisn.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun OverlayScreen() {
    val context = LocalContext.current

    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var a11yConnected by remember { mutableStateOf(HisnAccessibilityOverlayService.activeInstance != null) }
    var usingA11yOverlay by remember { mutableStateOf(HisnOverlayService.usingAccessibilityOverlay) }
    var isRunning by remember { mutableStateOf(HisnOverlayService.running) }
    var readingMode by remember { mutableStateOf(HisnOverlayService.readingMode) }
    var lastError by remember { mutableStateOf(HisnOverlayService.lastError) }
    var statusNote by remember { mutableStateOf(HisnOverlayService.statusNote) }
    var captureW by remember { mutableIntStateOf(HisnOverlayService.captureWidth) }
    var captureH by remember { mutableIntStateOf(HisnOverlayService.captureHeight) }
    var backend by remember { mutableStateOf(HisnOverlayService.activeBackend) }
    var detectorRuns by remember { mutableLongStateOf(HisnOverlayService.detectorRuns) }
    var trackedFrames by remember { mutableLongStateOf(HisnOverlayService.trackedFrames) }
    var level0Skipped by remember { mutableLongStateOf(HisnOverlayService.level0Skipped) }
    var activeTracks by remember { mutableIntStateOf(HisnOverlayService.activeTracks) }
    var activeBoxes by remember { mutableIntStateOf(HisnOverlayService.activeBoxes) }
    var lastTrackerMs by remember { mutableFloatStateOf(HisnOverlayService.lastTrackerMs) }
    var lastFrameMs by remember { mutableFloatStateOf(HisnOverlayService.lastFrameMs) }

    LaunchedEffect(Unit) {
        while (true) {
            hasOverlayPermission = Settings.canDrawOverlays(context)
            a11yConnected = HisnAccessibilityOverlayService.activeInstance != null
            usingA11yOverlay = HisnOverlayService.usingAccessibilityOverlay
            isRunning = HisnOverlayService.running
            readingMode = HisnOverlayService.readingMode
            lastError = HisnOverlayService.lastError
            statusNote = HisnOverlayService.statusNote
            captureW = HisnOverlayService.captureWidth
            captureH = HisnOverlayService.captureHeight
            backend = HisnOverlayService.activeBackend
            detectorRuns = HisnOverlayService.detectorRuns
            trackedFrames = HisnOverlayService.trackedFrames
            level0Skipped = HisnOverlayService.level0Skipped
            activeTracks = HisnOverlayService.activeTracks
            activeBoxes = HisnOverlayService.activeBoxes
            lastTrackerMs = HisnOverlayService.lastTrackerMs
            lastFrameMs = HisnOverlayService.lastFrameMs
            delay(500)
        }
    }

    val captureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val startIntent = Intent(context, HisnOverlayService::class.java).apply {
                action = HisnOverlayService.ACTION_START
                putExtra(HisnOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(HisnOverlayService.EXTRA_RESULT_DATA, data)
                putExtra(HisnOverlayService.EXTRA_READING_MODE, readingMode)
            }
            context.startForegroundService(startIntent)
        } else {
            lastError = "تم إلغاء إذن التقاط الشاشة"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "حصن — الوضع الشامل (MediaProjection + Overlay)",
            style = MaterialTheme.typography.headlineSmall
        )

        Text(
            text = "ملاحظة: ضمان Zero-Leak متاح في المتصفح المدمج فقط، بينما يعمل الوضع الشامل بأقصى سرعة ممكنة ضمن قيود أندرويد (MediaProjection وOverlay).",
            style = MaterialTheme.typography.bodySmall
        )

        if (!hasOverlayPermission) {
            Button(
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("منح إذن العرض فوق التطبيقات")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val opacityBadge = if (usingA11yOverlay || a11yConnected) {
                    "طبقة التعتيم الكامل (\u2066100%\u2069): مفعّلة"
                } else {
                    "طبقة التعتيم الكامل (\u2066100%\u2069): احتياطي (حد أقصى \u20660.8\u2069)"
                }
                Text(
                    text = opacityBadge,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "تُستخدم حصراً لرفع تعتيم درع البكسلات إلى 100% دون قراءة أي نصوص أو محتوى من الشاشة.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (a11yConnected) "إعدادات إمكانية الوصول (مفعّل)" else "تفعيل التعتيم الكامل 100% (إمكانية الوصول)"
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = !isRunning,
                onClick = {
                    val pm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                        as MediaProjectionManager
                    captureLauncher.launch(pm.createScreenCaptureIntent())
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("تشغيل الوضع الشامل")
            }

            OutlinedButton(
                enabled = isRunning,
                onClick = {
                    val stopIntent = Intent(context, HisnOverlayService::class.java).apply {
                        action = HisnOverlayService.ACTION_STOP
                    }
                    context.startService(stopIntent)
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("إيقاف")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "وضع القراءة (\u20660 NPU\u2069)")
            Switch(
                checked = readingMode,
                onCheckedChange = { checked ->
                    readingMode = checked
                    HisnOverlayService.readingMode = checked
                    if (isRunning) {
                        val intent = Intent(context, HisnOverlayService::class.java).apply {
                            action = HisnOverlayService.ACTION_SET_READING_MODE
                            putExtra(HisnOverlayService.EXTRA_READING_MODE, checked)
                        }
                        context.startService(intent)
                    }
                }
            )
        }

        OutlinedButton(
            enabled = isRunning,
            onClick = {
                val intent = Intent(context, HisnOverlayService::class.java).apply {
                    action = HisnOverlayService.ACTION_RESET_TRACKER
                }
                context.startService(intent)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("إعادة ضبط المتتبع (Scene Cut)")
        }

        lastError?.let { err ->
            Text(
                text = "تنبيه: $err",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        statusNote?.let { note ->
            Text(
                text = note,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "إحصاءات الوضع الشامل الحية",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(text = "الحالة: ${if (isRunning) "يعمل" else "متوقف"}")
                Text(text = "إذن العرض فوق التطبيقات: ${if (hasOverlayPermission) "ممنوح" else "غير ممنوح"}")
                Text(text = "دقة الالتقاط: ${if (captureW > 0 && captureH > 0) "${captureW}×${captureH}" else "—"}")
                Text(text = "المسار النشط: $backend")
                Text(text = "تشغيلات الكاشف (detectorRuns): $detectorRuns")
                Text(text = "الإطارات المتتبعة (trackedFrames): $trackedFrames")
                Text(text = "تخطي Level 0 (level0Skipped): $level0Skipped")
                Text(text = "المسارات النشطة (activeTracks): $activeTracks")
                Text(text = "مربعات الطمس المعروضة (activeBoxes): $activeBoxes")
                Text(text = "آخر زمن متتبع: \u2066${"%.3f".format(lastTrackerMs)} ms\u2069")
                Text(text = "آخر زمن إطار: \u2066${"%.3f".format(lastFrameMs)} ms\u2069")
            }
        }
    }
}
