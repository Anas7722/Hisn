package org.hisn.core.data.repository

import android.os.Build
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.hisn.core.data.db.HisnDatabase
import org.hisn.core.data.db.HisnDatabaseFactory
import org.hisn.recovery.domain.DefaultDopaminePreset
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TawbahFlowEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
class DopamineTawbahRepositoryTest {

    private lateinit var db: HisnDatabase
    private lateinit var purityRepo: PurityAndTriggerRepository
    private lateinit var repository: DopamineTawbahRepository

    @Before
    fun setUp() {
        db = HisnDatabaseFactory.createInMemoryForTesting(RuntimeEnvironment.getApplication())
        purityRepo = PurityAndTriggerRepository(
            dailyPurityDao = db.dailyPurityDao(),
            triggerEventDao = db.triggerEventDao(),
        )
        repository = DopamineTawbahRepository(
            dopamineAlternativeDao = db.dopamineAlternativeDao(),
            tawbahJournalDao = db.tawbahJournalDao(),
            purityRepository = purityRepo,
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `ensureDefaultPresetsSeeded is idempotent and custom items appear in top 3 rescue`() = runTest {
        repository.ensureDefaultPresetsSeeded()
        repository.ensureDefaultPresetsSeeded()

        val seeded = repository.observeAlternatives().first()
        assertEquals(DefaultDopaminePreset.entries.size, seeded.size)

        val customId = repository.addCustomAlternative("قراءة صفحتين من المصحف")
        repository.markAlternativeUsed(customId)
        val top3 = repository.observeEmergencyRescueTop3().first()
        assertEquals(3, top3.size)
        assertEquals("قراءة صفحتين من المصحف", top3.first().customTitle)
        assertEquals(1, top3.first().usageCount)

        repository.deleteCustomAlternative(customId)
        assertEquals(DefaultDopaminePreset.entries.size, repository.observeAlternatives().first().size)
    }

    @Test
    fun `completing Tawbah session logs journal entry without zeroing prior clean days`() = runTest {
        val today = 20050L
        for (offset in 1L..4L) {
            purityRepo.recordCleanDay(today - offset)
        }

        var flow = TawbahFlowEngine.start()
        flow = TawbahFlowEngine.acknowledgeIdentitySeparation(flow)
        flow = TawbahFlowEngine.confirmRepentanceReminder(flow, prayedTwoRakaat = true)
        flow = TawbahFlowEngine.selectSecurityGap(flow, SecurityGapType.VISUAL_FEED_EXPOSURE)

        val completed = repository.completeTawbahSession(today, flow)
        assertTrue(completed.isCompleted)

        val history = repository.observeTawbahHistory().first()
        assertEquals(1, history.size)
        assertEquals(SecurityGapType.VISUAL_FEED_EXPOSURE, history.first().identifiedGap)

        val summary = purityRepo.observePuritySummary { today }.first()
        assertEquals(4, summary.cleanDaysIn30)
        assertEquals(5, summary.trackedDaysIn30)
        assertEquals(80, summary.window30Percent)
    }
}
