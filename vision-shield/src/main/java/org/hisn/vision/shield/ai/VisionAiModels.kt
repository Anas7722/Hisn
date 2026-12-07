package org.hisn.vision.shield.ai

import android.graphics.Bitmap
import android.graphics.Rect
import org.hisn.vision.shield.GenderTarget
import kotlin.math.max
import kotlin.math.min

/**
 * Visual masking style for Gender Vision Shield (ADR-004, Phase 3).
 */
enum class VisionBlurStyle {
    TARGETED_BOUNDING_BOX,
    FULL_SCREEN,
}

enum class DetectedGender {
    FEMALE,
    MALE,
    UNKNOWN,
}

/**
 * Resolution-independent normalized bounding box in `[0f, 1f]` screen coordinates.
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val area: Float get() = width * height
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun clamped(): NormalizedRect {
        val cLeft = left.coerceIn(0f, 1f)
        val cTop = top.coerceIn(0f, 1f)
        val cRight = right.coerceIn(cLeft, 1f)
        val cBottom = bottom.coerceIn(cTop, 1f)
        return NormalizedRect(cLeft, cTop, cRight, cBottom)
    }

    fun union(other: NormalizedRect): NormalizedRect = NormalizedRect(
        left = min(left, other.left),
        top = min(top, other.top),
        right = max(right, other.right),
        bottom = max(bottom, other.bottom),
    ).clamped()

    fun containsCenterOf(other: NormalizedRect): Boolean =
        other.centerX in left..right && other.centerY in top..bottom

    fun iou(other: NormalizedRect): Float {
        val iLeft = max(left, other.left)
        val iTop = max(top, other.top)
        val iRight = min(right, other.right)
        val iBottom = min(bottom, other.bottom)
        val interW = (iRight - iLeft).coerceAtLeast(0f)
        val interH = (iBottom - iTop).coerceAtLeast(0f)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f
        val unionArea = area + other.area - interArea
        return if (unionArea > 0f) interArea / unionArea else 0f
    }

    fun toPixelRect(screenWidthPx: Int, screenHeightPx: Int): Rect {
        val c = clamped()
        return Rect(
            (c.left * screenWidthPx).toInt().coerceIn(0, screenWidthPx),
            (c.top * screenHeightPx).toInt().coerceIn(0, screenHeightPx),
            (c.right * screenWidthPx).toInt().coerceIn(0, screenWidthPx),
            (c.bottom * screenHeightPx).toInt().coerceIn(0, screenHeightPx),
        )
    }
}

data class DetectedFace(
    val box: NormalizedRect,
    val score: Float,
)

data class DetectedPerson(
    val box: NormalizedRect,
    val score: Float,
)

data class GenderPrediction(
    val maleProbability: Float,
    val femaleProbability: Float,
    val label: DetectedGender,
    val confidence: Float,
)

data class BlurRegion(
    val box: NormalizedRect,
    val gender: DetectedGender,
    val confidence: Float,
)

data class FrameAnalysisResult(
    val blurRegions: List<BlurRegion>,
    val shouldBlurFullScreen: Boolean,
    val detectedFaceCount: Int,
    val detectedPersonCount: Int,
    val inferenceLatencyMs: Long,
)

/**
 * Abstraction for offline in-memory frame inference so production uses native LiteRT
 * while JVM/Robolectric tests can inject deterministic analyzers without Android JNI.
 */
interface GenderVisionAnalyzer : AutoCloseable {
    fun analyzeFrame(
        frame: Bitmap,
        target: GenderTarget,
        blurStyle: VisionBlurStyle,
        minConfidence: Float = DEFAULT_MIN_CONFIDENCE,
    ): FrameAnalysisResult

    companion object {
        const val DEFAULT_MIN_CONFIDENCE = 0.58f
    }
}
