package org.hisn.core.engine.cooldown

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Silent NTP time verifier for ADR-005 (elapsedRealtime + BOOT_COUNT + silent NTP).
 *
 * Implementations MUST NEVER fall back to local wall-clock (`System.currentTimeMillis()`)
 * and MUST return `null` cleanly when the device is offline so Hisn remains 100% offline-ready.
 */
fun interface NtpTimeVerifier {
    /**
     * Fetches current UTC epoch milliseconds from a trusted NTP server, or `null` if offline
     * or unreachable.
     */
    fun fetchCurrentNtpUtcMs(): Long?
}

/**
 * No-op verifier for strictly offline or deterministic unit tests.
 */
object OfflineNtpTimeVerifier : NtpTimeVerifier {
    override fun fetchCurrentNtpUtcMs(): Long? = null
}

/**
 * Hardened SNTP v3 UDP client (RFC 4330, port 123) that verifies monotonic progress against
 * network time silently when connectivity is available, without ever reading local wall clock.
 *
 * Security & reliability properties:
 * - Bounded DNS resolution timeout so slow/broken DNS never hangs callers.
 * - Random 8-byte client transmit nonce verified against the server's Originate Timestamp.
 * - Source IP and port verification (`response.address == target && response.port == port`).
 * - Rejects unsynchronized servers (`LI == 3`, `stratum == 0`, `stratum > 15`, `mode != 4`).
 */
class SntpTimeVerifier(
    private val servers: List<String> = DEFAULT_NTP_SERVERS,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val port: Int = NTP_PORT,
) : NtpTimeVerifier {

    override fun fetchCurrentNtpUtcMs(): Long? {
        for (host in servers) {
            val result = querySingleServer(host)
            if (result != null) return result
        }
        return null
    }

    private fun resolveHostBounded(host: String): InetAddress? = runCatching {
        val future = dnsExecutor.submit<InetAddress> { InetAddress.getByName(host) }
        try {
            future.get(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        } finally {
            future.cancel(true)
        }
    }.getOrNull()

    private fun querySingleServer(host: String): Long? = runCatching {
        val address = resolveHostBounded(host) ?: return null
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            val requestBuf = ByteArray(NTP_PACKET_SIZE)
            // LI = 0, VN = 3 (SNTP v3), Mode = 3 (client) => 0b00_011_011 = 0x1B
            requestBuf[0] = 0x1B

            // Random 64-bit nonce in Transmit Timestamp (bytes 40..47) to prevent off-path spoofing.
            val nonce = ByteArray(8)
            secureRandom.nextBytes(nonce)
            System.arraycopy(nonce, 0, requestBuf, TRANSMIT_TIME_OFFSET, nonce.size)

            val request = DatagramPacket(requestBuf, requestBuf.size, address, port)
            socket.send(request)

            val responseBuf = ByteArray(NTP_PACKET_SIZE)
            val response = DatagramPacket(responseBuf, responseBuf.size)
            socket.receive(response)
            if (response.address != address || response.port != port) {
                return null
            }
            parseTransmitTimestampMs(responseBuf, response.length, expectedOriginateBytes = nonce)
        }
    }.getOrNull()

    companion object {
        const val NTP_PORT = 123
        const val NTP_PACKET_SIZE = 48
        const val DEFAULT_TIMEOUT_MS = 1_500
        private const val ORIGINATE_TIME_OFFSET = 24
        private const val TRANSMIT_TIME_OFFSET = 40
        // Seconds between 1900-01-01 (NTP epoch) and 1970-01-01 (Unix epoch)
        private const val OFFSET_1900_TO_1970_SEC = 2_208_988_800L
        private const val LEAP_UNSYNCHRONIZED = 3

        private val secureRandom = SecureRandom()
        private val dnsExecutor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "HisnSntpDns").apply { isDaemon = true }
        }

        val DEFAULT_NTP_SERVERS: List<String> = listOf(
            "time.google.com",
            "pool.ntp.org",
        )

        internal fun parseTransmitTimestampMs(
            packet: ByteArray,
            length: Int,
            expectedOriginateBytes: ByteArray? = null,
        ): Long? {
            if (length < NTP_PACKET_SIZE || packet.size < NTP_PACKET_SIZE) return null
            val header = packet[0].toInt() and 0xFF
            val leapIndicator = (header ushr 6) and 0x03
            val mode = header and 0x07
            val stratum = packet[1].toInt() and 0xFF

            // Reject unsynchronized alarm condition (LI=3), non-server packets, KoD (0), and invalid strata.
            if (leapIndicator == LEAP_UNSYNCHRONIZED || mode != 4 || stratum == 0 || stratum > 15) {
                return null
            }

            if (expectedOriginateBytes != null) {
                if (expectedOriginateBytes.size != 8) return null
                for (i in 0 until 8) {
                    if (packet[ORIGINATE_TIME_OFFSET + i] != expectedOriginateBytes[i]) {
                        return null
                    }
                }
            }

            val seconds = readUnsignedInt32(packet, TRANSMIT_TIME_OFFSET)
            val fraction = readUnsignedInt32(packet, TRANSMIT_TIME_OFFSET + 4)
            if (seconds < OFFSET_1900_TO_1970_SEC) return null

            val unixSeconds = seconds - OFFSET_1900_TO_1970_SEC
            val millisFraction = (fraction * 1000L) ushr 32
            return unixSeconds * 1000L + millisFraction
        }

        private fun readUnsignedInt32(buf: ByteArray, offset: Int): Long {
            val b0 = (buf[offset].toInt() and 0xFF).toLong()
            val b1 = (buf[offset + 1].toInt() and 0xFF).toLong()
            val b2 = (buf[offset + 2].toInt() and 0xFF).toLong()
            val b3 = (buf[offset + 3].toInt() and 0xFF).toLong()
            return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }
}
