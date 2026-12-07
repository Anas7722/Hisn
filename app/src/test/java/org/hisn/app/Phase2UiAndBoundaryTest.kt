package org.hisn.app

import org.hisn.app.ui.labelRes
import org.hisn.app.ui.resolveLabel
import org.hisn.app.ui.theme.HisnBrandColors
import org.hisn.recovery.domain.DefaultDopaminePreset
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.DopamineCategory
import org.hisn.recovery.domain.GapClosureAction
import org.hisn.recovery.domain.ProactiveRecommendation
import org.hisn.recovery.domain.PurityCompassionTier
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TriggerEmotion
import org.hisn.recovery.domain.TriggerOutcome
import org.hisn.recovery.domain.TriggerSourceCategory
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase2UiAndBoundaryTest {

    @Test
    fun `all Phase 2 domain enums map to valid string resource IDs`() {
        val ids = buildList {
            PurityCompassionTier.entries.forEach { add(it.labelRes()) }
            TriggerEmotion.entries.forEach { add(it.labelRes()) }
            TriggerSourceCategory.entries.forEach { add(it.labelRes()) }
            TriggerOutcome.entries.forEach { add(it.labelRes()) }
            ProactiveRecommendation.entries.forEach { add(it.labelRes()) }
            DefaultDopaminePreset.entries.forEach { add(it.labelRes()) }
            SecurityGapType.entries.forEach { add(it.labelRes()) }
            GapClosureAction.entries.forEach { add(it.labelRes()) }
            CompanionSignalType.entries.forEach { add(it.labelRes()) }
        }
        assertTrue(ids.all { it != 0 })
    }

    @Test
    fun `custom dopamine alternative resolves customTitle directly`() {
        val custom = DopamineAlternativeItem(
            id = 7L,
            preset = null,
            customTitle = "قراءة أذكار الصباح",
            category = DopamineCategory.CUSTOM,
            isCustom = true,
            sortOrder = 1,
        )
        assertEquals("قراءة أذكار الصباح", custom.resolveLabel { "fallback" })
    }

    @Test
    fun `brand theme and badge resources are wired across Phases 1 and 2`() {
        assertEquals(0xFF1F2D3FL, HisnBrandColors.DeepNavy.value.toLong() ushr 32)
        assertEquals(0xFF13DCC1L, HisnBrandColors.Turquoise.value.toLong() ushr 32)
        assertEquals(0xFFC6A15BL, HisnBrandColors.PremiumGold.value.toLong() ushr 32)
        assertEquals(0xFFFFFFFFL, HisnBrandColors.PureWhite.value.toLong() ushr 32)

        val badgeAndMetricIds = listOf(
            R.string.tier_fortress_short,
            R.string.privacy_zero_cloud_short,
            R.string.badge_active,
            R.string.badge_inactive,
            R.string.badge_standby,
            R.string.badge_locked,
            R.string.badge_ready,
            R.string.badge_scheduled,
            R.string.badge_hardened,
            R.string.badge_alert,
            R.string.badge_paired,
            R.string.badge_unpaired,
            R.string.badge_audited_69b,
            R.string.metric_blocked_label,
            R.string.metric_doh_label,
            R.string.metric_safesearch_label,
            R.string.purity_30d_ring_label,
            R.string.purity_90d_ring_label,
            R.string.card_gender_vision_title,
            R.string.gender_vision_target_female,
            R.string.gender_vision_target_male,
            R.string.gender_vision_target_both,
            R.string.gender_vision_style_targeted,
            R.string.gender_vision_style_fullscreen,
        )
        assertTrue(badgeAndMetricIds.all { it != 0 })
    }

    @Test
    fun `app module sources never reference DevicePolicyManager, VpnService, or MediaProjection directly`() {
        val appSrcDir = File("src/main/java").takeIf { it.isDirectory }
            ?: File("app/src/main/java")
        assertTrue("Expected app/src/main/java directory to exist", appSrcDir.isDirectory)

        val forbiddenApis = listOf("DevicePolicyManager", "VpnService", "MediaProjection")
        appSrcDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { ktFile ->
                val content = ktFile.readText()
                for (api in forbiddenApis) {
                    assertFalse(
                        "AGENTS.md violation: :app file ${ktFile.name} must not directly reference $api",
                        content.contains(api),
                    )
                }
            }
    }
}
