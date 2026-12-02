package org.hisn.core.engine.policy

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class StandardPolicyControllerTest {

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `standard flavor strictly isolates Device Owner policies`() {
        val context = RuntimeEnvironment.getApplication()
        val controller = FortressPolicyControllerProvider.create()

        assertEquals(
            PolicyApplyResult.NotSupportedInStandardFlavor,
            controller.applyPhase0SpikePolicies(context),
        )
        assertEquals(
            PolicyApplyResult.NotSupportedInStandardFlavor,
            controller.applyPhase1FortressPolicies(context),
        )
        assertEquals(
            PolicyApplyResult.NotSupportedInStandardFlavor,
            controller.setSystemGrayscale(context, true),
        )
        val status = controller.inspectStatus(context)
        assertFalse(status.isFortressFlavor)
        assertFalse(status.isDeviceOwnerActive)
        assertFalse(status.isSafeBootDisallowed)
        assertFalse(status.isProfileIsolationEnforced)
        assertFalse(status.isFullPhase1Hardened)
    }
}
