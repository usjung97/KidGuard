package com.kidguard.app

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import com.kidguard.ui.ButtonStyle
import com.kidguard.ui.Navigator
import com.kidguard.ui.Navigator.Screen
import com.kidguard.ui.Tone
import com.kidguard.ui.Ui

/**
 * QR 코드로 등록(공장 초기화 직후 첫 화면 6번 누르기)했을 때, KidGuard 처음 설정으로 이어 주기.
 *
 * Android 가 부르는 순서 (Android 12+):
 *  1. GET_PROVISIONING_MODE → "기기 전체 관리(Device Owner)"로 답한다
 *  2. ADMIN_POLICY_COMPLIANCE → 등록 완료 안내 화면. '계속'을 누르면 휴대폰 기본 설정이 이어진다
 *  3. 기본 설정이 끝나면 PROFILE_PROVISIONING_COMPLETE → 알림을 띄우고 KidGuard 를 연다
 * Android 10·11 은 1·2 없이 PROVISIONING_SUCCESSFUL 과 3 이 온다.
 * 어느 길이든 [Store.continueSetup] 을 켜 두므로, 사용자가 KidGuard 를 직접 열어도 처음 설정이 바로 나온다.
 */
object QrSetup {
    private const val CHANNEL = "setup"
    private const val NOTE_ID = 7001

    /** 관리 권한이 막 생겼을 때 (여러 번 불려도 된다). */
    fun onProvisioned(context: Context) {
        val store = Store.get(context)
        if (!store.isConfigured) store.continueSetup = true
        grantNotifications(context)
        PolicyManager(context).grantRuntimePermissions()
    }

    private fun grantNotifications(context: Context) {
        // 알림 권한 (Android 13+ 의 런타임 권한): Device Owner 는 묻지 않고 줄 수 있다.
        // 사용 시간 측정(GET_USAGE_STATS)은 런타임 권한이 아니라 appop 이라 이 방법으로 줄 수 없다 → 처음 설정 4단계 버튼으로 켠다.
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
            if (dpm.isDeviceOwnerApp(context.packageName))
                dpm.setPermissionGrantState(KidGuardAdminReceiver.component(context), context.packageName,
                    Manifest.permission.POST_NOTIFICATIONS, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
        }.onFailure { Log.w("KidGuard", "notification grant failed: $it") }
    }

    /**
     * 휴대폰 기본 설정이 끝났으면 KidGuard 를 열고, 아직이면 알림을 남기고 끝날 때까지 지켜본다 (설정 마법사를 가리지 않게).
     * Android 12+ 에서는 등록 완료 신호가 기본 설정이 끝나기 **전에** 오는 경우가 많아, 지켜보지 않으면 KidGuard 가 열리지 않았다.
     */
    fun continueToKidGuard(context: Context) {
        if (!Store.get(context).continueSetup) return
        grantNotifications(context)
        notify(context)
        if (userSetupComplete(context)) open(context) else SetupWatcher.start(context)
    }

    /** Device Owner 는 백그라운드에서 화면을 열 수 있다. 막히면 알림이 남는다. */
    fun open(context: Context) {
        runCatching {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }.onFailure { Log.w("KidGuard", "open after provisioning failed: $it") }
    }

    fun userSetupComplete(context: Context) =
        Settings.Secure.getInt(context.contentResolver, "user_setup_complete", 0) == 1

    private fun notify(context: Context) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "처음 설정", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTE_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("KidGuard 관리 권한이 등록되었습니다")
            .setContentText("눌러서 처음 설정(4단계)을 이어서 하세요")
            .setContentIntent(open).setAutoCancel(true).build())
    }.onFailure { Log.w("KidGuard", "setup notification failed: $it") }

    fun dismiss(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTE_ID) }
    }
}

/** QR 등록 중 Android 가 여는 화면 (manifest 의 GET_PROVISIONING_MODE, ADMIN_POLICY_COMPLIANCE, PROVISIONING_SUCCESSFUL). */
class ProvisioningActivity : Activity() {
    internal lateinit var nav: Navigator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            DevicePolicyManager.ACTION_GET_PROVISIONING_MODE -> answerMode()
            DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE -> { QrSetup.onProvisioned(this); showCompliance() }
            DevicePolicyManager.ACTION_PROVISIONING_SUCCESSFUL -> {
                // Android 10·11: 등록이 끝남. 기본 설정이 끝났으면 바로 처음 설정으로.
                QrSetup.onProvisioned(this)
                QrSetup.continueToKidGuard(this)
                finish()
            }
            else -> finish()
        }
    }

    /** 관리 방식: 이 휴대폰 전체를 관리(Device Owner). 업무 프로필 방식은 쓰지 않는다. */
    private fun answerMode() {
        val allowed = intent.getIntegerArrayListExtra(DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES)
        val full = DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE
        if (allowed != null && allowed.isNotEmpty() && full !in allowed) {
            setResult(RESULT_CANCELED) // 계정에서 시작한 업무 프로필 등록 등: KidGuard 는 지원하지 않음
        } else {
            setResult(RESULT_OK, Intent()
                .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, full)
                .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED, true))
        }
        finish()
    }

    private fun showCompliance() {
        val ui = Ui(this)
        nav = Navigator(this, ui)
        setContentView(nav.root)
        nav.setRoot(complianceScreen(ui))
    }

    internal fun complianceScreen(ui: Ui): Screen = Screen("KidGuard", "관리 권한 등록", autoRefresh = false) {
        addView(ui.hero("관리 권한이 등록되었습니다", "QR 등록 완료", Tone.SUCCESS, "✅"))
        addView(ui.card {
            addView(ui.heading("이제 남은 순서"))
            addView(ui.body("1. '계속'을 눌러 휴대폰 기본 설정(Wi-Fi, 약관, 화면 잠금 등)을 마칩니다.\n" +
                "2. 끝나면 KidGuard가 열리고 처음 설정 4단계(보호자 연락처 → 보호자 휴대폰 연결 → 비상 마스터키 → 보호 시작)가 이어집니다.\n" +
                "3. KidGuard가 열리지 않으면 알림이나 앱 목록에서 KidGuard를 눌러 주세요.").apply { setPadding(0, ui.dp(6), 0, 0) })
        })
        addView(ui.notice("보호자 휴대폰(KidGuard 보호자 앱)을 옆에 준비해 주세요. 2단계에서 QR을 찍습니다.", Tone.INFO, "📱"))
        addView(ui.card {
            addView(ui.heading("기본 설정 중 주의"))
            addView(ui.body("• Google 계정·삼성 계정 로그인은 '건너뛰기'. 계정은 처음 설정을 마친 뒤 보호자가 '계정 추가 허용'으로 넣습니다.\n" +
                "• '이전 기기에서 데이터 가져오기'(스마트스위치, 백업 복원)는 '건너뛰기'. 관리 권한 폰에서는 쓸 수 없고 앱이 섞여 들어옵니다.\n" +
                "• 이전 Google 계정 확인(초기화 보호, FRP) 화면이 나오면 이 폰에 마지막으로 로그인했던 Google 계정과 비밀번호가 필요합니다. 미리 준비해 두세요.\n" +
                "• 화면 잠금(PIN·패턴)은 자녀가 쓸 것으로 정합니다. 보호자는 따로 기억해 두세요.").apply { setPadding(0, ui.dp(6), 0, 0) })
        })
        addView(ui.button("계속") { done() })
    }

    private fun done() { setResult(RESULT_OK); finish() }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = done() // 취소하면 등록이 실패할 수 있으므로 뒤로 가기도 '계속'과 같게
}
