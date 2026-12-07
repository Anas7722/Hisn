package org.hisn.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DailyPurityEntity::class,
        TriggerEventEntity::class,
        DopamineAlternativeEntity::class,
        TawbahJournalEntity::class,
        CompanionConfigEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class HisnDatabase : RoomDatabase() {
    abstract fun dailyPurityDao(): DailyPurityDao
    abstract fun triggerEventDao(): TriggerEventDao
    abstract fun dopamineAlternativeDao(): DopamineAlternativeDao
    abstract fun tawbahJournalDao(): TawbahJournalDao
    abstract fun companionConfigDao(): CompanionConfigDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_trigger_events_epoch_day` ON `trigger_events` (`epoch_day`)",
                )
                db.execSQL(
                    "DELETE FROM `dopamine_alternatives` WHERE `preset_code` IS NOT NULL AND `id` NOT IN (" +
                        "SELECT MIN(`id`) FROM `dopamine_alternatives` WHERE `preset_code` IS NOT NULL GROUP BY `preset_code`" +
                        ")",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_dopamine_alternatives_preset_code` ON `dopamine_alternatives` (`preset_code`)",
                )
                db.execSQL(
                    "ALTER TABLE `companion_config` ADD COLUMN `local_sender_tag` INTEGER NOT NULL DEFAULT 0",
                )
            }
        }
    }
}
