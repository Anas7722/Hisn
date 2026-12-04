package org.hisn.core.engine.vpn

import java.io.ByteArrayOutputStream

data class DnsQuestion(
    val transactionId: Int,
    val domain: String,
    val qType: Int,
    val qClass: Int,
    val questionEndOffset: Int,
)

/**
 * Lightweight RFC 1035 DNS packet parser and response builder (< 1ms local response time).
 */
object DnsPacketCodec {
    const val DNS_HEADER_SIZE: Int = 12
    const val TYPE_A: Int = 1
    const val TYPE_AAAA: Int = 28
    const val CLASS_IN: Int = 1

    fun parseQuestion(payload: ByteArray, offset: Int = 0, length: Int = payload.size - offset): DnsQuestion? {
        if (offset < 0 || length < DNS_HEADER_SIZE + 5 || offset > payload.size || length > payload.size - offset) {
            return null
        }
        val endLimit = offset + length
        val flags = ((payload[offset + 2].toInt() and 0xFF) shl 8) or (payload[offset + 3].toInt() and 0xFF)
        val isResponse = (flags and 0x8000) != 0
        if (isResponse) return null

        val qdCount = ((payload[offset + 4].toInt() and 0xFF) shl 8) or (payload[offset + 5].toInt() and 0xFF)
        if (qdCount < 1) return null

        val txId = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
        val labels = mutableListOf<String>()
        var cursor = offset + DNS_HEADER_SIZE

        while (cursor < endLimit) {
            val labelLen = payload[cursor].toInt() and 0xFF
            cursor++
            if (labelLen == 0) break
            // Reject compression pointers in question section
            if ((labelLen and 0xC0) != 0) return null
            if (cursor + labelLen > endLimit) return null
            labels += String(payload, cursor, labelLen, Charsets.US_ASCII)
            cursor += labelLen
        }

        if (labels.isEmpty() || cursor + 4 > endLimit) return null
        val qType = ((payload[cursor].toInt() and 0xFF) shl 8) or (payload[cursor + 1].toInt() and 0xFF)
        val qClass = ((payload[cursor + 2].toInt() and 0xFF) shl 8) or (payload[cursor + 3].toInt() and 0xFF)
        val questionEnd = cursor + 4

        return DnsQuestion(
            transactionId = txId,
            domain = DomainFilterEngine.normalizeDomain(labels.joinToString(".")),
            qType = qType,
            qClass = qClass,
            questionEndOffset = questionEnd - offset,
        )
    }

    /**
     * Builds an RFC 1035 NXDOMAIN (RCODE=3) response for blocked domains.
     */
    fun buildNxDomainResponse(queryPayload: ByteArray, question: DnsQuestion): ByteArray {
        val out = ByteArrayOutputStream(question.questionEndOffset)
        // Transaction ID
        out.write((question.transactionId ushr 8) and 0xFF)
        out.write(question.transactionId and 0xFF)
        // Flags: QR=1, RD=1, RA=1, RCODE=3 (NXDOMAIN) -> 0x8183
        out.write(0x81)
        out.write(0x83)
        // QDCOUNT = 1, ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
        out.write(0x00); out.write(0x01)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        // Copy original question section
        out.write(queryPayload, DNS_HEADER_SIZE, question.questionEndOffset - DNS_HEADER_SIZE)
        return out.toByteArray()
    }

    /**
     * Builds an RFC 1035 IPv4 A-record response for SafeSearch enforcement.
     * For non-A queries (e.g., AAAA), returns NOERROR with 0 answers so clients fall back to IPv4 SafeSearch VIP.
     */
    fun buildSafeSearchResponse(
        queryPayload: ByteArray,
        question: DnsQuestion,
        ipv4Address: ByteArray,
        ttlSeconds: Int = 300,
    ): ByteArray {
        require(ipv4Address.size == 4) { "IPv4 address must be 4 bytes" }
        val includeAnswer = question.qType == TYPE_A && question.qClass == CLASS_IN
        val out = ByteArrayOutputStream(question.questionEndOffset + 16)
        // Transaction ID
        out.write((question.transactionId ushr 8) and 0xFF)
        out.write(question.transactionId and 0xFF)
        // Flags: QR=1, RD=1, RA=1, RCODE=0 (NOERROR) -> 0x8180
        out.write(0x81)
        out.write(0x80)
        // QDCOUNT = 1
        out.write(0x00); out.write(0x01)
        // ANCOUNT = 1 (for A) or 0 (for AAAA)
        out.write(0x00); out.write(if (includeAnswer) 0x01 else 0x00)
        // NSCOUNT = 0, ARCOUNT = 0
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        // Question section
        out.write(queryPayload, DNS_HEADER_SIZE, question.questionEndOffset - DNS_HEADER_SIZE)

        if (includeAnswer) {
            // Pointer to QNAME at offset 12 (0xC00C)
            out.write(0xC0); out.write(0x0C)
            // TYPE A, CLASS IN
            out.write(0x00); out.write(0x01)
            out.write(0x00); out.write(0x01)
            // TTL
            out.write((ttlSeconds ushr 24) and 0xFF)
            out.write((ttlSeconds ushr 16) and 0xFF)
            out.write((ttlSeconds ushr 8) and 0xFF)
            out.write(ttlSeconds and 0xFF)
            // RDLENGTH = 4
            out.write(0x00); out.write(0x04)
            // RDATA = IPv4
            out.write(ipv4Address)
        }
        return out.toByteArray()
    }
}
