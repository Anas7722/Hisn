package org.hisn.core.engine.policy

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import org.hisn.core.engine.AndroidMonotonicClockProvider
import org.hisn.core.engine.fortress.HisnDeviceAdminReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class DeviceOwnerPolicyControllerTest {

    @Test
    @Config(sdk = [Build.VERSION_CODES.O])
    fun `returns NotDeviceOwner on API 26 when app is not device owner`() {
        val context = RuntimeEnvironment.getApplication()
        val controller = FortressPolicyControllerProvider.create()

        assertEquals(PolicyApplyResult.NotDeviceOwner, controller.applyPhase0SpikePolicies(context))
        assertEquals(PolicyApplyResult.NotDeviceOwner, controller.applyPhase1FortressPolicies(context))
        assertEquals(PolicyApplyResult.NotDeviceOwner, controller.setSystemGrayscale(context, true))

        val status = controller.inspectStatus(context)
        assertTrue(status.isFortressFlavor)
        assertFalse(status.isDeviceOwnerActive)
        assertFalse(status.isSafeBootDisallowed)
        assertFalse(status.isProfileIsolationEnforced)
        assertFalse(status.isFullPhase1Hardened)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `profile isolation requires ALL restrictions (AND, not OR) on API 29`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        val admin = HisnDeviceAdminReceiver.componentName(context)

        shadowOf(dpm).setDeviceOwner(admin)
        shadowOf(userManager).setUserRestriction(
            android.os.Process.myUserHandle(),
            FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_USER,
            true,
        )

        val controller = FortressPolicyControllerProvider.create()
        val partialStatus = controller.inspectStatus(context)
        assertTrue(partialStatus.isDeviceOwnerActive)
        assertFalse(
            "Managed profile restriction is still missing so isolation must be false",
            partialStatus.isProfileIsolationEnforced,
        )

        shadowOf(userManager).setUserRestriction(
            android.os.Process.myUserHandle(),
            FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_MANAGED_PROFILE,
            true,
        )
        assertTrue(controller.inspectStatus(context).isProfileIsolationEnforced)
    }

    @Test
    @Config(sdk = [35])
    fun `applies all Phase 1 Fortress restrictions and uninstall block on API 35`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = HisnDeviceAdminReceiver.componentName(context)
        shadowOf(dpm).setDeviceOwner(admin)

        val controller = FortressPolicyControllerProvider.create()
        val result = controller.applyPhase1FortressPolicies(
            context = context,
            lockDebugging = true,
            enforceAlwaysOnVpn = false,
        )

        assertTrue(result is PolicyApplyResult.Applied)
        val applied = (result as PolicyApplyResult.Applied).appliedRestrictions
        assertTrue(applied.containsAll(FortressRestrictionPlanner.phase1FortressRestrictionsForApi(35)))
        assertTrue(FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED in applied)
        assertTrue(dpm.isUninstallBlocked(admin, context.packageName))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O])
    fun `API 26 applies Phase 1 Fortress policies without API 35 private profile`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = HisnDeviceAdminReceiver.componentName(context)
        shadowOf(dpm).setDeviceOwner(admin)

        val controller = FortressPolicyControllerProvider.create()
        val result = controller.applyPhase1FortressPolicies(
            context = context,
            lockDebugging = true,
            enforceAlwaysOnVpn = false,
        )

        assertTrue(result is PolicyApplyResult.Applied)
        val applied = (result as PolicyApplyResult.Applied).appliedRestrictions
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT in applied)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_CONFIG_DATE_TIME in applied)
        assertTrue(FortressRestrictionPlanner.RESTRICTION_DISALLOW_CONFIG_VPN in applied)
        assertTrue(FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED in applied)
        assertFalse(FortressRestrictionPlanner.RESTRICTION_DISALLOW_ADD_PRIVATE_PROFILE in applied)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `setSystemGrayscale toggles Daltonizer monochromacy when Device Owner`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = HisnDeviceAdminReceiver.componentName(context)
        shadowOf(dpm).setDeviceOwner(admin)

        val controller = FortressPolicyControllerProvider.create()
        val enableResult = controller.setSystemGrayscale(context, true)
        assertTrue(enableResult is PolicyApplyResult.Applied)
        assertEquals(
            1,
            Settings.Secure.getInt(context.contentResolver, "accessibility_display_daltonizer_enabled", 0),
        )
        assertEquals(
            0,
            Settings.Secure.getInt(context.contentResolver, "accessibility_display_daltonizer", -1),
        )
        assertTrue(controller.inspectStatus(context).isSystemGrayscaleEnabled)

        val disableResult = controller.setSystemGrayscale(context, false)
        assertTrue(disableResult is PolicyApplyResult.Applied)
        assertFalse(controller.inspectStatus(context).isSystemGrayscaleEnabled)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `AndroidMonotonicClockProvider reads monotonic elapsed time and boot count`() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(
            context.contentResolver,
            Settings.Global.BOOT_COUNT,
            7,
        )
        val snapshot = AndroidMonotonicClockProvider(context).currentSnapshot()
        assertEquals(7, snapshot.bootCount)
        assertTrue(snapshot.bootCountAvailable)
        assertTrue(snapshot.elapsedRealtimeMs >= 0L)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `isFullPhase1Hardened requires Always-On VPN, Lockdown, and Debugging restriction`() {
        val complete = FortressPolicyStatus(
            isFortressFlavor = true,
            isDeviceOwnerActive = true,
            isSafeBootDisallowed = true,
            isProfileIsolationEnforced = true,
            sdkInt = Build.VERSION.SDK_INT,
            isUninstallBlocked = true,
            isAlwaysOnVpnEnforced = true,
            isVpnLockdownEnforced = true,
            isDateTimeConfigDisallowed = true,
            isDebuggingDisallowed = true,
            isUnknownSourcesDisallowed = true,
            isVpnConfigDisallowed = true,
        )
        assertTrue(complete.isFullPhase1Hardened)
        assertFalse(complete.copy(isAlwaysOnVpnEnforced = false).isFullPhase1Hardened)
        assertFalse(complete.copy(isVpnLockdownEnforced = false).isFullPhase1Hardened)
        assertFalse(complete.copy(isDebuggingDisallowed = false).isFullPhase1Hardened)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `applyPhase1FortressPolicies enforces Always-On VPN lockdown or surfaces exact failure`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = HisnDeviceAdminReceiver.componentName(context)
        shadowOf(dpm).setDeviceOwner(admin)

        val recordedRestrictions = mutableSetOf<String>()
        var alwaysOnArgs: Pair<String, Boolean>? = null
        val trackingOps = object : DevicePolicyOps {
            override fun addUserRestriction(dpm: DevicePolicyManager, admin: ComponentName, key: String) {
                recordedRestrictions += key
                dpm.addUserRestriction(admin, key)
            }

            override fun setAlwaysOnVpnPackage(
                dpm: DevicePolicyManager,
                admin: ComponentName,
                packageName: String,
                lockdown: Boolean,
            ) {
                alwaysOnArgs = packageName to lockdown
                dpm.setAlwaysOnVpnPackage(admin, packageName, lockdown)
            }
        }

        val controller = DeviceOwnerPolicyController(trackingOps)
        val result = controller.applyPhase1FortressPolicies(
            context = context,
            lockDebugging = true,
            enforceAlwaysOnVpn = true,
        )

        val expectedRestrictions = FortressRestrictionPlanner.phase1FortressRestrictionsForApi(Build.VERSION.SDK_INT)
        assertEquals(expectedRestrictions, recordedRestrictions)
        assertEquals(context.packageName to true, alwaysOnArgs)

        when (result) {
            is PolicyApplyResult.Applied -> {
                assertTrue(result.appliedRestrictions.containsAll(expectedRestrictions))
                assertTrue(FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED in result.appliedRestrictions)
                assertTrue(FortressRestrictionPlanner.POLICY_ALWAYS_ON_VPN_LOCKDOWN in result.appliedRestrictions)
            }
            is PolicyApplyResult.PartialFailure -> {
                assertTrue(result.appliedRestrictions.containsAll(expectedRestrictions))
                assertTrue(FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED in result.appliedRestrictions)
                assertEquals(
                    setOf(FortressRestrictionPlanner.POLICY_ALWAYS_ON_VPN_LOCKDOWN),
                    result.failedRestrictions.keys,
                )
            }
            else -> throw AssertionError("Unexpected result $result")
        }
        assertTrue(dpm.isUninstallBlocked(admin, context.packageName))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `PartialFailure and Failed are returned accurately on OEM exceptions`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        shadowOf(dpm).setDeviceOwner(HisnDeviceAdminReceiver.componentName(context))

        val partialOps = object : DevicePolicyOps {
            override fun addUserRestriction(dpm: DevicePolicyManager, admin: ComponentName, key: String) {
                if (key == FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT) {
                    throw UnsupportedOperationException("OEM blocks safe boot restriction")
                }
                dpm.addUserRestriction(admin, key)
            }
        }
        val partialResult = DeviceOwnerPolicyController(partialOps).applyPhase1FortressPolicies(
            context = context,
            lockDebugging = true,
            enforceAlwaysOnVpn = false,
        )
        assertTrue(partialResult is PolicyApplyResult.PartialFailure)
        val partial = partialResult as PolicyApplyResult.PartialFailure
        assertEquals(
            setOf(FortressRestrictionPlanner.RESTRICTION_DISALLOW_SAFE_BOOT),
            partial.failedRestrictions.keys,
        )
        assertTrue(FortressRestrictionPlanner.POLICY_UNINSTALL_BLOCKED in partial.appliedRestrictions)

        val allFailOps = object : DevicePolicyOps {
            override fun addUserRestriction(dpm: DevicePolicyManager, admin: ComponentName, key: String) {
                throw SecurityException("Denied")
            }

            override fun setUninstallBlocked(
                dpm: DevicePolicyManager,
                admin: ComponentName,
                packageName: String,
                blocked: Boolean,
            ) {
                throw IllegalStateException("Denied")
            }
        }
        val failedResult = DeviceOwnerPolicyController(allFailOps).applyPhase1FortressPolicies(
            context = context,
            lockDebugging = true,
            enforceAlwaysOnVpn = false,
        )
        assertTrue(failedResult is PolicyApplyResult.Failed)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `setSystemGrayscale fallback fails closed when dpm setSecureSetting does not persist`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        shadowOf(dpm).setDeviceOwner(HisnDeviceAdminReceiver.componentName(context))

        val silentIgnoreOps = object : DevicePolicyOps {
            override fun putSecureInt(resolver: ContentResolver, name: String, value: Int): Boolean = false
            override fun setSecureSetting(
                dpm: DevicePolicyManager,
                admin: ComponentName,
                setting: String,
                value: String,
            ) {
                // Simulate OEM ROM silently ignoring DPM secure setting write without throwing
            }
        }
        val result = DeviceOwnerPolicyController(silentIgnoreOps).setSystemGrayscale(context, enabled = true)
        assertTrue("Must not falsely report Applied when Daltonizer remains inactive, got $result", result is PolicyApplyResult.Failed)
    }
}
