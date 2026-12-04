package org.hisn.recovery.domain.companion

import java.net.HttpURLConnection
import java.net.URI

sealed interface RelaySendResult {
    data class Success(val httpStatusCode: Int) : RelaySendResult
    data class AuditRejected(val violations: List<String>) : RelaySendResult
    data class Failure(val reason: String) : RelaySendResult
}

interface CompanionRelayTransport {
    fun sendEncryptedPacket(packet: ByteArray): RelaySendResult
}

/**
 * Blind HTTPS relay client for Zero-Knowledge Companion signals (ADR-006).
 * Audits every packet via [ZeroKnowledgePacketAuditor] before opening a connection,
 * prohibits query parameters, and sends ONLY the raw 69-byte opaque frame.
 */
class HttpBlindRelayTransport(
    private val endpointUrl: String,
    private val allowLoopbackHttpForTesting: Boolean = false,
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 5_000,
) : CompanionRelayTransport {

    init {
        val uri = URI(endpointUrl)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        val isLoopback = host == "127.0.0.1" || host == "localhost"
        val schemeAllowed = scheme == "https" ||
            (allowLoopbackHttpForTesting && scheme == "http" && isLoopback)
        require(schemeAllowed) { "Blind relay endpoint must use HTTPS" }
        require(uri.rawQuery.isNullOrEmpty()) { "Relay URL must not carry query parameters" }
    }

    override fun sendEncryptedPacket(packet: ByteArray): RelaySendResult {
        val audit = ZeroKnowledgePacketAuditor.audit(packet)
        if (!audit.passed) {
            return RelaySendResult.AuditRejected(audit.violations)
        }

        val url = URI(endpointUrl).toURL()
        var connection: HttpURLConnection? = null
        return try {
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                useCaches = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("Connection", "close")
                setFixedLengthStreamingMode(packet.size)
            }
            connection.outputStream.use { out ->
                out.write(packet)
                out.flush()
            }
            val code = connection.responseCode
            if (code in 200..299) {
                RelaySendResult.Success(code)
            } else {
                RelaySendResult.Failure("HTTP $code")
            }
        } catch (t: Throwable) {
            RelaySendResult.Failure(t::class.java.simpleName)
        } finally {
            connection?.disconnect()
        }
    }
}
