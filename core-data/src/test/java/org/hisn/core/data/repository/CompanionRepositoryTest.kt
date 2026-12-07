package org.hisn.core.data.repository

import android.os.Build
import androidx.room.withTransaction
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.hisn.core.data.db.HisnDatabase
import org.hisn.core.data.db.HisnDatabaseFactory
import org.hisn.core.data.security.CompanionSecretStore
import org.hisn.recovery.domain.companion.CompanionPairingSecret
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
class CompanionRepositoryTest {

    private class InMemoryCompanionSecretStore : CompanionSecretStore {
        private var secret: CompanionPairingSecret? = null
        override fun loadSecret(): CompanionPairingSecret? = secret
        override fun saveSecret(secret: CompanionPairingSecret) {
            this.secret = secret
        }

        override fun clearSecret() {
            this.secret = null
        }
    }

    private lateinit var userDb: HisnDatabase
    private lateinit var companionDb: HisnDatabase
    private lateinit var userRepo: CompanionRepository
    private lateinit var companionRepo: CompanionRepository

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        userDb = HisnDatabaseFactory.createInMemoryForTesting(context)
        companionDb = HisnDatabaseFactory.createInMemoryForTesting(context)
        userRepo = CompanionRepository(
            companionConfigDao = userDb.companionConfigDao(),
            secretStore = InMemoryCompanionSecretStore(),
            runInTransaction = { block -> userDb.withTransaction { block() } },
        )
        companionRepo = CompanionRepository(
            companionConfigDao = companionDb.companionConfigDao(),
            secretStore = InMemoryCompanionSecretStore(),
            runInTransaction = { block -> companionDb.withTransaction { block() } },
        )
    }

    @After
    fun tearDown() {
        userDb.close()
        companionDb.close()
    }

    @Test
    fun `pairing, emitting audited 69-byte signals, and verifying 6-digit approval code succeed`() = runTest {
        val pairingCode = userRepo.generateNewPairing()
        val pairedStatus = companionRepo.pairWithCode(pairingCode)
        assertTrue(pairedStatus.isPaired)

        val userStatus = userRepo.observeStatus().first()
        assertEquals(userStatus.pairFingerprintHex, pairedStatus.pairFingerprintHex)

        val generated = userRepo.emitSymbolicSignal(CompanionSignalType.UNLOCK_APPROVAL_REQUEST)
        assertEquals(69, generated.rawPacket.size)
        assertTrue(generated.auditResult.passed)
        assertTrue(generated.challengeId in 100_000..999_999)

        val decoded = companionRepo.decryptIncomingToken(generated.encodedToken)
        assertEquals(CompanionSignalType.UNLOCK_APPROVAL_REQUEST, decoded.signalType)
        assertEquals(generated.challengeId, decoded.challengeId)

        val approvalCode = companionRepo.deriveApprovalCodeForCompanion(decoded.challengeId)
        assertTrue(userRepo.verifyApprovalCode(generated.challengeId, approvalCode))
        assertFalse(userRepo.verifyApprovalCode(generated.challengeId, "999999".takeIf { it != approvalCode } ?: "000000"))

        userRepo.unpair()
        assertFalse(userRepo.observeStatus().first().isPaired)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `user device cannot decrypt its own outbound signal token (anti-reflection)`() = runTest {
        userRepo.generateNewPairing()
        val generated = userRepo.emitSymbolicSignal(CompanionSignalType.UNLOCK_APPROVAL_REQUEST)
        userRepo.decryptIncomingToken(generated.encodedToken)
    }

    @Test
    fun `concurrent emitSymbolicSignal calls produce strictly unique sequence numbers`() = runTest {
        val pairingCode = userRepo.generateNewPairing()
        companionRepo.pairWithCode(pairingCode)

        val signals = (1..5).map {
            async { userRepo.emitSymbolicSignal(CompanionSignalType.EMERGENCY_SOS) }
        }.awaitAll()

        val sequences = signals.map { sig ->
            companionRepo.decryptIncomingToken(sig.encodedToken).sequenceNumber
        }
        assertEquals(5, sequences.toSet().size)
    }
}
