package org.hisn.core.engine

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * Enforces the exclusive Android 8.0–15 (API 26–35) platform support contract (ADR-001).
 */
object SupportedApiRange {
    const val MIN_SDK: Int = 26
    const val MAX_SDK: Int = 35

    fun isSupported(sdkInt: Int): Boolean = sdkInt in MIN_SDK..MAX_SDK
}

/**
 * Snapshot from a tamper-resistant monotonic clock (never wall-clock System.currentTimeMillis).
 *
 * [bootCountAvailable] is false if [Settings.Global.BOOT_COUNT] could not be read on the device,
 * preventing false-positive boot-count regression alerts against a persisted bootCount > 0.
 */
data class MonotonicClockSnapshot(
    val elapsedRealtimeMs: Long,
    val bootCount: Int,
    val bootCountAvailable: Boolean = true,
)

interface MonotonicClockProvider {
    fun currentSnapshot(): MonotonicClockSnapshot
}

/**
 * Android implementation of [MonotonicClockProvider] backed by [SystemClock.elapsedRealtime]
 * and [Settings.Global.BOOT_COUNT] (ADR-005). Never reads wall-clock time.
 */
class AndroidMonotonicClockProvider(
    context: Context,
) : MonotonicClockProvider {
    private val appContext = context.applicationContext

    override fun currentSnapshot(): MonotonicClockSnapshot {
        val rawBootCount = runCatching {
            Settings.Global.getInt(
                appContext.contentResolver,
                Settings.Global.BOOT_COUNT,
                BOOT_COUNT_UNAVAILABLE,
            )
        }.getOrDefault(BOOT_COUNT_UNAVAILABLE)

        val available = rawBootCount >= 0
        return MonotonicClockSnapshot(
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            bootCount = if (available) rawBootCount else 0,
            bootCountAvailable = available,
        )
    }

    companion object {
        private const val BOOT_COUNT_UNAVAILABLE = -1
    }
}

/**
 * Detailed cooldown evaluation result including tamper and multi-reboot gap detection.
 */
data class CooldownEvaluation(
    val remainingMillis: Long,
    val tamperDetected: Boolean,
    val missedBootGaps: Int,
)

/**
 * Evaluates cooldown lock progress using monotonic time + boot count (ADR-005).
 */
object CooldownEvaluator {
    fun evaluate(
        requiredDurationMs: Long,
        accumulatedBeforeCurrentBootMs: Long,
        bootStartElapsedMs: Long,
        now: MonotonicClockSnapshot,
        startedBootCount: Int,
    ): CooldownEvaluation {
        require(requiredDurationMs >= 0L) { "requiredDurationMs must be non-negative" }
        val safeAccumulated = accumulatedBeforeCurrentBootMs.coerceAtLeast(0L)

        // If BOOT_COUNT is unreadable on this ROM, never fire a false boot-count regression,
        // and fail closed if elapsedRealtime regressed below bootStartElapsedMs.
        if (!now.bootCountAvailable) {
            if (now.elapsedRealtimeMs < bootStartElapsedMs) {
                return CooldownEvaluation(
                    remainingMillis = requiredDurationMs,
                    tamperDetected = true,
                    missedBootGaps = 0,
                )
            }
            val elapsed = (now.elapsedRealtimeMs - bootStartElapsedMs).coerceAtLeast(0L)
            val totalElapsed = saturatingAdd(safeAccumulated, elapsed)
            return CooldownEvaluation(
                remainingMillis = (requiredDurationMs - totalElapsed).coerceAtLeast(0L),
                tamperDetected = false,
                missedBootGaps = 0,
            )
        }

        // Boot count regression indicates tampering or state corruption: never credit elapsed time.
        if (now.bootCount < startedBootCount) {
            return CooldownEvaluation(
                remainingMillis = requiredDurationMs,
                tamperDetected = true,
                missedBootGaps = 0,
            )
        }

        if (now.bootCount == startedBootCount) {
            if (now.elapsedRealtimeMs < bootStartElapsedMs) {
                // Fail-closed: never return 0L (unlockable) when tampering is detected,
                // even if safeAccumulated >= requiredDurationMs.
                return CooldownEvaluation(
                    remainingMillis = requiredDurationMs,
                    tamperDetected = true,
                    missedBootGaps = 0,
                )
            }
            val elapsedInBoot = now.elapsedRealtimeMs - bootStartElapsedMs
            val totalElapsed = saturatingAdd(safeAccumulated, elapsedInBoot)
            return CooldownEvaluation(
                remainingMillis = (requiredDurationMs - totalElapsed).coerceAtLeast(0L),
                tamperDetected = false,
                missedBootGaps = 0,
            )
        }

        // Subsequent boot(s): track any intermediate reboot gaps where uptime was not recorded.
        val missedGaps = (now.bootCount - startedBootCount - 1).coerceAtLeast(0)
        val elapsedInCurrentBoot = now.elapsedRealtimeMs.coerceAtLeast(0L)
        val totalElapsed = saturatingAdd(safeAccumulated, elapsedInCurrentBoot)
        return CooldownEvaluation(
            remainingMillis = (requiredDurationMs - totalElapsed).coerceAtLeast(0L),
            tamperDetected = false,
            missedBootGaps = missedGaps,
        )
    }

    @Deprecated(
        message = "Use evaluate() so tamperDetected and missedBootGaps are never silently discarded.",
        replaceWith = ReplaceWith("evaluate(requiredDurationMs, accumulatedBeforeCurrentBootMs, bootStartElapsedMs, now, startedBootCount)"),
    )
    fun remainingMillis(
        requiredDurationMs: Long,
        accumulatedBeforeCurrentBootMs: Long,
        bootStartElapsedMs: Long,
        now: MonotonicClockSnapshot,
        startedBootCount: Int,
    ): Long = evaluate(
        requiredDurationMs = requiredDurationMs,
        accumulatedBeforeCurrentBootMs = accumulatedBeforeCurrentBootMs,
        bootStartElapsedMs = bootStartElapsedMs,
        now = now,
        startedBootCount = startedBootCount,
    ).remainingMillis

    private fun saturatingAdd(a: Long, b: Long): Long {
        if (a > Long.MAX_VALUE - b) return Long.MAX_VALUE
        return a + b
    }
}
