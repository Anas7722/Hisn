package org.hisn.core.engine.lockdown

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import org.hisn.core.engine.cooldown.NtpTimeVerifier
import org.hisn.core.engine.cooldown.OfflineNtpTimeVerifier
import org.hisn.core.engine.policy.FortressPolicyController
import org.hisn.core.engine.policy.PolicyApplyResult
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/**
 * Local hour/minute representation for Scheduled Dark-Hours Lockdown (FR-05).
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

    fun formatted(): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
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
 * Prefers silent NTP time (projected into the device's configured [ZoneId]) when connectivity
 * is available so shifting the device clock cannot trivially bypass Scheduled Lockdown, falling
 * back to [LocalTime.now] only when offline.
 */
class NtpBackedTimeOfDayProvider(
    private val ntpVerifier: NtpTimeVerifier = OfflineNtpTimeVerifier,
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
) : LocalTimeOfDayProvider {
    override fun currentTimeOfDay(): TimeOfDay {
        val ntpUtcMs = runCatching { ntpVerifier.fetchCurrentNtpUtcMs() }.getOrNull()
        if (ntpUtcMs != null) {
            val zoned = Instant.ofEpochMilli(ntpUtcMs).atZone(zoneIdProvider())
            return TimeOfDay(hour = zoned.hour, minute = zoned.minute)
        }
        return SystemLocalTimeOfDayProvider.currentTimeOfDay()
    }
}

/**
 * Persists [LockdownWindow] configuration locally using synchronous `.commit()`.
 */
class LockdownWindowStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): LockdownWindow {
        if (!prefs.contains(KEY_ENABLED)) return LockdownWindow()
        val startHour = prefs.getInt(KEY_START_HOUR, 23).coerceIn(0, 23)
        val startMin = prefs.getInt(KEY_START_MINUTE, 30).coerceIn(0, 59)
        val endHour = prefs.getInt(KEY_END_HOUR, 5).coerceIn(0, 23)
        val endMin = prefs.getInt(KEY_END_MINUTE, 30).coerceIn(0, 59)
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        return LockdownWindow(
            start = TimeOfDay(startHour, startMin),
            end = TimeOfDay(endHour, endMin),
            enabled = enabled,
        )
    }

    @Synchronized
    fun save(window: LockdownWindow) {
        prefs.edit()
            .putInt(KEY_START_HOUR, window.start.hour)
            .putInt(KEY_START_MINUTE, window.start.minute)
            .putInt(KEY_END_HOUR, window.end.hour)
            .putInt(KEY_END_MINUTE, window.end.minute)
            .putBoolean(KEY_ENABLED, window.enabled)
            .commit()
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_lockdown_window_store"
        private const val KEY_START_HOUR = "start_hour"
        private const val KEY_START_MINUTE = "start_minute"
        private const val KEY_END_HOUR = "end_hour"
        private const val KEY_END_MINUTE = "end_minute"
        private const val KEY_ENABLED = "enabled"
    }
}

data class LockdownEnforcementResult(
    val isWindowActiveNow: Boolean,
    val suspendedPackagesCount: Int,
    val isEnforcedByDeviceOwner: Boolean,
)

/**
 * Evaluates and enforces Scheduled Dark-Hours Lockdown rules and essential app allowlists (FR-05).
 */
object ScheduledLockdownEngine {

    val DEFAULT_ESSENTIAL_PACKAGES: Set<String> = setOf(
        "org.hisn.app",
        "org.hisn.app.fortress",
        // Critical Android system UI, telephony, emergency, settings, and launchers
        "android",
        "com.android.systemui",
        "com.android.phone",
        "com.android.incallui",
        "com.android.settings",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.android.launcher",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        // Quran apps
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

    /**
     * Resolves installed launchable/user packages eligible for suspension during dark hours,
     * strictly excluding [DEFAULT_ESSENTIAL_PACKAGES] and the device's default Home launcher.
     */
    fun resolveTargetPackagesForSuspension(
        context: Context,
        essentialPackages: Set<String> = DEFAULT_ESSENTIAL_PACKAGES,
    ): Set<String> {
        val pm = context.applicationContext.packageManager
        val effectiveAllowlist = essentialPackages.toMutableSet()
        effectiveAllowlist += context.applicationContext.packageName

        // Always allowlist the active default Home launcher
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val homeResolve = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        homeResolve?.activityInfo?.packageName?.let { effectiveAllowlist += it }

        val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }

        return installed
            .asSequence()
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { it.packageName }
            .filter { it.isNotBlank() && it !in effectiveAllowlist }
            .toSet()
    }

    /**
     * Enforces or lifts package suspension via [FortressPolicyController.setPackagesSuspended]
     * based on the current [LockdownWindow].
     */
    fun enforceNow(
        context: Context,
        window: LockdownWindow,
        policyController: FortressPolicyController,
        timeProvider: LocalTimeOfDayProvider = SystemLocalTimeOfDayProvider,
    ): LockdownEnforcementResult {
        val activeNow = isLockdownActive(window, timeProvider)
        val targets = resolveTargetPackagesForSuspension(context)
        if (targets.isEmpty()) {
            return LockdownEnforcementResult(
                isWindowActiveNow = activeNow,
                suspendedPackagesCount = 0,
                isEnforcedByDeviceOwner = false,
            )
        }
        val applyResult = policyController.setPackagesSuspended(
            context = context,
            packageNames = targets,
            suspended = activeNow,
        )
        val enforced = applyResult is PolicyApplyResult.Applied || applyResult is PolicyApplyResult.PartialFailure
        val count = when (applyResult) {
            is PolicyApplyResult.Applied -> if (activeNow) applyResult.appliedRestrictions.size else 0
            is PolicyApplyResult.PartialFailure -> if (activeNow) applyResult.appliedRestrictions.size else 0
            else -> 0
        }
        return LockdownEnforcementResult(
            isWindowActiveNow = activeNow,
            suspendedPackagesCount = count,
            isEnforcedByDeviceOwner = enforced,
        )
    }
}
