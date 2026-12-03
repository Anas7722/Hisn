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

        assertTrue(manager.cancelPendingRequest())
        assertEquals(CooldownLockStatus.Idle, manager.inspectStatus())
    }

    @Test
    fun `multi-reboot jump preserves missedBootGaps across inspectStatus calls`() {
        val clock = FakeClock(elapsedMs = 1_000L, bootCount = 1)
        val manager = CooldownLockManager(InMemoryStore(), clock)

        manager.requestUnlock(CooldownProtectedAction.DISABLE_VPN, durationHours = 24)
        clock.bootCount = 4
        clock.elapsedMs = 2L * CooldownLockManager.MILLIS_PER_HOUR

        val firstInspect = manager.inspectStatus() as CooldownLockStatus.Locked
        assertEquals(2, firstInspect.missedBootGaps)

        // Subsequent inspection on same boot must still report the accumulated missedBootGaps.
        clock.elapsedMs += 60_000L
        val secondInspect = manager.inspectStatus() as CooldownLockStatus.Locked
        assertEquals(2, secondInspect.missedBootGaps)
    }

    @Test
    fun `cancelPendingRequest refuses to wipe tamper evidence once tampering is flagged`() {
        val clock = FakeClock(elapsedMs = 50_000L, bootCount = 5)
        val manager = CooldownLockManager(InMemoryStore(), clock)

        manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 24)
        // Regress elapsedRealtime within same boot
        clock.elapsedMs = 10_000L
        val tampered = manager.inspectStatus() as CooldownLockStatus.Locked
        assertTrue(tampered.tamperDetected)
        assertEquals(24L * CooldownLockManager.MILLIS_PER_HOUR, tampered.remainingMillis)

        assertFalse(manager.cancelPendingRequest())
        val stillTampered = manager.inspectStatus() as CooldownLockStatus.Locked
        assertTrue(stillTampered.tamperDetected)
    }

    @Test
    fun `silent NTP verifier flags tamper when monotonic clock claims more elapsed time than NTP`() {
        val clock = FakeClock(elapsedMs = 1_000L, bootCount = 1)
        var ntpTimeMs: Long? = 1_700_000_000_000L
        val fakeNtp = NtpTimeVerifier { ntpTimeMs }
        val manager = CooldownLockManager(InMemoryStore(), clock, fakeNtp)

        manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 24)

        // Monotonic clock claims 24 hours elapsed, but NTP shows only 2 minutes elapsed -> tamper!
        clock.elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR
        ntpTimeMs = 1_700_000_120_000L

        val status = manager.inspectStatus() as CooldownLockStatus.Locked
        assertTrue(status.tamperDetected)
        assertNull(manager.consumeReadyUnlock())
    }

    @Test
    fun `SntpTimeVerifier parses valid RFC 4330 server response and rejects invalid packets`() {
        val packet = ByteArray(SntpTimeVerifier.NTP_PACKET_SIZE)
        packet[0] = 0x1C // LI=0, VN=3, Mode=4 (server)
        packet[1] = 2    // Stratum 2
        // Unix epoch 1_700_000_000L + 2_208_988_800L = 3_908_988_800L = 0xE8FD_2F80
        val ntpSeconds = 1_700_000_000L + 2_208_988_800L
        packet[40] = ((ntpSeconds ushr 24) and 0xFF).toByte()
        packet[41] = ((ntpSeconds ushr 16) and 0xFF).toByte()
        packet[42] = ((ntpSeconds ushr 8) and 0xFF).toByte()
        packet[43] = (ntpSeconds and 0xFF).toByte()

        val parsed = SntpTimeVerifier.parseTransmitTimestampMs(packet, packet.size)
        assertEquals(1_700_000_000_000L, parsed)

        // Stratum 0 (kiss-o'-death) must be rejected
        packet[1] = 0
        assertNull(SntpTimeVerifier.parseTransmitTimestampMs(packet, packet.size))
        assertNull(SntpTimeVerifier.parseTransmitTimestampMs(ByteArray(10), 10))
    }
}
