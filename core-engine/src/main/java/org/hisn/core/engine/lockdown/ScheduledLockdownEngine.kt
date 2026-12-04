package org.hisn.core.engine.lockdown

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import org.hisn.core.data.EncryptedLocalStore
import org.hisn.core.data.EncryptedReadResult
import org.hisn.core.engine.cooldown.NtpTimeVerifier
import org.hisn.core.engine.cooldown.OfflineNtpTimeVerifier
import org.hisn.core.engine.policy.FortressPolicyController
import org.hisn.core.engine.policy.PolicyApplyResult
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
 *
 * [targetPackages] defaults to `emptySet()` (strict opt-in): zero apps are ever suspended
 * until the user explicitly chooses which browsers or distracting apps to restrict.
 */
data class LockdownWindow(
    val start: TimeOfDay = TimeOfDay(23, 30),
    val end: TimeOfDay = TimeOfDay(5, 30),
    val enabled: Boolean = true,
    val targetPackages: Set<String> = emptySet(),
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

data class SelectableAppInfo(
    val packageName: String,
    val label: String,
)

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
 * Non-blocking NTP-assisted time-of-day provider.
 *
 * Uses a cached `(ntpUtcMs, fetchedElapsedMs)` baseline projected via monotonic elapsed time
 * and triggers async background refresh when stale, never stalling callers on network I/O.
 * Falls back to [SystemLocalTimeOfDayProvider] only when no NTP sample has been fetched yet.
 */
class NtpBackedTimeOfDayProvider(
    private val ntpVerifier: NtpTimeVerifier = OfflineNtpTimeVerifier,
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val elapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
    private val cacheTtlMs: Long = DEFAULT_NTP_CACHE_TTL_MS,
) : LocalTimeOfDayProvider {

    private data class CachedNtpBaseline(
        val ntpUtcMs: Long,
        val fetchedAtElapsedMs: Long,
    )

    private val baseline = AtomicReference<CachedNtpBaseline?>(null)
    private val refreshing = AtomicBoolean(false)

    override fun currentTimeOfDay(): TimeOfDay {
        val nowElapsed = elapsedMsProvider()
        val current = baseline.get()
        if (current == null || nowElapsed - current.fetchedAtElapsedMs >= cacheTtlMs) {
            triggerAsyncRefresh()
        }

        // Synchronous fast-path for deterministic tests with in-memory/instant verifiers when uninitialized.
        val resolvedBaseline = baseline.get() ?: run {
            if (ntpVerifier !== OfflineNtpTimeVerifier && !isDefaultSlowSntp()) {
                val immediate = runCatching { ntpVerifier.fetchCurrentNtpUtcMs() }.getOrNull()
                if (immediate != null) {
                    CachedNtpBaseline(immediate, elapsedMsProvider()).also { baseline.set(it) }
                } else {
                    null
                }
            } else {
                null
            }
        }

        if (resolvedBaseline != null) {
            val deltaMs = (elapsedMsProvider() - resolvedBaseline.fetchedAtElapsedMs).coerceAtLeast(0L)
            val estimatedUtcMs = resolvedBaseline.ntpUtcMs + deltaMs
            val zoned = Instant.ofEpochMilli(estimatedUtcMs).atZone(zoneIdProvider())
            return TimeOfDay(hour = zoned.hour, minute = zoned.minute)
        }

        return SystemLocalTimeOfDayProvider.currentTimeOfDay()
    }

    private fun isDefaultSlowSntp(): Boolean =
        ntpVerifier is org.hisn.core.engine.cooldown.SntpTimeVerifier

    private fun triggerAsyncRefresh() {
        if (!refreshing.compareAndSet(false, true)) return
        runCatching {
            refreshExecutor.execute {
                try {
                    val fetched = runCatching { ntpVerifier.fetchCurrentNtpUtcMs() }.getOrNull()
                    if (fetched != null) {
                        baseline.set(CachedNtpBaseline(fetched, elapsedMsProvider()))
                    }
                } finally {
                    refreshing.set(false)
                }
            }
        }.onFailure {
            refreshing.set(false)
        }
    }

    companion object {
        const val DEFAULT_NTP_CACHE_TTL_MS: Long = 30L * 60L * 1000L

        private val refreshExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "HisnLockdownNtpRefresh").apply { isDaemon = true }
        }
    }
}

