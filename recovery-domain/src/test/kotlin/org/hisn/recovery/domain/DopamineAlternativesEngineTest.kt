package org.hisn.recovery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DopamineAlternativesEngineTest {

    @Test
    fun `defaultPresets provides built-in non-empty presets`() {
        val presets = DopamineAlternativesEngine.defaultPresets()
        assertEquals(DefaultDopaminePreset.entries.size, presets.size)
        assertTrue(presets.all { !it.isCustom && it.isActive && it.preset != null })
    }

    @Test
    fun `selectForEmergencyRescue prioritizes custom items and diversifies categories`() {
        val items = listOf(
            DopamineAlternativeItem(
                id = 1,
                preset = DefaultDopaminePreset.QURAN_RECITATION,
                customTitle = null,
                category = DopamineCategory.SPIRITUAL,
                isCustom = false,
                sortOrder = 1,
                isActive = true,
            ),
            DopamineAlternativeItem(
                id = 2,
                preset = DefaultDopaminePreset.WUDU_AND_TWO_RAKAAT,
                customTitle = null,
                category = DopamineCategory.SPIRITUAL,
                isCustom = false,
                sortOrder = 2,
                isActive = true,
            ),
            DopamineAlternativeItem(
                id = 3,
                preset = DefaultDopaminePreset.BRISK_WALK_5_MIN,
                customTitle = null,
                category = DopamineCategory.PHYSICAL,
                isCustom = false,
                sortOrder = 3,
                isActive = true,
            ),
            DopamineAlternativeItem(
                id = 4,
                preset = null,
                customTitle = "ترك الهاتف والمشي في الفناء",
                category = DopamineCategory.CUSTOM,
                isCustom = true,
                sortOrder = 10,
                isActive = true,
            ),
            DopamineAlternativeItem(
                id = 5,
                preset = null,
                customTitle = "خيار معطّل",
                category = DopamineCategory.CUSTOM,
                isCustom = true,
                sortOrder = 11,
                isActive = false,
            ),
        )

        val top3 = DopamineAlternativesEngine.selectForEmergencyRescue(items, maxCount = 3)
        assertEquals(3, top3.size)
        assertEquals(4L, top3.first().id) // Custom active item is prioritized
        assertTrue(top3.none { it.id == 5L }) // Inactive excluded
        assertTrue(top3.any { it.category == DopamineCategory.PHYSICAL })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects alternative item without preset or customTitle`() {
        DopamineAlternativeItem(
            id = 99L,
            preset = null,
            customTitle = "   ",
            category = DopamineCategory.CUSTOM,
            isCustom = true,
            sortOrder = 1,
        )
    }
}
