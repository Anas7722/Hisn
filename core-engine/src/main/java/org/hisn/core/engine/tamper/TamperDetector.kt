package org.hisn.core.engine.tamper

import android.content.Context
import android.content.SharedPreferences
import org.hisn.core.engine.AndroidMonotonicClockProvider
import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.policy.FortressPolicyStatus

/**
 * Symbolic tamper event types for Zero-Knowledge reporting (FR-03, ADR-006).
 * Never contains browsing history, domain names, app names, or personal data.
 */
enum class TamperEventType {
    DEVICE_IN_SAFE_MODE,
    SAFE_MODE_CHECK_FAILED,
    DEVICE_OWNER_REVOKED,
    SAFE_BOOT_RESTRICTION_MISSING,
    DATE_TIME_RESTRICTION_MISSING,
    PROFILE_ISOLATION_WEAKENED,
    VPN_LOCKDOWN_WEAKENED,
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
 * Persists tamper-detection baselines (last observed boot count, whether VPN protection is expected,
 * and whether Device Owner was previously active) using synchronous `.commit()`.
 */
class TamperStateStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) {
    private val prefs: SharedPreferences =
        context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @Synchronized
    fun getLastRecordedBootCount(): Int? =
        if (prefs.contains(KEY_LAST_BOOT_COUNT)) prefs.getInt(KEY_LAST_BOOT_COUNT, 0) else null

    @Synchronized
    fun recordBootCount(bootCount: Int) {
        prefs.edit().putInt(KEY_LAST_BOOT_COUNT, bootCount).commit()
    }

    @Synchronized
    fun isVpnExpectedActive(): Boolean = prefs.getBoolean(KEY_VPN_EXPECTED_ACTIVE, false)

    @Synchronized
    fun setVpnExpectedActive(expected: Boolean) {
        prefs.edit().putBoolean(KEY_VPN_EXPECTED_ACTIVE, expected).commit()
    }

    @Synchronized
    fun wasDeviceOwnerEverActive(): Boolean = prefs.getBoolean(KEY_DEVICE_OWNER_EVER_ACTIVE, false)

    @Synchronized
    fun markDeviceOwnerActive() {
        if (!wasDeviceOwnerEverActive()) {
            prefs.edit().putBoolean(KEY_DEVICE_OWNER_EVER_ACTIVE, true).commit()
        }
    }

    @Synchronized
    fun getUnacknowledgedBootGaps(): Int =
        prefs.getInt(KEY_UNACKNOWLEDGED_BOOT_GAPS, 0).coerceAtLeast(0)

    @Synchronized
    fun addUnacknowledgedBootGaps(delta: Int) {
        if (delta <= 0) return
        val current = getUnacknowledgedBootGaps()
        val updated = if (current > Int.MAX_VALUE - delta) Int.MAX_VALUE else current + delta
        prefs.edit().putInt(KEY_UNACKNOWLEDGED_BOOT_GAPS, updated).commit()
    }

    @Synchronized
    fun acknowledgeBootGaps() {
        prefs.edit().putInt(KEY_UNACKNOWLEDGED_BOOT_GAPS, 0).commit()
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_tamper_state_store"
        private const val KEY_LAST_BOOT_COUNT = "last_boot_count"
        private const val KEY_VPN_EXPECTED_ACTIVE = "vpn_expected_active"
        private const val KEY_DEVICE_OWNER_EVER_ACTIVE = "device_owner_ever_active"
        private const val KEY_UNACKNOWLEDGED_BOOT_GAPS = "unacknowledged_boot_gaps"
    }
}

/**
 * Detects Safe Mode bypasses, boot count anomalies, revoked Device Owner, weakened Fortress
 * policies, and VPN protection gaps without ever using wall-clock time (ADR-005).
 */
object TamperDetector {

