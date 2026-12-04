package org.hisn.app.ui

import androidx.annotation.StringRes
import org.hisn.app.R
import org.hisn.recovery.domain.DefaultDopaminePreset
import org.hisn.recovery.domain.DopamineAlternativeItem
import org.hisn.recovery.domain.GapClosureAction
import org.hisn.recovery.domain.ProactiveRecommendation
import org.hisn.recovery.domain.PurityCompassionTier
import org.hisn.recovery.domain.SecurityGapType
import org.hisn.recovery.domain.TriggerEmotion
import org.hisn.recovery.domain.TriggerOutcome
import org.hisn.recovery.domain.TriggerSourceCategory
import org.hisn.recovery.domain.companion.CompanionSignalType

@StringRes
fun PurityCompassionTier.labelRes(): Int = when (this) {
    PurityCompassionTier.STEADY -> R.string.purity_tier_steady
    PurityCompassionTier.RECOVERING_STRONG -> R.string.purity_tier_recovering
    PurityCompassionTier.BUILDING_MOMENTUM -> R.string.purity_tier_building
    PurityCompassionTier.FRESH_START -> R.string.purity_tier_fresh
}

@StringRes
fun TriggerEmotion.labelRes(): Int = when (this) {
    TriggerEmotion.LONELINESS -> R.string.emotion_loneliness
    TriggerEmotion.BOREDOM -> R.string.emotion_boredom
    TriggerEmotion.STRESS -> R.string.emotion_stress
    TriggerEmotion.FATIGUE -> R.string.emotion_fatigue
    TriggerEmotion.ANGER -> R.string.emotion_anger
    TriggerEmotion.SADNESS -> R.string.emotion_sadness
    TriggerEmotion.INSOMNIA -> R.string.emotion_insomnia
}

@StringRes
fun TriggerSourceCategory.labelRes(): Int = when (this) {
    TriggerSourceCategory.SHORT_VIDEO_FEED -> R.string.source_short_video
    TriggerSourceCategory.SOCIAL_MEDIA -> R.string.source_social_media
    TriggerSourceCategory.MESSAGING_APP -> R.string.source_messaging
    TriggerSourceCategory.WEB_BROWSER -> R.string.source_web_browser
    TriggerSourceCategory.LOCAL_MEDIA -> R.string.source_local_media
    TriggerSourceCategory.LATE_NIGHT_IDLE -> R.string.source_late_night_idle
}

@StringRes
fun TriggerOutcome.labelRes(): Int = when (this) {
    TriggerOutcome.URGE_OVERCOME -> R.string.outcome_urge_overcome
    TriggerOutcome.USED_RESCUE_90S -> R.string.outcome_used_rescue
    TriggerOutcome.SLIP_OCCURRED -> R.string.outcome_slip_occurred
}

@StringRes
fun ProactiveRecommendation.labelRes(): Int = when (this) {
    ProactiveRecommendation.ENABLE_DARK_HOURS_LOCKDOWN -> R.string.rec_dark_hours
    ProactiveRecommendation.ENABLE_GRAYSCALE_SHIELD -> R.string.rec_grayscale
    ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES -> R.string.rec_dopamine
    ProactiveRecommendation.USE_RESCUE_BREATHING_90S -> R.string.rec_rescue_breathing
    ProactiveRecommendation.STRENGTHEN_NETWORK_SHIELD -> R.string.rec_network_shield
}

@StringRes
fun DefaultDopaminePreset.labelRes(): Int = when (this) {
    DefaultDopaminePreset.QURAN_RECITATION -> R.string.preset_quran
    DefaultDopaminePreset.WUDU_AND_TWO_RAKAAT -> R.string.preset_wudu
    DefaultDopaminePreset.BRISK_WALK_5_MIN -> R.string.preset_walk
    DefaultDopaminePreset.CALL_TRUSTED_FRIEND -> R.string.preset_call_friend
    DefaultDopaminePreset.COLD_WATER_LEAVE_ROOM -> R.string.preset_cold_water
    DefaultDopaminePreset.DHIKR_ISTIGHFAR -> R.string.preset_dhikr
}

fun DopamineAlternativeItem.resolveLabel(stringResolver: (Int) -> String): String =
    customTitle ?: stringResolver(requireNotNull(preset).labelRes())

@StringRes
fun SecurityGapType.labelRes(): Int = when (this) {
    SecurityGapType.LATE_NIGHT_SOLITUDE -> R.string.gap_late_night
    SecurityGapType.VISUAL_FEED_EXPOSURE -> R.string.gap_visual_feed
    SecurityGapType.UNFILTERED_BROWSER -> R.string.gap_unfiltered_browser
    SecurityGapType.WEAKENED_SHIELD -> R.string.gap_weakened_shield
    SecurityGapType.EMOTIONAL_EXHAUSTION -> R.string.gap_emotional_exhaustion
    SecurityGapType.BOREDOM_NO_ALTERNATIVE -> R.string.gap_boredom
}

@StringRes
fun GapClosureAction.labelRes(): Int = when (this) {
    GapClosureAction.ENABLE_DARK_HOURS_LOCKDOWN -> R.string.closure_dark_hours
    GapClosureAction.ENABLE_GRAYSCALE_SHIELD -> R.string.closure_grayscale
    GapClosureAction.ACTIVATE_NETWORK_SHIELD -> R.string.closure_network_shield
    GapClosureAction.STRENGTHEN_COOLDOWN_LOCK -> R.string.closure_cooldown
    GapClosureAction.USE_RESCUE_AND_REST -> R.string.closure_rescue_rest
    GapClosureAction.ADD_DOPAMINE_ALTERNATIVE -> R.string.closure_dopamine
}

@StringRes
fun CompanionSignalType.labelRes(): Int = when (this) {
    CompanionSignalType.EMERGENCY_SOS -> R.string.signal_sos_button
    CompanionSignalType.UNLOCK_APPROVAL_REQUEST -> R.string.signal_unlock_req_button
    CompanionSignalType.DUA_ENCOURAGEMENT -> R.string.signal_dua_button
    CompanionSignalType.TAMPER_DETECTED -> R.string.signal_tamper_button
}
