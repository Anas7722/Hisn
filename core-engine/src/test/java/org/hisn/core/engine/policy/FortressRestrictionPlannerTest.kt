package org.hisn.core.engine.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FortressRestrictionPlannerTest {

    @Test
    fun `API 26 to 34 plans Safe Boot lock and managed profile fallback without API 35 private profile`() {
        for (sdk in listOf(26, 29, 33, 34)) {
            val restrictions = FortressRestrictionPlanner.phase0RestrictionsForApi(sdk)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT in restrictions)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_USER in restrictions)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE in restrictions)
            assertFalse(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE in restrictions)
        }
    }

    @Test
    fun `API 35 plans Safe Boot lock and Android 15 Private Space restriction`() {
        val restrictions = FortressRestrictionPlanner.phase0RestrictionsForApi(35)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT in restrictions)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_USER in restrictions)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE in restrictions)
    }
}
