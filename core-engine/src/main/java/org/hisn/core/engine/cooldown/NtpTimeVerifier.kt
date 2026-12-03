package org.hisn.core.engine.cooldown

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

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
 * Lightweight SNTP v3 UDP client (RFC 4330, port 123) that verifies monotonic progress against
 * network time silently when connectivity is available, without ever reading local wall clock.
 */
class SntpTimeVerifier(
    private val servers: List<String> = DEFAULT_NTP_SERVERS,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : NtpTimeVerifier {

    override fun fetchCurrentNtpUtcMs(): Long? {
        for (host in servers) {
            val result = querySingleServer(host)
            if (result != null) return result
        }
        return null
    }

    private fun querySingleServer(host: String): Long? = runCatching {
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            val address = InetAddress.getByName(host)
            val buffer = ByteArray(NTP_PACKET_SIZE)
            // LI = 0, VN = 3 (SNTP v3), Mode = 3 (client) => 0b00_011_011 = 0x1B
            buffer[0] = 0x1B

            val request = DatagramPacket(buffer, buffer.size, address, NTP_PORT)
            socket.send(request)

            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            parseTransmitTimestampMs(buffer, response.length)
        }
    }.getOrNull()

    companion object {
        const val NTP_PORT = 123
        const val NTP_PACKET_SIZE = 48
        const val DEFAULT_TIMEOUT_MS = 1_500
        private const val TRANSMIT_TIME_OFFSET = 40
        // Seconds between 1900-01-01 (NTP epoch) and 1970-01-01 (Unix epoch)
        private const val OFFSET_1900_TO_1970_SEC = 2_208_988_800L

        val DEFAULT_NTP_SERVERS: List<String> = listOf(
            "time.google.com",
            "pool.ntp.org",
        )

        internal fun parseTransmitTimestampMs(packet: ByteArray, length: Int): Long? {
            if (length < NTP_PACKET_SIZE || packet.size < NTP_PACKET_SIZE) return null
            val mode = packet[0].toInt() and 0x07
            val stratum = packet[1].toInt() and 0xFF
            // Mode 4 = server, stratum 0 = kiss-o'-death / unsynchronized
            if (mode != 4 || stratum == 0) return null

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
