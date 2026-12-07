package org.hisn.core.data.repository

import android.os.Build
import androidx.room.withTransaction
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.hisn.core.data.db.HisnDatabase
import org.hisn.core.data.db.HisnDatabaseFactory
import org.hisn.recovery.domain.DefaultDopaminePreset
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TawbahFlowEngine
import org.hisn.recovery.domain.TriggerEmotion
import org.hisn.recovery.domain.TriggerLogEntry
import org.hisn.recovery.domain.TriggerOutcome
import org.hisn.recovery.domain.TriggerSourceCategory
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
        val txRunner: suspend (suspend () -> Unit) -> Unit = { block -> db.withTransaction { block() } }
        purityRepo = PurityAndTriggerRepository(
            dailyPurityDao = db.dailyPurityDao(),
            triggerEventDao = db.triggerEventDao(),
            runInTransaction = txRunner,
        )
        repository = DopamineTawbahRepository(
            dopamineAlternativeDao = db.dopamineAlternativeDao(),
            tawbahJournalDao = db.tawbahJournalDao(),
            purityRepository = purityRepo,
            runInTransaction = txRunner,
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

    @Test
    fun `concurrent preset seeding does not duplicate presets and sortOrder stays monotonic`() = runTest {
        (1..6).map {
            async { repository.ensureDefaultPresetsSeeded() }
        }.awaitAll()

        val seeded = repository.observeAlternatives().first()
        assertEquals(DefaultDopaminePreset.entries.size, seeded.size)

        val firstId = repository.addCustomAlternative("بديل  أول\nجديد")
        val secondId = repository.addCustomAlternative("بديل ثاني")
        repository.deleteCustomAlternative(firstId)
        val thirdId = repository.addCustomAlternative("بديل ثالث")

        val all = repository.observeAlternatives().first()
        val second = all.first { it.id == secondId }
        val third = all.first { it.id == thirdId }
        assertTrue(third.sortOrder > second.sortOrder)
    }

    @Test
    fun `completing Tawbah after TriggerMap slip on same day does not double-count slip`() = runTest {
        val today = 20055L
        purityRepo.logTrigger(
            TriggerLogEntry(
                epochDay = today,
                hourOfDay = 23,
                emotion = TriggerEmotion.LONELINESS,
                source = TriggerSourceCategory.SHORT_VIDEO_FEED,
                outcome = TriggerOutcome.SLIP_OCCURRED,
            ),
        )

        var flow = TawbahFlowEngine.start()
        flow = TawbahFlowEngine.acknowledgeIdentitySeparation(flow)
        flow = TawbahFlowEngine.confirmRepentanceReminder(flow, prayedTwoRakaat = true)
        flow = TawbahFlowEngine.selectSecurityGap(flow, SecurityGapType.LATE_NIGHT_SOLITUDE)
        repository.completeTawbahSession(today, flow)

        val dayRecord = db.dailyPurityDao().getByEpochDay(today)
        assertEquals(1, dayRecord?.slipCount)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `addCustomAlternative rejects titles exceeding 120 characters`() = runTest {
        repository.addCustomAlternative("أ".repeat(121))
    }
}
