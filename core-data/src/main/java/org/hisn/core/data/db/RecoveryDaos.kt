package org.hisn.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DailyPurityDao {
    @Query("SELECT * FROM daily_purity ORDER BY epoch_day ASC")
    fun observeAll(): Flow<List<DailyPurityEntity>>

    @Query("SELECT * FROM daily_purity WHERE epoch_day = :epochDay LIMIT 1")
    suspend fun getByEpochDay(epochDay: Long): DailyPurityEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DailyPurityEntity)
}

@Dao
interface TriggerEventDao {
    @Query("SELECT * FROM trigger_events ORDER BY epoch_day DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<TriggerEventEntity>>

    @Query("SELECT * FROM trigger_events ORDER BY epoch_day DESC, id DESC")
    fun observeAll(): Flow<List<TriggerEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: TriggerEventEntity): Long

    @Query("DELETE FROM trigger_events WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface DopamineAlternativeDao {
    @Query("SELECT * FROM dopamine_alternatives ORDER BY sort_order ASC, id ASC")
    fun observeAll(): Flow<List<DopamineAlternativeEntity>>

    @Query("SELECT COUNT(*) FROM dopamine_alternatives")
    suspend fun countAll(): Int

    @Query("SELECT MAX(sort_order) FROM dopamine_alternatives")
    suspend fun getMaxSortOrder(): Int?

    @Query("SELECT * FROM dopamine_alternatives WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DopamineAlternativeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: DopamineAlternativeEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<DopamineAlternativeEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<DopamineAlternativeEntity>)

    @Query("UPDATE dopamine_alternatives SET is_active = :isActive WHERE id = :id")
    suspend fun setActive(id: Long, isActive: Boolean)

    @Query("UPDATE dopamine_alternatives SET usage_count = usage_count + 1 WHERE id = :id")
    suspend fun incrementUsage(id: Long)

    @Query("DELETE FROM dopamine_alternatives WHERE id = :id AND is_custom = 1")
    suspend fun deleteCustomById(id: Long)
}

@Dao
interface TawbahJournalDao {
    @Query("SELECT * FROM tawbah_journal ORDER BY epoch_day DESC, id DESC")
    fun observeAll(): Flow<List<TawbahJournalEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: TawbahJournalEntity): Long
}

@Dao
interface CompanionConfigDao {
    @Query("SELECT * FROM companion_config WHERE id = 1 LIMIT 1")
    fun observeConfig(): Flow<CompanionConfigEntity?>

    @Query("SELECT * FROM companion_config WHERE id = 1 LIMIT 1")
    suspend fun getConfig(): CompanionConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CompanionConfigEntity)

    @Query("DELETE FROM companion_config")
    suspend fun clear()
}
