package org.hisn.vision.shield.ai

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Zero-allocation frame change detector using a 16x16 luma grid sampled directly from the
 * in-memory [Bitmap]. Allows `0 FPS` AI inference when screen content is static (ADR-004),
 * and skips self-occluded pixels inside active blur masks so overlays do not flicker.
 */
class FrameChangeDetector(
    private val meanLumaDeltaThreshold: Float = DEFAULT_DELTA_THRESHOLD,
) {
    private var previousSignature: IntArray? = null
    private val currentSignature = IntArray(GRID_SIZE * GRID_SIZE)

    @Synchronized
    fun hasSignificantChange(
        bitmap: Bitmap,
        ignoredRegions: List<NormalizedRect> = emptyList(),
    ): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false

        var idx = 0
        for (gy in 0 until GRID_SIZE) {
            val py = ((gy + 0.5f) * height / GRID_SIZE).toInt().coerceIn(0, height - 1)
            for (gx in 0 until GRID_SIZE) {
                val px = ((gx + 0.5f) * width / GRID_SIZE).toInt().coerceIn(0, width - 1)
                val pixel = bitmap.getPixel(px, py)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                currentSignature[idx++] = (r * 77 + g * 150 + b * 29) shr 8
            }
        }

        val prev = previousSignature
        if (prev == null) {
            previousSignature = currentSignature.copyOf()
            return true
        }

        var totalDiff = 0L
        var comparedCount = 0
        for (gy in 0 until GRID_SIZE) {
            val ny = (gy + 0.5f) / GRID_SIZE
            for (gx in 0 until GRID_SIZE) {
                val nx = (gx + 0.5f) / GRID_SIZE
                val i = gy * GRID_SIZE + gx
                val isMasked = ignoredRegions.any { rect ->
                    nx in rect.left..rect.right && ny in rect.top..rect.bottom
                }
                if (!isMasked) {
                    totalDiff += abs(currentSignature[i] - prev[i])
                    comparedCount++
                }
            }
        }

        // Fall back to full comparison if 100% of grid points are masked (e.g., FULL_SCREEN blur).
        if (comparedCount == 0) {
            totalDiff = 0L
            for (i in currentSignature.indices) {
                totalDiff += abs(currentSignature[i] - prev[i])
            }
            comparedCount = currentSignature.size
        }

        val meanDiff = totalDiff.toFloat() / comparedCount.toFloat()
        if (meanDiff >= meanLumaDeltaThreshold) {
            System.arraycopy(currentSignature, 0, prev, 0, currentSignature.size)
            return true
        }
        return false
    }

    @Synchronized
    fun reset() {
        previousSignature = null
    }

    companion object {
        private const val GRID_SIZE = 16
        const val DEFAULT_DELTA_THRESHOLD = 4.0f
    }
}