/**
 * Encrypted, synchronous (`.commit()`) persistence for [LockdownWindow], user-selected
 * [LockdownWindow.targetPackages], and the exact set of packages currently suspended by Hisn
 * (`suspendedByHisn`) so unsuspension is always guaranteed and strictly scoped.
 */
class LockdownWindowStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) {
    private val encryptedStore = EncryptedLocalStore(
        context = context.applicationContext,
        prefsName = prefsName,
        keyAlias = KEY_ALIAS,
        deviceProtectedStorage = true,
    )

    @Synchronized
    fun load(): LockdownWindow {
        return when (val result = encryptedStore.readEncryptedString(KEY_STATE)) {
            is EncryptedReadResult.Value -> parseWindow(result.plaintext)
            EncryptedReadResult.NotFound,
            EncryptedReadResult.CorruptedOrTampered,
            -> LockdownWindow()
        }
    }

    @Synchronized
    fun save(window: LockdownWindow) {
        val currentSuspended = loadSuspendedByHisn()
        writeState(window, currentSuspended)
    }

    @Synchronized
    fun loadSuspendedByHisn(): Set<String> {
        return when (val result = encryptedStore.readEncryptedString(KEY_STATE)) {
            is EncryptedReadResult.Value -> parseStringSet(result.plaintext, FIELD_SUSPENDED_BY_HISN)
            EncryptedReadResult.NotFound,
            EncryptedReadResult.CorruptedOrTampered,
            -> emptySet()
        }
    }

    @Synchronized
    fun saveSuspendedByHisn(packages: Set<String>) {
        val currentWindow = load()
        writeState(currentWindow, packages)
    }

    @Synchronized
    fun saveAll(window: LockdownWindow, suspendedByHisn: Set<String>) {
        writeState(window, suspendedByHisn)
    }

    private fun writeState(window: LockdownWindow, suspendedByHisn: Set<String>) {
        val json = JSONObject().apply {
            put(FIELD_START_HOUR, window.start.hour)
            put(FIELD_START_MINUTE, window.start.minute)
            put(FIELD_END_HOUR, window.end.hour)
            put(FIELD_END_MINUTE, window.end.minute)
            put(FIELD_ENABLED, window.enabled)
            put(FIELD_TARGETS, JSONArray(window.targetPackages.sorted()))
            put(FIELD_SUSPENDED_BY_HISN, JSONArray(suspendedByHisn.sorted()))
        }
        encryptedStore.putEncryptedString(KEY_STATE, json.toString())
    }

    private fun parseWindow(raw: String): LockdownWindow = runCatching {
        val json = JSONObject(raw)
        val startHour = json.optInt(FIELD_START_HOUR, 23).coerceIn(0, 23)
        val startMin = json.optInt(FIELD_START_MINUTE, 30).coerceIn(0, 59)
        val endHour = json.optInt(FIELD_END_HOUR, 5).coerceIn(0, 23)
        val endMin = json.optInt(FIELD_END_MINUTE, 30).coerceIn(0, 59)
        val enabled = json.optBoolean(FIELD_ENABLED, true)
        val targets = parseJsonArray(json.optJSONArray(FIELD_TARGETS))
        LockdownWindow(
            start = TimeOfDay(startHour, startMin),
            end = TimeOfDay(endHour, endMin),
            enabled = enabled,
            targetPackages = targets,
        )
    }.getOrElse { LockdownWindow() }

    private fun parseStringSet(raw: String, field: String): Set<String> = runCatching {
        val json = JSONObject(raw)
        parseJsonArray(json.optJSONArray(field))
    }.getOrElse { emptySet() }

    private fun parseJsonArray(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val out = linkedSetOf<String>()
        for (i in 0 until arr.length()) {
            val item = arr.optString(i, "").trim()
            if (item.isNotEmpty()) out += item
        }
        return out
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_lockdown_window_store"
        private const val KEY_ALIAS = "hisn_lockdown_store_aes256_gcm_v1"
        private const val KEY_STATE = "lockdown_state_v2"
        private const val FIELD_START_HOUR = "start_hour"
        private const val FIELD_START_MINUTE = "start_minute"
        private const val FIELD_END_HOUR = "end_hour"
        private const val FIELD_END_MINUTE = "end_minute"
        private const val FIELD_ENABLED = "enabled"
        private const val FIELD_TARGETS = "target_packages"
        private const val FIELD_SUSPENDED_BY_HISN = "suspended_by_hisn"
    }
}

