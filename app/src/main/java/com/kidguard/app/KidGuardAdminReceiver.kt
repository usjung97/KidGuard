package com.kidguard.app

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

class KidGuardAdminReceiver : DeviceAdminReceiver() {
    /** QR 등록이 끝났을 때 (adb 등록에서는 오지 않는다): KidGuard 처음 설정으로 이어 준다. */
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        QrSetup.onProvisioned(context)
        QrSetup.continueToKidGuard(context)
    }

    companion object {
        fun component(context: Context) = ComponentName(context, KidGuardAdminReceiver::class.java)
    }
}
