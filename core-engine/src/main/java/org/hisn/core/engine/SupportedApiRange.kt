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
 */
data class MonotonicClockSnapshot(
    val elapsedRealtimeMs: Long,
    val bootCount: Int,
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
        val bootCount = Settings.Global.getInt(
            appContext.contentResolver,
            Settings.Global.BOOT_COUNT,
            0,
        )
        return MonotonicClockSnapshot(
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            bootCount = bootCount,
        )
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
                return CooldownEvaluation(
                    remainingMillis = (requiredDurationMs - safeAccumulated).coerceAtLeast(0L),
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
