package org.hisn.core.engine.cooldown

import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.MonotonicClockSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class CooldownLockManagerTest {

    private class FakeClock(
        var elapsedMs: Long = 10_000L,
        var bootCount: Int = 1,
        var bootCountAvailable: Boolean = true,
    ) : MonotonicClockProvider {
        override fun currentSnapshot(): MonotonicClockSnapshot =
            MonotonicClockSnapshot(
                elapsedRealtimeMs = elapsedMs,
                bootCount = bootCount,
                bootCountAvailable = bootCountAvailable,
            )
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
    fun `SntpTimeVerifier parses valid RFC 4330 server response and rejects invalid or spoofed packets`() {
        val packet = ByteArray(SntpTimeVerifier.NTP_PACKET_SIZE)
        packet[0] = 0x1C // LI=0, VN=3, Mode=4 (server)
        packet[1] = 2    // Stratum 2
        val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        System.arraycopy(nonce, 0, packet, 24, 8)
        // Unix epoch 1_700_000_000L + 2_208_988_800L = 3_908_988_800L = 0xE8FD_2F80
        val ntpSeconds = 1_700_000_000L + 2_208_988_800L
        packet[40] = ((ntpSeconds ushr 24) and 0xFF).toByte()
        packet[41] = ((ntpSeconds ushr 16) and 0xFF).toByte()
        packet[42] = ((ntpSeconds ushr 8) and 0xFF).toByte()
        packet[43] = (ntpSeconds and 0xFF).toByte()

        val parsed = SntpTimeVerifier.parseTransmitTimestampMs(packet, packet.size, expectedOriginateBytes = nonce)
        assertEquals(1_700_000_000_000L, parsed)

        // Spoofed Originate Timestamp mismatch must be rejected
        assertNull(SntpTimeVerifier.parseTransmitTimestampMs(packet, packet.size, ByteArray(8)))

        // Leap Indicator 3 (unsynchronized clock) must be rejected
        val li3Packet = packet.copyOf()
        li3Packet[0] = (0xDC).toByte() // LI=3, VN=3, Mode=4
        assertNull(SntpTimeVerifier.parseTransmitTimestampMs(li3Packet, li3Packet.size, nonce))

        // Stratum 0 (kiss-o'-death) and Stratum 16 must be rejected
        packet[1] = 0
        assertNull(SntpTimeVerifier.parseTransmitTimestampMs(packet, packet.size, nonce))
        packet[1] = 16
        assertNull(SntpTimeVerifier.parseTransmitTimestampMs(packet, packet.size, nonce))
        assertNull(SntpTimeVerifier.parseTransmitTimestampMs(ByteArray(10), 10))
    }

    @Test
    fun `SntpTimeVerifier echoes nonce and verifies loopback UDP server end-to-end`() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 2_000
            val serverThread = thread(isDaemon = true) {
                val reqBuf = ByteArray(SntpTimeVerifier.NTP_PACKET_SIZE)
                val reqPkt = DatagramPacket(reqBuf, reqBuf.size)
                server.receive(reqPkt)
                val respBuf = ByteArray(SntpTimeVerifier.NTP_PACKET_SIZE)
                respBuf[0] = 0x1C // LI=0, VN=3, Mode=4
                respBuf[1] = 2
                // Copy client Transmit Timestamp [40..47] into server Originate Timestamp [24..31]
                System.arraycopy(reqBuf, 40, respBuf, 24, 8)
                val ntpSeconds = 1_750_000_000L + 2_208_988_800L
                respBuf[40] = ((ntpSeconds ushr 24) and 0xFF).toByte()
                respBuf[41] = ((ntpSeconds ushr 16) and 0xFF).toByte()
                respBuf[42] = ((ntpSeconds ushr 8) and 0xFF).toByte()
                respBuf[43] = (ntpSeconds and 0xFF).toByte()
                server.send(DatagramPacket(respBuf, respBuf.size, reqPkt.address, reqPkt.port))
            }

            val verifier = SntpTimeVerifier(
                servers = listOf("127.0.0.1"),
                timeoutMs = 1_500,
                port = server.localPort,
            )
            val result = verifier.fetchCurrentNtpUtcMs()
            serverThread.join(2_000)
            assertEquals(1_750_000_000_000L, result)
        }
    }

    @Test
    fun `unavailable BOOT_COUNT handles normal reboots without false-positive tamper lockout`() {
        val clock = FakeClock(elapsedMs = 10_000L, bootCount = 0, bootCountAvailable = false)
        val manager = CooldownLockManager(InMemoryStore(), clock)

        manager.requestUnlock(CooldownProtectedAction.DISABLE_VPN, durationHours = 24)

        // 5 hours pass in first boot
        clock.elapsedMs += 5L * CooldownLockManager.MILLIS_PER_HOUR
        val beforeReboot = manager.inspectStatus() as CooldownLockStatus.Locked
        assertFalse(beforeReboot.tamperDetected)
        assertEquals(19L * CooldownLockManager.MILLIS_PER_HOUR, beforeReboot.remainingMillis)

        // Device reboots normally: elapsedRealtime resets to 10s, bootCount still unavailable
        clock.elapsedMs = 10_000L
        val afterReboot = manager.inspectStatus() as CooldownLockStatus.Locked
        assertFalse(afterReboot.tamperDetected)
        assertEquals(19L * CooldownLockManager.MILLIS_PER_HOUR - 10_000L, afterReboot.remainingMillis)
        assertTrue(manager.cancelPendingRequest())
    }

    @Test
    fun `offline start backfills NTP baseline when connectivity returns and catches subsequent tamper`() {
        val clock = FakeClock(elapsedMs = 1_000L, bootCount = 1)
        var ntpTimeMs: Long? = null
        val manager = CooldownLockManager(InMemoryStore(), clock, NtpTimeVerifier { ntpTimeMs })

        // Start while offline
        manager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 24)

        // 1 hour later, device comes online and NTP baseline is established
        clock.elapsedMs += CooldownLockManager.MILLIS_PER_HOUR
        ntpTimeMs = 1_700_000_000_000L
        val onlineCheck = manager.inspectStatus() as CooldownLockStatus.Locked
        assertFalse(onlineCheck.tamperDetected)

        // Clock jumps 23h forward while NTP only moves 60s -> tamper detected!
        clock.elapsedMs += 23L * CooldownLockManager.MILLIS_PER_HOUR
        ntpTimeMs = 1_700_000_060_000L
        val tampered = manager.inspectStatus() as CooldownLockStatus.Locked
        assertTrue(tampered.tamperDetected)
        assertNull(manager.consumeReadyUnlock())
    }

    @Test
    fun `inspectStatus performs NTP I-O outside stateLock so concurrent cancel does not block`() {
        val clock = FakeClock(elapsedMs = 1_000L, bootCount = 1)
        val ntpEntered = CountDownLatch(1)
        val releaseNtp = CountDownLatch(1)
        val slowNtp = NtpTimeVerifier {
            ntpEntered.countDown()
            releaseNtp.await(3, TimeUnit.SECONDS)
            null
        }
        val manager = CooldownLockManager(InMemoryStore(), clock, slowNtp)
        manager.requestUnlock(CooldownProtectedAction.DISABLE_VPN, durationHours = 24)
        // Wait for initial requestUnlock NTP call? Reset latches cleanly:
        val entered2 = CountDownLatch(1)
        val release2 = CountDownLatch(1)
        val manager2 = CooldownLockManager(
            InMemoryStore().apply {
                save(
                    CooldownLockRecord(
                        action = CooldownProtectedAction.DISABLE_VPN,
                        requiredDurationMs = 24L * CooldownLockManager.MILLIS_PER_HOUR,
                        accumulatedBeforeCurrentBootMs = 0L,
                        bootStartElapsedMs = 1_000L,
                        startedBootCount = 1,
                        lastObservedElapsedMs = 1_000L,
                        startedNtpUtcMs = 1_700_000_000_000L,
                    ),
                )
            },
            clock,
            NtpTimeVerifier {
                entered2.countDown()
                release2.await(3, TimeUnit.SECONDS)
                null
            },
        )

        val inspectorThread = thread(isDaemon = true) { manager2.inspectStatus() }
        assertTrue(entered2.await(2, TimeUnit.SECONDS))
        // cancelPendingRequest must return immediately without waiting for slow NTP!
        val cancelled = manager2.cancelPendingRequest()
        release2.countDown()
        inspectorThread.join(2_000)
        assertTrue(cancelled)
    }
}
