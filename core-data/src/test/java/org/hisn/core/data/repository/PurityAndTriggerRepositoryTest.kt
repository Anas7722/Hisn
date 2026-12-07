package org.hisn.core.data.repository

import android.os.Build
import androidx.room.withTransaction
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.hisn.core.data.db.HisnDatabase
import org.hisn.core.data.db.HisnDatabaseFactory
import org.hisn.recovery.domain.ProactiveRecommendation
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
class PurityAndTriggerRepositoryTest {

    private lateinit var db: HisnDatabase
    private lateinit var repository: PurityAndTriggerRepository

    @Before
    fun setUp() {
        db = HisnDatabaseFactory.createInMemoryForTesting(RuntimeEnvironment.getApplication())
        repository = PurityAndTriggerRepository(
            dailyPurityDao = db.dailyPurityDao(),
            triggerEventDao = db.triggerEventDao(),
            runInTransaction = { block -> db.withTransaction { block() } },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `slip on today preserves previous clean days in rolling purity summary`() = runTest {
        val today = 20050L
        for (offset in 1L..9L) {
            repository.recordCleanDay(today - offset)
        }
        repository.recordSlipWithoutZeroing(today)

        val summary = repository.observePuritySummary { today }.first()
        assertEquals(9, summary.cleanDaysIn30)
        assertEquals(10, summary.trackedDaysIn30)
        assertEquals(90, summary.window30Percent)
    }

    @Test
    fun `logging triggers updates both trigger insights and purity urges overcome`() = runTest {
        val today = 20050L
        repository.logTrigger(
            TriggerLogEntry(
                epochDay = today,
                hourOfDay = 23,
                emotion = TriggerEmotion.STRESS,
                source = TriggerSourceCategory.WEB_BROWSER,
                outcome = TriggerOutcome.USED_RESCUE_90S,
            ),
        )

        val insights = repository.observeTriggerInsights().first()
        assertEquals(1, insights.totalEntries)
        assertEquals(1, insights.urgesOvercomeCount)
        assertTrue(insights.recommendations.contains(ProactiveRecommendation.ENABLE_DARK_HOURS_LOCKDOWN))
        assertTrue(insights.recommendations.contains(ProactiveRecommendation.STRENGTHEN_NETWORK_SHIELD))

        val summary = repository.observePuritySummary { today }.first()
        assertEquals(1, summary.totalUrgesOvercome)
        assertEquals(100, summary.window30Percent)
    }

    @Test
    fun `concurrent recordUrgeOvercome calls do not lose updates`() = runTest {
        val today = 20050L
        (1..10).map {
            async { repository.recordUrgeOvercome(today) }
        }.awaitAll()

        val summary = repository.observePuritySummary { today }.first()
        assertEquals(10, summary.totalUrgesOvercome)
    }
}
