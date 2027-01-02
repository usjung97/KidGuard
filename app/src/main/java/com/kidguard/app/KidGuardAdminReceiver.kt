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

    /**
     * 가벼운 모드: 기기 관리자를 끄려 할 때 (KidGuard를 지우려면 먼저 꺼야 한다). 보호자에게 마지막 알림을 보내고,
     * 확인 창에 보일 말을 돌려준다. 강한 모드에서는 관리 권한이 있어 이 화면에 오지 않는다.
     */
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence? {
        if (!Protection.isLight(context)) return null
        Watchdog.onAdminDisableRequested(context)
        return "KidGuard 보호(화면 잠그기, 삭제 막기)가 꺼지고 보호자에게 알림이 갑니다."
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Watchdog.onAdminDisabled(context)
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
