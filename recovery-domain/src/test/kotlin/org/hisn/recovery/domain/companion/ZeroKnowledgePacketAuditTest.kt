package org.hisn.recovery.domain.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Real wire-level Packet Audit over local TCP loopback socket (ROADMAP Phase 2 Exit Criterion).
 * Proves that ZERO plaintext domains, app names, Arabic/English user text, URLs, or images
 * are ever transmitted by the Zero-Knowledge Silent Companion protocol.
 */
class ZeroKnowledgePacketAuditTest {

    @Test
    fun `wire packet audit confirms 69-byte opaque packets with zero text or image leakage`() {
        val forbiddenSecrets = listOf(
            "youtube.com",
            "tiktok.com",
            "telegram.org",
            "example-forbidden-site.com",
            "com.google.android.youtube",
            "المحتوى المحرم",
            "الأفلام المحرمة",
            "سهر الليل",
            "unlock-reason",
        )

        val capturedBodies = CopyOnWriteArrayList<ByteArray>()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort

        val serverThread = thread(start = true) {
            repeat(CompanionSignalType.entries.size) {
                server.accept().use { client ->
                    val input = client.getInputStream()
                    val headerBuf = ByteArrayOutputStream()
                    var prevFour = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBuf.write(b)
                        prevFour = ((prevFour shl 8) or (b and 0xFF))
                        if (prevFour == 0x0D0A0D0A) break
                    }
                    val headersText = headerBuf.toString(StandardCharsets.ISO_8859_1.name())
                    val contentLength = Regex("Content-Length:\\s*(\\d+)", RegexOption.IGNORE_CASE)
                        .find(headersText)
                        ?.groupValues
                        ?.get(1)
                        ?.toInt()
                        ?: 0

                    val body = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(body, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    capturedBodies += body.copyOf(read)

                    val response = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().write(response.toByteArray(StandardCharsets.US_ASCII))
                    client.getOutputStream().flush()
                }
            }
        }

        try {
            val secret = CompanionPairingSecret.generate()
            val transport = HttpBlindRelayTransport(
                endpointUrl = "http://127.0.0.1:$port/relay",
                allowLoopbackHttpForTesting = true,
            )

            CompanionSignalType.entries.forEachIndexed { index, signalType ->
                val packet = ZeroKnowledgePacketCodec.encrypt(
                    secret = secret,
                    signalType = signalType,
                    sequenceNumber = index + 1,
                    challengeId = if (signalType == CompanionSignalType.UNLOCK_APPROVAL_REQUEST) 731942 else 0,
                )
                val result = transport.sendEncryptedPacket(packet)
                assertEquals(RelaySendResult.Success(200), result)
            }

            serverThread.join(5_000)
            assertEquals(CompanionSignalType.entries.size, capturedBodies.size)

            capturedBodies.forEachIndexed { idx, wireBody ->
                assertEquals(ZeroKnowledgePacketCodec.PACKET_SIZE_BYTES, wireBody.size)
                val audit = ZeroKnowledgePacketAuditor.audit(
                    rawPacket = wireBody,
                    forbiddenPlaintextSamples = forbiddenSecrets,
                )
                assertTrue("Packet #$idx failed audit: ${audit.violations}", audit.passed)
                println("PACKET_AUDIT_OK index=$idx size=${wireBody.size}B violations=0")
            }

            // Identical signals encrypted twice must produce distinct ciphertexts (random 96-bit IV)
            val sosA = ZeroKnowledgePacketCodec.encrypt(secret, CompanionSignalType.EMERGENCY_SOS, 99)
            val sosB = ZeroKnowledgePacketCodec.encrypt(secret, CompanionSignalType.EMERGENCY_SOS, 99)
            assertFalse(sosA.contentEquals(sosB))
        } finally {
            server.close()
        }
    }

    @Test
    fun `packet auditor rejects plaintext text, URLs, oversized frames, and image headers`() {
        val textPayload = "https://youtube.com watch history leak".toByteArray(StandardCharsets.UTF_8)
        val textAudit = ZeroKnowledgePacketAuditor.audit(textPayload, listOf("youtube.com"))
        assertFalse(textAudit.passed)
        assertTrue(textAudit.violations.isNotEmpty())

        val fakePng = ByteArray(69) { 0x42 }
        fakePng[0] = 0x01
        fakePng[10] = 0x89.toByte()
        fakePng[11] = 0x50
        fakePng[12] = 0x4E
        fakePng[13] = 0x47
        val pngAudit = ZeroKnowledgePacketAuditor.audit(fakePng)
        assertFalse(pngAudit.passed)
        assertTrue(pngAudit.violations.any { it.contains("PNG") })

        val transport = HttpBlindRelayTransport(
            endpointUrl = "http://127.0.0.1:18080/relay",
            allowLoopbackHttpForTesting = true,
        )
        val rejected = transport.sendEncryptedPacket(fakePng)
        assertTrue(rejected is RelaySendResult.AuditRejected)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blind relay transport rejects non-HTTPS non-loopback URLs`() {
        HttpBlindRelayTransport(endpointUrl = "http://relay.example.com/signal")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blind relay transport rejects URLs carrying query parameters`() {
        HttpBlindRelayTransport(endpointUrl = "https://relay.example.com/signal?domain=leak.com")
    }

    @Test
    fun `blind relay transport surfaces HTTP 500 errors cleanly`() {
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serverThread = thread(start = true) {
            server.accept().use { client ->
                val input = client.getInputStream()
                val buf = ByteArray(1024)
                input.read(buf)
                val response = "HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                client.getOutputStream().write(response.toByteArray(StandardCharsets.US_ASCII))
                client.getOutputStream().flush()
            }
        }
        try {
            val secret = CompanionPairingSecret.generate()
            val packet = ZeroKnowledgePacketCodec.encrypt(secret, CompanionSignalType.EMERGENCY_SOS, 1)
            val transport = HttpBlindRelayTransport(
                endpointUrl = "http://127.0.0.1:$port/relay",
                allowLoopbackHttpForTesting = true,
            )
            val result = transport.sendEncryptedPacket(packet)
            serverThread.join(3_000)
            assertEquals(RelaySendResult.Failure("HTTP 500"), result)
        } finally {
            server.close()
        }
    }
}
