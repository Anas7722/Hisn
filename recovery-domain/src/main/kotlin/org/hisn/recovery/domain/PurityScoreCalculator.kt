package org.hisn.recovery.domain

/**
 * Computes the compassionate rolling Purity Score (نسبة النقاء) over a window of days.
 * Never resets cumulative progress to zero on a single slip (AGENTS.md invariant).
 */
object PurityScoreCalculator {

    const val DEFAULT_WINDOW_DAYS: Int = 30
    const val EXTENDED_WINDOW_DAYS: Int = 90

    /**
     * @param cleanDays Number of clean days within [windowDays].
     * @param windowDays Rolling window length (e.g., 30 or 90 days). Must be > 0.
     * @return Rolling purity percentage clamped to [0, 100].
     */
    fun calculatePercentage(cleanDays: Int, windowDays: Int = DEFAULT_WINDOW_DAYS): Int {
        require(windowDays > 0) { "windowDays must be positive" }
        val boundedClean = cleanDays.coerceIn(0, windowDays)
        return ((boundedClean.toDouble() / windowDays.toDouble()) * 100.0).toInt()
    }
}