data class LockdownEnforcementResult(
    val isWindowActiveNow: Boolean,
    val suspendedPackagesCount: Int,
    val isEnforcedByDeviceOwner: Boolean,
)

/**
 * Evaluates and enforces Scheduled Dark-Hours Lockdown rules with strict opt-in targeting (FR-05).
 *
 * Never suspends apps blindly: only apps explicitly opted in by the user via
 * [LockdownWindow.targetPackages] are eligible, and critical system/IME/dialer/SMS/launcher/
 * accessibility/Quran packages are unconditionally protected via [isNeverSuspendablePackage].
 */
object ScheduledLockdownEngine {

    val DEFAULT_ESSENTIAL_PACKAGES: Set<String> = setOf(
        "org.hisn.app",
        "org.hisn.app.fortress",
        // Critical Android system UI, telephony, SMS, emergency, settings, clocks, and launchers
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
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.sec.android.app.clockpackage",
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
        if (packageName in essentialPackages) return false
        return if (window.targetPackages.isEmpty()) {
            false
        } else {
            packageName in window.targetPackages
        }
    }

    /**
     * Computes all packages on this device that must NEVER be suspended under any circumstance:
     * Hisn itself, system UI, settings, active launcher, default dialer, default SMS,
     * all enabled keyboards (IMEs), enabled accessibility services, clocks, and Quran apps.
     */
    fun resolveProtectedPackages(
        context: Context,
        essentialPackages: Set<String> = DEFAULT_ESSENTIAL_PACKAGES,
    ): Set<String> {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val protectedSet = essentialPackages.toMutableSet()
        protectedSet += appContext.packageName

        // Active default Home launcher
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val homeResolve = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        homeResolve?.activityInfo?.packageName?.let { protectedSet += it }

        // Default Dialer
        val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
        runCatching { telecom?.defaultDialerPackage }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { protectedSet += it }

        // Default SMS app
        runCatching { Telephony.Sms.getDefaultSmsPackage(appContext) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { protectedSet += it }

        // All enabled Keyboards (IMEs)
        val imm = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        runCatching { imm?.enabledInputMethodList.orEmpty() }
            .getOrDefault(emptyList())
            .mapNotNull { it.packageName }
            .filter { it.isNotBlank() }
            .forEach { protectedSet += it }

        // All enabled Accessibility Services
        val am = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        runCatching { am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).orEmpty() }
            .getOrDefault(emptyList())
            .mapNotNull { it.resolveInfo?.serviceInfo?.packageName }
            .filter { it.isNotBlank() }
            .forEach { protectedSet += it }

        return protectedSet
    }

    fun isNeverSuspendablePackage(
        context: Context,
        packageName: String,
        essentialPackages: Set<String> = DEFAULT_ESSENTIAL_PACKAGES,
    ): Boolean {
        if (packageName.isBlank()) return true
        return packageName in resolveProtectedPackages(context, essentialPackages)
    }

