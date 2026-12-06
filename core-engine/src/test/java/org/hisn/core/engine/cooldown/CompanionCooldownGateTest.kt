package org.hisn.core.engine.cooldown

import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.MonotonicClockSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionCooldownGateTest {

    private class FakeClock(
        var elapsedMs: Long = 1_000L,
        var bootCount: Int = 1,
    ) : MonotonicClockProvider {
        override fun currentSnapshot() = MonotonicClockSnapshot(elapsedMs, bootCount)
    }

    private class InMemoryCooldownStore : CooldownLockStore {
        var record: CooldownLockRecord? = null
        override fun load(): CooldownLockRecord? = record
        override fun save(record: CooldownLockRecord) {
            this.record = record
        }

        override fun clear() {
            record = null
        }
    }

    private class InMemoryGateStore : CompanionGateStore {
        private var required = false
        private var challengeId = 0
        override fun isApprovalRequired() = required
        override fun setApprovalRequired(required: Boolean) {
            this.required = required
        }

        override fun getChallengeId() = challengeId
        override fun setChallengeId(challengeId: Int) {
            this.challengeId = challengeId
        }

        override fun clearChallengeId() {
            this.challengeId = 0
        }
    }

    @Test
    fun `blocks unlock until monotonic cooldown completes AND valid companion approval code is given`() {
        val clock = FakeClock(elapsedMs = 10_000L, bootCount = 1)
        val manager = CooldownLockManager(InMemoryCooldownStore(), clock)
        val gateStore = InMemoryGateStore().apply { setApprovalRequired(true) }
        val gate = CompanionCooldownGate(
            cooldownLockManager = manager,
            gateStore = gateStore,
            challengeIdGenerator = { 518294 },
        )

        gate.requestUnlockWithChallenge(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 24)

        val verifier = ApprovalCodeVerifier { challengeId, submitted ->
            challengeId == 518294 && submitted == "654321"
        }

        // Still waiting on monotonic cooldown
        val whileLocked = gate.attemptCompleteUnlock("654321", verifier)
        assertTrue(whileLocked is CompanionUnlockAttemptResult.WaitingMonotonicCooldown)

        // Advance monotonic clock past 24 hours
        clock.elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR

        // Missing code -> asks for companion approval
        val missingCode = gate.attemptCompleteUnlock(null, verifier)
        assertEquals(CompanionUnlockAttemptResult.CompanionApprovalRequired(518294), missingCode)

        // Wrong code -> rejected
        val wrongCode = gate.attemptCompleteUnlock("000000", verifier)
        assertEquals(CompanionUnlockAttemptResult.InvalidApprovalCode(518294), wrongCode)

        // Valid code -> unlocked
        val unlocked = gate.attemptCompleteUnlock("654321", verifier)
        assertEquals(
            CompanionUnlockAttemptResult.Unlocked(CooldownProtectedAction.WEAKEN_SHIELD),
            unlocked,
        )
        assertEquals(CooldownLockStatus.Idle, manager.inspectStatus())
    }

    @Test
    fun `unlocks immediately after cooldown when companion approval is disabled`() {
        val clock = FakeClock(elapsedMs = 5_000L, bootCount = 1)
        val manager = CooldownLockManager(InMemoryCooldownStore(), clock)
        val gate = CompanionCooldownGate(
            cooldownLockManager = manager,
            gateStore = InMemoryGateStore(),
            challengeIdGenerator = { 123456 },
        )

        gate.requestUnlockWithChallenge(CooldownProtectedAction.DISABLE_VPN, durationHours = 24)
        clock.elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR

        val unlocked = gate.attemptCompleteUnlock(null) { _, _ -> false }
        assertEquals(
            CompanionUnlockAttemptResult.Unlocked(CooldownProtectedAction.DISABLE_VPN),
            unlocked,
        )
    }
}
