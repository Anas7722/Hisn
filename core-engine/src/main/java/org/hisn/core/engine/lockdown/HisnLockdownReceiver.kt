package org.hisn.core.engine.lockdown

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.hisn.core.engine.cooldown.SntpTimeVerifier
import org.hisn.core.engine.policy.FortressPolicyControllerProvider
import java.util.concurrent.Executors

/**
 * Background receiver enforcing Scheduled Dark-Hours Lockdown and guaranteed automatic unsuspension
 * across window boundaries, device reboots (`BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED`), and
 * system clock/timezone changes (`TIME_SET`, `TIMEZONE_CHANGED`).
 */
class HisnLockdownReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        executor.execute {
            try {
                val store = LockdownWindowStore(appContext)
                val window = store.load()
                val timeProvider = NtpBackedTimeOfDayProvider(SntpTimeVerifier())
                ScheduledLockdownEngine.enforceNow(
                    context = appContext,
                    window = window,
                    policyController = FortressPolicyControllerProvider.create(),
                    store = store,
                    timeProvider = timeProvider,
                )
                LockdownAlarmScheduler.scheduleNextTransition(
                    context = appContext,
                    window = window,
                    store = store,
                    timeProvider = timeProvider,
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            LockdownAlarmScheduler.ACTION_EVALUATE_LOCKDOWN,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )

        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "HisnLockdownReceiver").apply { isDaemon = true }
        }
    }
}
