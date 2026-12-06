package org.hisn.recovery.domain

data class DailyPurityRecord(
    val epochDay: Long,
    val isClean: Boolean,
    val slipCount: Int = 0,
    val urgesOvercome: Int = 0,
) {
    init {
        require(slipCount >= 0) { "slipCount must be non-negative" }
        require(urgesOvercome >= 0) { "urgesOvercome must be non-negative" }
    }
}

enum class PurityCompassionTier {
    STEADY,
    RECOVERING_STRONG,
    BUILDING_MOMENTUM,
    FRESH_START,
}

data class PuritySummary(
    val window30Percent: Int,
    val window90Percent: Int,
    val cleanDaysIn30: Int,
    val trackedDaysIn30: Int,
    val cleanDaysIn90: Int,
    val trackedDaysIn90: Int,
    val totalUrgesOvercome: Int,
    val compassionTier: PurityCompassionTier,
)

/**
 * Computes the compassionate rolling Purity Score (نسبة النقاء) over 30-day and 90-day windows.
 * Never resets cumulative progress to zero on a single slip (AGENTS.md invariant, FR-08).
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

    fun evaluateRollingSummary(
        records: List<DailyPurityRecord>,
        todayEpochDay: Long,
    ): PuritySummary {
        // Deduplicate by epochDay (latest entry wins for a given day).
        val byDay = LinkedHashMap<Long, DailyPurityRecord>()
        for (record in records) {
            if (record.epochDay <= todayEpochDay) {
                byDay[record.epochDay] = record
            }
        }

        val start30 = todayEpochDay - (DEFAULT_WINDOW_DAYS - 1)
        val start90 = todayEpochDay - (EXTENDED_WINDOW_DAYS - 1)

        val records30 = byDay.values.filter { it.epochDay >= start30 }
        val records90 = byDay.values.filter { it.epochDay >= start90 }

        val clean30 = records30.count { it.isClean }
        val tracked30 = records30.size
        val percent30 = if (tracked30 == 0) 100 else calculatePercentage(clean30, tracked30)

        val clean90 = records90.count { it.isClean }
        val tracked90 = records90.size
        val percent90 = if (tracked90 == 0) 100 else calculatePercentage(clean90, tracked90)

        val totalUrgesOvercome = byDay.values.sumOf { it.urgesOvercome }

        val tier = when {
            tracked30 == 0 -> PurityCompassionTier.FRESH_START
            percent30 >= 85 -> PurityCompassionTier.STEADY
            percent30 >= 60 -> PurityCompassionTier.RECOVERING_STRONG
            else -> PurityCompassionTier.BUILDING_MOMENTUM
        }

        return PuritySummary(
            window30Percent = percent30,
            window90Percent = percent90,
            cleanDaysIn30 = clean30,
            trackedDaysIn30 = tracked30,
            cleanDaysIn90 = clean90,
            trackedDaysIn90 = tracked90,
            totalUrgesOvercome = totalUrgesOvercome,
            compassionTier = tier,
        )
    }
}
