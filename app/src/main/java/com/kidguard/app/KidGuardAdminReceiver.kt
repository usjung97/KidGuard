package com.kidguard.app

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

class KidGuardAdminReceiver : DeviceAdminReceiver() {
    /** 관리자가 된 순간 (adb 등록 포함): 문자 권한을 바로 준다 (처음 설정의 연결 시험 전에). */
    override fun onEnabled(context: Context, intent: Intent) {
        PolicyManager(context).grantRuntimePermissions()
    }

    /** QR 등록이 끝났을 때 (adb 등록에서는 오지 않는다): KidGuard 처음 설정으로 이어 준다. */
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        PolicyManager(context).grantRuntimePermissions()
        QrSetup.onProvisioned(context)
        QrSetup.continueToKidGuard(context)
    }

    companion object {
        fun component(context: Context) = ComponentName(context, KidGuardAdminReceiver::class.java)
    }
}
