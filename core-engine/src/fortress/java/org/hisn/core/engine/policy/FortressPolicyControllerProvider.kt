package org.hisn.core.engine.policy

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import org.hisn.core.engine.fortress.HisnDeviceAdminReceiver

/**
 * Fortress flavor implementation: enforces full Device Owner anti-bypass policies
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

        val requiredProfileRestrictions =
            FortressRestrictionPlanner.profileIsolationRestrictionsForApi(sdkInt)
        val profileIsolationLocked = requiredProfileRestrictions.all { key ->
            restrictions?.getBoolean(key, false) == true
        }

        val dateTimeLocked =
            restrictions?.getBoolean(FortressRestrictionPlanner.RESTRICTION_DISALLOW_CONFIG_DATE_TIME, false) == true
        val debuggingLocked =
            restrictions?.getBoolean(FortressRestrictionPlanner.RESTRICTION_DISALLOW_DEBUGGING_FEATURES, false) == true
        val unknownSourcesLocked =
            restrictions?.getBoolean(FortressRestrictionPlanner.RESTRICTION_DISALLOW_INSTALL_UNKNOWN_SOURCES, false) == true
        val vpnConfigLocked =
            restrictions?.getBoolean(FortressRestrictionPlanner.RESTRICTION_DISALLOW_CONFIG_VPN, false) == true

        val admin = HisnDeviceAdminReceiver.componentName(appContext)
        val uninstallBlocked = if (isOwner && dpm != null) {
            runCatching { dpm.isUninstallBlocked(admin, appContext.packageName) }.getOrDefault(false)
        } else {
            false
        }

        val alwaysOnPkg = if (isOwner && dpm != null) {
            runCatching { dpm.getAlwaysOnVpnPackage(admin) }.getOrNull()
        } else {
            null
        }
        val alwaysOnEnforced = alwaysOnPkg == appContext.packageName

        val vpnLockdownEnforced = if (isOwner && dpm != null && alwaysOnEnforced) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { dpm.isAlwaysOnVpnLockdownEnabled(admin) }.getOrDefault(false)
            } else {
                // API 26-28 fallback: Always-On VPN + DISALLOW_CONFIG_VPN prevents disabling VPN.
                vpnConfigLocked
            }
        } else {
            false
        }

        val daltonizerEnabled = runCatching {
            Settings.Secure.getInt(appContext.contentResolver, SETTING_DALTONIZER_ENABLED, 0) == 1 &&
                Settings.Secure.getInt(appContext.contentResolver, SETTING_DALTONIZER_MODE, -1) == DALTONIZER_MONOCHROMACY
        }.getOrDefault(false)

        return FortressPolicyStatus(
            isFortressFlavor = true,
            isDeviceOwnerActive = isOwner,
            isSafeBootDisallowed = safeBootLocked,
            isProfileIsolationEnforced = profileIsolationLocked,
            sdkInt = sdkInt,
            isUninstallBlocked = uninstallBlocked,
            isAlwaysOnVpnEnforced = alwaysOnEnforced,
            isVpnLockdownEnforced = vpnLockdownEnforced,
            isDateTimeConfigDisallowed = dateTimeLocked,
            isDebuggingDisallowed = debuggingLocked,
            isUnknownSourcesDisallowed = unknownSourcesLocked,
            isVpnConfigDisallowed = vpnConfigLocked,
            isSystemGrayscaleEnabled = daltonizerEnabled,
        )
    }

    override fun applyPhase0SpikePolicies(context: Context): PolicyApplyResult {
        val restrictions = FortressRestrictionPlanner.phase0RestrictionsForApi(Build.VERSION.SDK_INT)
        return applyRestrictionsOnly(context, restrictions)
    }

    override fun applyPhase1FortressPolicies(
        context: Context,
        lockDebugging: Boolean,
        enforceAlwaysOnVpn: Boolean,
    ): PolicyApplyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return PolicyApplyResult.Failed("DevicePolicyManager unavailable")

        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return PolicyApplyResult.NotDeviceOwner
        }

        val admin = HisnDeviceAdminReceiver.componentName(appContext)
        val restrictions = FortressRestrictionPlanner.phase1FortressRestrictionsForApi(
            sdkInt = Build.VERSION.SDK_INT,
            includeDebuggingRestriction = lockDebugging,
        )

        val applied = linkedSetOf<String>()
        val failed = linkedMapOf<String, String>()

        for (restriction in restrictions) {
            try {
                dpm.addUserRestriction(admin, restriction)
                applied += restriction
            } catch (ex: SecurityException) {
                failed[restriction] = ex.message ?: "SecurityException"
            } catch (ex: IllegalArgumentException) {
                failed[restriction] = ex.message ?: "IllegalArgumentException"
            }
        }

        try {
            dpm.setUninstallBlocked(admin, appContext.packageName, true)
            applied += FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED
        } catch (ex: SecurityException) {
            failed[FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED] = ex.message ?: "SecurityException"
        }

        if (enforceAlwaysOnVpn) {
            try {
                dpm.setAlwaysOnVpnPackage(admin, appContext.packageName, true)
                applied += FortressRestrictionPlanner.POLICY_ALWAYS_ON_VPN_LOCKDOWN
            } catch (ex: PackageManager.NameNotFoundException) {
                failed[FortressRestrictionPlanner.POLICY_ALWAYS_ON_VPN_LOCKDOWN] =
                    ex.message ?: "NameNotFoundException"
            } catch (ex: UnsupportedOperationException) {
                failed[FortressRestrictionPlanner.POLICY_ALWAYS_ON_VPN_LOCKDOWN] =
                    ex.message ?: "UnsupportedOperationException"
            } catch (ex: SecurityException) {
                failed[FortressRestrictionPlanner.POLICY_ALWAYS_ON_VPN_LOCKDOWN] =
                    ex.message ?: "SecurityException"
            }
        }

        return buildResult(applied, failed)
    }

    override fun setSystemGrayscale(context: Context, enabled: Boolean): PolicyApplyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return PolicyApplyResult.Failed("DevicePolicyManager unavailable")

        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return PolicyApplyResult.NotDeviceOwner
        }

        val admin = HisnDeviceAdminReceiver.componentName(appContext)
        // Prefer direct Settings.Secure write when WRITE_SECURE_SETTINGS is granted (e.g. via hisn-provisioner),
        // with DevicePolicyManager.setSecureSetting as fallback on ROMs that whitelist Daltonizer in DPM.
        val directResult = runCatching {
            val resolver = appContext.contentResolver
            Settings.Secure.putInt(resolver, SETTING_DALTONIZER_ENABLED, if (enabled) 1 else 0)
            if (enabled) {
                Settings.Secure.putInt(resolver, SETTING_DALTONIZER_MODE, DALTONIZER_MONOCHROMACY)
            }
        }
        if (directResult.isSuccess) {
            return PolicyApplyResult.Applied(setOf(FortressRestrictionPlanner.POLICY_SYSTEM_GRAYSCALE))
        }

        return try {
            dpm.setSecureSetting(
                admin,
                SETTING_DALTONIZER_ENABLED,
                if (enabled) "1" else "0",
            )
            if (enabled) {
                dpm.setSecureSetting(
                    admin,
                    SETTING_DALTONIZER_MODE,
                    DALTONIZER_MONOCHROMACY.toString(),
                )
            }
            PolicyApplyResult.Applied(setOf(FortressRestrictionPlanner.POLICY_SYSTEM_GRAYSCALE))
        } catch (ex: SecurityException) {
            PolicyApplyResult.Failed(ex.message ?: "SecurityException")
        }
    }

    private fun applyRestrictionsOnly(
        context: Context,
        restrictions: Set<String>,
    ): PolicyApplyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return PolicyApplyResult.Failed("DevicePolicyManager unavailable")

        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return PolicyApplyResult.NotDeviceOwner
        }

        val admin = HisnDeviceAdminReceiver.componentName(appContext)
        val applied = linkedSetOf<String>()
        val failed = linkedMapOf<String, String>()

        for (restriction in restrictions) {
            try {
                dpm.addUserRestriction(admin, restriction)
                applied += restriction
            } catch (ex: SecurityException) {
                failed[restriction] = ex.message ?: "SecurityException"
            } catch (ex: IllegalArgumentException) {
                failed[restriction] = ex.message ?: "IllegalArgumentException"
            }
        }

        return buildResult(applied, failed)
    }

    private fun buildResult(
        applied: Set<String>,
        failed: Map<String, String>,
    ): PolicyApplyResult = when {
        failed.isEmpty() -> PolicyApplyResult.Applied(applied)
        applied.isNotEmpty() -> PolicyApplyResult.PartialFailure(
            appliedRestrictions = applied,
            failedRestrictions = failed,
        )
        else -> PolicyApplyResult.Failed(
            failed.entries.joinToString("; ") { (k, v) -> "$k: $v" },
        )
    }

    private companion object {
        const val SETTING_DALTONIZER_ENABLED = "accessibility_display_daltonizer_enabled"
        const val SETTING_DALTONIZER_MODE = "accessibility_display_daltonizer"
        const val DALTONIZER_MONOCHROMACY = 0
    }
}
