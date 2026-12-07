package org.hisn.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "daily_purity")
data class DailyPurityEntity(
    @PrimaryKey
    @ColumnInfo(name = "epoch_day")
    val epochDay: Long,
    @ColumnInfo(name = "is_clean")
    val isClean: Boolean,
    @ColumnInfo(name = "slip_count")
    val slipCount: Int,
    @ColumnInfo(name = "urges_overcome")
    val urgesOvercome: Int,
    @ColumnInfo(name = "updated_epoch_day")
    val updatedEpochDay: Long,
)

@Entity(
    tableName = "trigger_events",
    indices = [Index(value = ["epoch_day"])],
)
data class TriggerEventEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "epoch_day")
    val epochDay: Long,
    @ColumnInfo(name = "hour_of_day")
    val hourOfDay: Int,
    @ColumnInfo(name = "emotion_code")
    val emotionCode: String,
    @ColumnInfo(name = "source_app_code")
    val sourceAppCode: String,
    @ColumnInfo(name = "outcome_code")
    val outcomeCode: String,
)

@Entity(
    tableName = "dopamine_alternatives",
    indices = [Index(value = ["preset_code"], unique = true)],
)
data class DopamineAlternativeEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "preset_code")
    val presetCode: String?,
    @ColumnInfo(name = "custom_title")
    val customTitle: String?,
    @ColumnInfo(name = "category_code")
    val categoryCode: String,
    @ColumnInfo(name = "is_custom")
    val isCustom: Boolean,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "usage_count")
    val usageCount: Int,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
)

@Entity(tableName = "tawbah_journal")
data class TawbahJournalEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "epoch_day")
    val epochDay: Long,
    @ColumnInfo(name = "prayed_two_rakaat")
    val prayedTwoRakaat: Boolean,
    @ColumnInfo(name = "identified_gap_code")
    val identifiedGapCode: String,
    @ColumnInfo(name = "closure_action_code")
    val closureActionCode: String,
)

@Entity(tableName = "companion_config")
data class CompanionConfigEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int = SINGLETON_ID,
    @ColumnInfo(name = "pair_fingerprint_hex")
    val pairFingerprintHex: String,
    @ColumnInfo(name = "is_paired")
    val isPaired: Boolean,
    @ColumnInfo(name = "require_approval_for_unlock")
    val requireApprovalForUnlock: Boolean,
    @ColumnInfo(name = "relay_endpoint_url")
    val relayEndpointUrl: String?,
    @ColumnInfo(name = "last_outbound_sequence")
    val lastOutboundSequence: Int,
    @ColumnInfo(name = "last_inbound_sequence")
    val lastInboundSequence: Int,
    @ColumnInfo(name = "local_sender_tag")
    val localSenderTag: Int = 0,
) {
    companion object {
        const val SINGLETON_ID: Int = 1
    }
}
