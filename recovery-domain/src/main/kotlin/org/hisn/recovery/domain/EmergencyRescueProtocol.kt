package org.hisn.recovery.domain

/**
 * Activity mode for the 90-second immediate dopamine-wave breaker (FR-07).
 * Pure Kotlin — strictly no android.* dependencies (AGENTS.md invariant).
 */
enum class RescueMode {
    BREATHING_4_7_8,
    PHYSICAL_40_STEPS,
}

enum class BreathingPhase(val durationSeconds: Int) {
    INHALE(4),
    HOLD(7),
    EXHALE(8),
}

data class RescueSessionState(
    val mode: RescueMode,
    val elapsedSeconds: Int,
    val remainingSeconds: Int,
    val stepsCompleted: Int,
    val targetSteps: Int,
    val breathingPhase: BreathingPhase,
    val breathingPhaseRemainingSeconds: Int,
    val isCompleted: Boolean,
)

/**
 * Deterministic state machine for the 90-second Emergency Rescue Protocol (FR-07).
 */
object EmergencyRescueProtocol {
    const val RESCUE_DURATION_SECONDS: Int = 90
    const val TARGET_STEPS: Int = 40
    const val BREATHING_CYCLE_SECONDS: Int = 4 + 7 + 8 // 19 seconds

    fun start(mode: RescueMode): RescueSessionState {
        val (phase, phaseRemaining) = breathingPhaseAt(0)
        return RescueSessionState(
            mode = mode,
            elapsedSeconds = 0,
            remainingSeconds = RESCUE_DURATION_SECONDS,
            stepsCompleted = 0,
            targetSteps = TARGET_STEPS,
            breathingPhase = phase,
            breathingPhaseRemainingSeconds = phaseRemaining,
            isCompleted = false,
        )
    }

    fun switchMode(state: RescueSessionState, newMode: RescueMode): RescueSessionState {
        if (state.isCompleted || state.mode == newMode) return state
        val completed = when (newMode) {
            RescueMode.BREATHING_4_7_8 -> state.elapsedSeconds >= RESCUE_DURATION_SECONDS
            RescueMode.PHYSICAL_40_STEPS -> state.stepsCompleted >= state.targetSteps
        }
        return state.copy(
            mode = newMode,
            isCompleted = completed,
        )
    }

    fun tickSecond(state: RescueSessionState): RescueSessionState {
        if (state.isCompleted) return state
        val nextElapsed = (state.elapsedSeconds + 1).coerceAtMost(RESCUE_DURATION_SECONDS)
        val nextRemaining = (RESCUE_DURATION_SECONDS - nextElapsed).coerceAtLeast(0)
        val (phase, phaseRemaining) = breathingPhaseAt(nextElapsed)
        val completed = when (state.mode) {
            RescueMode.BREATHING_4_7_8 -> nextElapsed >= RESCUE_DURATION_SECONDS
            RescueMode.PHYSICAL_40_STEPS -> state.stepsCompleted >= state.targetSteps
        }

        return state.copy(
            elapsedSeconds = nextElapsed,
            remainingSeconds = nextRemaining,
            breathingPhase = phase,
            breathingPhaseRemainingSeconds = phaseRemaining,
            isCompleted = completed,
        )
    }

    fun recordSteps(state: RescueSessionState, deltaSteps: Int): RescueSessionState {
        if (state.isCompleted || deltaSteps <= 0) return state
        val nextSteps = (state.stepsCompleted.toLong() + deltaSteps.toLong())
            .coerceIn(0L, state.targetSteps.toLong())
            .toInt()
        val completed = state.mode == RescueMode.PHYSICAL_40_STEPS && nextSteps >= state.targetSteps
        return state.copy(
            stepsCompleted = nextSteps,
            isCompleted = state.isCompleted || completed,
        )
    }

    fun breathingPhaseAt(elapsedSeconds: Int): Pair<BreathingPhase, Int> {
        val safeElapsed = elapsedSeconds.coerceAtLeast(0)
        val cyclePos = safeElapsed % BREATHING_CYCLE_SECONDS
        val inhaleEnd = BreathingPhase.INHALE.durationSeconds
        val holdEnd = inhaleEnd + BreathingPhase.HOLD.durationSeconds

        return when {
            cyclePos < inhaleEnd -> BreathingPhase.INHALE to (inhaleEnd - cyclePos)
            cyclePos < holdEnd -> BreathingPhase.HOLD to (holdEnd - cyclePos)
            else -> BreathingPhase.EXHALE to (BREATHING_CYCLE_SECONDS - cyclePos)
        }
    }
}
