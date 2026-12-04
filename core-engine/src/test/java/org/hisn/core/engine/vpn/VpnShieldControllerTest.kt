package org.hisn.core.engine.vpn

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class VpnShieldControllerTest {

    @Before
    fun setUp() {
        VpnShieldController.resetForTest()
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `startShield starts foreground service and stopShield uses background-safe stopService`() {
        val app = RuntimeEnvironment.getApplication()
        val shadowApp = shadowOf(app)

        VpnShieldController.startShield(app)
        val started = shadowApp.nextStartedService
        assertNotNull(started)
        assertEquals(HisnVpnService.ACTION_START, started.action)

        // stopShield must call stopService() rather than startService() to avoid Android 8+ background crash
        VpnShieldController.stopShield(app)
        assertNull(shadowApp.nextStartedService)
        val stopped = shadowApp.nextStoppedService
        assertNotNull(stopped)
        assertEquals(HisnVpnService::class.java.name, stopped.component?.className)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q, 35])
    fun `HisnVpnService is exported with BIND_VPN_SERVICE permission for Always-On VPN`() {
        val app = RuntimeEnvironment.getApplication()
        val serviceInfo = app.packageManager.getServiceInfo(
            ComponentName(app, HisnVpnService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertTrue(serviceInfo.exported)
        assertEquals(android.Manifest.permission.BIND_VPN_SERVICE, serviceInfo.permission)
    }
}
