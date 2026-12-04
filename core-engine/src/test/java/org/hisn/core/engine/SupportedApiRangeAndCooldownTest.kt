package org.hisn.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportedApiRangeAndCooldownTest {

    @Test
    fun `enforces Android 8 to 15 (API 26-35) support boundaries`() {
        assertFalse(SupportedApiRange.isSupported(25))
        assertTrue(SupportedApiRange.isSupported(26))
        assertTrue(SupportedApiRange.isSupported(29))
        assertTrue(SupportedApiRange.isSupported(33))
        assertTrue(SupportedApiRange.isSupported(35))
        assertFalse(SupportedApiRange.isSupported(36))
    }

    @Test
    fun `cooldown lock ignores wall clock and tracks monotonic elapsed time across reboots`() {
        val lock72hMs = 72L * 60L * 60L * 1000L
        val oneHourMs = 60L * 60L * 1000L

        val sameBoot = CooldownEvaluator.evaluate(
            requiredDurationMs = lock72hMs,
            accumulatedBeforeCurrentBootMs = 0L,
            bootStartElapsedMs = 10_000L,
            now = MonotonicClockSnapshot(elapsedRealtimeMs = 10_000L + oneHourMs, bootCount = 1),
            startedBootCount = 1,
        )
        assertEquals(lock72hMs - oneHourMs, sameBoot.remainingMillis)
        assertFalse(sameBoot.tamperDetected)
        assertEquals(0, sameBoot.missedBootGaps)

        val afterSingleReboot = CooldownEvaluator.evaluate(
            requiredDurationMs = lock72hMs,
            accumulatedBeforeCurrentBootMs = oneHourMs,
            bootStartElapsedMs = 10_000L,
            now = MonotonicClockSnapshot(elapsedRealtimeMs = 30L * 60L * 1000L, bootCount = 2),
            startedBootCount = 1,
        )
        assertEquals(lock72hMs - (oneHourMs + 30L * 60L * 1000L), afterSingleReboot.remainingMillis)
        assertFalse(afterSingleReboot.tamperDetected)
        assertEquals(0, afterSingleReboot.missedBootGaps)
    }

    @Test
    fun `bootCount regression flags tamper and never credits elapsed time`() {
        val lock72hMs = 72L * 60L * 60L * 1000L
        val eval = CooldownEvaluator.evaluate(
            requiredDurationMs = lock72hMs,
            accumulatedBeforeCurrentBootMs = 10_000L,
            bootStartElapsedMs = 5_000L,
            now = MonotonicClockSnapshot(elapsedRealtimeMs = lock72hMs * 2, bootCount = 1),
            startedBootCount = 3,
        )
        assertTrue(eval.tamperDetected)
        assertEquals(lock72hMs, eval.remainingMillis)
    }

    @Test
    fun `elapsedRealtime regression within same boot flags tamper and fails closed even if accumulated meets required`() {
        val lock24hMs = 24L * 60L * 60L * 1000L
        val eval = CooldownEvaluator.evaluate(
            requiredDurationMs = lock24hMs,
            accumulatedBeforeCurrentBootMs = lock24hMs + 1_000L,
            bootStartElapsedMs = 50_000L,
            now = MonotonicClockSnapshot(elapsedRealtimeMs = 10_000L, bootCount = 2),
            startedBootCount = 2,
        )
        assertTrue(eval.tamperDetected)
        assertEquals(lock24hMs, eval.remainingMillis)
    }

    @Test
    fun `unavailable bootCount does not trigger false boot regression or false tamper on reboot`() {
        val lock24hMs = 24L * 60L * 60L * 1000L
        val sameBoot = CooldownEvaluator.evaluate(
            requiredDurationMs = lock24hMs,
            accumulatedBeforeCurrentBootMs = 0L,
            bootStartElapsedMs = 10_000L,
            now = MonotonicClockSnapshot(
                elapsedRealtimeMs = 20_000L,
                bootCount = 0,
                bootCountAvailable = false,
            ),
            startedBootCount = 5,
        )
        assertFalse(sameBoot.tamperDetected)
        assertEquals(lock24hMs - 10_000L, sameBoot.remainingMillis)

        // Normal reboot resets elapsedRealtimeMs below bootStartElapsedMs: must NOT false-flag tamper
        val afterReboot = CooldownEvaluator.evaluate(
            requiredDurationMs = lock24hMs,
            accumulatedBeforeCurrentBootMs = 60_000L,
            bootStartElapsedMs = 50_000L,
            now = MonotonicClockSnapshot(
                elapsedRealtimeMs = 15_000L,
                bootCount = 0,
                bootCountAvailable = false,
            ),
            startedBootCount = 5,
        )
        assertFalse(afterReboot.tamperDetected)
        assertEquals(lock24hMs - 75_000L, afterReboot.remainingMillis)

        // Negative elapsedRealtimeMs still fails closed
        val negativeElapsed = CooldownEvaluator.evaluate(
            requiredDurationMs = lock24hMs,
            accumulatedBeforeCurrentBootMs = 0L,
            bootStartElapsedMs = 10_000L,
            now = MonotonicClockSnapshot(
                elapsedRealtimeMs = -1L,
                bootCount = 0,
                bootCountAvailable = false,
            ),
            startedBootCount = 0,
        )
        assertTrue(negativeElapsed.tamperDetected)
        assertEquals(lock24hMs, negativeElapsed.remainingMillis)
    }

    @Test
    fun `multi-reboot jump reports missedBootGaps and saturating addition prevents Long overflow`() {
        val lock24hMs = 24L * 60L * 60L * 1000L
        val multiBoot = CooldownEvaluator.evaluate(
            requiredDurationMs = lock24hMs,
            accumulatedBeforeCurrentBootMs = Long.MAX_VALUE - 10L,
            bootStartElapsedMs = 0L,
            now = MonotonicClockSnapshot(elapsedRealtimeMs = 100_000L, bootCount = 5),
            startedBootCount = 2,
        )
        assertFalse(multiBoot.tamperDetected)
        assertEquals(2, multiBoot.missedBootGaps)
        assertEquals(0L, multiBoot.remainingMillis)
    }
}
