package org.hisn.core.engine.policy

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.UserManager
import org.hisn.core.engine.fortress.HisnDeviceAdminReceiver

/**
 * Fortress flavor implementation: enforces DISALLOW_SAFE_BOOT and Private Space / Profile isolation
 * across Android 8.0-15 (API 26-35) when active as Device Owner.
 */
object FortressPolicyControllerProvider {
    fun create(): FortressPolicyController = DeviceOwnerPolicyController()
}

internal class DeviceOwnerPolicyController : FortressPolicyController {

    override fun inspectStatus(context: Context): FortressPolicyStatus {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
        val isOwner = dpm?.isDeviceOwnerApp(appContext.packageName) == true
        val restrictions = userManager?.userRestrictions
        val sdkInt = Build.VERSION.SDK_INT

        val safeBootLocked =
            restrictions?.getBoolean(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT, false) == true

        val profileIsolationLocked = if (sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            restrictions?.getBoolean(
                FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE,
                false,
            ) == true
        } else {
            restrictions?.getBoolean(
                FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE,
                false,
            ) == true || restrictions?.getBoolean(
                FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_USER,
                false,
            ) == true
        }

        return FortressPolicyStatus(
            isFortressFlavor = true,
            isDeviceOwnerActive = isOwner,
            isSafeBootDisallowed = safeBootLocked,
            isProfileIsolationEnforced = profileIsolationLocked,
            sdkInt = sdkInt,
        )
    }

    override fun applyPhase0SpikePolicies(context: Context): PolicyApplyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return PolicyApplyResult.Failed("DevicePolicyManager unavailable")

        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return PolicyApplyResult.NotDeviceOwner
        }

        val admin = HisnDeviceAdminReceiver.componentName(appContext)
        val restrictions = FortressRestrictionPlanner.phase0RestrictionsForApi(Build.VERSION.SDK_INT)

        return try {
            for (restriction in restrictions) {
                dpm.addUserRestriction(admin, restriction)
            }
            PolicyApplyResult.Applied(restrictions)
        } catch (ex: SecurityException) {
            PolicyApplyResult.Failed(ex.message ?: "SecurityException")
        }
    }
}
