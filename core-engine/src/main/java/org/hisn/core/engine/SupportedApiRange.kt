package org.hisn.core.engine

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
 * Evaluates cooldown lock progress using monotonic time + boot count (ADR-005).
 */
object CooldownEvaluator {
    fun remainingMillis(
        requiredDurationMs: Long,
        accumulatedBeforeCurrentBootMs: Long,
        bootStartElapsedMs: Long,
        now: MonotonicClockSnapshot,
        startedBootCount: Int,
    ): Long {
        require(requiredDurationMs >= 0L) { "requiredDurationMs must be non-negative" }
        val elapsedInCurrentBoot = if (now.bootCount == startedBootCount) {
            (now.elapsedRealtimeMs - bootStartElapsedMs).coerceAtLeast(0L)
        } else {
            now.elapsedRealtimeMs.coerceAtLeast(0L)
        }
        val totalElapsed = accumulatedBeforeCurrentBootMs.coerceAtLeast(0L) + elapsedInCurrentBoot
        return (requiredDurationMs - totalElapsed).coerceAtLeast(0L)
    }
}
