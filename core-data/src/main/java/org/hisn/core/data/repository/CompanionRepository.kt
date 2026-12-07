package org.hisn.core.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.hisn.core.data.db.CompanionConfigDao
import org.hisn.core.data.db.CompanionConfigEntity
import org.hisn.core.data.security.CompanionSecretStore
import org.hisn.recovery.domain.companion.CompanionApprovalCodeGenerator
import org.hisn.recovery.domain.companion.CompanionPairingSecret
import org.hisn.recovery.domain.companion.CompanionRelayTransport
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.recovery.domain.companion.DecodedCompanionSignal
import org.hisn.recovery.domain.companion.HttpBlindRelayTransport
import org.hisn.recovery.domain.companion.PacketAuditResult
import org.hisn.recovery.domain.companion.RelaySendResult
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
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    private val relayTransportFactory: (String) -> CompanionRelayTransport = { url ->
        HttpBlindRelayTransport(endpointUrl = url)
    },
) {
    private val writeMutex = Mutex()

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
        return try {
            val senderTag = ZeroKnowledgePacketCodec.generateSenderTag()
            writeMutex.withLock {
                runInTransaction {
                    val existing = companionConfigDao.getConfig()
                    companionConfigDao.upsert(
                        CompanionConfigEntity(
                            pairFingerprintHex = secret.pairFingerprintHex(),
                            isPaired = true,
                            requireApprovalForUnlock = existing?.requireApprovalForUnlock ?: false,
                            relayEndpointUrl = existing?.relayEndpointUrl,
                            lastOutboundSequence = 0,
                            lastInboundSequence = 0,
                            localSenderTag = senderTag,
                        ),
                    )
                    secretStore.saveSecret(secret)
                }
            }
            secret.toPairingCode()
        } finally {
            secret.wipe()
        }
    }

    suspend fun pairWithCode(pairingCode: String): CompanionPairingStatus {
        val secret = CompanionPairingSecret.fromPairingCode(pairingCode)
        return try {
            val senderTag = ZeroKnowledgePacketCodec.generateSenderTag()
            lateinit var entity: CompanionConfigEntity
            writeMutex.withLock {
                runInTransaction {
                    val existing = companionConfigDao.getConfig()
                    entity = CompanionConfigEntity(
                        pairFingerprintHex = secret.pairFingerprintHex(),
                        isPaired = true,
                        requireApprovalForUnlock = existing?.requireApprovalForUnlock ?: false,
                        relayEndpointUrl = existing?.relayEndpointUrl,
                        lastOutboundSequence = 0,
                        lastInboundSequence = 0,
                        localSenderTag = senderTag,
                    )
                    companionConfigDao.upsert(entity)
                    secretStore.saveSecret(secret)
                }
            }
            CompanionPairingStatus(
                isPaired = true,
                pairFingerprintHex = entity.pairFingerprintHex,
                requireApprovalForUnlock = entity.requireApprovalForUnlock,
                lastOutboundSequence = 0,
                lastInboundSequence = 0,
            )
        } finally {
            secret.wipe()
        }
    }

    suspend fun currentPairingCodeOrNull(): String? {
        val secret = secretStore.loadSecret() ?: return null
        return try {
            secret.toPairingCode()
        } finally {
            secret.wipe()
        }
    }

    suspend fun setRequireApprovalForUnlock(required: Boolean) {
        writeMutex.withLock {
            runInTransaction {
                val existing = companionConfigDao.getConfig() ?: CompanionConfigEntity(
                    pairFingerprintHex = "",
                    isPaired = false,
                    requireApprovalForUnlock = required,
                    relayEndpointUrl = null,
                    lastOutboundSequence = 0,
                    lastInboundSequence = 0,
                    localSenderTag = 0,
                )
                companionConfigDao.upsert(existing.copy(requireApprovalForUnlock = required))
            }
        }
    }

    suspend fun unpair() {
        writeMutex.withLock {
            runInTransaction {
                secretStore.clearSecret()
                companionConfigDao.clear()
            }
        }
    }

    suspend fun emitSymbolicSignal(
        signalType: CompanionSignalType,
        explicitChallengeId: Int = 0,
    ): GeneratedZeroKnowledgeSignal {
        return writeMutex.withLock {
            val secret = secretStore.loadSecret()
                ?: throw IllegalStateException("Silent Companion is not paired")
            try {
                lateinit var generated: GeneratedZeroKnowledgeSignal
                runInTransaction {
                    val existing = companionConfigDao.getConfig()
                        ?: throw IllegalStateException("Companion configuration missing")
                    val senderTag = if (existing.localSenderTag != 0) {
                        existing.localSenderTag
                    } else {
                        ZeroKnowledgePacketCodec.generateSenderTag()
                    }

                    val nextSeq = existing.lastOutboundSequence + 1
                    val challengeId = when {
                        explicitChallengeId > 0 -> explicitChallengeId
                        signalType == CompanionSignalType.UNLOCK_APPROVAL_REQUEST ->
                            CompanionApprovalCodeGenerator.generateChallengeId()
                        else -> 0
                    }

                    var packet: ByteArray? = null
                    var audit: PacketAuditResult? = null
                    repeat(MAX_AUDIT_RETRIES) {
                        val candidate = ZeroKnowledgePacketCodec.encrypt(
                            secret = secret,
                            signalType = signalType,
                            sequenceNumber = nextSeq,
                            challengeId = challengeId,
                            senderTag = senderTag,
                        )
                        val candidateAudit = ZeroKnowledgePacketAuditor.audit(candidate)
                        packet = candidate
                        audit = candidateAudit
                        if (candidateAudit.passed) return@repeat
                    }
                    val finalPacket = requireNotNull(packet)
                    val finalAudit = requireNotNull(audit)
                    check(finalAudit.passed) { "Packet audit failed: ${finalAudit.violations}" }

                    companionConfigDao.upsert(
                        existing.copy(
                            lastOutboundSequence = nextSeq,
                            localSenderTag = senderTag,
                        ),
                    )
                    generated = GeneratedZeroKnowledgeSignal(
                        signalType = signalType,
                        rawPacket = finalPacket,
                        encodedToken = ZeroKnowledgePacketCodec.encodeToken(finalPacket),
                        challengeId = challengeId,
                        auditResult = finalAudit,
                    )
                }
                generated
            } finally {
                secret.wipe()
            }
        }
    }

    suspend fun sendSignalOverRelay(
        signalType: CompanionSignalType,
        explicitChallengeId: Int = 0,
    ): Pair<GeneratedZeroKnowledgeSignal, RelaySendResult> {
        val relayUrl = companionConfigDao.getConfig()?.relayEndpointUrl
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Blind relay endpoint URL is not configured")
        val signal = emitSymbolicSignal(signalType, explicitChallengeId)
        val result = relayTransportFactory(relayUrl).sendEncryptedPacket(signal.rawPacket)
        return signal to result
    }

    suspend fun decryptIncomingToken(token: String): DecodedCompanionSignal {
        return writeMutex.withLock {
            val secret = secretStore.loadSecret()
                ?: throw IllegalStateException("Silent Companion is not paired")
            try {
                lateinit var decodedResult: DecodedCompanionSignal
                runInTransaction {
                    val existing = companionConfigDao.getConfig()
                        ?: throw IllegalStateException("Companion configuration missing")

                    val packet = ZeroKnowledgePacketCodec.decodeToken(token)
                    val decoded = ZeroKnowledgePacketCodec.decrypt(
                        secret = secret,
                        packetBytes = packet,
                        minExclusiveSequence = existing.lastInboundSequence,
                        rejectedSenderTag = existing.localSenderTag.takeIf { it != 0 },
                    )
                    companionConfigDao.upsert(existing.copy(lastInboundSequence = decoded.sequenceNumber))
                    decodedResult = decoded
                }
                decodedResult
            } finally {
                secret.wipe()
            }
        }
    }

    fun deriveApprovalCodeForCompanion(challengeId: Int): String {
        val secret = secretStore.loadSecret()
            ?: throw IllegalStateException("Silent Companion is not paired")
        return try {
            CompanionApprovalCodeGenerator.deriveApprovalCode(secret, challengeId)
        } finally {
            secret.wipe()
        }
    }

    fun verifyApprovalCode(challengeId: Int, submittedCode: String): Boolean {
        val secret = secretStore.loadSecret() ?: return false
        return try {
            CompanionApprovalCodeGenerator.verifyApprovalCode(secret, challengeId, submittedCode)
        } finally {
            secret.wipe()
        }
    }

    companion object {
        private const val MAX_AUDIT_RETRIES = 3
    }
}
