package org.hisn.core.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.hisn.core.data.db.DopamineAlternativeDao
import org.hisn.core.data.db.DopamineAlternativeEntity
import org.hisn.core.data.db.TawbahJournalDao
import org.hisn.core.data.db.TawbahJournalEntity
import org.hisn.recovery.domain.DefaultDopaminePreset
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.DopamineAlternativesEngine
import org.hisn.recovery.domain.DopamineCategory
import org.hisn.recovery.domain.GapClosureAction
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TawbahFlowEngine
import org.hisn.recovery.domain.TawbahSessionState

data class TawbahJournalEntry(
    val id: Long,
    val epochDay: Long,
    val prayedTwoRakaat: Boolean,
    val identifiedGap: SecurityGapType,
    val closureAction: GapClosureAction,
)

class DopamineTawbahRepository(
    private val dopamineAlternativeDao: DopamineAlternativeDao,
    private val tawbahJournalDao: TawbahJournalDao,
    private val purityRepository: PurityAndTriggerRepository,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) {
    private val writeMutex = Mutex()

    fun observeAlternatives(): Flow<List<DopamineAlternativeItem>> {
        return dopamineAlternativeDao.observeAll().map { entities ->
            entities.mapNotNull { it.toDomainOrNull() }
        }
    }

    fun observeEmergencyRescueTop3(): Flow<List<DopamineAlternativeItem>> {
        return observeAlternatives().map { items ->
            DopamineAlternativesEngine.selectForEmergencyRescue(items, maxCount = 3)
        }
    }

    fun observeTawbahHistory(): Flow<List<TawbahJournalEntry>> {
        return tawbahJournalDao.observeAll().map { entities ->
            entities.mapNotNull { entity ->
                val gap = runCatching { SecurityGapType.valueOf(entity.identifiedGapCode) }.getOrNull()
                    ?: return@mapNotNull null
                val action = runCatching { GapClosureAction.valueOf(entity.closureActionCode) }.getOrNull()
                    ?: return@mapNotNull null
                TawbahJournalEntry(
                    id = entity.id,
                    epochDay = entity.epochDay,
                    prayedTwoRakaat = entity.prayedTwoRakaat,
                    identifiedGap = gap,
                    closureAction = action,
                )
            }
        }
    }

    /**
     * Seeds default presets idempotently only when the table is empty.
     */
    suspend fun ensureDefaultPresetsSeeded() {
        writeMutex.withLock {
            runInTransaction {
                if (dopamineAlternativeDao.countAll() > 0) return@runInTransaction
                val entities = DopamineAlternativesEngine.defaultPresets().map { item ->
                    DopamineAlternativeEntity(
                        presetCode = item.preset?.name,
                        customTitle = null,
                        categoryCode = item.category.name,
                        isCustom = false,
                        sortOrder = item.sortOrder,
                        usageCount = 0,
                        isActive = true,
                    )
                }
                dopamineAlternativeDao.insertAllIgnore(entities)
            }
        }
    }

    suspend fun addCustomAlternative(
        title: String,
        category: DopamineCategory = DopamineCategory.CUSTOM,
    ): Long {
        val sanitized = title.replace(Regex("\\s+"), " ").trim()
        require(sanitized.isNotEmpty()) { "Custom dopamine alternative title must not be blank" }
        require(sanitized.length <= MAX_CUSTOM_TITLE_LENGTH) {
            "Custom dopamine alternative must be at most $MAX_CUSTOM_TITLE_LENGTH characters"
        }
        return writeMutex.withLock {
            val nextSortOrder = (dopamineAlternativeDao.getMaxSortOrder() ?: 0) + 1
            dopamineAlternativeDao.insert(
                DopamineAlternativeEntity(
                    presetCode = null,
                    customTitle = sanitized,
                    categoryCode = category.name,
                    isCustom = true,
                    sortOrder = nextSortOrder,
                    usageCount = 0,
                    isActive = true,
                ),
            )
        }
    }

    suspend fun toggleAlternative(id: Long, isActive: Boolean) {
        dopamineAlternativeDao.setActive(id = id, isActive = isActive)
    }

    suspend fun deleteCustomAlternative(id: Long) {
        dopamineAlternativeDao.deleteCustomById(id)
    }

    suspend fun markAlternativeUsed(id: Long) {
        dopamineAlternativeDao.incrementUsage(id)
    }

    /**
     * Persists the completed Tawbah flow and updates [epochDay] without zeroing
     * prior clean days in the rolling Purity Score (AGENTS.md & FR-08/FR-11).
     */
    suspend fun completeTawbahSession(
        epochDay: Long,
        state: TawbahSessionState,
    ): TawbahSessionState {
        val completed = TawbahFlowEngine.completeFlow(state)
        val gap = requireNotNull(completed.selectedGap)
        val action = completed.recommendedClosure ?: TawbahFlowEngine.recommendedClosureFor(gap)

        writeMutex.withLock {
            runInTransaction {
                tawbahJournalDao.insert(
                    TawbahJournalEntity(
                        epochDay = epochDay,
                        prayedTwoRakaat = completed.prayedTwoRakaat,
                        identifiedGapCode = gap.name,
                        closureActionCode = action.name,
                    ),
                )
                purityRepository.recordSlipWithoutZeroingIfClean(epochDay)
            }
        }
        return completed
    }

    private fun DopamineAlternativeEntity.toDomainOrNull(): DopamineAlternativeItem? {
        val preset = presetCode?.let { code ->
            runCatching { DefaultDopaminePreset.valueOf(code) }.getOrNull()
        }
        val category = runCatching { DopamineCategory.valueOf(categoryCode) }
            .getOrDefault(DopamineCategory.CUSTOM)
        if (preset == null && customTitle.isNullOrBlank()) return null
        return DopamineAlternativeItem(
            id = id,
            preset = preset,
            customTitle = customTitle,
            category = category,
            isCustom = isCustom,
            sortOrder = sortOrder,
            usageCount = usageCount,
            isActive = isActive,
        )
    }

    companion object {
        const val MAX_CUSTOM_TITLE_LENGTH: Int = 120
    }
}
