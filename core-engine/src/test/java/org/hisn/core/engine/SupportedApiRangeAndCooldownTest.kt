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

        // Same boot: 1 hour elapsed monotonically (even if user jumps wall clock +72h)
        val remainingSameBoot = CooldownEvaluator.remainingMillis(
            requiredDurationMs = lock72hMs,
            accumulatedBeforeCurrentBootMs = 0L,
            bootStartElapsedMs = 10_000L,
            now = MonotonicClockSnapshot(elapsedRealtimeMs = 10_000L + oneHourMs, bootCount = 1),
            startedBootCount = 1,
        )
        assertEquals(lock72hMs - oneHourMs, remainingSameBoot)

        // After reboot (bootCount increments from 1 to 2): elapsedRealtime resets to 0
        val remainingAfterReboot = CooldownEvaluator.remainingMillis(
            requiredDurationMs = lock72hMs,
            accumulatedBeforeCurrentBootMs = oneHourMs,
            bootStartElapsedMs = 10_000L,
            now = MonotonicClockSnapshot(elapsedRealtimeMs = 30L * 60L * 1000L, bootCount = 2),
            startedBootCount = 1,
        )
        assertEquals(lock72hMs - (oneHourMs + 30L * 60L * 1000L), remainingAfterReboot)
    }
}
