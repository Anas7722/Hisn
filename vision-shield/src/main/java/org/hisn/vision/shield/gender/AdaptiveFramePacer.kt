package org.hisn.vision.shield.gender

/**
 * Monotonic-time adaptive frame pacer (`2-5 FPS` during motion/video, `0 FPS` AI inference on
 * static screens) to enforce `< 8%` per-hour battery overhead (ROADMAP Phase 3).
 */
class AdaptiveFramePacer(
    private val minIntervalMs: Long = 200L, // 5 FPS upper cap
    private val activeIntervalMs: Long = 250L, // 4 FPS active playback
    private val idleBackoffIntervalMs: Long = 500L, // 2 FPS probe when static
    private val staticSleepThresholdFrames: Int = 6,
) {
    private var lastProcessedElapsedMs: Long = Long.MIN_VALUE
    private var consecutiveStaticFrames: Int = 0

    @Synchronized
    fun shouldProcessFrame(nowElapsedMs: Long): Boolean {
        if (lastProcessedElapsedMs == Long.MIN_VALUE) {
            lastProcessedElapsedMs = nowElapsedMs
            return true
        }
        val elapsed = nowElapsedMs - lastProcessedElapsedMs
        val requiredInterval = currentRequiredIntervalMs()
        if (elapsed < requiredInterval) return false
        lastProcessedElapsedMs = nowElapsedMs
        return true
    }

    @Synchronized
    fun currentRequiredIntervalMs(): Long = when {
        consecutiveStaticFrames >= staticSleepThresholdFrames -> idleBackoffIntervalMs
        else -> maxOf(minIntervalMs, activeIntervalMs)
    }

    @Synchronized
    fun recordFrameMotion(hasChanged: Boolean) {
        if (hasChanged) {
            consecutiveStaticFrames = 0
        } else {
            consecutiveStaticFrames = (consecutiveStaticFrames + 1).coerceAtMost(1_000)
        }
    }

    @Synchronized
    fun isInStaticBackoff(): Boolean = consecutiveStaticFrames >= staticSleepThresholdFrames

    @Synchronized
    fun reset() {
        lastProcessedElapsedMs = Long.MIN_VALUE
        consecutiveStaticFrames = 0
    }
}
