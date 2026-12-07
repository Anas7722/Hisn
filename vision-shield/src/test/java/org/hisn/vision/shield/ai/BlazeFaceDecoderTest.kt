package org.hisn.vision.shield.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class BlazeFaceDecoderTest {

    @Test
    fun `short range anchor generator produces exact 896 anchors in unit square`() {
        val anchors = BlazeFaceDecoder.generateShortRangeAnchors()
        assertEquals(BlazeFaceDecoder.NUM_BOXES, anchors.size)
        assertTrue(anchors.all { it.xCenter in 0f..1f && it.yCenter in 0f..1f })
    }

    @Test
    fun `decode converts logits and anchor offsets and applies NMS`() {
        val regressors = Array(BlazeFaceDecoder.NUM_BOXES) { FloatArray(16) }
        val scores = Array(BlazeFaceDecoder.NUM_BOXES) { FloatArray(1) { -10f } }

        // High-confidence face at anchor 0
        scores[0][0] = logit(0.95f)
        regressors[0][0] = 2.0f
        regressors[0][1] = 2.0f
        regressors[0][2] = 32.0f
        regressors[0][3] = 36.0f

        // Overlapping lower-confidence duplicate at anchor 1 (same cell)
        scores[1][0] = logit(0.75f)
        regressors[1][0] = 2.5f
        regressors[1][1] = 2.5f
        regressors[1][2] = 32.0f
        regressors[1][3] = 36.0f

        // Distant second face at anchor 600
        scores[600][0] = logit(0.88f)
        regressors[600][0] = 0f
        regressors[600][1] = 0f
        regressors[600][2] = 28.0f
        regressors[600][3] = 28.0f

        val faces = BlazeFaceDecoder.decode(regressors, scores, scoreThreshold = 0.55f, iouThreshold = 0.35f)
        assertEquals(2, faces.size)
        assertTrue(faces[0].score > 0.90f)
        assertTrue(faces[1].score > 0.85f)
    }

    private fun logit(p: Float): Float = ln(p / (1f - p))
}
