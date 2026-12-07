package org.hisn.core.data.repository

import android.util.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) {
    private val writeMutex = Mutex()

    fun observePuritySummary(
        dayChangeSignal: Flow<Unit> = flowOf(Unit),
        todayEpochDayProvider: () -> Long,
    ): Flow<PuritySummary> {
        val todayFlow = dayChangeSignal
            .map { todayEpochDayProvider() }
            .distinctUntilChanged()

        return combine(dailyPurityDao.observeAll(), todayFlow) { entities, todayEpochDay ->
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
                todayEpochDay = todayEpochDay,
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

    suspend fun recordCleanDay(epochDay: Long): Boolean {
        var isMarkedClean = true
        writeMutex.withLock {
            runInTransaction {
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
                    isMarkedClean = existing.slipCount == 0
                    dailyPurityDao.upsert(
                        existing.copy(
                            isClean = isMarkedClean,
                            updatedEpochDay = epochDay,
                        ),
                    )
                }
            }
        }
        return isMarkedClean
    }

    suspend fun recordUrgeOvercome(epochDay: Long) {
        writeMutex.withLock {
            runInTransaction {
                recordUrgeOvercomeInternal(epochDay)
            }
        }
    }

    /**
     * Marks a slip ONLY on [epochDay] without altering or resetting any prior clean days (FR-08).
     */
    suspend fun recordSlipWithoutZeroing(epochDay: Long) {
        writeMutex.withLock {
            runInTransaction {
                recordSlipWithoutZeroingInternal(epochDay, incrementIfAlreadySlipped = true)
            }
        }
    }

    /**
     * Marks [epochDay] as slipped without zeroing prior days, avoiding duplicate slip increments
     * if [epochDay] was already marked as slipped earlier today (e.g., via Trigger Map).
     */
    suspend fun recordSlipWithoutZeroingIfClean(epochDay: Long) {
        writeMutex.withLock {
            runInTransaction {
                recordSlipWithoutZeroingInternal(epochDay, incrementIfAlreadySlipped = false)
            }
        }
    }

    suspend fun logTrigger(entry: TriggerLogEntry): Long {
        var insertedId = 0L
        writeMutex.withLock {
            runInTransaction {
                insertedId = triggerEventDao.insert(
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
                    TriggerOutcome.USED_RESCUE_90S -> recordUrgeOvercomeInternal(entry.epochDay)
                    TriggerOutcome.SLIP_OCCURRED ->
                        recordSlipWithoutZeroingInternal(entry.epochDay, incrementIfAlreadySlipped = true)
                }
            }
        }
        return insertedId
    }

    private suspend fun recordUrgeOvercomeInternal(epochDay: Long) {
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

    private suspend fun recordSlipWithoutZeroingInternal(
        epochDay: Long,
        incrementIfAlreadySlipped: Boolean,
    ) {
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
        } else if (existing.isClean || incrementIfAlreadySlipped) {
            dailyPurityDao.upsert(
                existing.copy(
                    isClean = false,
                    slipCount = existing.slipCount + 1,
                    updatedEpochDay = epochDay,
                ),
            )
        }
    }

    private fun TriggerEventEntity.toDomainOrNull(): TriggerLogEntry? {
        val emotion = runCatching { TriggerEmotion.valueOf(emotionCode) }.getOrNull()
        if (emotion == null) {
            Log.w(TAG, "Skipped trigger row id=$id due to unrecognized emotion_code")
            return null
        }
        val source = runCatching { TriggerSourceCategory.valueOf(sourceAppCode) }.getOrNull()
        if (source == null) {
            Log.w(TAG, "Skipped trigger row id=$id due to unrecognized source_app_code")
            return null
        }
        val outcome = runCatching { TriggerOutcome.valueOf(outcomeCode) }.getOrNull()
        if (outcome == null) {
            Log.w(TAG, "Skipped trigger row id=$id due to unrecognized outcome_code")
            return null
        }
        if (hourOfDay !in 0..23) {
            Log.w(TAG, "Skipped trigger row id=$id due to invalid hour_of_day")
            return null
        }
        return TriggerLogEntry(
            epochDay = epochDay,
            hourOfDay = hourOfDay,
            emotion = emotion,
            source = source,
            outcome = outcome,
        )
    }

    companion object {
        private const val TAG = "HisnPurityRepo"
    }
}
