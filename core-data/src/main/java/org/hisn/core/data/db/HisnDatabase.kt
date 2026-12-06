package org.hisn.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        DailyPurityEntity::class,
        TriggerEventEntity::class,
        DopamineAlternativeEntity::class,
        TawbahJournalEntity::class,
        CompanionConfigEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class HisnDatabase : RoomDatabase() {
    abstract fun dailyPurityDao(): DailyPurityDao
    abstract fun triggerEventDao(): TriggerEventDao
    abstract fun dopamineAlternativeDao(): DopamineAlternativeDao
    abstract fun tawbahJournalDao(): TawbahJournalDao
    abstract fun companionConfigDao(): CompanionConfigDao
}
