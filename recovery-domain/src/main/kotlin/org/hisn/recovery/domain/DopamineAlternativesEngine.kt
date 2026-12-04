package org.hisn.recovery.domain

/**
 * Pure Kotlin personal Dopamine Alternatives engine (FR-10).
 * Prepared during moments of clarity and surfaced immediately on Emergency Rescue.
 */
enum class DopamineCategory {
    SPIRITUAL,
    PHYSICAL,
    SOCIAL,
    ENVIRONMENT_CHANGE,
    CUSTOM,
}

enum class DefaultDopaminePreset(val category: DopamineCategory) {
    QURAN_RECITATION(DopamineCategory.SPIRITUAL),
    WUDU_AND_TWO_RAKAAT(DopamineCategory.SPIRITUAL),
    BRISK_WALK_5_MIN(DopamineCategory.PHYSICAL),
    CALL_TRUSTED_FRIEND(DopamineCategory.SOCIAL),
    COLD_WATER_LEAVE_ROOM(DopamineCategory.ENVIRONMENT_CHANGE),
    DHIKR_ISTIGHFAR(DopamineCategory.SPIRITUAL),
}

data class DopamineAlternativeItem(
    val id: Long,
    val preset: DefaultDopaminePreset?,
    val customTitle: String?,
    val category: DopamineCategory,
    val isCustom: Boolean,
    val sortOrder: Int,
    val usageCount: Int = 0,
    val isActive: Boolean = true,
) {
    init {
        require(preset != null || !customTitle.isNullOrBlank()) {
            "Alternative item must have either a preset or a non-blank customTitle"
        }
    }
}

object DopamineAlternativesEngine {

    fun defaultPresets(): List<DopamineAlternativeItem> {
        return DefaultDopaminePreset.entries.mapIndexed { index, preset ->
            DopamineAlternativeItem(
                id = (index + 1).toLong(),
                preset = preset,
                customTitle = null,
                category = preset.category,
                isCustom = false,
                sortOrder = index + 1,
                usageCount = 0,
                isActive = true,
            )
        }
    }

    /**
     * Selects up to [maxCount] active alternatives for the 90s Emergency Rescue screen:
     * prioritizes user-crafted custom alternatives prepared in clarity, then fills remaining
     * slots with diverse categories from built-in presets.
     */
    fun selectForEmergencyRescue(
        items: List<DopamineAlternativeItem>,
        maxCount: Int = 3,
    ): List<DopamineAlternativeItem> {
        require(maxCount >= 0) { "maxCount must be non-negative" }
        if (maxCount == 0) return emptyList()

        val active = items.filter { it.isActive }
            .sortedWith(compareByDescending<DopamineAlternativeItem> { it.isCustom }.thenBy { it.sortOrder }.thenBy { it.id })
        if (active.size <= maxCount) return active

        val selected = mutableListOf<DopamineAlternativeItem>()
        val usedCategories = HashSet<DopamineCategory>()

        // Pass 1: prioritize custom alternatives
        for (item in active) {
            if (selected.size >= maxCount) break
            if (item.isCustom) {
                selected += item
                usedCategories += item.category
            }
        }

        // Pass 2: diversify categories for remaining slots
        for (item in active) {
            if (selected.size >= maxCount) break
            if (item !in selected && item.category !in usedCategories) {
                selected += item
                usedCategories += item.category
            }
        }

        // Pass 3: fill any remaining slots by sort order
        for (item in active) {
            if (selected.size >= maxCount) break
            if (item !in selected) {
                selected += item
            }
        }

        return selected
    }
}
