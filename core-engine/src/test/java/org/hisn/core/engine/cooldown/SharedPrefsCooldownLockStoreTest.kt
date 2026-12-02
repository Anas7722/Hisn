package org.hisn.core.engine.cooldown

import android.os.Build
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class SharedPrefsCooldownLockStoreTest {

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `persists and restores monotonic cooldown lock across manager instances`() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 4)

        val firstManager = CooldownLockManager.create(context)
        val initial = firstManager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 48)
        assertTrue(initial is CooldownLockStatus.Locked)

        val secondManager = CooldownLockManager.create(context)
        val restored = secondManager.inspectStatus()
        assertTrue(restored is CooldownLockStatus.Locked)
        val locked = restored as CooldownLockStatus.Locked
        assertEquals(CooldownProtectedAction.WEAKEN_SHIELD, locked.action)
        assertEquals(48L * CooldownLockManager.MILLIS_PER_HOUR, locked.requiredDurationMillis)

        secondManager.cancelPendingRequest()
        assertEquals(CooldownLockStatus.Idle, firstManager.inspectStatus())
    }
}
