package com.kidguard.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * 사이트 필터(VPN)가 꺼져 있는 동안(보호 잠시 끄기, 인터넷 전체 열기) 인터넷 제어를 이어 가는 포그라운드 서비스.
 * VPN 서비스가 돌 때는 그쪽이 프로세스를 살려 두므로 이 서비스는 멈춘다 (알림이 두 개 뜨지 않게).
 * 켜고 끄는 판단은 [update] 한곳에서 한다.
 */
class RemoteService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, n)
        }.onFailure { Log.w(TAG, "startForeground failed: $it"); stopSelf(); return START_NOT_STICKY }
        Remote.start(this)
        return START_STICKY
    }

    companion object {
        private const val TAG = "KidGuard"
        private const val ID = 7
        private const val CHANNEL = "kidguard_link"
        private val main = Handler(Looper.getMainLooper())

        /** 지금 이 서비스가 필요한지: 보호 중이고 (강한 모드는 관리 권한, 가벼운 모드), 연결돼 있고, 인터넷 제어 주소가 있고, VPN이 꺼져 있을 때. */
        fun needed(context: Context): Boolean {
            val store = Store.get(context)
            return Remote.configured && store.secret != null && Protection.of(context).isActive && FilterVpnService.running == null
        }

        /**
         * 켜고 끄기를 한곳에서 정한다. 잠시 끄기·다시 켜기·인터넷 열기·부팅·앱 업데이트·VPN 시작/끝·완전 해제 때 부른다.
         * VPN은 조금 늦게 켜지고 꺼지므로 잠시 뒤 한 번 더 본다.
         */
        fun update(context: Context) {
            val app = context.applicationContext
            apply(app)
            main.postDelayed({ apply(app) }, 3_000)
        }

        private fun apply(app: Context) {
            val intent = Intent(app, RemoteService::class.java)
            if (needed(app)) runCatching { app.startForegroundService(intent) }.onFailure { Log.w(TAG, "remote service start failed: $it") }
            else app.stopService(intent)
        }

        private fun notification(context: Context): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "보호자 연결", NotificationManager.IMPORTANCE_LOW).apply {
                description = "보호를 잠시 끈 동안에도 보호자 앱의 인터넷 명령을 받습니다"
                setShowBadge(false)
            })
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("KidGuard: 보호자 연결 유지 중")
                .setContentText("보호를 잠시 끈 동안에도 보호자가 인터넷으로 제어합니다")
                .setOngoing(true)
                .setContentIntent(open)
                .build()
        }
    }
}
