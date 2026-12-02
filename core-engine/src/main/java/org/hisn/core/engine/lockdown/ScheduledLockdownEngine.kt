package org.hisn.core.engine.lockdown

import java.time.LocalTime

/**
 * Local wall-time hour/minute representation for Scheduled Dark-Hours Lockdown (FR-05).
 */
data class TimeOfDay(
    val hour: Int,
    val minute: Int,
) {
    init {
        require(hour in 0..23) { "Hour must be in 0..23, got $hour" }
        require(minute in 0..59) { "Minute must be in 0..59, got $minute" }
    }

    val minuteOfDay: Int
        get() = hour * 60 + minute

    fun formatted(): String = "%02d:%02d".format(hour, minute)
}

/**
 * Configurable dark-hours lockdown window (default 23:30 - 05:30 per FR-05).
 */
data class LockdownWindow(
    val start: TimeOfDay = TimeOfDay(23, 30),
    val end: TimeOfDay = TimeOfDay(5, 30),
    val enabled: Boolean = true,
) {
    fun isActiveAt(now: TimeOfDay): Boolean {
        if (!enabled) return false
        val startMin = start.minuteOfDay
        val endMin = end.minuteOfDay
        val nowMin = now.minuteOfDay

        return if (startMin == endMin) {
            // Equal start and end represents a full 24h lockdown when enabled.
            true
        } else if (startMin < endMin) {
            nowMin in startMin until endMin
        } else {
            // Overnight wrap-around (e.g., 23:30 -> 05:30)
            nowMin >= startMin || nowMin < endMin
        }
    }
}

fun interface LocalTimeOfDayProvider {
    fun currentTimeOfDay(): TimeOfDay
}

object SystemLocalTimeOfDayProvider : LocalTimeOfDayProvider {
    override fun currentTimeOfDay(): TimeOfDay {
        val now = LocalTime.now()
        return TimeOfDay(hour = now.hour, minute = now.minute)
    }
}

/**
 * Evaluates Scheduled Dark-Hours Lockdown rules and essential app allowlists (FR-05).
 */
object ScheduledLockdownEngine {

    val DEFAULT_ESSENTIAL_PACKAGES: Set<String> = setOf(
        "org.hisn.app",
        "org.hisn.app.fortress",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.quran.labs.androidquran",
        "com.ayah.quran",
    )

    fun isLockdownActive(
        window: LockdownWindow,
        timeProvider: LocalTimeOfDayProvider = SystemLocalTimeOfDayProvider,
    ): Boolean = window.isActiveAt(timeProvider.currentTimeOfDay())

    fun shouldBlockApp(
        packageName: String,
        window: LockdownWindow,
        now: TimeOfDay,
        essentialPackages: Set<String> = DEFAULT_ESSENTIAL_PACKAGES,
    ): Boolean {
        if (packageName.isBlank()) return false
        if (!window.isActiveAt(now)) return false
        return packageName !in essentialPackages
    }
}
