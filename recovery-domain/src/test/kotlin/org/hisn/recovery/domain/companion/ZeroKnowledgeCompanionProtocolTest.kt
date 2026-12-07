package org.hisn.recovery.domain.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import javax.crypto.AEADBadTagException

class ZeroKnowledgeCompanionProtocolTest {

    @Test
    fun `pairing code round-trip preserves 32-byte secret and fingerprint`() {
        val secret = CompanionPairingSecret.generate()
        val code = secret.toPairingCode()
        assertTrue(code.startsWith(CompanionPairingSecret.PAIRING_CODE_PREFIX))

        val restored = CompanionPairingSecret.fromPairingCode(code)
        assertEquals(secret, restored)
        assertEquals(secret.pairFingerprintHex(), restored.pairFingerprintHex())
        assertEquals(16, restored.pairFingerprintHex().length)
    }

    @Test
    fun `all four symbolic signals encrypt to 69 bytes and decrypt cleanly via token`() {
        val secret = CompanionPairingSecret.generate()
        var seq = 0
        for (signal in CompanionSignalType.entries) {
            seq++
            val challenge = if (signal == CompanionSignalType.UNLOCK_APPROVAL_REQUEST) 482910 else 0
            val packet = ZeroKnowledgePacketCodec.encrypt(
                secret = secret,
                signalType = signal,
                sequenceNumber = seq,
                challengeId = challenge,
            )
            assertEquals(69, packet.size)

            val token = ZeroKnowledgePacketCodec.encodeToken(packet)
            val decodedBytes = ZeroKnowledgePacketCodec.decodeToken(token)
            val decoded = ZeroKnowledgePacketCodec.decrypt(
                secret = secret,
                packetBytes = decodedBytes,
                minExclusiveSequence = seq - 1,
            )
            assertEquals(signal, decoded.signalType)
            assertEquals(seq, decoded.sequenceNumber)
            assertEquals(challenge, decoded.challengeId)
            assertEquals(secret.pairFingerprintHex(), decoded.pairFingerprintHex)
        }
    }

    @Test(expected = AEADBadTagException::class)
    fun `flipping one bit in ciphertext fails GCM authentication`() {
        val secret = CompanionPairingSecret.generate()
        val packet = ZeroKnowledgePacketCodec.encrypt(secret, CompanionSignalType.EMERGENCY_SOS, 1)
        packet[packet.lastIndex] = (packet[packet.lastIndex].toInt() xor 0x01).toByte()
        ZeroKnowledgePacketCodec.decrypt(secret, packet)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decrypting with wrong secret fails fingerprint verification`() {
        val senderSecret = CompanionPairingSecret.generate()
        val otherSecret = CompanionPairingSecret.generate()
        val packet = ZeroKnowledgePacketCodec.encrypt(senderSecret, CompanionSignalType.DUA_ENCOURAGEMENT, 1)
        ZeroKnowledgePacketCodec.decrypt(otherSecret, packet)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `replaying stale sequence number is rejected`() {
        val secret = CompanionPairingSecret.generate()
        val packet = ZeroKnowledgePacketCodec.encrypt(secret, CompanionSignalType.TAMPER_DETECTED, 5)
        ZeroKnowledgePacketCodec.decrypt(secret, packet, minExclusiveSequence = 5)
    }

    @Test
    fun `offline 6-digit approval code derivation and constant-time verification work deterministically`() {
        val secret = CompanionPairingSecret.generate()
        val challengeId = CompanionApprovalCodeGenerator.generateChallengeId()
        assertTrue(challengeId in 100_000..999_999)

        val code = CompanionApprovalCodeGenerator.deriveApprovalCode(secret, challengeId)
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })

        assertTrue(CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, code))
        assertFalse(CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, "000000".takeIf { it != code } ?: "111111"))
        assertFalse(CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId + 1, code))

        val otherSecret = CompanionPairingSecret.generate()
        assertNotEquals(
            code,
            CompanionApprovalCodeGenerator.deriveApprovalCode(otherSecret, challengeId),
        )
    }

    @Test
    fun `approval code derivation and verification remain immune to Arabic-Indic locale formatting`() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.Builder().setLanguage("ar").setRegion("EG").build())
            val secret = CompanionPairingSecret.generate()
            val challengeId = 654321
            val code = CompanionApprovalCodeGenerator.deriveApprovalCode(secret, challengeId)

            assertEquals(6, code.length)
            assertTrue(code.all { it in '0'..'9' })
            assertTrue(CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, code))

            // Eastern Arabic numerals representing a wrong code must NEVER collide via '?' US_ASCII fallback
            assertFalse(CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, "\u0660\u0660\u0660\u0660\u0660\u0660"))
            assertFalse(CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, "\u0669\u0669\u0669\u0669\u0669\u0669"))

            // Eastern Arabic numerals representing the exact derived digits normalize cleanly
            val easternCode = code.map { ch -> ('\u0660'.code + (ch - '0')).toChar() }.joinToString("")
            assertTrue(CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, easternCode))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `reflected outbound packet with matching senderTag is rejected`() {
        val secret = CompanionPairingSecret.generate()
        val tag = ZeroKnowledgePacketCodec.generateSenderTag()
        val packet = ZeroKnowledgePacketCodec.encrypt(
            secret = secret,
            signalType = CompanionSignalType.UNLOCK_APPROVAL_REQUEST,
            sequenceNumber = 1,
            challengeId = 222333,
            senderTag = tag,
        )
        ZeroKnowledgePacketCodec.decrypt(
            secret = secret,
            packetBytes = packet,
            minExclusiveSequence = 0,
            rejectedSenderTag = tag,
        )
    }

    @Test
    fun `wipe zeroes out CompanionPairingSecret bytes`() {
        val secret = CompanionPairingSecret.generate()
        secret.wipe()
        assertTrue(secret.secretBytes().all { it == 0.toByte() })
    }
}
