package org.hisn.recovery.domain.companion

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin Zero-Knowledge Silent Companion Protocol (FR-12, ADR-006).
 * Only symbolic fixed-size 69-byte E2EE packets are ever exchanged:
 *   [version:1][pairFingerprint:8][iv:12][aesGcmCiphertext+tag:48]
 * Plaintext inside GCM is strictly fixed to 32 bytes:
 *   [opcode:1][reserved:3][sequence:4][challengeId:4][randomPadding:20]
 * Zero domains, app names, free-form text, or media can ever fit or be transmitted.
 */
enum class CompanionSignalType(val opcode: Byte) {
    EMERGENCY_SOS(0x01),
    UNLOCK_APPROVAL_REQUEST(0x02),
    DUA_ENCOURAGEMENT(0x03),
    TAMPER_DETECTED(0x04);

    companion object {
        fun fromOpcode(opcode: Byte): CompanionSignalType? =
            entries.firstOrNull { it.opcode == opcode }
    }
}

class CompanionPairingSecret(rawBytes: ByteArray) {

    private val bytes: ByteArray = rawBytes.copyOf()

    init {
        require(bytes.size == SECRET_SIZE_BYTES) {
            "Companion pairing secret must be $SECRET_SIZE_BYTES bytes, got ${bytes.size}"
        }
    }

    fun secretBytes(): ByteArray = bytes.copyOf()

    fun pairFingerprintBytes(): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.copyOfRange(0, ZeroKnowledgePacketCodec.FINGERPRINT_SIZE_BYTES)
    }

    fun pairFingerprintHex(): String =
        pairFingerprintBytes().joinToString(separator = "") { "%02X".format(Locale.US, it) }

    fun toPairingCode(): String =
        PAIRING_CODE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun wipe() {
        bytes.fill(0.toByte())
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CompanionPairingSecret) return false
        return MessageDigest.isEqual(bytes, other.bytes)
    }

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "CompanionPairingSecret(fp=${pairFingerprintHex()})"

    companion object {
        const val SECRET_SIZE_BYTES: Int = 32
        const val PAIRING_CODE_PREFIX: String = "HISN-PAIR-V1:"

        fun generate(random: SecureRandom = SecureRandom()): CompanionPairingSecret {
            val generated = ByteArray(SECRET_SIZE_BYTES)
            random.nextBytes(generated)
            return CompanionPairingSecret(generated)
        }

        fun fromPairingCode(code: String): CompanionPairingSecret {
            val trimmed = code.trim()
            require(trimmed.startsWith(PAIRING_CODE_PREFIX)) {
                "Invalid pairing code prefix"
            }
            val encoded = trimmed.removePrefix(PAIRING_CODE_PREFIX)
            require(encoded.isNotEmpty()) { "Empty pairing code payload" }
            val decoded = Base64.getUrlDecoder().decode(encoded)
            return CompanionPairingSecret(decoded)
        }
    }
}

data class DecodedCompanionSignal(
    val signalType: CompanionSignalType,
    val sequenceNumber: Int,
    val challengeId: Int,
    val pairFingerprintHex: String,
    val senderTag: Int = 0,
)

object ZeroKnowledgePacketCodec {

    const val PROTOCOL_VERSION: Byte = 0x01
    const val FINGERPRINT_SIZE_BYTES: Int = 8
    const val NONCE_SIZE_BYTES: Int = 12
    const val PLAINTEXT_SIZE_BYTES: Int = 32
    const val GCM_TAG_BYTES: Int = 16
    const val GCM_TAG_BITS: Int = GCM_TAG_BYTES * 8
    const val CIPHERTEXT_SIZE_BYTES: Int = PLAINTEXT_SIZE_BYTES + GCM_TAG_BYTES // 48
    const val PACKET_SIZE_BYTES: Int =
        1 + FINGERPRINT_SIZE_BYTES + NONCE_SIZE_BYTES + CIPHERTEXT_SIZE_BYTES // 69
    const val TOKEN_PREFIX: String = "HISN-ZK1:"

    private val ENC_INFO = "HISN_ZK_ENC_V1".toByteArray(StandardCharsets.US_ASCII)
    internal val APPROVAL_INFO = "HISN_ZK_APPROVAL_V1".toByteArray(StandardCharsets.US_ASCII)

