package org.hisn.core.engine.lockdown

import android.app.AlarmManager
import android.content.Context
import android.os.Build
import org.hisn.core.engine.policy.FortressPolicyController
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.policy.PolicyApplyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ScheduledLockdownEngineTest {

    private class RecordingPolicyController : FortressPolicyController {
        val calls = mutableListOf<Pair<Set<String>, Boolean>>()
        var failResult: PolicyApplyResult? = null

        override fun inspectStatus(context: Context) = FortressPolicyStatus(
            isFortressFlavor = true,
            isDeviceOwnerActive = true,
            isSafeBootDisallowed = true,
            isProfileIsolationEnforced = true,
            sdkInt = Build.VERSION.SDK_INT,
        )

        override fun applyPhase0SpikePolicies(context: Context) = PolicyApplyResult.Applied(emptySet())
        override fun applyPhase1FortressPolicies(
            context: Context,
            lockDebugging: Boolean,
            enforceAlwaysOnVpn: Boolean,
        ) = PolicyApplyResult.Applied(emptySet())

        override fun setSystemGrayscale(context: Context, enabled: Boolean) = PolicyApplyResult.Applied(emptySet())

        override fun setPackagesSuspended(
            context: Context,
            packageNames: Collection<String>,
            suspended: Boolean,
        ): PolicyApplyResult {
            calls += packageNames.toSet() to suspended
            return failResult ?: PolicyApplyResult.Applied(packageNames.toSet())
        }
    }

    @Test
    fun `overnight dark-hours window 23_30 to 05_30 handles midnight wrap-around`() {
        val window = LockdownWindow(
            start = TimeOfDay(23, 30),
            end = TimeOfDay(5, 30),
            enabled = true,
        )

        assertFalse(window.isActiveAt(TimeOfDay(23, 29)))
        assertTrue(window.isActiveAt(TimeOfDay(23, 30)))
        assertTrue(window.isActiveAt(TimeOfDay(0, 0)))
        assertTrue(window.isActiveAt(TimeOfDay(3, 15)))
        assertTrue(window.isActiveAt(TimeOfDay(5, 29)))
        assertFalse(window.isActiveAt(TimeOfDay(5, 30)))
        assertFalse(window.isActiveAt(TimeOfDay(14, 0)))
    }

    @Test
    fun `same-day window and disabled window evaluate accurately`() {
        val afternoon = LockdownWindow(
            start = TimeOfDay(13, 0),
            end = TimeOfDay(15, 0),
            enabled = true,
        )
        assertFalse(afternoon.isActiveAt(TimeOfDay(12, 59)))
        assertTrue(afternoon.isActiveAt(TimeOfDay(13, 0)))
        assertTrue(afternoon.isActiveAt(TimeOfDay(14, 59)))
        assertFalse(afternoon.isActiveAt(TimeOfDay(15, 0)))

        val disabled = afternoon.copy(enabled = false)
        assertFalse(disabled.isActiveAt(TimeOfDay(14, 0)))
    }

    @Test
    fun `default targetPackages is empty and only opted-in non-essential apps are blocked`() {
        val defaultWindow = LockdownWindow(TimeOfDay(23, 30), TimeOfDay(5, 30), enabled = true)
        assertTrue(defaultWindow.targetPackages.isEmpty())

        val lateNight = TimeOfDay(1, 15)
        // With empty opt-in list, NO app is blocked blindly
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.chrome", defaultWindow, lateNight))

        val optedIn = defaultWindow.copy(
            targetPackages = setOf("com.android.chrome", "com.zhiliaoapp.musically"),
        )
        assertTrue(ScheduledLockdownEngine.shouldBlockApp("com.android.chrome", optedIn, lateNight))
        assertTrue(ScheduledLockdownEngine.shouldBlockApp("com.zhiliaoapp.musically", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.example.other", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.dialer", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.quran.labs.androidquran", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("org.hisn.app.fortress", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.systemui", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.phone", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("   ", optedIn, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.chrome", optedIn, TimeOfDay(10, 0)))
    }

    @Test
    fun `handles 24h equal start-end window, invalid TimeOfDay bounds, and Locale_ROOT formatting`() {
        val fullDay = LockdownWindow(start = TimeOfDay(0, 0), end = TimeOfDay(0, 0), enabled = true)
        assertTrue(fullDay.isActiveAt(TimeOfDay(0, 0)))
        assertTrue(fullDay.isActiveAt(TimeOfDay(14, 45)))
        assertFalse(fullDay.copy(enabled = false).isActiveAt(TimeOfDay(14, 45)))

        assertTrue(runCatching { TimeOfDay(24, 0) }.isFailure)
        assertTrue(runCatching { TimeOfDay(-1, 0) }.isFailure)
        assertTrue(runCatching { TimeOfDay(12, 60) }.isFailure)

        val prevLocale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("ar", "EG"))
            assertEquals("23:30", TimeOfDay(23, 30).formatted())
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun `NtpBackedTimeOfDayProvider uses NTP epoch when available without blocking`() {
        // 2026-01-01T23:45:00Z = 1767311100000L
        var elapsed = 1_000L
        val ntpProvider = NtpBackedTimeOfDayProvider(
            ntpVerifier = { 1_767_311_100_000L },
            zoneIdProvider = { java.time.ZoneOffset.UTC },
            elapsedMsProvider = { elapsed },
        )
        assertEquals(TimeOfDay(23, 45), ntpProvider.currentTimeOfDay())

        // Advancing monotonic elapsed time by 20 minutes updates time without re-querying network
        elapsed += 20L * 60_000L
        assertEquals(TimeOfDay(0, 5), ntpProvider.currentTimeOfDay())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `enforceNow suspends ONLY opted-in non-essential apps and guarantees unsuspension outside window`() {
        val context = RuntimeEnvironment.getApplication()
        val store = LockdownWindowStore(context, "test_lockdown_enforce_store")
        val recorder = RecordingPolicyController()

        // 1. Default empty targets during dark hours -> suspends ZERO apps!
        val emptyWindow = LockdownWindow(TimeOfDay(23, 30), TimeOfDay(5, 30), enabled = true)
        val emptyResult = ScheduledLockdownEngine.enforceNow(
            context = context,
            window = emptyWindow,
            policyController = recorder,
            store = store,
            timeProvider = { TimeOfDay(1, 0) },
        )
        assertEquals(0, emptyResult.suspendedPackagesCount)
        assertTrue(recorder.calls.isEmpty())

        // 2. Opt in Chrome + SystemUI -> SystemUI is stripped by hard allowlist; only Chrome suspended!
        val optedIn = emptyWindow.copy(
            targetPackages = setOf("com.android.chrome", "com.android.systemui", "com.quran.labs.androidquran"),
        )
        store.save(optedIn)
        val activeResult = ScheduledLockdownEngine.enforceNow(
            context = context,
            window = optedIn,
            policyController = recorder,
            store = store,
            timeProvider = { TimeOfDay(1, 0) },
        )
        assertTrue(activeResult.isWindowActiveNow)
        assertTrue(activeResult.isEnforcedByDeviceOwner)
        assertEquals(1, activeResult.suspendedPackagesCount)
        assertEquals(setOf("com.android.chrome") to true, recorder.calls.last())
        assertEquals(setOf("com.android.chrome"), store.loadSuspendedByHisn())

        // 3. Morning arrives (05:30) -> MUST automatically unsuspend Chrome and clear suspendedByHisn
        val morningResult = ScheduledLockdownEngine.enforceNow(
            context = context,
            window = optedIn,
            policyController = recorder,
            store = store,
            timeProvider = { TimeOfDay(5, 30) },
        )
        assertFalse(morningResult.isWindowActiveNow)
        assertEquals(0, morningResult.suspendedPackagesCount)
        assertEquals(setOf("com.android.chrome") to false, recorder.calls.last())
        assertTrue(store.loadSuspendedByHisn().isEmpty())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, 35])
    fun `LockdownAlarmScheduler computes exact boundary delays and schedules background alarm`() {
        val window = LockdownWindow(TimeOfDay(23, 30), TimeOfDay(5, 30), enabled = true)
        assertEquals(30L * 60_000L, LockdownAlarmScheduler.computeMillisUntilNextBoundary(window, 23 * 60))
        assertEquals(60L * 60_000L, LockdownAlarmScheduler.computeMillisUntilNextBoundary(window, 4 * 60 + 30))

        val context = RuntimeEnvironment.getApplication()
        val store = LockdownWindowStore(context, "test_lockdown_alarm_store")
        LockdownAlarmScheduler.scheduleNextTransition(
            context = context,
            window = window,
            store = store,
            timeProvider = { TimeOfDay(23, 0) },
        )
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        assertNotNull(shadowOf(alarmManager).nextScheduledAlarm)

        LockdownAlarmScheduler.scheduleNextTransition(
            context = context,
            window = window.copy(enabled = false),
            store = store,
            timeProvider = { TimeOfDay(23, 0) },
        )
        assertNull(shadowOf(alarmManager).nextScheduledAlarm)
    }
}
