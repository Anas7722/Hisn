package org.hisn.core.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.hisn.core.data.db.CompanionConfigDao
import org.hisn.core.data.db.CompanionConfigEntity
import org.hisn.core.data.security.CompanionSecretStore
import org.hisn.recovery.domain.companion.CompanionApprovalCodeGenerator
import org.hisn.recovery.domain.companion.CompanionPairingSecret
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.recovery.domain.companion.DecodedCompanionSignal
import org.hisn.recovery.domain.companion.PacketAuditResult
import org.hisn.recovery.domain.companion.ZeroKnowledgePacketAuditor
import org.hisn.recovery.domain.companion.ZeroKnowledgePacketCodec

data class CompanionPairingStatus(
    val isPaired: Boolean,
    val pairFingerprintHex: String,
    val requireApprovalForUnlock: Boolean,
    val lastOutboundSequence: Int,
    val lastInboundSequence: Int,
)

data class GeneratedZeroKnowledgeSignal(
    val signalType: CompanionSignalType,
    val rawPacket: ByteArray,
    val encodedToken: String,
    val challengeId: Int,
    val auditResult: PacketAuditResult,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GeneratedZeroKnowledgeSignal) return false
        return signalType == other.signalType &&
            rawPacket.contentEquals(other.rawPacket) &&
            encodedToken == other.encodedToken &&
            challengeId == other.challengeId &&
            auditResult == other.auditResult
    }

    override fun hashCode(): Int {
        var result = signalType.hashCode()
        result = 31 * result + rawPacket.contentHashCode()
        result = 31 * result + encodedToken.hashCode()
        result = 31 * result + challengeId
        result = 31 * result + auditResult.hashCode()
        return result
    }
}

class CompanionRepository(
    private val companionConfigDao: CompanionConfigDao,
    private val secretStore: CompanionSecretStore,
) {

    fun observeStatus(): Flow<CompanionPairingStatus> {
        return companionConfigDao.observeConfig().map { entity ->
            if (entity == null || !entity.isPaired) {
                CompanionPairingStatus(
                    isPaired = false,
                    pairFingerprintHex = "",
                    requireApprovalForUnlock = entity?.requireApprovalForUnlock ?: false,
                    lastOutboundSequence = entity?.lastOutboundSequence ?: 0,
                    lastInboundSequence = entity?.lastInboundSequence ?: 0,
                )
            } else {
                CompanionPairingStatus(
                    isPaired = true,
                    pairFingerprintHex = entity.pairFingerprintHex,
                    requireApprovalForUnlock = entity.requireApprovalForUnlock,
                    lastOutboundSequence = entity.lastOutboundSequence,
                    lastInboundSequence = entity.lastInboundSequence,
                )
            }
        }
    }

    suspend fun generateNewPairing(): String {
        val secret = CompanionPairingSecret.generate()
        secretStore.saveSecret(secret)
        val existing = companionConfigDao.getConfig()
        companionConfigDao.upsert(
            CompanionConfigEntity(
                pairFingerprintHex = secret.pairFingerprintHex(),
                isPaired = true,
                requireApprovalForUnlock = existing?.requireApprovalForUnlock ?: false,
                relayEndpointUrl = existing?.relayEndpointUrl,
                lastOutboundSequence = 0,
                lastInboundSequence = 0,
            ),
        )
        return secret.toPairingCode()
    }

    suspend fun pairWithCode(pairingCode: String): CompanionPairingStatus {
        val secret = CompanionPairingSecret.fromPairingCode(pairingCode)
        secretStore.saveSecret(secret)
        val existing = companionConfigDao.getConfig()
        val entity = CompanionConfigEntity(
            pairFingerprintHex = secret.pairFingerprintHex(),
            isPaired = true,
            requireApprovalForUnlock = existing?.requireApprovalForUnlock ?: false,
            relayEndpointUrl = existing?.relayEndpointUrl,
            lastOutboundSequence = 0,
            lastInboundSequence = 0,
        )
        companionConfigDao.upsert(entity)
        return CompanionPairingStatus(
            isPaired = true,
            pairFingerprintHex = entity.pairFingerprintHex,
            requireApprovalForUnlock = entity.requireApprovalForUnlock,
            lastOutboundSequence = 0,
            lastInboundSequence = 0,
        )
    }

    suspend fun currentPairingCodeOrNull(): String? = secretStore.loadSecret()?.toPairingCode()

    suspend fun setRequireApprovalForUnlock(required: Boolean) {
        val existing = companionConfigDao.getConfig() ?: CompanionConfigEntity(
            pairFingerprintHex = "",
            isPaired = false,
            requireApprovalForUnlock = required,
            relayEndpointUrl = null,
            lastOutboundSequence = 0,
            lastInboundSequence = 0,
        )
        companionConfigDao.upsert(existing.copy(requireApprovalForUnlock = required))
    }

    suspend fun unpair() {
        secretStore.clearSecret()
        companionConfigDao.clear()
    }

    suspend fun emitSymbolicSignal(
        signalType: CompanionSignalType,
        explicitChallengeId: Int = 0,
    ): GeneratedZeroKnowledgeSignal {
        val secret = secretStore.loadSecret()
            ?: throw IllegalStateException("Silent Companion is not paired")
        val existing = companionConfigDao.getConfig()
            ?: throw IllegalStateException("Companion configuration missing")

        val nextSeq = existing.lastOutboundSequence + 1
        val challengeId = when {
            explicitChallengeId > 0 -> explicitChallengeId
            signalType == CompanionSignalType.UNLOCK_APPROVAL_REQUEST ->
                CompanionApprovalCodeGenerator.generateChallengeId()
            else -> 0
        }

        val packet = ZeroKnowledgePacketCodec.encrypt(
            secret = secret,
            signalType = signalType,
            sequenceNumber = nextSeq,
            challengeId = challengeId,
        )
        val audit = ZeroKnowledgePacketAuditor.audit(packet)
        check(audit.passed) { "Packet audit failed: ${audit.violations}" }

        companionConfigDao.upsert(existing.copy(lastOutboundSequence = nextSeq))
        return GeneratedZeroKnowledgeSignal(
            signalType = signalType,
            rawPacket = packet,
            encodedToken = ZeroKnowledgePacketCodec.encodeToken(packet),
            challengeId = challengeId,
            auditResult = audit,
        )
    }

    suspend fun decryptIncomingToken(token: String): DecodedCompanionSignal {
        val secret = secretStore.loadSecret()
            ?: throw IllegalStateException("Silent Companion is not paired")
        val existing = companionConfigDao.getConfig()
            ?: throw IllegalStateException("Companion configuration missing")

        val packet = ZeroKnowledgePacketCodec.decodeToken(token)
        val decoded = ZeroKnowledgePacketCodec.decrypt(
            secret = secret,
            packetBytes = packet,
            minExclusiveSequence = existing.lastInboundSequence,
        )
        companionConfigDao.upsert(existing.copy(lastInboundSequence = decoded.sequenceNumber))
        return decoded
    }

    fun deriveApprovalCodeForCompanion(challengeId: Int): String {
        val secret = secretStore.loadSecret()
            ?: throw IllegalStateException("Silent Companion is not paired")
        return CompanionApprovalCodeGenerator.deriveApprovalCode(secret, challengeId)
    }

    fun verifyApprovalCode(challengeId: Int, submittedCode: String): Boolean {
        val secret = secretStore.loadSecret() ?: return false
        return CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, submittedCode)
    }
}
