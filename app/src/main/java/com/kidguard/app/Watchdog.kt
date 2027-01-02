package com.kidguard.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kidguard.core.LightPermissions

/**
 * 가벼운 모드의 우회 감지. 관리 권한이 없어 설정을 막을 수 없으므로, 꺼진 것을 바로 보호자에게 알린다.
 *  - 바로 알아채는 것: VPN 끊김(onRevoke), 기기 관리자 해제 시도·해제, 접근성 꺼짐
 *  - 15분마다(그리고 앱을 열 때, 부팅, 매일 보고 때) 권한 전체를 다시 보고, 전에 켜져 있던 것이 꺼졌으면 알린다
 * 알림은 인터넷으로 먼저 보내고, 안 되면 문자로. 중요한 것(VPN, 기기 관리자, 접근성, 문자)은 문자로도 보낸다
 * (보호자 앱이 닫혀 있으면 인터넷 알림은 다음에 열 때 보이기 때문). 같은 상태는 다시 알리지 않는다.
 * 강한 모드에서는 아무것도 하지 않는다.
 */
object Watchdog {
    private const val TAG = "KidGuard"
    private const val CHANNEL = "kidguard_watch"
    private const val NOTE_ID = 11
    private val main = Handler(Looper.getMainLooper())

    /** 가벼운 모드에서 처음 설정의 '보호 시작'까지 마쳤을 때만 (설정 중에 권한을 켜고 끄는 것은 알리지 않는다). */
    private fun active(context: Context) = Protection.isLight(context) && Store.get(context).setupStep >= 4

    /** 보호 시작 때: 지금 상태를 기준으로 삼고 주기 점검을 건다. */
    fun start(context: Context) {
        if (!Protection.isLight(context)) return
        Store.get(context).lightGranted = LightState.granted(context)
        schedule(context)
    }

    fun stop(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context))
        Store.get(context).lightGranted = null
        context.getSystemService(NotificationManager::class.java).cancel(NOTE_ID)
    }

    /** 권한 전체를 다시 보고 꺼진 것을 알린다. 켜진 것은 조용히 기준에 넣는다. */
    fun check(context: Context) {
        if (!active(context)) return
        val store = Store.get(context)
        val now = LightState.granted(context)
        val prev = store.lightGranted
        store.lightGranted = now
        if (prev == null) return
        val lost = LightPermissions.lost(prev, now)
        if (lost.isNotEmpty()) alert(context, lost, now)
        if (LightPermissions.Key.VPN !in now) notifyChild(context) else clearChildNote(context)
    }

    /** VPN이 끊겼을 때 (설정에서 끊음, 다른 VPN 앱을 켬). 다시 켜 보고, 안 되면 자녀 폰에 안내를 띄운다. */
    fun onVpnRevoked(context: Context) {
        val app = context.applicationContext
        if (!active(app)) return
        val store = Store.get(app)
        if (store.isOpen() || store.isSuspended()) return
        val granted = LightState.granted(app) - LightPermissions.Key.VPN
        val prevHad = store.lightGranted?.contains(LightPermissions.Key.VPN) != false
        store.lightGranted = granted
        if (prevHad) alert(app, listOf(LightPermissions.Key.VPN), granted,
            "VPN 연결이 꺼졌습니다 (자녀 폰 설정에서 끊었거나 다른 VPN 앱을 켬) → 사이트 필터가 동작하지 않아 모든 사이트가 열립니다")
        // 동의가 남아 있으면 곧 다시 켠다. 없으면 자녀 폰 화면에서 다시 허용해야 한다
        main.postDelayed({
            if (VpnService.prepare(app) == null) runCatching { InternetGate.apply(app) }
            main.postDelayed({ check(app) }, 5_000)
            if (VpnService.prepare(app) != null) notifyChild(app)
        }, 2_000)
    }

    /** 기기 관리자를 끄려 할 때 (삭제 직전일 수 있다): 마지막 알림을 문자와 인터넷으로. */
    fun onAdminDisableRequested(context: Context) {
        if (!active(context)) return
        val granted = LightState.granted(context)
        alert(context, listOf(LightPermissions.Key.DEVICE_ADMIN), granted,
            "기기 관리자를 끄려고 합니다. KidGuard 삭제 직전일 수 있습니다 (삭제되면 매일 보고가 오지 않습니다)", force = true)
    }

    fun onAdminDisabled(context: Context) {
        if (!active(context)) return
        val store = Store.get(context)
        val granted = LightState.granted(context) - LightPermissions.Key.DEVICE_ADMIN
        val prevHad = store.lightGranted?.contains(LightPermissions.Key.DEVICE_ADMIN) != false
        store.lightGranted = granted
        if (prevHad) alert(context, listOf(LightPermissions.Key.DEVICE_ADMIN), granted)
    }

    fun onAccessibilityOff(context: Context) {
        if (!active(context)) return
        main.postDelayed({ check(context.applicationContext) }, 1_000) // 설정 값이 바뀐 뒤에 본다
    }

    /**
     * 보호자에게 알린다: 인터넷 먼저, 안 되거나 중요한 것이면 문자도.
     * @param force 인터넷이 되더라도 문자를 꼭 보낸다
     */
    fun alert(context: Context, lost: List<LightPermissions.Key>, granted: Set<LightPermissions.Key>, what: String? = null, force: Boolean = false) {
        val app = context.applicationContext
        val store = Store.get(app)
        val text = "[KidGuard] ALERT: " + LightPermissions.alertBody(lost, granted, what)
        Log.w(TAG, text)
        store.addCommandLog(Store.CommandEntry(System.currentTimeMillis(), "이 폰", "우회 감지", text.substringAfter(" | "), false))
        val sms = force || lost.any { it.critical }
        Thread {
            val net = runCatching { Remote.pushToParent(app, text) }.getOrDefault(false)
            if (!net || sms) store.parentNumbers.forEach { StatusReport.send(app, it, text, forceTag = true) }
        }.start()
    }

    /** 자녀 폰 알림: 사이트 필터가 꺼졌으니 다시 켜 달라 (누르면 KidGuard 첫 화면). */
    private fun notifyChild(context: Context) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "보호 상태", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(context, 5, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(NOTE_ID, Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("KidGuard: 사이트 필터가 꺼졌습니다")
                .setContentText("보호자에게 알렸습니다. 눌러서 다시 켜 주세요")
                .setContentIntent(open)
                .setOngoing(true)
                .build())
        }
    }

    private fun clearChildNote(context: Context) { runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTE_ID) } }

    private fun pending(context: Context) = PendingIntent.getBroadcast(
        context, 6, Intent(context, Receiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun schedule(context: Context) {
        if (!Protection.isLight(context)) return
        context.getSystemService(AlarmManager::class.java).setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
            AlarmManager.INTERVAL_FIFTEEN_MINUTES, pending(context),
        )
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // 필터가 죽어 있으면 먼저 다시 켜 본다 (동의가 있으면)
            val app = context.applicationContext
            if (active(app) && FilterVpnService.running == null && VpnService.prepare(app) == null) {
                runCatching { InternetGate.apply(app) }
                val pending = goAsync()
                main.postDelayed({ try { check(app) } finally { pending.finish() } }, 5_000) // 켜지는 데 잠시 걸린다
            } else check(app)
        }
    }
}