    fun generateSenderTag(random: SecureRandom = SecureRandom()): Int =
        1 + random.nextInt(0x00FF_FFFE)

    fun encrypt(
        secret: CompanionPairingSecret,
        signalType: CompanionSignalType,
        sequenceNumber: Int,
        challengeId: Int = 0,
        random: SecureRandom = SecureRandom(),
        senderTag: Int = 0,
    ): ByteArray {
        require(sequenceNumber > 0) { "sequenceNumber must be positive" }
        require(challengeId >= 0) { "challengeId must be non-negative" }

        val normalizedTag = senderTag and 0x00FF_FFFF
        val fp = secret.pairFingerprintBytes()
        val iv = ByteArray(NONCE_SIZE_BYTES).also { random.nextBytes(it) }
        val aad = byteArrayOf(PROTOCOL_VERSION) + fp

        val randomPad = ByteArray(20).also { random.nextBytes(it) }
        val plaintext = ByteBuffer.allocate(PLAINTEXT_SIZE_BYTES)
            .put(signalType.opcode)
            .put(((normalizedTag ushr 16) and 0xFF).toByte())
            .put(((normalizedTag ushr 8) and 0xFF).toByte())
            .put((normalizedTag and 0xFF).toByte())
            .putInt(sequenceNumber)
            .putInt(challengeId)
            .put(randomPad)
            .array()

        val rawSecret = secret.secretBytes()
        val encKey = hkdfSha256(rawSecret, ENC_INFO, 32)
        val ciphertext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(encKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            cipher.updateAAD(aad)
            cipher.doFinal(plaintext)
        } finally {
            rawSecret.fill(0.toByte())
            encKey.fill(0.toByte())
            plaintext.fill(0.toByte())
            randomPad.fill(0.toByte())
        }
        check(ciphertext.size == CIPHERTEXT_SIZE_BYTES) {
            "Unexpected ciphertext size: ${ciphertext.size}"
        }

        val packet = ByteBuffer.allocate(PACKET_SIZE_BYTES)
            .put(PROTOCOL_VERSION)
            .put(fp)
            .put(iv)
            .put(ciphertext)
            .array()
        check(packet.size == PACKET_SIZE_BYTES)
        return packet
    }

    fun decrypt(
        secret: CompanionPairingSecret,
        packetBytes: ByteArray,
        minExclusiveSequence: Int = 0,
        rejectedSenderTag: Int? = null,
    ): DecodedCompanionSignal {
        require(packetBytes.size == PACKET_SIZE_BYTES) {
            "Packet must be $PACKET_SIZE_BYTES bytes, got ${packetBytes.size}"
        }
        val version = packetBytes[0]
        require(version == PROTOCOL_VERSION) { "Unsupported protocol version: $version" }

        val packetFp = packetBytes.copyOfRange(1, 1 + FINGERPRINT_SIZE_BYTES)
        val expectedFp = secret.pairFingerprintBytes()
        require(MessageDigest.isEqual(packetFp, expectedFp)) {
            "Pair fingerprint mismatch"
        }

        val ivStart = 1 + FINGERPRINT_SIZE_BYTES
        val ivEnd = ivStart + NONCE_SIZE_BYTES
        val iv = packetBytes.copyOfRange(ivStart, ivEnd)
        val ciphertext = packetBytes.copyOfRange(ivEnd, packetBytes.size)
        val aad = byteArrayOf(version) + packetFp

        val rawSecret = secret.secretBytes()
        val encKey = hkdfSha256(rawSecret, ENC_INFO, 32)
        val plaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(encKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } finally {
            rawSecret.fill(0.toByte())
            encKey.fill(0.toByte())
        }
        require(plaintext.size == PLAINTEXT_SIZE_BYTES) { "Invalid plaintext frame size" }

        try {
            val buffer = ByteBuffer.wrap(plaintext)
            val opcode = buffer.get()
            val tagHigh = buffer.get().toInt() and 0xFF
            val tagMid = buffer.get().toInt() and 0xFF
            val tagLow = buffer.get().toInt() and 0xFF
            val senderTag = (tagHigh shl 16) or (tagMid shl 8) or tagLow
            val sequenceNumber = buffer.int
            val challengeId = buffer.int

            val signalType = CompanionSignalType.fromOpcode(opcode)
                ?: throw IllegalArgumentException("Unknown companion signal opcode: $opcode")
            if (rejectedSenderTag != null) {
                val normalizedRejected = rejectedSenderTag and 0x00FF_FFFF
                require(normalizedRejected == 0 || senderTag != normalizedRejected) {
                    "Reflected outbound packet cannot be decrypted on the originating device"
                }
            }
            require(sequenceNumber > minExclusiveSequence) {
                "Replay or stale sequence number: $sequenceNumber <= $minExclusiveSequence"
            }

            return DecodedCompanionSignal(
                signalType = signalType,
                sequenceNumber = sequenceNumber,
                challengeId = challengeId,
                pairFingerprintHex = secret.pairFingerprintHex(),
                senderTag = senderTag,
            )
        } finally {
            plaintext.fill(0.toByte())
        }
    }

