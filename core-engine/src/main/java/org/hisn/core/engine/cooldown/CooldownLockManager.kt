package org.hisn.core.engine.cooldown

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import org.hisn.core.engine.AndroidMonotonicClockProvider
import org.hisn.core.engine.CooldownEvaluator
import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.MonotonicClockSnapshot
import org.json.JSONObject

/**
 * Actions that weaken protection and therefore require a mandatory 24-72h cooldown (FR-04).
 */
enum class CooldownProtectedAction {
    WEAKEN_SHIELD,
    EDIT_BLOCKLIST,
    DISABLE_VPN,
    DISABLE_GRAYSCALE,
    DISABLE_GENDER_VISION,
    DISABLE_LOCKDOWN,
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
    val accumulatedMissedBootGaps: Int = 0,
    val startedNtpUtcMs: Long? = null,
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

/**
 * Encrypted, synchronous ([SharedPreferences.Editor.commit]) cooldown store backed by
 * AES-256-GCM ([AndroidKeystorePrefsCipher]) compatible with Android 8.0-15 (API 26-35).
 *
 * Fails closed: if a stored payload is tampered with or corrupted (or has an invalid
 * `requiredDurationMs`), [load] returns a tamper-flagged record with at least
 * [CooldownLockManager.MIN_COOLDOWN_HOURS] rather than unlocking.
 */
class SharedPrefsCooldownLockStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
    private val cipher: PrefsPayloadCipher = AndroidKeystorePrefsCipher.createDefault(),
) : CooldownLockStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @Synchronized
    override fun load(): CooldownLockRecord? {
        val encrypted = prefs.getString(KEY_ENCRYPTED_PAYLOAD, null)
        if (encrypted != null) {
            val plaintext = cipher.decrypt(encrypted)
                ?: return failClosedCorruptedRecord()
            return deserializeOrFailClosed(plaintext)
        }

        // Legacy plaintext migration / tamper detection: if any legacy key exists, fail-closed
        // if corrupted, or migrate to encrypted payload immediately.
        val legacyAction = prefs.getString(LEGACY_KEY_ACTION, null) ?: return null
        val parsedAction = runCatching { CooldownProtectedAction.valueOf(legacyAction) }.getOrNull()
            ?: return failClosedCorruptedRecord()
        val rawRequiredMs = prefs.getLong(LEGACY_KEY_REQUIRED_MS, -1L)
        val minRequiredMs = CooldownLockManager.MIN_COOLDOWN_HOURS.toLong() * CooldownLockManager.MILLIS_PER_HOUR
        val requiredMs = if (rawRequiredMs < minRequiredMs) minRequiredMs else rawRequiredMs
        val record = CooldownLockRecord(
            action = parsedAction,
            requiredDurationMs = requiredMs,
            accumulatedBeforeCurrentBootMs = prefs.getLong(LEGACY_KEY_ACCUMULATED_MS, 0L).coerceAtLeast(0L),
            bootStartElapsedMs = prefs.getLong(LEGACY_KEY_BOOT_START_ELAPSED_MS, 0L).coerceAtLeast(0L),
            startedBootCount = prefs.getInt(LEGACY_KEY_STARTED_BOOT_COUNT, 0),
            lastObservedElapsedMs = prefs.getLong(LEGACY_KEY_LAST_OBSERVED_ELAPSED_MS, 0L).coerceAtLeast(0L),
            tamperFlagged = prefs.getBoolean(LEGACY_KEY_TAMPER_FLAGGED, false) || rawRequiredMs < minRequiredMs,
        )
        save(record)
        return record
    }

    @Synchronized
    override fun save(record: CooldownLockRecord) {
        val json = JSONObject().apply {
            put(FIELD_ACTION, record.action.name)
            put(FIELD_REQUIRED_MS, record.requiredDurationMs)
            put(FIELD_ACCUMULATED_MS, record.accumulatedBeforeCurrentBootMs)
            put(FIELD_BOOT_START_ELAPSED_MS, record.bootStartElapsedMs)
            put(FIELD_STARTED_BOOT_COUNT, record.startedBootCount)
            put(FIELD_LAST_OBSERVED_ELAPSED_MS, record.lastObservedElapsedMs)
            put(FIELD_TAMPER_FLAGGED, record.tamperFlagged)
            put(FIELD_MISSED_BOOT_GAPS, record.accumulatedMissedBootGaps)
            if (record.startedNtpUtcMs != null) {
                put(FIELD_STARTED_NTP_UTC_MS, record.startedNtpUtcMs)
            }
        }
        val encrypted = cipher.encrypt(json.toString())
        prefs.edit()
            .clear()
            .putString(KEY_ENCRYPTED_PAYLOAD, encrypted)
            .commit()
    }

    @Synchronized
    override fun clear() {
        prefs.edit().clear().commit()
    }

    private fun deserializeOrFailClosed(plaintext: String): CooldownLockRecord {
        return runCatching {
            val json = JSONObject(plaintext)
            val action = CooldownProtectedAction.valueOf(json.getString(FIELD_ACTION))
            val minRequiredMs = CooldownLockManager.MIN_COOLDOWN_HOURS.toLong() * CooldownLockManager.MILLIS_PER_HOUR
            val rawRequiredMs = json.optLong(FIELD_REQUIRED_MS, -1L)
            val corruptedRequired = rawRequiredMs < minRequiredMs
            val requiredMs = if (corruptedRequired) minRequiredMs else rawRequiredMs
            val startedNtp = if (json.has(FIELD_STARTED_NTP_UTC_MS) && !json.isNull(FIELD_STARTED_NTP_UTC_MS)) {
                json.getLong(FIELD_STARTED_NTP_UTC_MS)
            } else {
                null
            }
            CooldownLockRecord(
                action = action,
                requiredDurationMs = requiredMs,
                accumulatedBeforeCurrentBootMs = json.optLong(FIELD_ACCUMULATED_MS, 0L).coerceAtLeast(0L),
                bootStartElapsedMs = json.optLong(FIELD_BOOT_START_ELAPSED_MS, 0L).coerceAtLeast(0L),
                startedBootCount = json.optInt(FIELD_STARTED_BOOT_COUNT, 0),
                lastObservedElapsedMs = json.optLong(FIELD_LAST_OBSERVED_ELAPSED_MS, 0L).coerceAtLeast(0L),
                tamperFlagged = json.optBoolean(FIELD_TAMPER_FLAGGED, false) || corruptedRequired,
                accumulatedMissedBootGaps = json.optInt(FIELD_MISSED_BOOT_GAPS, 0).coerceAtLeast(0),
                startedNtpUtcMs = startedNtp,
            )
        }.getOrElse { failClosedCorruptedRecord() }
    }

    private fun failClosedCorruptedRecord(): CooldownLockRecord = CooldownLockRecord(
        action = CooldownProtectedAction.WEAKEN_SHIELD,
        requiredDurationMs = CooldownLockManager.MIN_COOLDOWN_HOURS.toLong() * CooldownLockManager.MILLIS_PER_HOUR,
        accumulatedBeforeCurrentBootMs = 0L,
        bootStartElapsedMs = 0L,
        startedBootCount = Int.MAX_VALUE,
        lastObservedElapsedMs = 0L,
        tamperFlagged = true,
    )

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_cooldown_lock_store"
        internal const val KEY_ENCRYPTED_PAYLOAD = "enc_payload_v1"

        private const val FIELD_ACTION = "action"
        private const val FIELD_REQUIRED_MS = "required_ms"
        private const val FIELD_ACCUMULATED_MS = "accumulated_ms"
        private const val FIELD_BOOT_START_ELAPSED_MS = "boot_start_elapsed_ms"
        private const val FIELD_STARTED_BOOT_COUNT = "started_boot_count"
        private const val FIELD_LAST_OBSERVED_ELAPSED_MS = "last_observed_elapsed_ms"
        private const val FIELD_TAMPER_FLAGGED = "tamper_flagged"
        private const val FIELD_MISSED_BOOT_GAPS = "missed_boot_gaps"
        private const val FIELD_STARTED_NTP_UTC_MS = "started_ntp_utc_ms"

        private const val LEGACY_KEY_ACTION = "action"
        private const val LEGACY_KEY_REQUIRED_MS = "required_ms"
        private const val LEGACY_KEY_ACCUMULATED_MS = "accumulated_ms"
        private const val LEGACY_KEY_BOOT_START_ELAPSED_MS = "boot_start_elapsed_ms"
        private const val LEGACY_KEY_STARTED_BOOT_COUNT = "started_boot_count"
        private const val LEGACY_KEY_LAST_OBSERVED_ELAPSED_MS = "last_observed_elapsed_ms"
        private const val LEGACY_KEY_TAMPER_FLAGGED = "tamper_flagged"
    }
}

