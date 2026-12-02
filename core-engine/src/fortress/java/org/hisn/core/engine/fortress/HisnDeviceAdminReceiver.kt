package org.hisn.core.engine.fortress

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context

/**
 * Device Owner receiver isolated exclusively to the `fortress` Build Flavor (ADR-002).
 */
class HisnDeviceAdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, HisnDeviceAdminReceiver::class.java)
    }
}
