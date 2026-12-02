package org.hisn.core.engine.cooldown

import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.MonotonicClockSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CooldownLockManagerTest {

    private class FakeClock(
        var elapsedMs: Long = 10_000L,
        var bootCount: Int = 1,
    ) : MonotonicClockProvider {
        override fun currentSnapshot(): MonotonicClockSnapshot =
            MonotonicClockSnapshot(elapsedRealtimeMs = elapsedMs, bootCount = bootCount)
    }

    private class InMemoryStore : CooldownLockStore {
        private var record: CooldownLockRecord? = null
        override fun load(): CooldownLockRecord? = record
        override fun save(record: CooldownLockRecord) {
            this.record = record
        }

        override fun clear() {
            record = null
        }
    }

    @Test
    fun `enforces 24 to 72 hour bounds and rejects invalid durations`() {
        val manager = CooldownLockManager(InMemoryStore(), FakeClock())

        val tooShort = runCatching {
            manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 23)
        }
        assertTrue(tooShort.isFailure)

        val tooLong = runCatching {
            manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 73)
        }
        assertTrue(tooLong.isFailure)

        val valid = manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 72)
        assertTrue(valid is CooldownLockStatus.Locked)
        assertEquals(72L * CooldownLockManager.MILLIS_PER_HOUR, (valid as CooldownLockStatus.Locked).remainingMillis)
    }

    @Test
    fun `advancing wall clock by 72 hours has zero effect on monotonic cooldown`() {
        val clock = FakeClock(elapsedMs = 5_000L, bootCount = 3)
        val manager = CooldownLockManager(InMemoryStore(), clock)

        manager.requestUnlock(CooldownProtectedAction.DISABLE_VPN, durationHours = 24)

        // Simulate user setting system wall-clock +72 hours ahead: monotonic elapsedMs only advanced 10s.
        clock.elapsedMs += 10_000L
        val status = manager.inspectStatus()
        assertTrue(status is CooldownLockStatus.Locked)
        val locked = status as CooldownLockStatus.Locked
        assertEquals(24L * CooldownLockManager.MILLIS_PER_HOUR - 10_000L, locked.remainingMillis)
        assertFalse(locked.tamperDetected)
        assertNull(manager.consumeReadyUnlock())
    }

    @Test
    fun `accumulates legitimate uptime across reboots and unlocks after full duration offline`() {
        val clock = FakeClock(elapsedMs = 1_000L, bootCount = 1)
        val manager = CooldownLockManager(InMemoryStore(), clock)

        manager.requestUnlock(CooldownProtectedAction.EDIT_BLOCKLIST, durationHours = 24)

        // 10 hours pass on boot 1
        clock.elapsedMs += 10L * CooldownLockManager.MILLIS_PER_HOUR
        val beforeReboot = manager.inspectStatus() as CooldownLockStatus.Locked
        assertEquals(14L * CooldownLockManager.MILLIS_PER_HOUR, beforeReboot.remainingMillis)

        // Device reboots to boot 2, and 14 hours pass on boot 2
        clock.bootCount = 2
        clock.elapsedMs = 14L * CooldownLockManager.MILLIS_PER_HOUR
        val ready = manager.inspectStatus()
        assertTrue(ready is CooldownLockStatus.ReadyToApply)

        val consumed = manager.consumeReadyUnlock()
        assertEquals(CooldownProtectedAction.EDIT_BLOCKLIST, consumed)
        assertEquals(CooldownLockStatus.Idle, manager.inspectStatus())
    }

    @Test
    fun `boot count regression flags tamper and prevents unlock`() {
        val clock = FakeClock(elapsedMs = 1_000L, bootCount = 5)
        val manager = CooldownLockManager(InMemoryStore(), clock)

        manager.requestUnlock(CooldownProtectedAction.REQUEST_UNINSTALL, durationHours = 24)

        // Tamper: bootCount regressed from 5 to 2 even with huge elapsedMs
        clock.bootCount = 2
        clock.elapsedMs = 100L * CooldownLockManager.MILLIS_PER_HOUR
        val status = manager.inspectStatus()
        assertTrue(status is CooldownLockStatus.Locked)
        val locked = status as CooldownLockStatus.Locked
        assertTrue(locked.tamperDetected)
        assertNull(manager.consumeReadyUnlock())
    }

    @Test
    fun `cannot shorten an active 72h lock by re-requesting a 24h lock, but cancel works immediately`() {
        val clock = FakeClock(elapsedMs = 1_000L, bootCount = 1)
        val manager = CooldownLockManager(InMemoryStore(), clock)

        manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 72)
        val secondAttempt = manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 24)
        assertTrue(secondAttempt is CooldownLockStatus.Locked)
        assertEquals(
            72L * CooldownLockManager.MILLIS_PER_HOUR,
            (secondAttempt as CooldownLockStatus.Locked).remainingMillis,
        )

        manager.cancelPendingRequest()
        assertEquals(CooldownLockStatus.Idle, manager.inspectStatus())
    }
}
