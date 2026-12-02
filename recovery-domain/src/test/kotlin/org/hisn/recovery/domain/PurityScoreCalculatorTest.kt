package org.hisn.recovery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PurityScoreCalculatorTest {

    @Test
    fun `single slip in 30 days preserves rolling progress instead of resetting to zero`() {
        val score = PurityScoreCalculator.calculatePercentage(cleanDays = 29, windowDays = 30)
        assertEquals(96, score)
        assertTrue(score > 0)
    }

    @Test
    fun `clamps out-of-range cleanDays safely`() {
        assertEquals(0, PurityScoreCalculator.calculatePercentage(cleanDays = -5, windowDays = 30))
        assertEquals(100, PurityScoreCalculator.calculatePercentage(cleanDays = 40, windowDays = 30))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non-positive windowDays`() {
        PurityScoreCalculator.calculatePercentage(cleanDays = 10, windowDays = 0)
    }
}
