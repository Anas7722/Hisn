package org.hisn.vision.shield.ai

import kotlin.math.exp

data class BlazeAnchor(
    val xCenter: Float,
    val yCenter: Float,
)

/**
 * Pure-Kotlin decoder for MediaPipe BlazeFace short-range TFLite outputs:
 * - `regressors`: `[1, 896, 16]`
 * - `classificators`: `[1, 896, 1]`
 */
object BlazeFaceDecoder {
    const val INPUT_SIZE = 128
    const val NUM_BOXES = 896

    private val STRIDES = intArrayOf(8, 16)
    private val ANCHORS_PER_CELL = intArrayOf(2, 6)

    val SHORT_RANGE_ANCHORS: List<BlazeAnchor> by lazy { generateShortRangeAnchors() }

    fun generateShortRangeAnchors(): List<BlazeAnchor> {
        val anchors = ArrayList<BlazeAnchor>(NUM_BOXES)
        for (layerIdx in STRIDES.indices) {
            val stride = STRIDES[layerIdx]
            val grid = INPUT_SIZE / stride
            val count = ANCHORS_PER_CELL[layerIdx]
            for (y in 0 until grid) {
                val yCenter = (y + 0.5f) / grid.toFloat()
                for (x in 0 until grid) {
                    val xCenter = (x + 0.5f) / grid.toFloat()
                    repeat(count) {
                        anchors += BlazeAnchor(xCenter = xCenter, yCenter = yCenter)
                    }
                }
            }
        }
        return anchors
    }

    fun sigmoid(logit: Float): Float {
        val clamped = logit.coerceIn(-40f, 40f)
        return 1f / (1f + exp(-clamped))
    }

    fun decode(
        regressors: Array<FloatArray>,
        scores: Array<FloatArray>,
        scoreThreshold: Float = 0.55f,
        iouThreshold: Float = 0.35f,
        maxDetections: Int = 12,
    ): List<DetectedFace> {
        val anchors = SHORT_RANGE_ANCHORS
        val limit = minOf(anchors.size, regressors.size, scores.size)
        val candidates = ArrayList<DetectedFace>()

        for (i in 0 until limit) {
            val rawScore = scores[i].firstOrNull() ?: continue
            val prob = sigmoid(rawScore)
            if (prob < scoreThreshold) continue

            val reg = regressors[i]
            if (reg.size < 4) continue

            val anchor = anchors[i]
            val xCenter = anchor.xCenter + (reg[0] / INPUT_SIZE.toFloat())
            val yCenter = anchor.yCenter + (reg[1] / INPUT_SIZE.toFloat())
            val w = (reg[2] / INPUT_SIZE.toFloat()).coerceAtLeast(0f)
            val h = (reg[3] / INPUT_SIZE.toFloat()).coerceAtLeast(0f)
            if (w <= 0.01f || h <= 0.01f) continue

            val box = NormalizedRect(
                left = xCenter - w * 0.5f,
                top = yCenter - h * 0.5f,
                right = xCenter + w * 0.5f,
                bottom = yCenter + h * 0.5f,
            ).clamped()

            if (box.area > 0.0004f) {
                candidates += DetectedFace(box = box, score = prob)
            }
        }

        if (candidates.isEmpty()) return emptyList()
        candidates.sortByDescending { it.score }

        val selected = ArrayList<DetectedFace>(minOf(maxDetections, candidates.size))
        for (candidate in candidates) {
            if (selected.size >= maxDetections) break
            val overlapsExisting = selected.any { kept -> kept.box.iou(candidate.box) > iouThreshold }
            if (!overlapsExisting) {
                selected += candidate
            }
        }
        return selected
    }
}