    fun encodeToken(packetBytes: ByteArray): String {
        require(packetBytes.size == PACKET_SIZE_BYTES) {
            "Packet must be $PACKET_SIZE_BYTES bytes"
        }
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(packetBytes)
    }

    fun decodeToken(token: String): ByteArray {
        val trimmed = token.trim()
        require(trimmed.startsWith(TOKEN_PREFIX)) { "Invalid token prefix" }
        val encoded = trimmed.removePrefix(TOKEN_PREFIX)
        require(encoded.isNotEmpty()) { "Empty token payload" }
        val decoded = Base64.getUrlDecoder().decode(encoded)
        require(decoded.size == PACKET_SIZE_BYTES) {
            "Decoded packet must be $PACKET_SIZE_BYTES bytes, got ${decoded.size}"
        }
        return decoded
    }

    internal fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..32) { "HKDF single-block output supports 1..32 bytes" }
        val salt = ByteArray(32)
        val extractMac = Mac.getInstance("HmacSHA256")
        extractMac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = extractMac.doFinal(ikm)

        return try {
            val expandMac = Mac.getInstance("HmacSHA256")
            expandMac.init(SecretKeySpec(prk, "HmacSHA256"))
            expandMac.update(info)
            expandMac.update(0x01.toByte())
            val okm = expandMac.doFinal()
            try {
                okm.copyOfRange(0, length)
            } finally {
                okm.fill(0.toByte())
            }
        } finally {
            prk.fill(0.toByte())
        }
    }
}

object CompanionApprovalCodeGenerator {

    fun generateChallengeId(random: SecureRandom = SecureRandom()): Int =
        100_000 + random.nextInt(900_000)

    fun deriveApprovalCode(secret: CompanionPairingSecret, challengeId: Int): String {
        require(challengeId > 0) { "challengeId must be positive" }
        val rawSecret = secret.secretBytes()
        val approvalKey = ZeroKnowledgePacketCodec.hkdfSha256(
            rawSecret,
            ZeroKnowledgePacketCodec.APPROVAL_INFO,
            32,
        )
        val challengeBytes = ByteBuffer.allocate(4).putInt(challengeId).array()
        val hmac = try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(approvalKey, "HmacSHA256"))
            mac.doFinal(challengeBytes)
        } finally {
            rawSecret.fill(0.toByte())
            approvalKey.fill(0.toByte())
        }

        // Dynamic truncation per RFC 4226
        val offset = hmac.last().toInt() and 0x0F
        val binary = ((hmac[offset].toInt() and 0x7F) shl 24) or
            ((hmac[offset + 1].toInt() and 0xFF) shl 16) or
            ((hmac[offset + 2].toInt() and 0xFF) shl 8) or
            (hmac[offset + 3].toInt() and 0xFF)
        hmac.fill(0.toByte())
        val codeInt = binary % 1_000_000
        return "%06d".format(Locale.US, codeInt)
    }

    fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input.trim()) {
            when (ch) {
                in '0'..'9' -> sb.append(ch)
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - 0x0660)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - 0x06F0)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun verifyApprovalCode(
        secret: CompanionPairingSecret,
        challengeId: Int,
        submittedCode: String,
    ): Boolean {
        val cleaned = normalizeDigits(submittedCode)
        if (cleaned.length != 6 || !cleaned.all { it in '0'..'9' }) return false
        val expected = deriveApprovalCode(secret, challengeId)
        return MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.US_ASCII),
            cleaned.toByteArray(StandardCharsets.US_ASCII),
        )
    }
}
