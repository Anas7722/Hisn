package org.hisn.core.engine.lockdown

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledLockdownEngineTest {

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
    fun `blocks browsers and social apps during lockdown while allowing essential apps`() {
        val window = LockdownWindow(TimeOfDay(23, 30), TimeOfDay(5, 30), enabled = true)
        val lateNight = TimeOfDay(1, 15)

        assertTrue(ScheduledLockdownEngine.shouldBlockApp("com.android.chrome", window, lateNight))
        assertTrue(ScheduledLockdownEngine.shouldBlockApp("com.zhiliaoapp.musically", window, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.dialer", window, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.quran.labs.androidquran", window, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("org.hisn.app.fortress", window, lateNight))

        // Outside lockdown window -> nothing blocked
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.chrome", window, TimeOfDay(10, 0)))

        // Critical Android system UI / telephony / launcher packages must never be blocked
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.systemui", window, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.phone", window, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.incallui", window, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("com.android.launcher3", window, lateNight))
        assertFalse(ScheduledLockdownEngine.shouldBlockApp("   ", window, lateNight))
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
            org.junit.Assert.assertEquals("23:30", TimeOfDay(23, 30).formatted())
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun `NtpBackedTimeOfDayProvider uses NTP epoch when available`() {
        // 2026-01-01T23:45:00Z = 1767311100000L
        val ntpProvider = NtpBackedTimeOfDayProvider(
            ntpVerifier = { 1_767_311_100_000L },
            zoneIdProvider = { java.time.ZoneOffset.UTC },
        )
        val tod = ntpProvider.currentTimeOfDay()
        org.junit.Assert.assertEquals(TimeOfDay(23, 45), tod)
    }
}
