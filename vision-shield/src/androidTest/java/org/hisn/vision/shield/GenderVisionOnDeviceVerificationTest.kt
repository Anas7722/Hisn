package org.hisn.vision.shield

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hisn.vision.shield.ai.LiteRtGenderVisionPipeline
import org.hisn.vision.shield.ai.NormalizedRect
import org.hisn.vision.shield.ai.VisionBlurStyle
import org.hisn.vision.shield.gender.FastInMemoryBlurEngine
import org.hisn.vision.shield.gender.GenderVisionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class GenderVisionOnDeviceVerificationTest {

    @Test
    fun offlineLiteRtPipelineRunsUnder120msWithZeroDiskWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        val assetSizes = listOf(
            LiteRtGenderVisionPipeline.ASSET_FACE_MODEL,
            LiteRtGenderVisionPipeline.ASSET_PERSON_MODEL,
            LiteRtGenderVisionPipeline.ASSET_GENDER_MODEL,
        ).sumOf { path ->
            context.assets.openFd(path).use { it.length }
        }
        assertTrue(
            "Bundled TFLite models ($assetSizes bytes) must be < 25MB",
            assetSizes in 1L until (25L * 1024L * 1024L),
        )

        val storageBefore = snapshotDirs(
            context.filesDir,
            context.cacheDir,
            context.noBackupFilesDir,
            context.externalCacheDir,
        )

        val pipeline = LiteRtGenderVisionPipeline.create(context)
        val frame = buildSyntheticPortraitFrame(360, 640)
        try {
            // Warm-up run (JIT/XNNPACK initialization)
            pipeline.analyzeFrame(frame, GenderTarget.FEMALE, VisionBlurStyle.TARGETED_BOUNDING_BOX)

            var totalLatencyMs = 0L
            val iterations = 10
            for (i in 0 until iterations) {
                val target = when (i % 3) {
                    0 -> GenderTarget.FEMALE
                    1 -> GenderTarget.MALE
                    else -> GenderTarget.BOTH
                }
                val style = if (i % 2 == 0) {
                    VisionBlurStyle.TARGETED_BOUNDING_BOX
                } else {
                    VisionBlurStyle.FULL_SCREEN
                }
                val res = pipeline.analyzeFrame(frame, target, style)
                totalLatencyMs += res.inferenceLatencyMs
            }

            val avgLatencyMs = totalLatencyMs / iterations
            Log.i(
                "HisnVisionTest",
                "ASSET_BYTES=$assetSizes AVG_LATENCY_MS=$avgLatencyMs ITERATIONS=$iterations",
            )
            assertTrue(
                "Expected average on-device LiteRT inference latency < 120ms, was ${avgLatencyMs}ms",
                avgLatencyMs < 120L,
            )

            // Additional passes to verify zero disk writes across repeated calls
            repeat(5) {
                pipeline.analyzeFrame(frame, GenderTarget.BOTH, VisionBlurStyle.TARGETED_BOUNDING_BOX)
            }

            val storageAfter = snapshotDirs(
                context.filesDir,
                context.cacheDir,
                context.noBackupFilesDir,
                context.externalCacheDir,
            )
            assertEquals("Zero-Disk-Write violated on device", storageBefore, storageAfter)
        } finally {
            frame.recycle()
            pipeline.close()
        }
    }

    @Test
    fun inferencePlusHaramBlurRunsUnder120msWithZeroDiskWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storageBefore = snapshotDirs(
            context.filesDir,
            context.cacheDir,
            context.noBackupFilesDir,
            context.externalCacheDir,
        )
        val pipeline = LiteRtGenderVisionPipeline.create(context)
        val frame = buildSyntheticPortraitFrame(360, 640)
        try {
            pipeline.analyzeFrame(frame, GenderTarget.FEMALE, VisionBlurStyle.TARGETED_BOUNDING_BOX)
            var totalMs = 0L
            val iterations = 10
            for (i in 0 until iterations) {
                val res = pipeline.analyzeFrame(
                    frame = frame,
                    target = GenderTarget.FEMALE,
                    blurStyle = VisionBlurStyle.TARGETED_BOUNDING_BOX,
                    minConfidence = GenderVisionStore.strictnessToMinConfidence(50),
                )
                val blurStartNs = System.nanoTime()
                val patch = FastInMemoryBlurEngine.blurRegion(
                    source = frame,
                    normalizedBox = NormalizedRect(0.2f, 0.1f, 0.8f, 0.9f),
                    blurAmountPx = 20,
                    grayscale = true,
                )
                val blurMs = ((System.nanoTime() - blurStartNs) / 1_000_000L).coerceAtLeast(0L)
                assertNotNull(patch)
                patch?.recycle()
                totalMs += res.inferenceLatencyMs + blurMs
            }
            val avgCombinedMs = totalMs / iterations
            Log.i("HisnVisionTest", "AVG_COMBINED_BLUR_LATENCY_MS=$avgCombinedMs")
            assertTrue(
                "Expected combined inference + real blur latency < 120ms, was ${avgCombinedMs}ms",
                avgCombinedMs < 120L,
            )
            val storageAfter = snapshotDirs(
                context.filesDir,
                context.cacheDir,
                context.noBackupFilesDir,
                context.externalCacheDir,
            )
            assertEquals("Zero-Disk-Write violated during blur patch generation", storageBefore, storageAfter)
        } finally {
            frame.recycle()
            pipeline.close()
        }
    }

    private fun buildSyntheticPortraitFrame(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(230, 232, 236))
        val skinPaint = Paint().apply { color = Color.rgb(216, 175, 148) }
        val hairPaint = Paint().apply { color = Color.rgb(32, 24, 22) }
        val clothesPaint = Paint().apply { color = Color.rgb(40, 72, 110) }
        canvas.drawOval(110f, 95f, 250f, 265f, skinPaint)
        canvas.drawArc(105f, 80f, 255f, 185f, 180f, 180f, true, hairPaint)
        canvas.drawRect(85f, 265f, 275f, 560f, clothesPaint)
        return bmp
    }

    private fun snapshotDirs(vararg dirs: File?): Set<String> =
        dirs.filterNotNull()
            .filter { it.exists() }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toList() }
            .toSet()
}
