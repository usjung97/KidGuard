package com.kidguard.app

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * 가벼운 모드의 앱 제한 (관리 권한이 없어 앱을 정지할 수 없을 때).
 *  - 사용 금지 시간·하루 사용 시간이 끝난 앱(Store.suspendedByUs)이 앞으로 오면 홈으로 보내고 안내를 띄운다.
 *  - 잠금 중(Store.deviceLocked)에 전화 외의 앱으로 나가면 잠금 화면(덮개)을 다시 띄운다.
 * 화면 내용은 읽지 않는다: 앞에 온 앱 이름(창 바뀜)만 본다 (accessibility_service.xml).
 * 강한 모드에서는 켜져 있어도 아무것도 하지 않는다 (앱 정지와 Lock Task가 대신한다).
 */
class KidGuardAccessibilityService : AccessibilityService() {
    private var lastToastAt = 0L

    override fun onServiceConnected() {
        running = this
        Log.i(TAG, "accessibility connected")
        Watchdog.check(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (!Protection.isLight(this)) return
        val store = Store.get(this)
        when {
            store.deviceLocked && !allowedWhileLocked(pkg) -> LockScreenActivity.show(this)
            pkg in store.suspendedByUs -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                val now = System.currentTimeMillis()
                if (now - lastToastAt > 3_000) {
                    lastToastAt = now
                    Toast.makeText(this, "${Apps.label(this, pkg)}: 지금은 쓸 수 없는 시간입니다 (보호자 규칙)", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 잠금 중에도 되는 것: KidGuard(덮개), 전화, 시스템 화면(알림창·전원 메뉴·긴급 전화). */
    private fun allowedWhileLocked(pkg: String): Boolean =
        pkg == packageName || pkg == getSystemService(TelecomManager::class.java)?.defaultDialerPackage ||
            pkg in ALWAYS_ALLOWED || pkg.contains("incallui") || pkg.contains("emergency") || pkg == keyboardPackage()

    /** 키보드 (잠금 화면에서 비상 코드를 넣을 때 뜬다). */
    private fun keyboardPackage(): String? =
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.let { ComponentName.unflattenFromString(it)?.packageName }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (running === this) running = null
        Watchdog.onAccessibilityOff(applicationContext) // 설정에서 껐으면 보호자에게 알림
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KidGuard"
        @Volatile var running: KidGuardAccessibilityService? = null
        private val ALWAYS_ALLOWED = setOf("com.android.systemui", "android", "com.android.phone", "com.android.server.telecom", "com.samsung.android.incallui")

        fun component(context: Context) = ComponentName(context, KidGuardAccessibilityService::class.java)

        /** 설정 → 접근성에서 켜져 있는지. */
        fun isEnabled(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val me = component(context)
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