/**
 * Stateful anti-tamper cooldown manager enforcing 24-72h waiting windows
 * strictly via [MonotonicClockProvider] (elapsedRealtime + BOOT_COUNT) + silent [NtpTimeVerifier]
 * — never wall clock (ADR-005).
 */
class CooldownLockManager(
    private val store: CooldownLockStore,
    private val clockProvider: MonotonicClockProvider,
    private val ntpVerifier: NtpTimeVerifier = OfflineNtpTimeVerifier,
) {
    private val stateLock = Any()

    fun requestUnlock(
        action: CooldownProtectedAction,
        durationHours: Int = DEFAULT_COOLDOWN_HOURS,
    ): CooldownLockStatus {
        require(durationHours in MIN_COOLDOWN_HOURS..MAX_COOLDOWN_HOURS) {
            "Cooldown duration must be between $MIN_COOLDOWN_HOURS and $MAX_COOLDOWN_HOURS hours"
        }

        // Perform network NTP lookup outside stateLock so concurrent callers are never blocked.
        val ntpNow = fetchNtpUtcSafe()
        synchronized(stateLock) {
            val existing = store.load()
            if (existing != null) {
                // Never allow shortening or resetting an active cooldown lock to bypass waiting.
                return inspectStatusLocked(ntpNow)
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
                accumulatedMissedBootGaps = 0,
                startedNtpUtcMs = ntpNow,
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
    }

    fun inspectStatus(): CooldownLockStatus {
        val hasPending = synchronized(stateLock) { store.load() != null }
        if (!hasPending) return CooldownLockStatus.Idle

        // Query SNTP outside stateLock to avoid holding the lock during UDP/DNS I/O.
        val ntpNow = fetchNtpUtcSafe()
        return synchronized(stateLock) {
            inspectStatusLocked(ntpNow)
        }
    }

    private fun inspectStatusLocked(ntpNow: Long?): CooldownLockStatus {
        val record = store.load() ?: return CooldownLockStatus.Idle
        val now = clockProvider.currentSnapshot()

        // Evaluate BEFORE checkpointing so reboot jumps (now.bootCount > record.startedBootCount)
        // accurately report missedBootGaps instead of being zeroed out.
        val preCheckpointEval = CooldownEvaluator.evaluate(
            requiredDurationMs = record.requiredDurationMs,
            accumulatedBeforeCurrentBootMs = record.accumulatedBeforeCurrentBootMs,
            bootStartElapsedMs = record.bootStartElapsedMs,
            now = now,
            startedBootCount = record.startedBootCount,
        )

        val totalMissedBootGaps = saturatingAddInt(
            record.accumulatedMissedBootGaps,
            preCheckpointEval.missedBootGaps,
        )

        val checkpointed = checkpointRecord(
            record = record,
            now = now,
            totalMissedBootGaps = totalMissedBootGaps,
        )

        val evaluation = CooldownEvaluator.evaluate(
            requiredDurationMs = checkpointed.requiredDurationMs,
            accumulatedBeforeCurrentBootMs = checkpointed.accumulatedBeforeCurrentBootMs,
            bootStartElapsedMs = checkpointed.bootStartElapsedMs,
            now = now,
            startedBootCount = checkpointed.startedBootCount,
        )

        val localClaimedElapsedMs = (checkpointed.requiredDurationMs - evaluation.remainingMillis)
            .coerceAtLeast(0L)
        val ntpTamper = checkSilentNtpTamper(
            record = checkpointed,
            currentNtp = ntpNow,
            localClaimedElapsedMs = localClaimedElapsedMs,
        )

        // If lock started while offline (startedNtpUtcMs == null) and NTP is now reachable,
        // backfill a conservative NTP baseline so future checks still enforce NTP monotonicity.
        val withNtpBaseline = if (checkpointed.startedNtpUtcMs == null && ntpNow != null) {
            checkpointed.copy(startedNtpUtcMs = ntpNow - localClaimedElapsedMs)
        } else {
            checkpointed
        }

        val anyTamper = withNtpBaseline.tamperFlagged ||
            preCheckpointEval.tamperDetected ||
            evaluation.tamperDetected ||
            ntpTamper

        val finalRecord = if (anyTamper && !withNtpBaseline.tamperFlagged) {
            withNtpBaseline.copy(tamperFlagged = true)
        } else {
            withNtpBaseline
        }
        if (finalRecord != record) {
            store.save(finalRecord)
        }

        return if (evaluation.remainingMillis == 0L && !anyTamper) {
            CooldownLockStatus.ReadyToApply(
                action = finalRecord.action,
                missedBootGaps = totalMissedBootGaps,
            )
        } else {
            val effectiveRemaining = if (anyTamper) {
                maxOf(evaluation.remainingMillis, finalRecord.requiredDurationMs)
            } else {
                evaluation.remainingMillis
            }
            CooldownLockStatus.Locked(
                action = finalRecord.action,
                remainingMillis = effectiveRemaining,
                requiredDurationMillis = finalRecord.requiredDurationMs,
                tamperDetected = anyTamper,
                missedBootGaps = totalMissedBootGaps,
            )
        }
    }

    /**
     * Safe direction: cancelling a clean pending weakening request is immediate.
     * However, if tampering was detected on the active lock, refuses to wipe tamper evidence
     * and returns `false` so an attacker cannot erase a tamper flag via cancel + re-request.
     */
    fun cancelPendingRequest(): Boolean = synchronized(stateLock) {
        val existing = store.load() ?: return@synchronized true
        if (existing.tamperFlagged) {
            return@synchronized false
        }
        store.clear()
        true
    }

    /**
     * Consumes a completed cooldown lock only if waiting time reached zero without tampering.
     */
    fun consumeReadyUnlock(): CooldownProtectedAction? {
        val hasPending = synchronized(stateLock) { store.load() != null }
        if (!hasPending) return null
        val ntpNow = fetchNtpUtcSafe()
        return synchronized(stateLock) {
            val status = inspectStatusLocked(ntpNow)
            if (status is CooldownLockStatus.ReadyToApply) {
                store.clear()
                status.action
            } else {
                null
            }
        }
    }

    private fun fetchNtpUtcSafe(): Long? {
        val isMainThread = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
        if (isMainThread) return null
        return runCatching { ntpVerifier.fetchCurrentNtpUtcMs() }.getOrNull()
    }

    private fun checkSilentNtpTamper(
        record: CooldownLockRecord,
        currentNtp: Long?,
        localClaimedElapsedMs: Long,
    ): Boolean {
        val baselineNtp = record.startedNtpUtcMs ?: return false
        val verifiedNtp = currentNtp ?: return false
        if (verifiedNtp < baselineNtp - NTP_DRIFT_TOLERANCE_MS) {
            return true
        }
        val ntpElapsedMs = (verifiedNtp - baselineNtp).coerceAtLeast(0L)
        return localClaimedElapsedMs > ntpElapsedMs + NTP_DRIFT_TOLERANCE_MS
    }

    private fun checkpointRecord(
        record: CooldownLockRecord,
        now: MonotonicClockSnapshot,
        totalMissedBootGaps: Int,
    ): CooldownLockRecord {
        if (!now.bootCountAvailable) {
            if (now.elapsedRealtimeMs < 0L) {
                return record.copy(tamperFlagged = true, accumulatedMissedBootGaps = totalMissedBootGaps)
            }
            return if (now.elapsedRealtimeMs < record.lastObservedElapsedMs) {
                // On devices without BOOT_COUNT, elapsedRealtime dropping below lastObservedElapsedMs
                // indicates a reboot: bank prior boot uptime instead of triggering a false-positive tamper lock.
                val previousBootContribution =
                    (record.lastObservedElapsedMs - record.bootStartElapsedMs).coerceAtLeast(0L)
                val newAccumulated = saturatingAdd(
                    record.accumulatedBeforeCurrentBootMs,
                    previousBootContribution,
                )
                record.copy(
                    accumulatedBeforeCurrentBootMs = newAccumulated,
                    bootStartElapsedMs = 0L,
                    lastObservedElapsedMs = now.elapsedRealtimeMs,
                    accumulatedMissedBootGaps = totalMissedBootGaps,
                )
            } else {
                record.copy(
                    lastObservedElapsedMs = now.elapsedRealtimeMs,
                    accumulatedMissedBootGaps = totalMissedBootGaps,
                )
            }
        }
        return when {
            now.bootCount < record.startedBootCount -> {
                record.copy(tamperFlagged = true, accumulatedMissedBootGaps = totalMissedBootGaps)
            }
            now.bootCount == record.startedBootCount -> {
                if (now.elapsedRealtimeMs < record.lastObservedElapsedMs) {
                    record.copy(tamperFlagged = true, accumulatedMissedBootGaps = totalMissedBootGaps)
                } else {
                    record.copy(
                        lastObservedElapsedMs = now.elapsedRealtimeMs,
                        accumulatedMissedBootGaps = totalMissedBootGaps,
                    )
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
                    accumulatedMissedBootGaps = totalMissedBootGaps,
                )
            }
        }
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        if (a > Long.MAX_VALUE - b) return Long.MAX_VALUE
        return a + b
    }

    private fun saturatingAddInt(a: Int, b: Int): Int {
        if (a > Int.MAX_VALUE - b) return Int.MAX_VALUE
        return a + b
    }

    companion object {
        const val MIN_COOLDOWN_HOURS: Int = 24
        const val DEFAULT_COOLDOWN_HOURS: Int = 24
        const val MAX_COOLDOWN_HOURS: Int = 72
        const val MILLIS_PER_HOUR: Long = 60L * 60L * 1000L
        const val NTP_DRIFT_TOLERANCE_MS: Long = 5L * 60L * 1000L

        fun create(
            context: Context,
            ntpVerifier: NtpTimeVerifier = SntpTimeVerifier(),
        ): CooldownLockManager = CooldownLockManager(
            store = SharedPrefsCooldownLockStore(context),
            clockProvider = AndroidMonotonicClockProvider(context),
            ntpVerifier = ntpVerifier,
        )
    }
}
