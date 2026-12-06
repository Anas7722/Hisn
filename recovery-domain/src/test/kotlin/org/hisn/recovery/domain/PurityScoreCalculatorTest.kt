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

    @Test
    fun `empty history starts compassionately at 100 percent fresh start`() {
        val summary = PurityScoreCalculator.evaluateRollingSummary(
            records = emptyList(),
            todayEpochDay = 20050L,
        )
        assertEquals(100, summary.window30Percent)
        assertEquals(100, summary.window90Percent)
        assertEquals(0, summary.trackedDaysIn30)
        assertEquals(PurityCompassionTier.FRESH_START, summary.compassionTier)
    }

    @Test
    fun `evaluateRollingSummary keeps 96 percent after 29 clean days and 1 slip`() {
        val today = 20050L
        val records = (0L..28L).map { offset ->
            DailyPurityRecord(epochDay = today - 29L + offset, isClean = true, urgesOvercome = 1)
        } + DailyPurityRecord(epochDay = today, isClean = false, slipCount = 1, urgesOvercome = 0)

        val summary = PurityScoreCalculator.evaluateRollingSummary(records, todayEpochDay = today)
        assertEquals(96, summary.window30Percent)
        assertEquals(29, summary.cleanDaysIn30)
        assertEquals(30, summary.trackedDaysIn30)
        assertEquals(29, summary.totalUrgesOvercome)
        assertEquals(PurityCompassionTier.STEADY, summary.compassionTier)
    }

    @Test
    fun `evaluateRollingSummary tracks separate 30 and 90 day windows accurately`() {
        val today = 20100L
        // 30 clean days in recent window, plus 30 mixed days between day -60 and -31
        val recent30 = (0L..29L).map { offset ->
            DailyPurityRecord(epochDay = today - offset, isClean = true)
        }
        val older30 = (30L..59L).map { offset ->
            DailyPurityRecord(epochDay = today - offset, isClean = offset % 2L == 0L)
        }
        val outOfWindow = DailyPurityRecord(epochDay = today - 120L, isClean = false, slipCount = 2)

        val summary = PurityScoreCalculator.evaluateRollingSummary(
            records = recent30 + older30 + outOfWindow,
            todayEpochDay = today,
        )
        assertEquals(100, summary.window30Percent)
        assertEquals(30, summary.trackedDaysIn30)
        assertEquals(45, summary.cleanDaysIn90)
        assertEquals(60, summary.trackedDaysIn90)
        assertEquals(75, summary.window90Percent)
    }
}
