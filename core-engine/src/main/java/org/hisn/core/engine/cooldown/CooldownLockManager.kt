package org.hisn.core.engine.cooldown

import android.content.Context
import android.content.SharedPreferences
import org.hisn.core.engine.AndroidMonotonicClockProvider
import org.hisn.core.engine.CooldownEvaluator
import org.hisn.core.engine.MonotonicClockProvider

/**
 * Actions that weaken protection and therefore require a mandatory 24-72h cooldown (FR-04).
 */
enum class CooldownProtectedAction {
    WEAKEN_SHIELD,
    EDIT_BLOCKLIST,
    DISABLE_VPN,
    DISABLE_GRAYSCALE,
    REQUEST_UNINSTALL,
}

/**
 * Persisted monotonic lock snapshot. Never stores wall-clock timestamps (ADR-005).
 */
data class CooldownLockRecord(
    val action: CooldownProtectedAction,
    val requiredDurationMs: Long,
    val accumulatedBeforeCurrentBootMs: Long,
    val bootStartElapsedMs: Long,
    val startedBootCount: Int,
    val lastObservedElapsedMs: Long,
    val tamperFlagged: Boolean = false,
)

sealed interface CooldownLockStatus {
    data object Idle : CooldownLockStatus

    data class Locked(
        val action: CooldownProtectedAction,
        val remainingMillis: Long,
        val requiredDurationMillis: Long,
        val tamperDetected: Boolean,
        val missedBootGaps: Int,
    ) : CooldownLockStatus

    data class ReadyToApply(
        val action: CooldownProtectedAction,
        val missedBootGaps: Int,
    ) : CooldownLockStatus
}

interface CooldownLockStore {
    fun load(): CooldownLockRecord?
    fun save(record: CooldownLockRecord)
    fun clear()
}

class SharedPrefsCooldownLockStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : CooldownLockStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun load(): CooldownLockRecord? {
        val actionName = prefs.getString(KEY_ACTION, null) ?: return null
        val action = runCatching { CooldownProtectedAction.valueOf(actionName) }.getOrNull() ?: return null
        return CooldownLockRecord(
            action = action,
            requiredDurationMs = prefs.getLong(KEY_REQUIRED_MS, 0L),
            accumulatedBeforeCurrentBootMs = prefs.getLong(KEY_ACCUMULATED_MS, 0L),
            bootStartElapsedMs = prefs.getLong(KEY_BOOT_START_ELAPSED_MS, 0L),
            startedBootCount = prefs.getInt(KEY_STARTED_BOOT_COUNT, 0),
            lastObservedElapsedMs = prefs.getLong(KEY_LAST_OBSERVED_ELAPSED_MS, 0L),
            tamperFlagged = prefs.getBoolean(KEY_TAMPER_FLAGGED, false),
        )
    }

    override fun save(record: CooldownLockRecord) {
        prefs.edit()
            .putString(KEY_ACTION, record.action.name)
            .putLong(KEY_REQUIRED_MS, record.requiredDurationMs)
            .putLong(KEY_ACCUMULATED_MS, record.accumulatedBeforeCurrentBootMs)
            .putLong(KEY_BOOT_START_ELAPSED_MS, record.bootStartElapsedMs)
            .putInt(KEY_STARTED_BOOT_COUNT, record.startedBootCount)
            .putLong(KEY_LAST_OBSERVED_ELAPSED_MS, record.lastObservedElapsedMs)
            .putBoolean(KEY_TAMPER_FLAGGED, record.tamperFlagged)
            .apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_cooldown_lock_store"
        private const val KEY_ACTION = "action"
        private const val KEY_REQUIRED_MS = "required_ms"
        private const val KEY_ACCUMULATED_MS = "accumulated_ms"
        private const val KEY_BOOT_START_ELAPSED_MS = "boot_start_elapsed_ms"
        private const val KEY_STARTED_BOOT_COUNT = "started_boot_count"
        private const val KEY_LAST_OBSERVED_ELAPSED_MS = "last_observed_elapsed_ms"
        private const val KEY_TAMPER_FLAGGED = "tamper_flagged"
    }
}

/**
 * Stateful anti-tamper cooldown manager enforcing 24-72h waiting windows
 * strictly via [MonotonicClockProvider] (elapsedRealtime + BOOT_COUNT) — never wall clock.
 */
