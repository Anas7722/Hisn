package org.hisn.core.engine.policy

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentResolver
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

internal interface DevicePolicyOps {
    fun isDeviceOwnerApp(dpm: DevicePolicyManager, packageName: String): Boolean =
        dpm.isDeviceOwnerApp(packageName)

    fun addUserRestriction(dpm: DevicePolicyManager, admin: ComponentName, key: String) {
        dpm.addUserRestriction(admin, key)
    }

    fun setUninstallBlocked(dpm: DevicePolicyManager, admin: ComponentName, packageName: String, blocked: Boolean) {
        dpm.setUninstallBlocked(admin, packageName, blocked)
    }

    fun setAlwaysOnVpnPackage(dpm: DevicePolicyManager, admin: ComponentName, packageName: String, lockdown: Boolean) {
        dpm.setAlwaysOnVpnPackage(admin, packageName, lockdown)
    }

    fun putSecureInt(resolver: ContentResolver, name: String, value: Int): Boolean =
        Settings.Secure.putInt(resolver, name, value)

    fun setSecureSetting(dpm: DevicePolicyManager, admin: ComponentName, setting: String, value: String) {
        dpm.setSecureSetting(admin, setting, value)
    }
}

internal object AndroidDevicePolicyOps : DevicePolicyOps