    /**
     * Lists user-launchable applications eligible for opt-in dark-hours lockdown selection
     * (works for Chrome, YouTube, TikTok, etc. via `<queries>` without `QUERY_ALL_PACKAGES`
     * and without excluding `FLAG_SYSTEM` pre-installed browsers, while strictly hiding
     * protected system/IME/phone/Quran apps).
     */
    fun listSelectableApps(
        context: Context,
        essentialPackages: Set<String> = DEFAULT_ESSENTIAL_PACKAGES,
    ): List<SelectableAppInfo> {
        val pm = context.applicationContext.packageManager
        val protectedSet = resolveProtectedPackages(context, essentialPackages)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcherIntent, 0)
        }

        val byPackage = LinkedHashMap<String, SelectableAppInfo>()
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName?.trim().orEmpty()
            if (pkg.isEmpty() || pkg in protectedSet || pkg in byPackage) continue
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg).ifBlank { pkg }
            byPackage[pkg] = SelectableAppInfo(packageName = pkg, label = label)
        }
        return byPackage.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    /**
     * Resolves ONLY the opted-in [LockdownWindow.targetPackages] filtered through [resolveProtectedPackages].
     */
    fun resolveTargetPackagesForSuspension(
        context: Context,
        window: LockdownWindow,
        essentialPackages: Set<String> = DEFAULT_ESSENTIAL_PACKAGES,
    ): Set<String> {
        if (window.targetPackages.isEmpty()) return emptySet()
        val protectedSet = resolveProtectedPackages(context, essentialPackages)
        return window.targetPackages
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in protectedSet }
            .toSet()
    }

    /**
     * Enforces or lifts package suspension via [FortressPolicyController.setPackagesSuspended]
     * strictly for user-selected [LockdownWindow.targetPackages], and tracks `suspendedByHisn`
     * in [LockdownWindowStore] so apps suspended by Hisn are ALWAYS unsuspended when the window
     * ends or lockdown is disabled.
     */
    fun enforceNow(
        context: Context,
        window: LockdownWindow,
        policyController: FortressPolicyController,
        store: LockdownWindowStore = LockdownWindowStore(context),
        timeProvider: LocalTimeOfDayProvider = SystemLocalTimeOfDayProvider,
    ): LockdownEnforcementResult {
        val activeNow = isLockdownActive(window, timeProvider)
        val previouslySuspended = store.loadSuspendedByHisn()

        if (!activeNow) {
            if (previouslySuspended.isEmpty()) {
                return LockdownEnforcementResult(
                    isWindowActiveNow = false,
                    suspendedPackagesCount = 0,
                    isEnforcedByDeviceOwner = false,
                )
            }
            val unsuspendResult = policyController.setPackagesSuspended(
                context = context,
                packageNames = previouslySuspended,
                suspended = false,
            )
            when (unsuspendResult) {
                is PolicyApplyResult.Applied -> store.saveSuspendedByHisn(emptySet())
                is PolicyApplyResult.PartialFailure -> {
                    val remaining = previouslySuspended - unsuspendResult.appliedRestrictions
                    store.saveSuspendedByHisn(remaining)
                }
                PolicyApplyResult.NotDeviceOwner,
                PolicyApplyResult.NotSupportedInStandardFlavor,
                -> store.saveSuspendedByHisn(emptySet())
                is PolicyApplyResult.Failed -> Unit
            }
            return LockdownEnforcementResult(
                isWindowActiveNow = false,
                suspendedPackagesCount = 0,
                isEnforcedByDeviceOwner = unsuspendResult is PolicyApplyResult.Applied ||
                    unsuspendResult is PolicyApplyResult.PartialFailure,
            )
        }

        val desiredTargets = resolveTargetPackagesForSuspension(context, window)

        // Unsuspend any package that was previously suspended by Hisn but removed from targetPackages.
        val removedFromTargets = previouslySuspended - desiredTargets
        if (removedFromTargets.isNotEmpty()) {
            policyController.setPackagesSuspended(
                context = context,
                packageNames = removedFromTargets,
                suspended = false,
            )
        }

        if (desiredTargets.isEmpty()) {
            store.saveSuspendedByHisn(emptySet())
            return LockdownEnforcementResult(
                isWindowActiveNow = true,
                suspendedPackagesCount = 0,
                isEnforcedByDeviceOwner = false,
            )
        }

        val applyResult = policyController.setPackagesSuspended(
            context = context,
            packageNames = desiredTargets,
            suspended = true,
        )
        val enforced = applyResult is PolicyApplyResult.Applied || applyResult is PolicyApplyResult.PartialFailure
        val actuallySuspended = when (applyResult) {
            is PolicyApplyResult.Applied -> desiredTargets
            is PolicyApplyResult.PartialFailure -> applyResult.appliedRestrictions
            else -> emptySet()
        }
        store.saveSuspendedByHisn(actuallySuspended)

        return LockdownEnforcementResult(
            isWindowActiveNow = true,
            suspendedPackagesCount = actuallySuspended.size,
            isEnforcedByDeviceOwner = enforced,
        )
    }
}
