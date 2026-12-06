package org.hisn.recovery.domain.companion

import java.nio.charset.StandardCharsets

data class PacketAuditResult(
    val passed: Boolean,
    val packetSizeBytes: Int,
    val violations: List<String>,
)

/**
 * Runtime & CI Packet Auditor verifying that Zero-Knowledge Companion payloads
 * strictly conform to the 69-byte opaque binary contract and contain ZERO
 * plaintext domains, app names, user text, or image headers (ROADMAP Phase 2 Exit Criterion).
 */
object ZeroKnowledgePacketAuditor {

    private val IMAGE_SIGNATURES: List<Pair<String, ByteArray>> = listOf(
        "PNG" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
        "JPEG" to byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
        "GIF87a" to "GIF87a".toByteArray(StandardCharsets.US_ASCII),
        "GIF89a" to "GIF89a".toByteArray(StandardCharsets.US_ASCII),
        "WEBP_RIFF" to "RIFF".toByteArray(StandardCharsets.US_ASCII),
        "MP4_FTYP" to "ftyp".toByteArray(StandardCharsets.US_ASCII),
    )

    private val FORBIDDEN_TEXT_MARKERS: List<String> = listOf(
        "http://",
        "https://",
        "www.",
        ".com",
        ".net",
        ".org",
        "org.hisn",
    )

    fun audit(
        rawPacket: ByteArray,
        forbiddenPlaintextSamples: List<String> = emptyList(),
    ): PacketAuditResult {
        val violations = mutableListOf<String>()

        if (rawPacket.size != ZeroKnowledgePacketCodec.PACKET_SIZE_BYTES) {
            violations += "Expected ${ZeroKnowledgePacketCodec.PACKET_SIZE_BYTES} bytes, got ${rawPacket.size}"
        }

        if (rawPacket.isEmpty() || rawPacket[0] != ZeroKnowledgePacketCodec.PROTOCOL_VERSION) {
            violations += "Invalid protocol version byte"
        }

        if (rawPacket.toSet().size <= 1) {
            violations += "Low-entropy constant byte payload"
        }

        for ((label, signature) in IMAGE_SIGNATURES) {
            if (containsBytes(rawPacket, signature)) {
                violations += "Detected image/media header signature: $label"
            }
        }

        val asciiLower = String(rawPacket, StandardCharsets.ISO_8859_1).lowercase()
        val utf8Lower = String(rawPacket, StandardCharsets.UTF_8).lowercase()

        for (marker in FORBIDDEN_TEXT_MARKERS) {
            if (asciiLower.contains(marker)) {
                violations += "Detected forbidden URL/text marker: $marker"
            }
        }

        for (sample in forbiddenPlaintextSamples) {
            val normalized = sample.trim().lowercase()
            if (normalized.isNotEmpty() &&
                (asciiLower.contains(normalized) || utf8Lower.contains(normalized))
            ) {
                violations += "Detected forbidden plaintext sample leak"
            }
        }

        return PacketAuditResult(
            passed = violations.isEmpty(),
            packetSizeBytes = rawPacket.size,
            violations = violations,
        )
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
