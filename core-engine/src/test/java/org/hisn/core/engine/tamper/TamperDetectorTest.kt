package org.hisn.core.engine.tamper

import org.hisn.core.engine.policy.FortressPolicyStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TamperDetectorTest {

    private fun hardenedStatus(sdkInt: Int = 29) = FortressPolicyStatus(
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
    fun `clean hardened device produces no tamper events and null signal`() {
        val report = TamperDetector.evaluate(
            policyStatus = hardenedStatus(),
            isDeviceInSafeMode = false,
            lastRecordedBootCount = 10,
            currentBootCount = 11,
            vpnExpectedActive = true,
            vpnCurrentlyActive = true,
        )

        assertFalse(report.isTampered)
        assertEquals(0, report.missedBootGaps)
        assertNull(report.toZeroKnowledgeSignal())
    }

    @Test
    fun `detects Safe Mode boot, missing safe boot restriction, boot gap, and VPN gap`() {
        val weakened = hardenedStatus().copy(
            isSafeBootDisallowed = false,
            isUninstallBlocked = false,
        )
        val report = TamperDetector.evaluate(
            policyStatus = weakened,
            isDeviceInSafeMode = true,
            lastRecordedBootCount = 5,
            currentBootCount = 8,
            vpnExpectedActive = true,
            vpnCurrentlyActive = false,
        )

        assertTrue(report.isTampered)
        assertEquals(2, report.missedBootGaps)
        assertTrue(TamperEventType.DEVICE_IN_SAFE_MODE in report.events)
        assertTrue(TamperEventType.SAFE_BOOT_RESTRICTION_MISSING in report.events)
        assertTrue(TamperEventType.UNINSTALL_PROTECTION_WEAKENED in report.events)
        assertTrue(TamperEventType.UNPROTECTED_BOOT_GAP in report.events)
        assertTrue(TamperEventType.VPN_PROTECTION_GAP in report.events)

        val signal = report.toZeroKnowledgeSignal()
        assertNotNull(signal)
        assertTrue(signal!!.startsWith("HISN_ZK_TAMPER:"))
    }

    @Test
    fun `detects boot count regression`() {
        val report = TamperDetector.evaluate(
            policyStatus = hardenedStatus(),
            isDeviceInSafeMode = false,
            lastRecordedBootCount = 12,
            currentBootCount = 10,
            vpnExpectedActive = false,
            vpnCurrentlyActive = false,
        )

        assertTrue(report.isTampered)
        assertEquals(setOf(TamperEventType.BOOT_COUNT_REGRESSION), report.events)
    }

    @Test
    fun `detects revoked Device Owner, weakened Fortress policies, and fail-closed Safe Mode check`() {
        val revokedStatus = hardenedStatus().copy(isDeviceOwnerActive = false)
        val revokedReport = TamperDetector.evaluate(
            policyStatus = revokedStatus,
            isDeviceInSafeMode = false,
            lastRecordedBootCount = 5,
            currentBootCount = 5,
            vpnExpectedActive = false,
            vpnCurrentlyActive = false,
            deviceOwnerExpectedActive = true,
            safeModeCheckFailed = true,
        )
        assertTrue(revokedReport.isTampered)
        assertTrue(TamperEventType.DEVICE_OWNER_REVOKED in revokedReport.events)
        assertTrue(TamperEventType.SAFE_MODE_CHECK_FAILED in revokedReport.events)

        val weakenedFortress = hardenedStatus().copy(
            isDateTimeConfigDisallowed = false,
            isProfileIsolationEnforced = false,
            isVpnLockdownEnforced = false,
        )
        val weakenedReport = TamperDetector.evaluate(
            policyStatus = weakenedFortress,
            isDeviceInSafeMode = false,
            lastRecordedBootCount = 5,
            currentBootCount = 5,
            vpnExpectedActive = true,
            vpnCurrentlyActive = true,
        )
        assertTrue(TamperEventType.DATE_TIME_RESTRICTION_MISSING in weakenedReport.events)
        assertTrue(TamperEventType.PROFILE_ISOLATION_WEAKENED in weakenedReport.events)
        assertTrue(TamperEventType.VPN_LOCKDOWN_WEAKENED in weakenedReport.events)
    }
}
