package org.hisn.recovery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TawbahFlowEngineTest {

    @Test
    fun `full Tawbah flow guides from identity separation to practical gap closure`() {
        var state = TawbahFlowEngine.start()
        assertEquals(TawbahStep.SEPARATE_SIN_FROM_IDENTITY, state.currentStep)
        assertFalse(state.identitySeparationAcknowledged)
        assertNull(state.selectedGap)
        assertFalse(state.isCompleted)

        state = TawbahFlowEngine.acknowledgeIdentitySeparation(state)
        assertTrue(state.identitySeparationAcknowledged)
        assertEquals(TawbahStep.RENEW_REPENTANCE_AND_WUDU, state.currentStep)

        state = TawbahFlowEngine.confirmRepentanceReminder(state, prayedTwoRakaat = true)
        assertTrue(state.prayedTwoRakaat)
        assertEquals(TawbahStep.IDENTIFY_SECURITY_GAP, state.currentStep)

        state = TawbahFlowEngine.selectSecurityGap(state, SecurityGapType.LATE_NIGHT_SOLITUDE)
        assertEquals(SecurityGapType.LATE_NIGHT_SOLITUDE, state.selectedGap)
        assertEquals(GapClosureAction.ENABLE_DARK_HOURS_LOCKDOWN, state.recommendedClosure)
        assertEquals(TawbahStep.GAP_CLOSURE_COMMITMENT, state.currentStep)
        assertFalse(state.isCompleted)

        state = TawbahFlowEngine.completeFlow(state)
        assertTrue(state.isCompleted)
    }

    @Test
    fun `every SecurityGapType maps to an actionable GapClosureAction`() {
        for (gap in SecurityGapType.entries) {
            val action = TawbahFlowEngine.recommendedClosureFor(gap)
            assertTrue(GapClosureAction.entries.contains(action))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `completeFlow rejects session when no security gap is selected`() {
        val state = TawbahFlowEngine.acknowledgeIdentitySeparation(TawbahFlowEngine.start())
        TawbahFlowEngine.completeFlow(state)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `confirmRepentanceReminder rejects skipping identity separation step`() {
        val state = TawbahFlowEngine.start()
        TawbahFlowEngine.confirmRepentanceReminder(state, prayedTwoRakaat = true)
    }

    @Test
    fun `goBack navigates backward across steps cleanly`() {
        var state = TawbahFlowEngine.start()
        state = TawbahFlowEngine.acknowledgeIdentitySeparation(state)
        state = TawbahFlowEngine.confirmRepentanceReminder(state, prayedTwoRakaat = true)
        state = TawbahFlowEngine.selectSecurityGap(state, SecurityGapType.VISUAL_FEED_EXPOSURE)
        assertEquals(TawbahStep.GAP_CLOSURE_COMMITMENT, state.currentStep)

        state = TawbahFlowEngine.goBack(state)
        assertEquals(TawbahStep.IDENTIFY_SECURITY_GAP, state.currentStep)

        state = TawbahFlowEngine.goBack(state)
        assertEquals(TawbahStep.RENEW_REPENTANCE_AND_WUDU, state.currentStep)

        state = TawbahFlowEngine.goBack(state)
        assertEquals(TawbahStep.SEPARATE_SIN_FROM_IDENTITY, state.currentStep)
    }
}
