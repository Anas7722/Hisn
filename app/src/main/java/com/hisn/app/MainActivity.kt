package com.hisn.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.hisn.app.browser.HisnBrowserScreen
import com.hisn.app.ui.SettingsScreen
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private val engine by lazy { HisnNative(inputSize = 320) }
    private val settingsStore by lazy { HisnSettingsStore(this) }
    private val bgExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val initialSettings = settingsStore.load()
        engine.updateSettings(
            readingMode = initialSettings.readingMode,
            scoreThreshold = initialSettings.scoreThreshold,
            enabledMask = initialSettings.enabledMask,
        )

        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        var selectedTab by remember { mutableIntStateOf(0) }
                        var settings by remember { mutableStateOf(initialSettings) }

                        var backend by remember { mutableStateOf(engine.activeBackend()) }
                        var vulkanReady by remember { mutableStateOf(engine.isVulkanReady()) }
                        var modelLoaded by remember { mutableStateOf(engine.isModelLoaded()) }
                        var initMs by remember { mutableStateOf<Double?>(null) }
                        var isInitializing by remember { mutableStateOf(false) }

                        var cacheHits by remember { mutableLongStateOf(engine.cacheHits()) }
                        var cacheMisses by remember { mutableLongStateOf(engine.cacheMisses()) }
                        var cacheSize by remember { mutableIntStateOf(engine.cacheSize()) }
                        var lastDecisionMs by remember { mutableFloatStateOf(engine.lastDecisionMs()) }

                        val refreshStats = {
                            cacheHits = engine.cacheHits()
                            cacheMisses = engine.cacheMisses()
                            cacheSize = engine.cacheSize()
                            lastDecisionMs = engine.lastDecisionMs()
                        }

                        val updateSettings: (HisnSettingsState) -> Unit = { next ->
                            settings = next
                            settingsStore.save(next)
                            engine.updateSettings(
                                readingMode = next.readingMode,
                                scoreThreshold = next.scoreThreshold,
                                enabledMask = next.enabledMask,
                            )
                        }

                        val tabs = listOf("المتصفح", "الوضع الشامل", "الإعدادات", "التشخيص")

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .systemBarsPadding()
                        ) {
                            TabRow(selectedTabIndex = selectedTab) {
                                tabs.forEachIndexed { index, title ->
                                    Tab(
                                        selected = selectedTab == index,
                                        onClick = {
                                            selectedTab = index
                                            refreshStats()
                                        },
                                        text = { Text(title) }
                                    )
                                }
                            }

                            Box(modifier = Modifier.weight(1f)) {
                                // Keep WebView mounted across tab switches so open pages & scroll state persist.
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .alpha(if (selectedTab == 0) 1f else 0f)
                                        .zIndex(if (selectedTab == 0) 1f else 0f)
                                ) {
                                    HisnBrowserScreen(
                                        engine = engine,
                                        engineExecutor = bgExecutor,
                                        settings = settings,
                                        isActiveTab = selectedTab == 0,
                                        onStatsChanged = refreshStats,
                                    )
                                }

                                if (selectedTab == 1) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(2f)
                                    ) {
                                        OverlayScreen()
                                    }
                                } else if (selectedTab == 2) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(2f)
                                    ) {
                                        SettingsScreen(
                                            settings = settings,
                                            onSettingsChange = updateSettings,
                                            onClearCache = {
                                                engine.clearCache()
                                                refreshStats()
                                            },
                                        )
                                    }
                                } else if (selectedTab == 3) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(2f)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(24.dp),
                                            verticalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Text(
                                                text = "حصن — التشخيص (المرحلة 2)",
                                                style = MaterialTheme.typography.headlineSmall
                                            )
                                            Text(text = "المسار النشط: $backend")
                                            Text(text = "Vulkan جاهز: ${if (vulkanReady) "نعم" else "لا"}")
                                            Text(
                                                text = "النموذج محمّل: ${if (modelLoaded) "نعم" else "لا (يبقى الطمس المبدئي فعّالاً)"}"
                                            )
                                            initMs?.let {
                                                Text(text = "زمن التهيئة: ${"%.1f".format(it)} ms")
                                            }
                                            Text(text = "إصابات الكاش (Cache Hits): $cacheHits")
                                            Text(text = "إخفاقات الكاش (Cache Misses): $cacheMisses")
                                            Text(text = "العناصر المخزنة: $cacheSize / 512")
                                            Text(text = "آخر زمن قرار: ${"%.2f".format(lastDecisionMs)} ms")

                                            Button(
                                                enabled = !isInitializing,
                                                onClick = {
                                                    isInitializing = true
                                                    val modelFile = File(
                                                        getExternalFilesDir(null),
                                                        "yolo11n_android_litert_optimized.tflite"
                                                    )
                                                    val path = if (modelFile.exists()) modelFile.absolutePath else ""
                                                    bgExecutor.execute {
                                                        val t0 = System.nanoTime()
                                                        engine.initialize(path)
                                                        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                                                        val newBackend = engine.activeBackend()
                                                        val newVulkan = engine.isVulkanReady()
                                                        val newLoaded = engine.isModelLoaded()
                                                        runOnUiThread {
                                                            initMs = elapsedMs
                                                            backend = newBackend
                                                            vulkanReady = newVulkan
                                                            modelLoaded = newLoaded
                                                            isInitializing = false
                                                            refreshStats()
                                                        }
                                                    }
                                                }
                                            ) {
                                                Text(if (isInitializing) "جاري التهيئة..." else "تهيئة المحرك")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        engine.close()
        super.onDestroy()
    }
}