class CooldownLockManager(
    private val store: CooldownLockStore,
    private val clockProvider: MonotonicClockProvider,
) {

    fun requestUnlock(
        action: CooldownProtectedAction,
        durationHours: Int = DEFAULT_COOLDOWN_HOURS,
    ): CooldownLockStatus {
        require(durationHours in MIN_COOLDOWN_HOURS..MAX_COOLDOWN_HOURS) {
            "Cooldown duration must be between $MIN_COOLDOWN_HOURS and $MAX_COOLDOWN_HOURS hours"
        }

        val existing = store.load()
        if (existing != null) {
            // Never allow shortening or resetting an active cooldown lock to bypass waiting.
            return inspectStatus()
        }

        val now = clockProvider.currentSnapshot()
        val requiredMs = durationHours.toLong() * MILLIS_PER_HOUR
        val record = CooldownLockRecord(
            action = action,
            requiredDurationMs = requiredMs,
            accumulatedBeforeCurrentBootMs = 0L,
            bootStartElapsedMs = now.elapsedRealtimeMs,
            startedBootCount = now.bootCount,
            lastObservedElapsedMs = now.elapsedRealtimeMs,
            tamperFlagged = false,
        )
        store.save(record)
        return CooldownLockStatus.Locked(
            action = action,
            remainingMillis = requiredMs,
            requiredDurationMillis = requiredMs,
            tamperDetected = false,
            missedBootGaps = 0,
        )
    }

    fun inspectStatus(): CooldownLockStatus {
        val record = store.load() ?: return CooldownLockStatus.Idle
        val now = clockProvider.currentSnapshot()

        val updatedRecord = checkpointRecord(record, now)
        if (updatedRecord != record) {
            store.save(updatedRecord)
        }

        val evaluation = CooldownEvaluator.evaluate(
            requiredDurationMs = updatedRecord.requiredDurationMs,
            accumulatedBeforeCurrentBootMs = updatedRecord.accumulatedBeforeCurrentBootMs,
            bootStartElapsedMs = updatedRecord.bootStartElapsedMs,
            now = now,
            startedBootCount = updatedRecord.startedBootCount,
        )

        val anyTamper = updatedRecord.tamperFlagged || evaluation.tamperDetected
        if (anyTamper && !updatedRecord.tamperFlagged) {
            store.save(updatedRecord.copy(tamperFlagged = true))
        }

        return if (evaluation.remainingMillis == 0L && !anyTamper) {
            CooldownLockStatus.ReadyToApply(
                action = updatedRecord.action,
                missedBootGaps = evaluation.missedBootGaps,
            )
        } else {
            val effectiveRemaining = if (anyTamper) {
                maxOf(evaluation.remainingMillis, updatedRecord.requiredDurationMs)
            } else {
                evaluation.remainingMillis
            }
            CooldownLockStatus.Locked(
                action = updatedRecord.action,
                remainingMillis = effectiveRemaining,
                requiredDurationMillis = updatedRecord.requiredDurationMs,
                tamperDetected = anyTamper,
                missedBootGaps = evaluation.missedBootGaps,
            )
        }
    }

    /**
     * Safe direction: cancelling a pending weakening request is always immediate.
     */
    fun cancelPendingRequest() {
        store.clear()
    }

    /**
     * Consumes a completed cooldown lock only if waiting time reached zero without tampering.
     */
    fun consumeReadyUnlock(): CooldownProtectedAction? {
        val status = inspectStatus()
        return if (status is CooldownLockStatus.ReadyToApply) {
            store.clear()
            status.action
        } else {
            null
        }
    }

    private fun checkpointRecord(
        record: CooldownLockRecord,
        now: org.hisn.core.engine.MonotonicClockSnapshot,
    ): CooldownLockRecord {
        return when {
            now.bootCount < record.startedBootCount -> {
                record.copy(tamperFlagged = true)
            }
            now.bootCount == record.startedBootCount -> {
                if (now.elapsedRealtimeMs < record.lastObservedElapsedMs) {
                    record.copy(tamperFlagged = true)
                } else {
                    record.copy(lastObservedElapsedMs = now.elapsedRealtimeMs)
                }
            }
            else -> {
                // Device rebooted: bank uptime accumulated during previous boot before resetting boot baseline.
                val previousBootContribution =
                    (record.lastObservedElapsedMs - record.bootStartElapsedMs).coerceAtLeast(0L)
                val newAccumulated = saturatingAdd(
                    record.accumulatedBeforeCurrentBootMs,
                    previousBootContribution,
                )
                record.copy(
                    accumulatedBeforeCurrentBootMs = newAccumulated,
                    bootStartElapsedMs = 0L,
                    startedBootCount = now.bootCount,
                    lastObservedElapsedMs = now.elapsedRealtimeMs.coerceAtLeast(0L),
                )
            }
        }
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        if (a > Long.MAX_VALUE - b) return Long.MAX_VALUE
        return a + b
    }

    companion object {
        const val MIN_COOLDOWN_HOURS: Int = 24
        const val DEFAULT_COOLDOWN_HOURS: Int = 24
        const val MAX_COOLDOWN_HOURS: Int = 72
        const val MILLIS_PER_HOUR: Long = 60L * 60L * 1000L

        fun create(context: Context): CooldownLockManager = CooldownLockManager(
            store = SharedPrefsCooldownLockStore(context),
            clockProvider = AndroidMonotonicClockProvider(context),
        )
    }
}
