package org.hisn.core.engine.policy

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.UserManager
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

        val result = controller.applyPhase0SpikePolicies(context)
        assertEquals(PolicyApplyResult.NotDeviceOwner, result)

        val status = controller.inspectStatus(context)
        assertTrue(status.isFortressFlavor)
        assertFalse(status.isDeviceOwnerActive)
        assertFalse(status.isSafeBootDisallowed)
        assertFalse(status.isProfileIsolationEnforced)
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
    fun `applies all 4 restrictions on API 35 including managed profile and private profile`() {
        val context = RuntimeEnvironment.getApplication()
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = HisnDeviceAdminReceiver.componentName(context)
        shadowOf(dpm).setDeviceOwner(admin)

        val controller = FortressPolicyControllerProvider.create()
        val result = controller.applyPhase0SpikePolicies(context)

        assertTrue(result is PolicyApplyResult.Applied)
        val applied = (result as PolicyApplyResult.Applied).appliedRestrictions
        assertEquals(
            FortressRestrictionPlanner.phase0RestrictionsForApi(35),
            applied,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `AndroidMonotonicClockProvider reads monotonic elapsed time and boot count`() {
        val context = RuntimeEnvironment.getApplication()
        android.provider.Settings.Global.putInt(
            context.contentResolver,
            android.provider.Settings.Global.BOOT_COUNT,
            7,
        )
        val snapshot = AndroidMonotonicClockProvider(context).currentSnapshot()
        assertEquals(7, snapshot.bootCount)
        assertTrue(snapshot.elapsedRealtimeMs >= 0L)
    }
}
