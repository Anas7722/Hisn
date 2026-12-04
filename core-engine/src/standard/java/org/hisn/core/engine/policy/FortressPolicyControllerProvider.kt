package org.hisn.core.engine.policy

import android.content.Context
import android.os.Build

/**
 * Standard flavor implementation: strictly no DevicePolicyManager or Device Owner APIs.
 */
object FortressPolicyControllerProvider {
    fun create(): FortressPolicyController = StandardPolicyController()
}

internal class StandardPolicyController : FortressPolicyController {
    override fun inspectStatus(context: Context): FortressPolicyStatus = FortressPolicyStatus(
        isFortressFlavor = false,
        isDeviceOwnerActive = false,
        isSafeBootDisallowed = false,
        isProfileIsolationEnforced = false,
        sdkInt = Build.VERSION.SDK_INT,
    )

    override fun applyPhase0SpikePolicies(context: Context): PolicyApplyResult =
        PolicyApplyResult.NotSupportedInStandardFlavor

    override fun applyPhase1FortressPolicies(
        context: Context,
        lockDebugging: Boolean,
        enforceAlwaysOnVpn: Boolean,
    ): PolicyApplyResult = PolicyApplyResult.NotSupportedInStandardFlavor

    override fun setSystemGrayscale(context: Context, enabled: Boolean): PolicyApplyResult =
        PolicyApplyResult.NotSupportedInStandardFlavor

    override fun setPackagesSuspended(
        context: Context,
        packageNames: Collection<String>,
        suspended: Boolean,
    ): PolicyApplyResult = PolicyApplyResult.NotSupportedInStandardFlavor
}
