package org.hisn.core.engine.cooldown

import android.content.Context
import android.content.SharedPreferences

fun interface ApprovalCodeVerifier {
    fun verify(challengeId: Int, submittedCode: String): Boolean
}

interface CompanionGateStore {
    fun isApprovalRequired(): Boolean
    fun setApprovalRequired(required: Boolean)
    fun getChallengeId(): Int
    fun setChallengeId(challengeId: Int)
    fun clearChallengeId()
}

class SharedPrefsCompanionGateStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : CompanionGateStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun isApprovalRequired(): Boolean = prefs.getBoolean(KEY_REQUIRE_APPROVAL, false)

    override fun setApprovalRequired(required: Boolean) {
        prefs.edit().putBoolean(KEY_REQUIRE_APPROVAL, required).apply()
    }

    override fun getChallengeId(): Int = prefs.getInt(KEY_CHALLENGE_ID, 0)

    override fun setChallengeId(challengeId: Int) {
        prefs.edit().putInt(KEY_CHALLENGE_ID, challengeId).apply()
    }

    override fun clearChallengeId() {
        prefs.edit().remove(KEY_CHALLENGE_ID).apply()
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_companion_cooldown_gate"
        private const val KEY_REQUIRE_APPROVAL = "require_companion_approval"
        private const val KEY_CHALLENGE_ID = "active_challenge_id"
    }
}

sealed interface CompanionUnlockAttemptResult {
    data class Unlocked(val action: CooldownProtectedAction) : CompanionUnlockAttemptResult
    data class WaitingMonotonicCooldown(val status: CooldownLockStatus.Locked) : CompanionUnlockAttemptResult
    data class CompanionApprovalRequired(val challengeId: Int) : CompanionUnlockAttemptResult
    data class InvalidApprovalCode(val challengeId: Int) : CompanionUnlockAttemptResult
    data object NoPendingUnlock : CompanionUnlockAttemptResult
}

/**
 * Coordinates the monotonic [CooldownLockManager] with an optional Silent Companion
 * 6-digit approval code (FR-12, ADR-006). Strictly relies on monotonic clock status —
 * never wall-clock time (ADR-005).
 */
class CompanionCooldownGate(
    private val cooldownLockManager: CooldownLockManager,
    private val gateStore: CompanionGateStore,
    private val challengeIdGenerator: () -> Int,
) {

    fun isApprovalRequired(): Boolean = gateStore.isApprovalRequired()

    fun setApprovalRequired(required: Boolean) {
        gateStore.setApprovalRequired(required)
    }

    /**
     * Prevents silently disabling companion approval while a cooldown unlock request is active
     * unless [allowBypassCooldown] is true (e.g., inside an approved 15m modification window).
     */
    fun tryDisableApproval(allowBypassCooldown: Boolean): Boolean {
        if (!gateStore.isApprovalRequired()) return true
        val status = cooldownLockManager.inspectStatus()
        if (!allowBypassCooldown && status !is CooldownLockStatus.Idle) {
            return false
        }
        gateStore.setApprovalRequired(false)
        gateStore.clearChallengeId()
        return true
    }

    fun requestUnlockWithChallenge(
        action: CooldownProtectedAction,
        durationHours: Int = CooldownLockManager.DEFAULT_COOLDOWN_HOURS,
    ): CooldownLockStatus {
        val status = cooldownLockManager.requestUnlock(action = action, durationHours = durationHours)
        if (gateStore.isApprovalRequired() && gateStore.getChallengeId() <= 0) {
            gateStore.setChallengeId(challengeIdGenerator())
        }
        return status
    }

    fun getOrCreateChallengeIdIfNeeded(): Int {
        if (!gateStore.isApprovalRequired()) return 0
        val existing = gateStore.getChallengeId()
        if (existing > 0) return existing
        val generated = challengeIdGenerator()
        require(generated > 0) { "Generated challengeId must be positive" }
        gateStore.setChallengeId(generated)
        return generated
    }

    fun cancelPendingRequest() {
        cooldownLockManager.cancelPendingRequest()
        gateStore.clearChallengeId()
    }

    fun attemptCompleteUnlock(
        submittedCode: String?,
        verifier: ApprovalCodeVerifier,
    ): CompanionUnlockAttemptResult {
        val status = cooldownLockManager.inspectStatus()
        return when (status) {
            CooldownLockStatus.Idle -> CompanionUnlockAttemptResult.NoPendingUnlock
            is CooldownLockStatus.Locked -> CompanionUnlockAttemptResult.WaitingMonotonicCooldown(status)
            is CooldownLockStatus.ReadyToApply -> {
                if (!gateStore.isApprovalRequired()) {
                    val action = cooldownLockManager.consumeReadyUnlock()
                    gateStore.clearChallengeId()
                    return if (action != null) {
                        CompanionUnlockAttemptResult.Unlocked(action)
                    } else {
                        CompanionUnlockAttemptResult.NoPendingUnlock
                    }
                }

                val challengeId = getOrCreateChallengeIdIfNeeded()
                val code = submittedCode?.trim().orEmpty()
                if (code.isEmpty()) {
                    return CompanionUnlockAttemptResult.CompanionApprovalRequired(challengeId)
                }
                if (!verifier.verify(challengeId, code)) {
                    return CompanionUnlockAttemptResult.InvalidApprovalCode(challengeId)
                }

                val action = cooldownLockManager.consumeReadyUnlock()
                if (action != null) {
                    gateStore.clearChallengeId()
                    CompanionUnlockAttemptResult.Unlocked(action)
                } else {
                    CompanionUnlockAttemptResult.NoPendingUnlock
                }
            }
        }
    }
}
