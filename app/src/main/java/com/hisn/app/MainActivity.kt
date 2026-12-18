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

class MainActivity : ComponentActivity() {

    private val engine by lazy { HisnNative(inputSize = 320) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var backend by remember { mutableStateOf(engine.activeBackend()) }
                    var vulkanReady by remember { mutableStateOf(engine.isVulkanReady()) }
                    var modelLoaded by remember { mutableStateOf(engine.isModelLoaded()) }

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
                        Button(onClick = {
                            engine.initialize("")
                            backend = engine.activeBackend()
                            vulkanReady = engine.isVulkanReady()
                            modelLoaded = engine.isModelLoaded()
                        }) {
                            Text("تهيئة المحرك")
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        engine.close()
        super.onDestroy()
    }
}
