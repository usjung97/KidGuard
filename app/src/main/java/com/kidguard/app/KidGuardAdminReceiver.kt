package com.kidguard.app

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context

class KidGuardAdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun component(context: Context) = ComponentName(context, KidGuardAdminReceiver::class.java)
    }
}
