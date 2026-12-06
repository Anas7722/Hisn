package org.hisn.core.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.hisn.core.data.db.DailyPurityDao
import org.hisn.core.data.db.DailyPurityEntity
import org.hisn.core.data.db.TriggerEventDao
import org.hisn.core.data.db.TriggerEventEntity
import org.hisn.recovery.domain.DailyPurityRecord
import org.hisn.recovery.domain.PurityScoreCalculator
import org.hisn.recovery.domain.PuritySummary
import org.hisn.recovery.domain.TriggerEmotion
import org.hisn.recovery.domain.TriggerInsightReport
import org.hisn.recovery.domain.TriggerLogEntry
import org.hisn.recovery.domain.TriggerMapEngine
import org.hisn.recovery.domain.TriggerOutcome
import org.hisn.recovery.domain.TriggerSourceCategory

class PurityAndTriggerRepository(
    private val dailyPurityDao: DailyPurityDao,
    private val triggerEventDao: TriggerEventDao,
) {

    fun observePuritySummary(todayEpochDayProvider: () -> Long): Flow<PuritySummary> {
        return dailyPurityDao.observeAll().map { entities ->
            val records = entities.map { entity ->
                DailyPurityRecord(
                    epochDay = entity.epochDay,
                    isClean = entity.isClean,
                    slipCount = entity.slipCount,
                    urgesOvercome = entity.urgesOvercome,
                )
            }
            PurityScoreCalculator.evaluateRollingSummary(
                records = records,
                todayEpochDay = todayEpochDayProvider(),
            )
        }
    }

    fun observeTriggerInsights(): Flow<TriggerInsightReport> {
        return triggerEventDao.observeAll().map { entities ->
            val domainEntries = entities.mapNotNull { it.toDomainOrNull() }
            TriggerMapEngine.analyze(domainEntries)
        }
    }

    fun observeRecentTriggers(limit: Int = 20): Flow<List<TriggerLogEntry>> {
        return triggerEventDao.observeRecent(limit).map { entities ->
            entities.mapNotNull { it.toDomainOrNull() }
        }
    }

    suspend fun recordCleanDay(epochDay: Long) {
        val existing = dailyPurityDao.getByEpochDay(epochDay)
        if (existing == null) {
            dailyPurityDao.upsert(
                DailyPurityEntity(
                    epochDay = epochDay,
                    isClean = true,
                    slipCount = 0,
                    urgesOvercome = 0,
                    updatedEpochDay = epochDay,
                ),
            )
        } else {
            dailyPurityDao.upsert(
                existing.copy(
                    isClean = existing.slipCount == 0,
                    updatedEpochDay = epochDay,
                ),
            )
        }
    }

    suspend fun recordUrgeOvercome(epochDay: Long) {
        val existing = dailyPurityDao.getByEpochDay(epochDay)
        if (existing == null) {
            dailyPurityDao.upsert(
                DailyPurityEntity(
                    epochDay = epochDay,
                    isClean = true,
                    slipCount = 0,
                    urgesOvercome = 1,
                    updatedEpochDay = epochDay,
                ),
            )
        } else {
            dailyPurityDao.upsert(
                existing.copy(
                    urgesOvercome = existing.urgesOvercome + 1,
                    updatedEpochDay = epochDay,
                ),
            )
        }
    }

    /**
     * Marks a slip ONLY on [epochDay] without altering or resetting any prior clean days (FR-08).
     */
    suspend fun recordSlipWithoutZeroing(epochDay: Long) {
        val existing = dailyPurityDao.getByEpochDay(epochDay)
        if (existing == null) {
            dailyPurityDao.upsert(
                DailyPurityEntity(
                    epochDay = epochDay,
                    isClean = false,
                    slipCount = 1,
                    urgesOvercome = 0,
                    updatedEpochDay = epochDay,
                ),
            )
        } else {
            dailyPurityDao.upsert(
                existing.copy(
                    isClean = false,
                    slipCount = existing.slipCount + 1,
                    updatedEpochDay = epochDay,
                ),
            )
        }
    }

    suspend fun logTrigger(entry: TriggerLogEntry): Long {
        val insertedId = triggerEventDao.insert(
            TriggerEventEntity(
                epochDay = entry.epochDay,
                hourOfDay = entry.hourOfDay,
                emotionCode = entry.emotion.name,
                sourceAppCode = entry.source.name,
                outcomeCode = entry.outcome.name,
            ),
        )
        when (entry.outcome) {
            TriggerOutcome.URGE_OVERCOME,
            TriggerOutcome.USED_RESCUE_90S -> recordUrgeOvercome(entry.epochDay)
            TriggerOutcome.SLIP_OCCURRED -> recordSlipWithoutZeroing(entry.epochDay)
        }
        return insertedId
    }

    private fun TriggerEventEntity.toDomainOrNull(): TriggerLogEntry? {
        val emotion = runCatching { TriggerEmotion.valueOf(emotionCode) }.getOrNull() ?: return null
        val source = runCatching { TriggerSourceCategory.valueOf(sourceAppCode) }.getOrNull() ?: return null
        val outcome = runCatching { TriggerOutcome.valueOf(outcomeCode) }.getOrNull() ?: return null
        if (hourOfDay !in 0..23) return null
        return TriggerLogEntry(
            epochDay = epochDay,
            hourOfDay = hourOfDay,
            emotion = emotion,
            source = source,
            outcome = outcome,
        )
    }
}