    fun evaluate(
        policyStatus: FortressPolicyStatus,
        isDeviceInSafeMode: Boolean,
        lastRecordedBootCount: Int?,
        currentBootCount: Int,
        vpnExpectedActive: Boolean,
        vpnCurrentlyActive: Boolean,
        deviceOwnerExpectedActive: Boolean = false,
        safeModeCheckFailed: Boolean = false,
        bootCountAvailable: Boolean = true,
        persistedUnacknowledgedBootGaps: Int = 0,
    ): TamperReport {
        val events = linkedSetOf<TamperEventType>()

        if (isDeviceInSafeMode) {
            events += TamperEventType.DEVICE_IN_SAFE_MODE
        }
        if (safeModeCheckFailed) {
            events += TamperEventType.SAFE_MODE_CHECK_FAILED
        }

        if (policyStatus.isFortressFlavor) {
            if (!policyStatus.isDeviceOwnerActive) {
                if (deviceOwnerExpectedActive) {
                    events += TamperEventType.DEVICE_OWNER_REVOKED
                }
            } else {
                if (!policyStatus.isSafeBootDisallowed) {
                    events += TamperEventType.SAFE_BOOT_RESTRICTION_MISSING
                }
                if (!policyStatus.isUninstallBlocked) {
                    events += TamperEventType.UNINSTALL_PROTECTION_WEAKENED
                }
                if (!policyStatus.isDateTimeConfigDisallowed) {
                    events += TamperEventType.DATE_TIME_RESTRICTION_MISSING
                }
                if (!policyStatus.isProfileIsolationEnforced) {
                    events += TamperEventType.PROFILE_ISOLATION_WEAKENED
                }
                if (vpnExpectedActive && (!policyStatus.isAlwaysOnVpnEnforced || !policyStatus.isVpnLockdownEnforced)) {
                    events += TamperEventType.VPN_LOCKDOWN_WEAKENED
                }
            }
        }

        var missedGaps = persistedUnacknowledgedBootGaps.coerceAtLeast(0)
        if (bootCountAvailable && lastRecordedBootCount != null) {
            when {
                currentBootCount < lastRecordedBootCount -> {
                    events += TamperEventType.BOOT_COUNT_REGRESSION
                }
                currentBootCount > lastRecordedBootCount + 1 -> {
                    val newGaps = currentBootCount - lastRecordedBootCount - 1
                    missedGaps = if (missedGaps > Int.MAX_VALUE - newGaps) Int.MAX_VALUE else missedGaps + newGaps
                }
            }
        }
        if (missedGaps > 0) {
            events += TamperEventType.UNPROTECTED_BOOT_GAP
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
        lastRecordedBootCount: Int? = null,
        vpnExpectedActive: Boolean? = null,
        vpnCurrentlyActive: Boolean,
        clockProvider: MonotonicClockProvider = AndroidMonotonicClockProvider(context),
        stateStore: TamperStateStore = TamperStateStore(context),
        deviceOwnerExpectedActive: Boolean? = null,
    ): TamperReport {
        val appContext = context.applicationContext
        val safeModeResult = runCatching { appContext.packageManager.isSafeMode }
        val inSafeMode = safeModeResult.getOrDefault(false)
        val safeModeFailed = safeModeResult.isFailure

        if (policyStatus.isFortressFlavor && policyStatus.isDeviceOwnerActive) {
            stateStore.markDeviceOwnerActive()
        }

        val snapshot = clockProvider.currentSnapshot()
        val effectiveLastBootCount = lastRecordedBootCount ?: stateStore.getLastRecordedBootCount()
        val effectiveVpnExpected = vpnExpectedActive ?: stateStore.isVpnExpectedActive()
        val effectiveOwnerExpected = deviceOwnerExpectedActive ?: stateStore.wasDeviceOwnerEverActive()
        val persistedGaps = stateStore.getUnacknowledgedBootGaps()

        val report = evaluate(
            policyStatus = policyStatus,
            isDeviceInSafeMode = inSafeMode,
            lastRecordedBootCount = effectiveLastBootCount,
            currentBootCount = snapshot.bootCount,
            vpnExpectedActive = effectiveVpnExpected,
            vpnCurrentlyActive = vpnCurrentlyActive,
            deviceOwnerExpectedActive = effectiveOwnerExpected,
            safeModeCheckFailed = safeModeFailed,
            bootCountAvailable = snapshot.bootCountAvailable,
            persistedUnacknowledgedBootGaps = persistedGaps,
        )

        // Persist newly observed boot gaps before advancing lastRecordedBootCount so evidence
        // is never erased across subsequent inspections, while avoiding double-counting.
        if (snapshot.bootCountAvailable) {
            when {
                effectiveLastBootCount == null -> stateStore.recordBootCount(snapshot.bootCount)
                snapshot.bootCount > effectiveLastBootCount + 1 -> {
                    if (lastRecordedBootCount == null) {
                        stateStore.addUnacknowledgedBootGaps(snapshot.bootCount - effectiveLastBootCount - 1)
                        stateStore.recordBootCount(snapshot.bootCount)
                    }
                }
                snapshot.bootCount >= effectiveLastBootCount -> {
                    if (lastRecordedBootCount == null) {
                        stateStore.recordBootCount(snapshot.bootCount)
                    }
                }
                // Regression (snapshot.bootCount < effectiveLastBootCount): do NOT overwrite baseline.
            }
        }

        return report
    }
}
