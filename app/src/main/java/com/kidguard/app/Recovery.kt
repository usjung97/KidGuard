package com.kidguard.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 보호자 연결 복구 (보호자 앱의 연결 키를 잃었을 때).
 *
 * 비상 마스터키로 요청하면 24시간 뒤부터 48시간 동안, 자녀 폰에서 보호자 코드 없이 새 보호자 앱을 연결할 수 있다.
 * 자녀가 비상 코드를 알게 되어 자기 폰을 연결하려 해도, 보호자가 알림을 받고 그 사이에 취소할 수 있도록 기다리게 한다.
 *  - 요청할 때, 가능해질 때, 연결될 때 모든 보호자 번호로 알림 문자
 *  - 취소: 다른 비상 코드나 OTP로 문자 `RECOVER CANCEL`, 또는 보호자 설정 화면
 */
object Recovery {
    const val DELAY_MS = 24 * 3_600_000L
    const val WINDOW_MS = 48 * 3_600_000L

    enum class Phase { NONE, WAITING, READY }

    fun phase(context: Context, now: Long = System.currentTimeMillis()): Phase {
        val s = Store.get(context)
        return when {
            s.recoveryReadyAt <= 0 || now >= s.recoveryUntil -> Phase.NONE
            now < s.recoveryReadyAt -> Phase.WAITING
            else -> Phase.READY
        }
    }

    fun readyText(context: Context) = fmt(Store.get(context).recoveryReadyAt)
    fun untilText(context: Context) = fmt(Store.get(context).recoveryUntil)

    /** 복구 요청. [how] 는 알림에 쓸 요청 경로 ("자녀 폰 화면", "010-… 번호의 문자"). */
    fun request(context: Context, how: String): String {
        val s = Store.get(context)
        if (phase(context) != Phase.NONE) return "이미 복구가 요청되어 있습니다 (${readyText(context)}부터 가능)"
        val now = System.currentTimeMillis()
        s.recoveryReadyAt = now + DELAY_MS
        s.recoveryUntil = now + DELAY_MS + WINDOW_MS
        schedule(context, s.recoveryReadyAt)
        Emergency.notifyParents(context, "$how 에서 보호자 연결 복구를 요청했습니다. ${readyText(context)}부터 자녀 폰에서 새 보호자 앱을 연결할 수 있게 됩니다. " +
            "요청한 적이 없다면 비상 코드나 OTP로 'KG RECOVER CANCEL'을 보내 취소하세요")
        return "복구를 요청했습니다. ${readyText(context)}부터 ${untilText(context)}까지 자녀 폰에서 새로 연결할 수 있습니다. 보호자에게 알렸습니다."
    }

    fun cancel(context: Context, how: String): String {
        if (phase(context) == Phase.NONE) return "요청된 복구가 없습니다"
        clear(context)
        Emergency.notifyParents(context, "$how 에서 보호자 연결 복구를 취소했습니다")
        return "복구 요청을 취소했습니다"
    }

    /** 복구로 새 연결을 마쳤을 때. */
    fun completed(context: Context) {
        clear(context)
        Emergency.notifyParents(context, "복구로 새 보호자 앱이 연결되었습니다. 이전 보호자 앱의 코드는 이제 쓸 수 없습니다")
    }

    private fun clear(context: Context) {
        val s = Store.get(context)
        s.recoveryReadyAt = 0
        s.recoveryUntil = 0
    }

    private fun fmt(ms: Long) = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(Date(ms))

    private fun schedule(context: Context, at: Long) {
        val pi = PendingIntent.getBroadcast(context, 5, Intent(context, Receiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** 부팅 뒤 대기 중인 복구 알람을 다시 건다. */
    fun reschedule(context: Context) {
        if (phase(context) == Phase.WAITING) schedule(context, Store.get(context).recoveryReadyAt)
    }

    /** 복구가 가능해지는 시각에 보호자에게 한 번 더 알린다. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (phase(context) == Phase.READY) {
                Emergency.notifyParents(context, "이제 자녀 폰에서 보호자 연결 복구를 할 수 있습니다 (${untilText(context)}까지). " +
                    "요청한 적이 없다면 'KG RECOVER CANCEL'로 취소하세요")
            }
        }
    }
}
