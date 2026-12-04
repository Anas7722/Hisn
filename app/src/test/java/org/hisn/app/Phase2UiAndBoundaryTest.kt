package org.hisn.app

import org.hisn.app.ui.labelRes
import org.hisn.app.ui.resolveLabel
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
