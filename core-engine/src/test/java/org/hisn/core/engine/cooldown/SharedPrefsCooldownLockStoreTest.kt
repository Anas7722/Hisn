package org.hisn.core.engine.cooldown

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
class SharedPrefsCooldownLockStoreTest {

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `persists encrypted lock and tracks monotonic elapsed time across timezone changes in Robolectric`() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 4)

        val firstManager = CooldownLockManager.create(context, OfflineNtpTimeVerifier)
        val initial = firstManager.requestUnlock(CooldownProtectedAction.WEAKEN_SHIELD, durationHours = 48)
        assertTrue(initial is CooldownLockStatus.Locked)

        // Verify raw SharedPreferences contains encrypted payload and zero plaintext fields.
        val rawPrefs = context.getSharedPreferences(
            SharedPrefsCooldownLockStore.DEFAULT_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val encrypted = rawPrefs.getString(SharedPrefsCooldownLockStore.KEY_ENCRYPTED_PAYLOAD, null)
        assertNotNull(encrypted)
        assertFalse(encrypted!!.contains("WEAKEN_SHIELD"))
        assertNull(rawPrefs.getString("action", null))

        // Shifting device timezone and advancing real monotonic uptime by 1 hour must only deduct 1 hour.
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            val beforeElapsed = SystemClock.elapsedRealtime()
            ShadowSystemClock.advanceBy(Duration.ofHours(1))
            assertEquals(beforeElapsed + CooldownLockManager.MILLIS_PER_HOUR, SystemClock.elapsedRealtime())

            val secondManager = CooldownLockManager.create(context, OfflineNtpTimeVerifier)
            val restored = secondManager.inspectStatus()
            assertTrue(restored is CooldownLockStatus.Locked)
            val locked = restored as CooldownLockStatus.Locked
            assertEquals(CooldownProtectedAction.WEAKEN_SHIELD, locked.action)
            assertEquals(48L * CooldownLockManager.MILLIS_PER_HOUR, locked.requiredDurationMillis)
            assertEquals(47L * CooldownLockManager.MILLIS_PER_HOUR, locked.remainingMillis)
            assertNull(secondManager.consumeReadyUnlock())

            assertTrue(secondManager.cancelPendingRequest())
            assertEquals(CooldownLockStatus.Idle, firstManager.inspectStatus())
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `tampered encrypted payload fails closed with tamperDetected and minimum 24h lock`() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 2)

        val manager = CooldownLockManager.create(context, OfflineNtpTimeVerifier)
        manager.requestUnlock(CooldownProtectedAction.DISABLE_VPN, durationHours = 24)

        // Corrupt the encrypted payload in SharedPreferences XML
        val rawPrefs = context.getSharedPreferences(
            SharedPrefsCooldownLockStore.DEFAULT_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        rawPrefs.edit()
            .putString(SharedPrefsCooldownLockStore.KEY_ENCRYPTED_PAYLOAD, "v1:corrupted_tampered_data")
            .commit()

        val status = manager.inspectStatus()
        assertTrue(status is CooldownLockStatus.Locked)
        val locked = status as CooldownLockStatus.Locked
        assertTrue(locked.tamperDetected)
        assertEquals(24L * CooldownLockManager.MILLIS_PER_HOUR, locked.remainingMillis)
        assertNull(manager.consumeReadyUnlock())
        assertFalse(manager.cancelPendingRequest())
    }
}
