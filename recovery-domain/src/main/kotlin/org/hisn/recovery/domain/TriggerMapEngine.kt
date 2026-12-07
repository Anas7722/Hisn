package org.hisn.recovery.domain

/**
 * Pure Kotlin local Trigger Map & proactive recommendation engine (FR-09).
 * Zero cloud transmission — all pattern analysis runs strictly on-device.
 */
enum class TriggerEmotion {
    LONELINESS,
    BOREDOM,
    STRESS,
    FATIGUE,
    ANGER,
    SADNESS,
    INSOMNIA,
}

enum class TriggerSourceCategory {
    SHORT_VIDEO_FEED,
    SOCIAL_MEDIA,
    MESSAGING_APP,
    WEB_BROWSER,
    LOCAL_MEDIA,
    LATE_NIGHT_IDLE,
}

enum class TriggerOutcome {
    URGE_OVERCOME,
    USED_RESCUE_90S,
    SLIP_OCCURRED,
}

enum class TriggerTimeBucket {
    LATE_NIGHT,     // 23:00 - 04:59
    EARLY_MORNING,  // 05:00 - 08:59
    DAYTIME,        // 09:00 - 17:59
    EVENING,        // 18:00 - 22:59
}

enum class ProactiveRecommendation {
    ENABLE_DARK_HOURS_LOCKDOWN,
    ENABLE_GRAYSCALE_SHIELD,
    PREPARE_DOPAMINE_ALTERNATIVES,
    USE_RESCUE_BREATHING_90S,
    STRENGTHEN_NETWORK_SHIELD,
}

data class TriggerLogEntry(
    val epochDay: Long,
    val hourOfDay: Int,
    val emotion: TriggerEmotion,
    val source: TriggerSourceCategory,
    val outcome: TriggerOutcome,
) {
    init {
        require(hourOfDay in 0..23) { "hourOfDay must be in 0..23, got $hourOfDay" }
    }
}

data class TriggerInsightReport(
    val totalEntries: Int,
    val urgesOvercomeCount: Int,
    val slipsCount: Int,
    val resistanceRatePercent: Int,
    val dominantTimeBucket: TriggerTimeBucket?,
    val dominantEmotion: TriggerEmotion?,
    val dominantSource: TriggerSourceCategory?,
    val recommendations: List<ProactiveRecommendation>,
)

object TriggerMapEngine {

    fun bucketForHour(hourOfDay: Int): TriggerTimeBucket {
        require(hourOfDay in 0..23) { "hourOfDay must be in 0..23, got $hourOfDay" }
        return when (hourOfDay) {
            23, in 0..4 -> TriggerTimeBucket.LATE_NIGHT
            in 5..8 -> TriggerTimeBucket.EARLY_MORNING
            in 9..17 -> TriggerTimeBucket.DAYTIME
            else -> TriggerTimeBucket.EVENING
        }
    }

    fun analyze(entries: List<TriggerLogEntry>): TriggerInsightReport {
        if (entries.isEmpty()) {
            return TriggerInsightReport(
                totalEntries = 0,
                urgesOvercomeCount = 0,
                slipsCount = 0,
                resistanceRatePercent = 100,
                dominantTimeBucket = null,
                dominantEmotion = null,
                dominantSource = null,
                recommendations = emptyList(),
            )
        }

        val total = entries.size
        val overcome = entries.count {
            it.outcome == TriggerOutcome.URGE_OVERCOME || it.outcome == TriggerOutcome.USED_RESCUE_90S
        }
        val slips = entries.count { it.outcome == TriggerOutcome.SLIP_OCCURRED }
        val resistancePercent = ((overcome.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)

        val dominantBucket = selectDominant(entries) { bucketForHour(it.hourOfDay) }
        val dominantEmotion = selectDominant(entries) { it.emotion }
        val dominantSource = selectDominant(entries) { it.source }

        val recommendations = buildRecommendations(
            entries = entries,
            dominantBucket = dominantBucket,
            dominantEmotion = dominantEmotion,
            dominantSource = dominantSource,
        )

        return TriggerInsightReport(
            totalEntries = total,
            urgesOvercomeCount = overcome,
            slipsCount = slips,
            resistanceRatePercent = resistancePercent,
            dominantTimeBucket = dominantBucket,
            dominantEmotion = dominantEmotion,
            dominantSource = dominantSource,
            recommendations = recommendations,
        )
    }

    private fun buildRecommendations(
        entries: List<TriggerLogEntry>,
        dominantBucket: TriggerTimeBucket?,
        dominantEmotion: TriggerEmotion?,
        dominantSource: TriggerSourceCategory?,
    ): List<ProactiveRecommendation> {
        val result = LinkedHashSet<ProactiveRecommendation>()

        if (dominantBucket == TriggerTimeBucket.LATE_NIGHT ||
            entries.any { it.source == TriggerSourceCategory.LATE_NIGHT_IDLE }
        ) {
            result += ProactiveRecommendation.ENABLE_DARK_HOURS_LOCKDOWN
        }

        if (dominantSource == TriggerSourceCategory.SHORT_VIDEO_FEED ||
            dominantSource == TriggerSourceCategory.SOCIAL_MEDIA ||
            dominantSource == TriggerSourceCategory.LOCAL_MEDIA
        ) {
            result += ProactiveRecommendation.ENABLE_GRAYSCALE_SHIELD
        }

        if (dominantSource == TriggerSourceCategory.WEB_BROWSER ||
            dominantSource == TriggerSourceCategory.MESSAGING_APP
        ) {
            result += ProactiveRecommendation.STRENGTHEN_NETWORK_SHIELD
        }

        if (dominantEmotion == TriggerEmotion.BOREDOM ||
            dominantEmotion == TriggerEmotion.LONELINESS
        ) {
            result += ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES
        }

        if (dominantEmotion == TriggerEmotion.STRESS ||
            dominantEmotion == TriggerEmotion.ANGER ||
            dominantEmotion == TriggerEmotion.INSOMNIA ||
            dominantEmotion == TriggerEmotion.FATIGUE ||
            dominantEmotion == TriggerEmotion.SADNESS
        ) {
            result += ProactiveRecommendation.USE_RESCUE_BREATHING_90S
        }

        if (result.isEmpty()) {
            result += ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES
        }

        return result.toList()
    }

    /**
     * Selects the highest-frequency key; ties break deterministically toward the most recent
     * entry (latest epochDay, then latest hourOfDay, then latest list position).
     */
    private fun <K> selectDominant(
        entries: List<TriggerLogEntry>,
        selector: (TriggerLogEntry) -> K,
    ): K? {
        if (entries.isEmpty()) return null
        val counts = LinkedHashMap<K, Int>()
        val latestOrder = HashMap<K, Long>()
        entries.forEachIndexed { index, entry ->
            val key = selector(entry)
            counts[key] = (counts[key] ?: 0) + 1
            val recency = (entry.epochDay shl 16) + (entry.hourOfDay.toLong() shl 8) + index.toLong()
            val prev = latestOrder[key]
            if (prev == null || recency > prev) {
                latestOrder[key] = recency
            }
        }
        return counts.entries.maxWithOrNull(
            compareBy<Map.Entry<K, Int>> { it.value }
                .thenBy { latestOrder[it.key] ?: Long.MIN_VALUE },
        )?.key
    }
}
