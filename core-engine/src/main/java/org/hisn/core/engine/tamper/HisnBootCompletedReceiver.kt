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
        // Advance recorded boot count only on consecutive or initial boots; preserve gap/regression
        // evidence if a boot was skipped (e.g. Safe Mode) or regressed so TamperDetector reports it.
        if (previous == null || snapshot.bootCount == previous + 1 || snapshot.bootCount == previous) {
            store.recordBootCount(snapshot.bootCount)
        }
    }
}
