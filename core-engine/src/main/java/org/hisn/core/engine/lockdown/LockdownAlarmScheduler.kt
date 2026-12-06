package org.hisn.core.engine.lockdown

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Schedules background transition alarms at the next [LockdownWindow.start] / [LockdownWindow.end]
 * boundary via [AlarmManager] (`ELAPSED_REALTIME_WAKEUP` + `setAndAllowWhileIdle`) so scheduled
 * suspension and automatic unsuspension run reliably without requiring user interaction or
 * `SCHEDULE_EXACT_ALARM` permission on API 26-35.
 */
object LockdownAlarmScheduler {
    const val ACTION_EVALUATE_LOCKDOWN = "org.hisn.core.engine.lockdown.ACTION_EVALUATE_LOCKDOWN"
    private const val REQUEST_CODE = 2045
    private const val MINUTES_PER_DAY = 24 * 60
    private const val MILLIS_PER_MINUTE = 60L * 1000L

    fun computeMillisUntilNextBoundary(
        window: LockdownWindow,
        currentMinuteOfDay: Int,
    ): Long {
        val safeNow = currentMinuteOfDay.mod(MINUTES_PER_DAY)
        val startMin = window.start.minuteOfDay
        val endMin = window.end.minuteOfDay

        if (startMin == endMin) {
            // 24h window: re-verify once per hour as a safety watchdog
            return 60L * MILLIS_PER_MINUTE
        }

        val minutesToStart = positiveMinutesUntil(safeNow, startMin)
        val minutesToEnd = positiveMinutesUntil(safeNow, endMin)
        val nextMinutes = minOf(minutesToStart, minutesToEnd)
        return nextMinutes * MILLIS_PER_MINUTE
    }

    private fun positiveMinutesUntil(nowMinute: Int, targetMinute: Int): Int {
        val diff = (targetMinute - nowMinute).mod(MINUTES_PER_DAY)
        return if (diff == 0) MINUTES_PER_DAY else diff
    }

    fun scheduleNextTransition(
        context: Context,
        window: LockdownWindow,
        store: LockdownWindowStore = LockdownWindowStore(context),
        timeProvider: LocalTimeOfDayProvider = SystemLocalTimeOfDayProvider,
    ) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = buildPendingIntent(appContext)

        val shouldKeepScheduled = window.enabled || store.loadSuspendedByHisn().isNotEmpty()
        if (!shouldKeepScheduled) {
            alarmManager.cancel(pendingIntent)
            return
        }

        val now = timeProvider.currentTimeOfDay()
        val delayMs = computeMillisUntilNextBoundary(window, now.minuteOfDay)
        val triggerAtElapsed = SystemClock.elapsedRealtime() + delayMs

        alarmManager.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtElapsed,
            pendingIntent,
        )
    }

    fun cancel(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        alarmManager.cancel(buildPendingIntent(appContext))
    }

    private fun buildPendingIntent(appContext: Context): PendingIntent {
        val intent = Intent(appContext, HisnLockdownReceiver::class.java).apply {
            action = ACTION_EVALUATE_LOCKDOWN
        }
        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
