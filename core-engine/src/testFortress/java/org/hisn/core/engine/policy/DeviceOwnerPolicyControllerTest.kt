package org.hisn.core.engine.policy

import android.app.admin.DevicePolicyManager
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
        assertTrue(snapshot.elapsedRealtimeMs >= 0L)
    }
}
