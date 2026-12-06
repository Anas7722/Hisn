package org.hisn.core.engine.tamper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.hisn.core.engine.AndroidMonotonicClockProvider

/**
 * Records [android.provider.Settings.Global.BOOT_COUNT] on every normal device boot so
 * [TamperDetector] can accurately detect unprotected boots (e.g., Safe Mode boots where user
 * BroadcastReceivers do not run) without false positives after normal reboots.
 */
class HisnBootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            return
        }
        val snapshot = AndroidMonotonicClockProvider(context).currentSnapshot()
        if (!snapshot.bootCountAvailable) return

        val store = TamperStateStore(context)
        val previous = store.getLastRecordedBootCount()
        when {
            previous == null -> store.recordBootCount(snapshot.bootCount)
            snapshot.bootCount > previous + 1 -> {
                // Record the missed boot gap explicitly before advancing boot count so evidence persists
                // across subsequent inspections without double-counting.
                store.addUnacknowledgedBootGaps(snapshot.bootCount - previous - 1)
                store.recordBootCount(snapshot.bootCount)
            }
            snapshot.bootCount >= previous -> store.recordBootCount(snapshot.bootCount)
            // Regression (snapshot.bootCount < previous): preserve previous baseline so TamperDetector reports it.
        }
    }
}
