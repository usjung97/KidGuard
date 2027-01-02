package com.kidguard.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * QR 등록 뒤 휴대폰 기본 설정(설정 마법사)이 끝나기를 지켜보다가 KidGuard 처음 설정을 연다.
 * 두 가지를 겹쳐 쓴다: 프로세스가 살아 있으면 설정 값(user_setup_complete) 감시, 죽어도 1분마다 알람으로 확인.
 * 처음 설정이 끝났거나(연결됨) KidGuard 가 한 번 열리면 멈춘다.
 */
object SetupWatcher {
    private const val INTERVAL_MS = 60_000L
    private var observer: ContentObserver? = null

    fun start(context: Context) {
        val app = context.applicationContext
        if (!pending(app)) { stop(app); return }
        if (QrSetup.userSetupComplete(app)) { finish(app); return }
        if (observer == null) runCatching {
            observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { if (QrSetup.userSetupComplete(app)) finish(app) }
            }.also { app.contentResolver.registerContentObserver(Settings.Secure.getUriFor("user_setup_complete"), false, it) }
        }
        app.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + INTERVAL_MS, pi(app))
    }

    private fun pending(context: Context) = Store.get(context).continueSetup && !Store.get(context).isConfigured

    private fun finish(app: Context) {
        stop(app)
        if (pending(app)) QrSetup.open(app)
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        observer?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
        observer = null
        app.getSystemService(AlarmManager::class.java).cancel(pi(app))
    }

    private fun pi(context: Context) = PendingIntent.getBroadcast(context, 8, Intent(context, Receiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { start(context) }
    }
}
