package org.hisn.vision.shield.gender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveFramePacerTest {

    @Test
    fun `enforces 2-5 FPS pacing and backs off on static frames`() {
        val pacer = AdaptiveFramePacer(
            minIntervalMs = 200L,
            activeIntervalMs = 250L,
            idleBackoffIntervalMs = 500L,
            staticSleepThresholdFrames = 3,
        )

        assertTrue(pacer.shouldProcessFrame(1_000L))
        // Too soon (< 250ms) -> 5 FPS cap respected
        assertFalse(pacer.shouldProcessFrame(1_100L))
        assertTrue(pacer.shouldProcessFrame(1_250L))
        assertEquals(250L, pacer.currentRequiredIntervalMs())

        // 3 static frames trigger 2 FPS idle probe backoff
        pacer.recordFrameMotion(false)
        pacer.recordFrameMotion(false)
        pacer.recordFrameMotion(false)
        assertTrue(pacer.isInStaticBackoff())
        assertEquals(500L, pacer.currentRequiredIntervalMs())
        assertFalse(pacer.shouldProcessFrame(1_550L))
        assertTrue(pacer.shouldProcessFrame(1_750L))

        // Motion resumes 4 FPS active pacing
        pacer.recordFrameMotion(true)
        assertFalse(pacer.isInStaticBackoff())
        assertEquals(250L, pacer.currentRequiredIntervalMs())
    }
}
