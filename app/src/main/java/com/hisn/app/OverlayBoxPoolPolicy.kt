package com.hisn.app

/**
 * Pure Kotlin viewport-clamping math for the pre-allocated overlay View pool.
 * Kept free of Android framework types so it can be unit tested directly on the JVM.
 */
data class OverlayRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val score: Float,
    val classId: Int,
    val trackId: Int,
    val sourceIndex: Int = 0
)

object OverlayBoxPoolPolicy {
    const val DEFAULT_STRIDE = 7 // [x1, y1, x2, y2, score, classId, trackId]

    /**
     * Converts a single packed 7-float box tuple at [boxIndex] into clamped screen-space
     * coordinates, or returns null when the box or viewport is invalid/empty.
     */
    fun computeOverlayRect(
        packed: FloatArray,
        boxIndex: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        stride: Int = DEFAULT_STRIDE
    ): OverlayRect? {
        if (boxIndex < 0 || viewportWidth <= 0 || viewportHeight <= 0 || stride < DEFAULT_STRIDE) {
            return null
        }
        val base = boxIndex * stride
        if (base + DEFAULT_STRIDE > packed.size) {
            return null
        }

        val rawX1 = packed[base + 0]
        val rawY1 = packed[base + 1]
        val rawX2 = packed[base + 2]
        val rawY2 = packed[base + 3]
        val score = packed[base + 4]
        val rawClassId = packed[base + 5]
        val rawTrackId = packed[base + 6]

        if (!rawX1.isFinite() || !rawY1.isFinite() || !rawX2.isFinite() || !rawY2.isFinite() ||
            !score.isFinite() || !rawClassId.isFinite() || !rawTrackId.isFinite()
        ) {
            return null
        }

        val x1 = rawX1.coerceIn(0f, 1f)
        val y1 = rawY1.coerceIn(0f, 1f)
        val x2 = rawX2.coerceIn(0f, 1f)
        val y2 = rawY2.coerceIn(0f, 1f)

        val normW = x2 - x1
        val normH = y2 - y1
        if (normW <= 0f || normH <= 0f) {
            return null
        }

        return OverlayRect(
            left = x1 * viewportWidth,
            top = y1 * viewportHeight,
            width = normW * viewportWidth,
            height = normH * viewportHeight,
            score = score.coerceIn(0f, 1f),
            classId = rawClassId.toInt(),
            trackId = rawTrackId.toInt(),
            sourceIndex = boxIndex
        )
    }

    /**
     * Converts up to [count] packed boxes (capped by [maxBoxes]) into valid screen-space rects.
     */
    fun computeOverlayRects(
        packed: FloatArray,
        count: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        stride: Int = DEFAULT_STRIDE,
        maxBoxes: Int = 64
    ): List<OverlayRect> {
        if (count <= 0 || maxBoxes <= 0 || stride < DEFAULT_STRIDE) {
            return emptyList()
        }
        val cap = minOf(count, maxBoxes, packed.size / stride)
        val result = ArrayList<OverlayRect>(cap)
        for (i in 0 until cap) {
            val rect = computeOverlayRect(packed, i, viewportWidth, viewportHeight, stride)
            if (rect != null) {
                result.add(rect)
            }
        }
        return result
    }
}
