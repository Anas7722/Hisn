package org.hisn.recovery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerMapEngineTest {

    @Test
    fun `bucketForHour classifies late night, morning, daytime, and evening accurately`() {
        assertEquals(TriggerTimeBucket.LATE_NIGHT, TriggerMapEngine.bucketForHour(23))
        assertEquals(TriggerTimeBucket.LATE_NIGHT, TriggerMapEngine.bucketForHour(0))
        assertEquals(TriggerTimeBucket.LATE_NIGHT, TriggerMapEngine.bucketForHour(4))
        assertEquals(TriggerTimeBucket.EARLY_MORNING, TriggerMapEngine.bucketForHour(5))
        assertEquals(TriggerTimeBucket.DAYTIME, TriggerMapEngine.bucketForHour(13))
        assertEquals(TriggerTimeBucket.EVENING, TriggerMapEngine.bucketForHour(20))
    }

    @Test
    fun `empty entries produce clean empty report`() {
        val report = TriggerMapEngine.analyze(emptyList())
        assertEquals(0, report.totalEntries)
        assertEquals(100, report.resistanceRatePercent)
        assertNull(report.dominantTimeBucket)
        assertTrue(report.recommendations.isEmpty())
    }

    @Test
    fun `late night short video boredom triggers targeted proactive recommendations`() {
        val entries = listOf(
            TriggerLogEntry(
                epochDay = 20050L,
                hourOfDay = 23,
                emotion = TriggerEmotion.BOREDOM,
                source = TriggerSourceCategory.SHORT_VIDEO_FEED,
                outcome = TriggerOutcome.USED_RESCUE_90S,
            ),
            TriggerLogEntry(
                epochDay = 20051L,
                hourOfDay = 1,
                emotion = TriggerEmotion.BOREDOM,
                source = TriggerSourceCategory.SHORT_VIDEO_FEED,
                outcome = TriggerOutcome.URGE_OVERCOME,
            ),
            TriggerLogEntry(
                epochDay = 20052L,
                hourOfDay = 0,
                emotion = TriggerEmotion.LONELINESS,
                source = TriggerSourceCategory.LATE_NIGHT_IDLE,
                outcome = TriggerOutcome.SLIP_OCCURRED,
            ),
        )

        val report = TriggerMapEngine.analyze(entries)
        assertEquals(3, report.totalEntries)
        assertEquals(2, report.urgesOvercomeCount)
        assertEquals(1, report.slipsCount)
        assertEquals(66, report.resistanceRatePercent)
        assertEquals(TriggerTimeBucket.LATE_NIGHT, report.dominantTimeBucket)
        assertEquals(TriggerEmotion.BOREDOM, report.dominantEmotion)
        assertEquals(TriggerSourceCategory.SHORT_VIDEO_FEED, report.dominantSource)
        assertTrue(report.recommendations.contains(ProactiveRecommendation.ENABLE_DARK_HOURS_LOCKDOWN))
        assertTrue(report.recommendations.contains(ProactiveRecommendation.ENABLE_GRAYSCALE_SHIELD))
        assertTrue(report.recommendations.contains(ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects invalid hourOfDay outside 0 to 23`() {
        TriggerLogEntry(
            epochDay = 20050L,
            hourOfDay = 24,
            emotion = TriggerEmotion.STRESS,
            source = TriggerSourceCategory.WEB_BROWSER,
            outcome = TriggerOutcome.URGE_OVERCOME,
        )
    }

    @Test
    fun `tie in emotion or time bucket resolves deterministically to most recent entry`() {
        val entries = listOf(
            TriggerLogEntry(
                epochDay = 20050L,
                hourOfDay = 13,
                emotion = TriggerEmotion.BOREDOM,
                source = TriggerSourceCategory.WEB_BROWSER,
                outcome = TriggerOutcome.URGE_OVERCOME,
            ),
            TriggerLogEntry(
                epochDay = 20051L,
                hourOfDay = 23,
                emotion = TriggerEmotion.LONELINESS,
                source = TriggerSourceCategory.SHORT_VIDEO_FEED,
                outcome = TriggerOutcome.USED_RESCUE_90S,
            ),
        )
        val report = TriggerMapEngine.analyze(entries)
        assertEquals(TriggerTimeBucket.LATE_NIGHT, report.dominantTimeBucket)
        assertEquals(TriggerEmotion.LONELINESS, report.dominantEmotion)
        assertEquals(TriggerSourceCategory.SHORT_VIDEO_FEED, report.dominantSource)
    }
}
