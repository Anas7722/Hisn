package org.hisn.core.engine.tamper

import android.content.Context
import android.os.Build
import org.hisn.core.engine.AndroidMonotonicClockProvider
import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.policy.FortressPolicyStatus

/**
 * Symbolic tamper event types for Zero-Knowledge reporting (FR-03, ADR-006).
 * Never contains browsing history, domain names, app names, or personal data.
 */
enum class TamperEventType {
    DEVICE_IN_SAFE_MODE,
    SAFE_BOOT_RESTRICTION_MISSING,
    BOOT_COUNT_REGRESSION,
    UNPROTECTED_BOOT_GAP,
    VPN_PROTECTION_GAP,
    UNINSTALL_PROTECTION_WEAKENED,
}

data class TamperReport(
    val events: Set<TamperEventType>,
    val currentBootCount: Int,
    val missedBootGaps: Int,
    val sdkInt: Int,
) {
    val isTampered: Boolean
        get() = events.isNotEmpty()

    /**
     * Generates a strictly symbolic Zero-Knowledge alert payload for Silent Companion relay.
     */
    fun toZeroKnowledgeSignal(): String? {
        if (events.isEmpty()) return null
        return "HISN_ZK_TAMPER:" + events.map { it.name }.sorted().joinToString(",")
    }
}

/**
 * Detects Safe Mode bypasses, boot count anomalies, weakened Device Owner policies,
 * and VPN protection gaps without ever using wall-clock time (ADR-005).
 */
object TamperDetector {

    fun evaluate(
        policyStatus: FortressPolicyStatus,
        isDeviceInSafeMode: Boolean,
        lastRecordedBootCount: Int?,
        currentBootCount: Int,
        vpnExpectedActive: Boolean,
        vpnCurrentlyActive: Boolean,
    ): TamperReport {
        val events = linkedSetOf<TamperEventType>()

        if (isDeviceInSafeMode) {
            events += TamperEventType.DEVICE_IN_SAFE_MODE
        }

        if (policyStatus.isFortressFlavor && policyStatus.isDeviceOwnerActive) {
            if (!policyStatus.isSafeBootDisallowed) {
                events += TamperEventType.SAFE_BOOT_RESTRICTION_MISSING
            }
            if (!policyStatus.isUninstallBlocked) {
                events += TamperEventType.UNINSTALL_PROTECTION_WEAKENED
            }
        }

        var missedGaps = 0
        if (lastRecordedBootCount != null) {
            when {
                currentBootCount < lastRecordedBootCount -> {
                    events += TamperEventType.BOOT_COUNT_REGRESSION
                }
                currentBootCount > lastRecordedBootCount + 1 -> {
                    missedGaps = currentBootCount - lastRecordedBootCount - 1
                    events += TamperEventType.UNPROTECTED_BOOT_GAP
                }
            }
        }

        if (vpnExpectedActive && !vpnCurrentlyActive) {
            events += TamperEventType.VPN_PROTECTION_GAP
        }

        return TamperReport(
            events = events,
            currentBootCount = currentBootCount,
            missedBootGaps = missedGaps,
            sdkInt = policyStatus.sdkInt,
        )
    }

    fun inspectDevice(
        context: Context,
        policyStatus: FortressPolicyStatus,
        lastRecordedBootCount: Int?,
        vpnExpectedActive: Boolean,
        vpnCurrentlyActive: Boolean,
        clockProvider: MonotonicClockProvider = AndroidMonotonicClockProvider(context),
    ): TamperReport {
        val appContext = context.applicationContext
        val inSafeMode = runCatching { appContext.packageManager.isSafeMode }.getOrDefault(false)
        val snapshot = clockProvider.currentSnapshot()
        return evaluate(
            policyStatus = policyStatus,
            isDeviceInSafeMode = inSafeMode,
            lastRecordedBootCount = lastRecordedBootCount,
            currentBootCount = snapshot.bootCount,
            vpnExpectedActive = vpnExpectedActive,
            vpnCurrentlyActive = vpnCurrentlyActive,
        )
    }
}
