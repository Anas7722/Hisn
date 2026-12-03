package org.hisn.core.engine.policy

import android.content.Context

/**
 * Snapshot of Fortress Mode policy enforcement state across Android 8.0-15 (API 26-35).
 */
data class FortressPolicyStatus(
    val isFortressFlavor: Boolean,
    val isDeviceOwnerActive: Boolean,
    val isSafeBootDisallowed: Boolean,
    val isProfileIsolationEnforced: Boolean,
    val sdkInt: Int,
    val isUninstallBlocked: Boolean = false,
    val isAlwaysOnVpnEnforced: Boolean = false,
    val isVpnLockdownEnforced: Boolean = false,
    val isDateTimeConfigDisallowed: Boolean = false,
    val isDebuggingDisallowed: Boolean = false,
    val isUnknownSourcesDisallowed: Boolean = false,
    val isVpnConfigDisallowed: Boolean = false,
    val isSystemGrayscaleEnabled: Boolean = false,
) {
    val isFullPhase1Hardened: Boolean
        get() = isFortressFlavor &&
            isDeviceOwnerActive &&
            isSafeBootDisallowed &&
            isProfileIsolationEnforced &&
            isUninstallBlocked &&
            isAlwaysOnVpnEnforced &&
            isVpnLockdownEnforced &&
            isDateTimeConfigDisallowed &&
            isDebuggingDisallowed &&
            isUnknownSourcesDisallowed &&
            isVpnConfigDisallowed
}

/**
 * Single source of truth for Android system Daltonizer (monochrome grayscale) Secure Settings keys.
 */
object DaltonizerSettings {
    const val SETTING_DALTONIZER_ENABLED: String = "accessibility_display_daltonizer_enabled"
    const val SETTING_DALTONIZER_MODE: String = "accessibility_display_daltonizer"
    const val DALTONIZER_MONOCHROMACY: Int = 0

    fun isMonochromeActive(context: Context): Boolean = runCatching {
        val resolver = context.applicationContext.contentResolver
        android.provider.Settings.Secure.getInt(resolver, SETTING_DALTONIZER_ENABLED, 0) == 1 &&
            android.provider.Settings.Secure.getInt(resolver, SETTING_DALTONIZER_MODE, -1) == DALTONIZER_MONOCHROMACY
    }.getOrDefault(false)
}

sealed interface PolicyApplyResult {
    data class Applied(val appliedRestrictions: Set<String>) : PolicyApplyResult
    data class PartialFailure(
        val appliedRestrictions: Set<String>,
        val failedRestrictions: Map<String, String>,
    ) : PolicyApplyResult
    data object NotDeviceOwner : PolicyApplyResult
    data object NotSupportedInStandardFlavor : PolicyApplyResult
    data class Failed(val reason: String) : PolicyApplyResult
}

/**
 * Pure API-version-aware restriction planner for Android 8.0-15 (API 26-35).
 */
object FortressRestrictionPlanner {
    const val RESTRICTION_DISALLOW_SAFE_BOOT: String = "no_safe_boot"
    const val RESTRICTION_DISALLOW_ADD_USER: String = "no_add_user"
    const val RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE: String = "no_add_managed_profile"
    const val RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE: String = "no_add_private_profile"
    const val RESTRICTION_DISALLOW_CONFIG_DATE_TIME: String = "no_config_date_time"
    const val RESTRICTION_DISALLOW_DEBUGGING_FEATURES: String = "no_debugging_features"
    const val RESTRICTION_DISALLOW_INSTALL_UNKNOWN_SOURCES: String = "no_install_unknown_sources"
    const val RESTRICTION_DISALLOW_CONFIG_VPN: String = "no_config_vpn"

    const val POLICY_UNINSTALL_BLOCKED: String = "uninstall_blocked"
    const val POLICY_ALWAYS_ON_VPN_LOCKDOWN: String = "always_on_vpn_lockdown"
    const val POLICY_SYSTEM_GRAYSCALE: String = "system_grayscale"

    const val ANDROID_15_API: Int = 35

    fun phase0RestrictionsForApi(sdkInt: Int): Set<String> {
        val restrictions = linkedSetOf(
            RESTRICTION_DISALLOW_SAFE_BOOT,
            RESTRICTION_DISALLOW_ADD_USER,
            RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE,
        )
        if (sdkInt >= ANDROID_15_API) {
            restrictions += RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE
        }
        return restrictions
    }

    fun phase1FortressRestrictionsForApi(
        sdkInt: Int,
        includeDebuggingRestriction: Boolean = true,
    ): Set<String> {
        val restrictions = linkedSetOf<String>()
        restrictions += phase0RestrictionsForApi(sdkInt)
        restrictions += RESTRICTION_DISALLOW_CONFIG_DATE_TIME
        restrictions += RESTRICTION_DISALLOW_INSTALL_UNKNOWN_SOURCES
        restrictions += RESTRICTION_DISALLOW_CONFIG_VPN
        if (includeDebuggingRestriction) {
            restrictions += RESTRICTION_DISALLOW_DEBUGGING_FEATURES
        }
        return restrictions
    }

    fun profileIsolationRestrictionsForApi(sdkInt: Int): Set<String> {
        val restrictions = linkedSetOf(
            RESTRICTION_DISALLOW_ADD_USER,
            RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE,
        )
        if (sdkInt >= ANDROID_15_API) {
            restrictions += RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE
        }
        return restrictions
    }
}

interface FortressPolicyController {
    fun inspectStatus(context: Context): FortressPolicyStatus
    fun applyPhase0SpikePolicies(context: Context): PolicyApplyResult
    fun applyPhase1FortressPolicies(
        context: Context,
        lockDebugging: Boolean = true,
        enforceAlwaysOnVpn: Boolean = true,
    ): PolicyApplyResult

    fun setSystemGrayscale(context: Context, enabled: Boolean): PolicyApplyResult

    /**
     * Suspends or unsuspends non-essential app packages during Scheduled Dark-Hours Lockdown (FR-05).
     * Supported only in Fortress Mode when active as Device Owner (API 26-35).
     */
    fun setPackagesSuspended(
        context: Context,
        packageNames: Collection<String>,
        suspended: Boolean,
    ): PolicyApplyResult
}
