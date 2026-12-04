package org.hisn.recovery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyRescueProtocolTest {

    @Test
    fun `4-7-8 breathing cycle transitions accurately and completes at 90 seconds`() {
        var state = EmergencyRescueProtocol.start(RescueMode.BREATHING_4_7_8)
        assertEquals(90, state.remainingSeconds)
        assertEquals(BreathingPhase.INHALE, state.breathingPhase)
        assertEquals(4, state.breathingPhaseRemainingSeconds)
        assertFalse(state.isCompleted)

        // Advance 4 seconds -> enters HOLD (7s)
        repeat(4) { state = EmergencyRescueProtocol.tickSecond(state) }
        assertEquals(BreathingPhase.HOLD, state.breathingPhase)
        assertEquals(7, state.breathingPhaseRemainingSeconds)

        // Advance 7 more seconds (total 11s) -> enters EXHALE (8s)
        repeat(7) { state = EmergencyRescueProtocol.tickSecond(state) }
        assertEquals(BreathingPhase.EXHALE, state.breathingPhase)
        assertEquals(8, state.breathingPhaseRemainingSeconds)

        // Advance 8 more seconds (total 19s) -> loops back to INHALE (4s)
        repeat(8) { state = EmergencyRescueProtocol.tickSecond(state) }
        assertEquals(BreathingPhase.INHALE, state.breathingPhase)
        assertEquals(4, state.breathingPhaseRemainingSeconds)

        // Advance remaining 71 seconds (total 90s) -> completed
        repeat(71) { state = EmergencyRescueProtocol.tickSecond(state) }
        assertEquals(0, state.remainingSeconds)
        assertTrue(state.isCompleted)
    }

    @Test
    fun `40-step physical rescue completes upon reaching 40 steps`() {
        var state = EmergencyRescueProtocol.start(RescueMode.PHYSICAL_40_STEPS)
        state = EmergencyRescueProtocol.recordSteps(state, 25)
        assertEquals(25, state.stepsCompleted)
        assertFalse(state.isCompleted)

        state = EmergencyRescueProtocol.recordSteps(state, 20)
        assertEquals(40, state.stepsCompleted)
        assertTrue(state.isCompleted)
    }

    @Test
    fun `recordSteps prevents Int overflow and physical mode does not complete with zero steps`() {
        var state = EmergencyRescueProtocol.start(RescueMode.PHYSICAL_40_STEPS)

        // 90 seconds elapse with 0 steps -> must NOT falsely complete PHYSICAL_40_STEPS
        repeat(95) { state = EmergencyRescueProtocol.tickSecond(state) }
        assertEquals(0, state.remainingSeconds)
        assertFalse(state.isCompleted)

        // Large deltaSteps (Int.MAX_VALUE) must not overflow to negative
        state = EmergencyRescueProtocol.recordSteps(state, 10)
        state = EmergencyRescueProtocol.recordSteps(state, Int.MAX_VALUE)
        assertEquals(EmergencyRescueProtocol.TARGET_STEPS, state.stepsCompleted)
        assertTrue(state.isCompleted)
    }

    @Test
    fun `switchMode preserves elapsedSeconds and stepsCompleted without resetting countdown`() {
        var state = EmergencyRescueProtocol.start(RescueMode.BREATHING_4_7_8)
        repeat(30) { state = EmergencyRescueProtocol.tickSecond(state) }
        assertEquals(30, state.elapsedSeconds)
        assertEquals(60, state.remainingSeconds)

        // Switching to PHYSICAL_40_STEPS keeps elapsedSeconds=30 and remainingSeconds=60
        state = EmergencyRescueProtocol.switchMode(state, RescueMode.PHYSICAL_40_STEPS)
        assertEquals(RescueMode.PHYSICAL_40_STEPS, state.mode)
        assertEquals(30, state.elapsedSeconds)
        assertEquals(60, state.remainingSeconds)
        assertFalse(state.isCompleted)

        state = EmergencyRescueProtocol.recordSteps(state, 12)
        // Switching back to BREATHING_4_7_8 preserves stepsCompleted=12
        state = EmergencyRescueProtocol.switchMode(state, RescueMode.BREATHING_4_7_8)
        assertEquals(RescueMode.BREATHING_4_7_8, state.mode)
        assertEquals(12, state.stepsCompleted)
        assertEquals(30, state.elapsedSeconds)
    }
}
