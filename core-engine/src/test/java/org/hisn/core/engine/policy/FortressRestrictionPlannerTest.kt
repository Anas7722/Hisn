package org.hisn.core.engine.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FortressRestrictionPlannerTest {

    @Test
    fun `API 26 to 34 plans Safe Boot, add user, and managed profile without API 35 private profile`() {
        for (sdk in listOf(26, 29, 33, 34)) {
            val restrictions = FortressRestrictionPlanner.phase0RestrictionsForApi(sdk)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT in restrictions)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_USER in restrictions)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE in restrictions)
            assertFalse(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE in restrictions)
        }
    }

    @Test
    fun `API 35 plans Safe Boot, add user, managed profile, and Android 15 Private Space restrictions`() {
        val restrictions = FortressRestrictionPlanner.phase0RestrictionsForApi(35)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT in restrictions)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_USER in restrictions)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE in restrictions)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE in restrictions)
    }

    @Test
    fun `Phase 1 Fortress planner includes anti-bypass restrictions across API 26 to 35`() {
        for (sdk in listOf(26, 29, 33, 35)) {
            val full = FortressRestrictionPlanner.phase1FortressRestrictionsForApi(sdk, includeDebuggingRestriction = true)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT in full)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_CONFIG_DATE_TIME in full)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_DEBUGGING_FEATURES in full)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_INSTALL_UNKNOWN_SOURCES in full)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_CONFIG_VPN in full)
            assertTrue((FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE in full) == (sdk >= 35))

            val withoutAdbLock = FortressRestrictionPlanner.phase1FortressRestrictionsForApi(
                sdkInt = sdk,
                includeDebuggingRestriction = false,
            )
            assertFalse(FortressRestrictionPlanner.RESTRICTION_DISALLOW_DEBUGGING_FEATURES in withoutAdbLock)
            assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_CONFIG_DATE_TIME in withoutAdbLock)
        }
    }
}
