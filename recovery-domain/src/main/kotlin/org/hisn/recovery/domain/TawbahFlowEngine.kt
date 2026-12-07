package org.hisn.recovery.domain

/**
 * Pure Kotlin deterministic state machine for the Post-Slip Practical Tawbah Flow (FR-11).
 * Breaks the shame/despair spiral, separates sin from identity, reminds of two rak'ahs
 * of repentance, and concludes by identifying the practical security gap to close now.
 */
enum class TawbahStep {
    SEPARATE_SIN_FROM_IDENTITY,
    RENEW_REPENTANCE_AND_WUDU,
    IDENTIFY_SECURITY_GAP,
    GAP_CLOSURE_COMMITMENT,
}

enum class SecurityGapType {
    LATE_NIGHT_SOLITUDE,
    VISUAL_FEED_EXPOSURE,
    UNFILTERED_BROWSER,
    WEAKENED_SHIELD,
    EMOTIONAL_EXHAUSTION,
    BOREDOM_NO_ALTERNATIVE,
}

enum class GapClosureAction {
    ENABLE_DARK_HOURS_LOCKDOWN,
    ENABLE_GRAYSCALE_SHIELD,
    ACTIVATE_NETWORK_SHIELD,
    STRENGTHEN_COOLDOWN_LOCK,
    USE_RESCUE_AND_REST,
    ADD_DOPAMINE_ALTERNATIVE,
}

data class TawbahSessionState(
    val currentStep: TawbahStep,
    val identitySeparationAcknowledged: Boolean,
    val prayedTwoRakaat: Boolean,
    val selectedGap: SecurityGapType?,
    val recommendedClosure: GapClosureAction?,
    val isCompleted: Boolean,
)

object TawbahFlowEngine {

    fun start(): TawbahSessionState = TawbahSessionState(
        currentStep = TawbahStep.SEPARATE_SIN_FROM_IDENTITY,
        identitySeparationAcknowledged = false,
        prayedTwoRakaat = false,
        selectedGap = null,
        recommendedClosure = null,
        isCompleted = false,
    )

    fun acknowledgeIdentitySeparation(state: TawbahSessionState): TawbahSessionState {
        if (state.isCompleted) return state
        return state.copy(
            identitySeparationAcknowledged = true,
            currentStep = TawbahStep.RENEW_REPENTANCE_AND_WUDU,
        )
    }

    fun confirmRepentanceReminder(
        state: TawbahSessionState,
        prayedTwoRakaat: Boolean,
    ): TawbahSessionState {
        if (state.isCompleted) return state
        require(state.identitySeparationAcknowledged) {
            "Identity separation step must be acknowledged first"
        }
        return state.copy(
            prayedTwoRakaat = prayedTwoRakaat,
            currentStep = TawbahStep.IDENTIFY_SECURITY_GAP,
        )
    }

    fun selectSecurityGap(
        state: TawbahSessionState,
        gap: SecurityGapType,
    ): TawbahSessionState {
        if (state.isCompleted) return state
        require(state.identitySeparationAcknowledged) {
            "Identity separation step must be acknowledged before selecting a security gap"
        }
        return state.copy(
            selectedGap = gap,
            recommendedClosure = recommendedClosureFor(gap),
            currentStep = TawbahStep.GAP_CLOSURE_COMMITMENT,
        )
    }

    fun goBack(state: TawbahSessionState): TawbahSessionState {
        if (state.isCompleted) return state
        val previous = when (state.currentStep) {
            TawbahStep.SEPARATE_SIN_FROM_IDENTITY -> TawbahStep.SEPARATE_SIN_FROM_IDENTITY
            TawbahStep.RENEW_REPENTANCE_AND_WUDU -> TawbahStep.SEPARATE_SIN_FROM_IDENTITY
            TawbahStep.IDENTIFY_SECURITY_GAP -> TawbahStep.RENEW_REPENTANCE_AND_WUDU
            TawbahStep.GAP_CLOSURE_COMMITMENT -> TawbahStep.IDENTIFY_SECURITY_GAP
        }
        return state.copy(currentStep = previous)
    }

    fun completeFlow(state: TawbahSessionState): TawbahSessionState {
        require(state.identitySeparationAcknowledged) {
            "Identity separation step must be acknowledged before completing Tawbah flow"
        }
        require(state.selectedGap != null) { "A security gap must be selected before completing Tawbah flow" }
        return state.copy(
            recommendedClosure = state.recommendedClosure ?: recommendedClosureFor(state.selectedGap),
            currentStep = TawbahStep.GAP_CLOSURE_COMMITMENT,
            isCompleted = true,
        )
    }

    fun recommendedClosureFor(gap: SecurityGapType): GapClosureAction = when (gap) {
        SecurityGapType.LATE_NIGHT_SOLITUDE -> GapClosureAction.ENABLE_DARK_HOURS_LOCKDOWN
        SecurityGapType.VISUAL_FEED_EXPOSURE -> GapClosureAction.ENABLE_GRAYSCALE_SHIELD
        SecurityGapType.UNFILTERED_BROWSER -> GapClosureAction.ACTIVATE_NETWORK_SHIELD
        SecurityGapType.WEAKENED_SHIELD -> GapClosureAction.STRENGTHEN_COOLDOWN_LOCK
        SecurityGapType.EMOTIONAL_EXHAUSTION -> GapClosureAction.USE_RESCUE_AND_REST
        SecurityGapType.BOREDOM_NO_ALTERNATIVE -> GapClosureAction.ADD_DOPAMINE_ALTERNATIVE
    }
}
