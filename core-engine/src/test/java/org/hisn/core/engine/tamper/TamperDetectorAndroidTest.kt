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
        assertEquals(13, store.getLastRecordedBootCount())
        assertEquals(1, store.getUnacknowledgedBootGaps())

        val firstReport = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION.SDK_INT),
            vpnCurrentlyActive = false,
            stateStore = store,
        )
        assertTrue(firstReport.isTampered)
        assertEquals(1, firstReport.missedBootGaps)
        assertTrue(TamperEventType.UNPROTECTED_BOOT_GAP in firstReport.events)

        // Subsequent inspection MUST STILL report UNPROTECTED_BOOT_GAP (must not erase evidence!)
        val secondReport = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION.SDK_INT),
            vpnCurrentlyActive = false,
            stateStore = store,
        )
        assertTrue(secondReport.isTampered)
        assertEquals(1, secondReport.missedBootGaps)
        assertTrue(TamperEventType.UNPROTECTED_BOOT_GAP in secondReport.events)

        // Only explicit acknowledgment clears the gap alert
        store.acknowledgeBootGaps()
        val afterAck = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION.SDK_INT),
            vpnCurrentlyActive = false,
            stateStore = store,
        )
        assertFalse(afterAck.isTampered)
        assertEquals(0, afterAck.missedBootGaps)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `inspectDevice preserves UNPROTECTED_BOOT_GAP across repeated calls even without receiver`() {
        val context = RuntimeEnvironment.getApplication()
        val store = TamperStateStore(context, prefsName = "tamper_gap_direct_test")
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 5)
        assertFalse(
            TamperDetector.inspectDevice(
                context = context,
                policyStatus = cleanHardenedStatus(Build.VERSION.SDK_INT),
                vpnCurrentlyActive = false,
                stateStore = store,
            ).isTampered,
        )

        // Jump directly to boot 8 (2 missed boots: 6 and 7)
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 8)
        val first = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION.SDK_INT),
            vpnCurrentlyActive = false,
            stateStore = store,
        )
        assertEquals(2, first.missedBootGaps)
        assertTrue(TamperEventType.UNPROTECTED_BOOT_GAP in first.events)

        // Second call must NOT double-count (must stay 2, not 4) and must NOT reset to 0!
        val second = TamperDetector.inspectDevice(
            context = context,
            policyStatus = cleanHardenedStatus(Build.VERSION.SDK_INT),
            vpnCurrentlyActive = false,
            stateStore = store,
        )
        assertEquals(2, second.missedBootGaps)
        assertTrue(TamperEventType.UNPROTECTED_BOOT_GAP in second.events)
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
