package org.hisn.core.engine.tamper

import android.content.Intent
import android.os.Build
import android.provider.Settings
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class TamperDetectorAndroidTest {

    private fun cleanHardenedStatus(sdkInt: Int) = FortressPolicyStatus(
        isFortressFlavor = true,
        isDeviceOwnerActive = true,
        isSafeBootDisallowed = true,
        isProfileIsolationEnforced = true,
        sdkInt = sdkInt,
        isUninstallBlocked = true,
        isAlwaysOnVpnEnforced = true,
        isVpnLockdownEnforced = true,
        isDateTimeConfigDisallowed = true,
        isDebuggingDisallowed = true,
        isUnknownSourcesDisallowed = true,
        isVpnConfigDisallowed = true,
    )

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `HisnBootCompletedReceiver advances bootCount on normal boot and preserves gap evidence`() {
        val context = RuntimeEnvironment.getApplication()
        val store = TamperStateStore(context)
        val receiver = HisnBootCompletedReceiver()

        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 10)
        receiver.onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        assertEquals(10, store.getLastRecordedBootCount())

        // Normal consecutive reboot -> advances cleanly to 11
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 11)
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(11, store.getLastRecordedBootCount())

        // Unmonitored boot gap (e.g. Safe Mode boot skipped boot 12, now at boot 13)
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 13)
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        // Receiver must preserve previous count (11) so TamperDetector reports UNPROTECTED_BOOT_GAP
        assertEquals(11, store.getLastRecordedBootCount())

        val report = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION.SDK_INT),
            vpnCurrentlyActive = false,
            stateStore = store,
        )
        assertTrue(report.isTampered)
        assertEquals(1, report.missedBootGaps)
        assertTrue(TamperEventType.UNPROTECTED_BOOT_GAP in report.events)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `inspectDevice tracks expected VPN and Device Owner state via TamperStateStore`() {
        val context = RuntimeEnvironment.getApplication()
        val store = TamperStateStore(context)
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 3)

        store.setVpnExpectedActive(true)
        val initial = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION_CODES.Q),
            vpnCurrentlyActive = true,
            stateStore = store,
        )
        assertFalse(initial.isTampered)

        // VPN unexpectedly stopped + Device Owner revoked
        val compromised = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION_CODES.Q).copy(isDeviceOwnerActive = false),
            vpnCurrentlyActive = false,
            stateStore = store,
        )
        assertTrue(compromised.isTampered)
        assertTrue(TamperEventType.VPN_PROTECTION_GAP in compromised.events)
        assertTrue(TamperEventType.DEVICE_OWNER_REVOKED in compromised.events)
    }
}
