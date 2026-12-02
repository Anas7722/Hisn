package org.hisn.core.engine.policy

import android.content.Context

/**
 * Snapshot of Phase 0 Fortress Spike policy enforcement state.
 */
data class FortressPolicyStatus(
    val isFortressFlavor: Boolean,
    val isDeviceOwnerActive: Boolean,
    val isSafeBootDisallowed: Boolean,
    val isProfileIsolationEnforced: Boolean,
    val sdkInt: Int,
)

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
}
