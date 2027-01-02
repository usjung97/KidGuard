package com.kidguard.parent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 가벼운 모드 자녀 폰의 우회 감지를 알림으로 (보호자 앱이 닫혀 있어도 문자로 받으면 바로 보인다).
 * 알림 권한이 없으면 조용히 넘어간다 (문자는 메시지 앱에도 보인다).
 */
object Alerts {
    private const val CHANNEL = "kidguard_alert"

    fun show(context: Context, kidName: String, text: String) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "자녀 폰 우회 감지", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "가벼운 모드 자녀 폰에서 VPN이 끊기거나 권한이 꺼지면 알립니다"
            })
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(kidName.hashCode(), Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("$kidName: 우회 감지")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build())
        }
    }
}
