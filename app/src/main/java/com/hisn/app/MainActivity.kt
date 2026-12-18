package com.hisn.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private val engine by lazy { HisnNative(inputSize = 320) }
    private val bgExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var backend by remember { mutableStateOf(engine.activeBackend()) }
                    var vulkanReady by remember { mutableStateOf(engine.isVulkanReady()) }
                    var modelLoaded by remember { mutableStateOf(engine.isModelLoaded()) }
                    var initMs by remember { mutableStateOf<Double?>(null) }
                    var isInitializing by remember { mutableStateOf(false) }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(text = "حصن — المرحلة 1 (نواة السرعة)", style = MaterialTheme.typography.headlineSmall)
                        Text(text = "المسار النشط: $backend")
                        Text(text = "Vulkan جاهز: ${if (vulkanReady) "نعم" else "لا"}")
                        Text(text = "النموذج محمّل: ${if (modelLoaded) "نعم" else "لا (بانتظار ملف INT8)"}")
                        initMs?.let { Text(text = "زمن التهيئة: ${"%.1f".format(it)} ms") }
                        Button(
                            enabled = !isInitializing,
                            onClick = {
                                isInitializing = true
                                val modelFile = File(getExternalFilesDir(null), "yolo11n_android_litert_optimized.tflite")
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

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        engine.close()
        super.onDestroy()
    }
}