internal class DeviceOwnerPolicyController(
    private val ops: DevicePolicyOps = AndroidDevicePolicyOps,
) : FortressPolicyController {

    override fun inspectStatus(context: Context): FortressPolicyStatus {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
        val isOwner = dpm != null && ops.isDeviceOwnerApp(dpm, appContext.packageName)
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
        val uninstallBlocked = if (dpm != null && ops.isDeviceOwnerApp(dpm, appContext.packageName)) {
            runCatching { dpm.isUninstallBlocked(admin, appContext.packageName) }.getOrDefault(false)
        } else {
            false
        }

        val alwaysOnPkg = if (dpm != null && ops.isDeviceOwnerApp(dpm, appContext.packageName)) {
            runCatching { dpm.getAlwaysOnVpnPackage(admin) }.getOrNull()
        } else {
            null
        }
        val alwaysOnEnforced = alwaysOnPkg == appContext.packageName

        val vpnLockdownEnforced = if (dpm != null && ops.isDeviceOwnerApp(dpm, appContext.packageName) && alwaysOnEnforced) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { dpm.isAlwaysOnVpnLockdownEnabled(admin) }.getOrDefault(false)
            } else {
                // API 26-28 fallback: Always-On VPN + DISALLOW_CONFIG_VPN prevents disabling VPN.
                vpnConfigLocked
            }
        } else {
            false
        }

        val daltonizerEnabled = DaltonizerSettings.isMonochromeActive(appContext)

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
        return withDeviceOwner(context) { appContext, dpm ->
            val admin = HisnDeviceAdminReceiver.componentName(appContext)
            val applied = linkedSetOf<String>()
            val failed = linkedMapOf<String, String>()
            applyRestrictions(dpm, admin, restrictions, applied, failed)
            buildResult(applied, failed)
        }
    }

    override fun applyPhase1FortressPolicies(
        context: Context,
        lockDebugging: Boolean,
        enforceAlwaysOnVpn: Boolean,
    ): PolicyApplyResult = withDeviceOwner(context) { appContext, dpm ->
        val admin = HisnDeviceAdminReceiver.componentName(appContext)
        val restrictions = FortressRestrictionPlanner.phase1FortressRestrictionsForApi(
            sdkInt = Build.VERSION.SDK_INT,
            includeDebuggingRestriction = lockDebugging,
        )

        val applied = linkedSetOf<String>()
        val failed = linkedMapOf<String, String>()
        applyRestrictions(dpm, admin, restrictions, applied, failed)

        try {
            ops.setUninstallBlocked(dpm, admin, appContext.packageName, true)
            applied += FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED
        } catch (ex: SecurityException) {
            failed[FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED] = ex.message ?: "SecurityException"
        } catch (ex: UnsupportedOperationException) {
            failed[FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED] = ex.message ?: "UnsupportedOperationException"
        } catch (ex: IllegalStateException) {
            failed[FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED] = ex.message ?: "IllegalStateException"
        }

        if (enforceAlwaysOnVpn) {
            try {
                ops.setAlwaysOnVpnPackage(dpm, admin, appContext.packageName, true)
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
            } catch (ex: IllegalStateException) {
                failed[FortressRestrictionPlanner.POLICY_ALWAYS_ON_VPN_LOCKDOWN] =
                    ex.message ?: "IllegalStateException"
            }
        }

        buildResult(applied, failed)
    }

    override fun setSystemGrayscale(context: Context, enabled: Boolean): PolicyApplyResult =
        withDeviceOwner(context) { appContext, dpm ->
            val resolver = appContext.contentResolver
            val prevEnabled = runCatching {
                Settings.Secure.getInt(resolver, DaltonizerSettings.SETTING_DALTONIZER_ENABLED, 0)
            }.getOrDefault(0)
            val prevMode = runCatching {
                Settings.Secure.getInt(resolver, DaltonizerSettings.SETTING_DALTONIZER_MODE, -1)
            }.getOrDefault(-1)

            // 1. Preferred path: direct Settings.Secure write (requires WRITE_SECURE_SETTINGS granted via hisn-provisioner).
            val directOutcome = runCatching {
                if (enabled) {
                    val modeOk = ops.putSecureInt(
                        resolver,
                        DaltonizerSettings.SETTING_DALTONIZER_MODE,
                        DaltonizerSettings.DALTONIZER_MONOCHROMACY,
                    )
                    if (!modeOk) {
                        throw IllegalStateException("Settings.Secure.putInt returned false for daltonizer mode")
                    }
                    val enabledOk = ops.putSecureInt(
                        resolver,
                        DaltonizerSettings.SETTING_DALTONIZER_ENABLED,
                        1,
                    )
                    if (!enabledOk) {
                        // Rollback mode to avoid leaving partial state.
                        if (prevMode >= 0) {
                            runCatching {
                                ops.putSecureInt(resolver, DaltonizerSettings.SETTING_DALTONIZER_MODE, prevMode)
                            }
                        }
                        throw IllegalStateException("Settings.Secure.putInt returned false for daltonizer enabled")
                    }
                } else {
                    val disabledOk = ops.putSecureInt(
                        resolver,
                        DaltonizerSettings.SETTING_DALTONIZER_ENABLED,
                        0,
                    )
                    if (!disabledOk) {
                        throw IllegalStateException("Settings.Secure.putInt returned false when disabling daltonizer")
                    }
                }
            }

            if (directOutcome.isSuccess) {
                val activeNow = DaltonizerSettings.isMonochromeActive(appContext)
                if (activeNow == enabled) {
                    return@withDeviceOwner PolicyApplyResult.Applied(
                        setOf(FortressRestrictionPlanner.POLICY_SYSTEM_GRAYSCALE),
                    )
                }
                // Rollback if Settings.Secure silently ignored the write.
                runCatching {
                    ops.putSecureInt(resolver, DaltonizerSettings.SETTING_DALTONIZER_ENABLED, prevEnabled)
                    if (prevMode >= 0) {
                        ops.putSecureInt(resolver, DaltonizerSettings.SETTING_DALTONIZER_MODE, prevMode)
                    }
                }
            }

            // 2. Fallback for OEM ROMs that whitelist Daltonizer in DevicePolicyManager.setSecureSetting.
            // Note: Standard AOSP throws SecurityException here unless WRITE_SECURE_SETTINGS is granted.
            val admin = HisnDeviceAdminReceiver.componentName(appContext)
            try {
                if (enabled) {
                    ops.setSecureSetting(
                        dpm,
                        admin,
                        DaltonizerSettings.SETTING_DALTONIZER_MODE,
                        DaltonizerSettings.DALTONIZER_MONOCHROMACY.toString(),
                    )
                    try {
                        ops.setSecureSetting(
                            dpm,
                            admin,
                            DaltonizerSettings.SETTING_DALTONIZER_ENABLED,
                            "1",
                        )
                    } catch (inner: RuntimeException) {
                        if (prevMode >= 0) {
                            runCatching {
                                ops.setSecureSetting(
                                    dpm,
                                    admin,
                                    DaltonizerSettings.SETTING_DALTONIZER_MODE,
                                    prevMode.toString(),
                                )
                            }
                        }
                        throw inner
                    }
                } else {
                    ops.setSecureSetting(
                        dpm,
                        admin,
                        DaltonizerSettings.SETTING_DALTONIZER_ENABLED,
                        "0",
                    )
                }
                if (DaltonizerSettings.isMonochromeActive(appContext) == enabled) {
                    PolicyApplyResult.Applied(setOf(FortressRestrictionPlanner.POLICY_SYSTEM_GRAYSCALE))
                } else {
                    runCatching {
                        ops.setSecureSetting(
                            dpm,
                            admin,
                            DaltonizerSettings.SETTING_DALTONIZER_ENABLED,
                            prevEnabled.toString(),
                        )
                        if (prevMode >= 0) {
                            ops.setSecureSetting(
                                dpm,
                                admin,
                                DaltonizerSettings.SETTING_DALTONIZER_MODE,
                                prevMode.toString(),
                            )
                        }
                    }
                    PolicyApplyResult.Failed(
                        "Daltonizer setting was not applied by DevicePolicyManager.setSecureSetting",
                    )
                }
            } catch (ex: SecurityException) {
                PolicyApplyResult.Failed(
                    "WRITE_SECURE_SETTINGS required (grant via hisn-provisioner): ${ex.message ?: "SecurityException"}",
                )
            } catch (ex: UnsupportedOperationException) {
                PolicyApplyResult.Failed(ex.message ?: "UnsupportedOperationException")
            } catch (ex: IllegalArgumentException) {
                PolicyApplyResult.Failed(ex.message ?: "IllegalArgumentException")
            } catch (ex: IllegalStateException) {
                PolicyApplyResult.Failed(ex.message ?: "IllegalStateException")
            }
        }

    override fun setPackagesSuspended(
        context: Context,
        packageNames: Collection<String>,
        suspended: Boolean,
    ): PolicyApplyResult = withDeviceOwner(context) { appContext, dpm ->
        val filtered = packageNames.filter { it.isNotBlank() && it != appContext.packageName }.distinct()
        if (filtered.isEmpty()) {
            return@withDeviceOwner PolicyApplyResult.Applied(emptySet())
        }
        val admin = HisnDeviceAdminReceiver.componentName(appContext)
        try {
            val notSuspended = dpm.setPackagesSuspended(admin, filtered.toTypedArray(), suspended)
                ?.toSet()
                .orEmpty()
            val applied = filtered.filterNot { it in notSuspended }.toSet()
            val failed = notSuspended.associateWith { "Package could not be suspended/unsuspended by DPM" }
            buildResult(applied, failed)
        } catch (ex: SecurityException) {
            PolicyApplyResult.Failed(ex.message ?: "SecurityException")
        } catch (ex: IllegalArgumentException) {
            PolicyApplyResult.Failed(ex.message ?: "IllegalArgumentException")
        } catch (ex: UnsupportedOperationException) {
            PolicyApplyResult.Failed(ex.message ?: "UnsupportedOperationException")
        } catch (ex: IllegalStateException) {
            PolicyApplyResult.Failed(ex.message ?: "IllegalStateException")
        }
    }

    private inline fun withDeviceOwner(
        context: Context,
        block: (appContext: Context, dpm: DevicePolicyManager) -> PolicyApplyResult,
    ): PolicyApplyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return PolicyApplyResult.Failed("DevicePolicyManager unavailable")
        if (!ops.isDeviceOwnerApp(dpm, appContext.packageName)) {
            return PolicyApplyResult.NotDeviceOwner
        }
        return block(appContext, dpm)
    }

    private fun applyRestrictions(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        restrictions: Set<String>,
        applied: MutableSet<String>,
        failed: MutableMap<String, String>,
    ) {
        for (restriction in restrictions) {
            try {
                ops.addUserRestriction(dpm, admin, restriction)
                applied += restriction
            } catch (ex: SecurityException) {
                failed[restriction] = ex.message ?: "SecurityException"
            } catch (ex: IllegalArgumentException) {
                failed[restriction] = ex.message ?: "IllegalArgumentException"
            } catch (ex: UnsupportedOperationException) {
                failed[restriction] = ex.message ?: "UnsupportedOperationException"
            } catch (ex: IllegalStateException) {
                failed[restriction] = ex.message ?: "IllegalStateException"
            }
        }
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
}
