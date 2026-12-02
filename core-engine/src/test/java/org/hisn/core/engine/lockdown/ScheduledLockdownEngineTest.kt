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
    }
}
