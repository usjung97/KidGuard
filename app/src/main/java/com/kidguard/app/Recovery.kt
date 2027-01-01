package com.kidguard.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kidguard.core.RecoveryWindow
import kidguard.core.RecoveryWindow.Kind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 비상 마스터키로 요청하고 24시간을 기다리는 일 ([RecoveryWindow]):
 *  - [Kind.LINK] 보호자 연결 복구: 보호자 앱의 연결 키를 잃었을 때, 보호자 코드 없이 새 보호자 앱을 연결
 *  - [Kind.RELEASE] 완전 해제: 보호자 폰·Google OTP가 모두 없을 때, 새 보호자 앱 없이 관리 권한까지 지워 앱을 지울 수 있게
 *
 * 24시간 뒤부터 48시간 동안 할 수 있다. 자녀가 비상 코드를 알게 되어도, 보호자가 알림을 받고 그 사이에 취소할 수 있다.
 *  - 요청할 때, 가능해질 때, 마칠 때 모든 보호자 번호로 알림 문자
 *  - 취소: 다른 비상 코드나 OTP로 문자 `RECOVER CANCEL`, 또는 보호자 설정 화면 (두 종류 모두)
 *  - 한 번에 하나만 요청할 수 있다
 *  - 완전 해제는 자녀 폰 화면에서만 요청한다 (비상 코드 문자로는 RELEASE 를 계속 막음)
 */
object Recovery {
    const val DELAY_MS = RecoveryWindow.DELAY_MS
    const val WINDOW_MS = RecoveryWindow.WINDOW_MS

    enum class Phase { NONE, WAITING, READY }

    fun phase(context: Context, now: Long = System.currentTimeMillis()): Phase {
        val s = Store.get(context)
        return when (RecoveryWindow.phase(s.recoveryReadyAt, s.recoveryUntil, now)) {
            RecoveryWindow.Phase.NONE -> Phase.NONE
            RecoveryWindow.Phase.WAITING -> Phase.WAITING
            RecoveryWindow.Phase.READY -> Phase.READY
        }
    }

    /** 지금 요청된 종류 (요청이 없으면 의미 없음). */
    fun kind(context: Context): Kind = Kind.of(Store.get(context).recoveryKind)

    fun readyText(context: Context) = fmt(Store.get(context).recoveryReadyAt)
    fun untilText(context: Context) = fmt(Store.get(context).recoveryUntil)

    /** 요청. [how] 는 알림에 쓸 요청 경로 ("자녀 폰 화면", "010-… 번호의 문자"). */
    fun request(context: Context, how: String, kind: Kind = Kind.LINK): String {
        val s = Store.get(context)
        if (phase(context) != Phase.NONE) {
            val other = kind(context)
            return if (other == kind) "이미 ${kind.label}가 요청되어 있습니다 (${readyText(context)}부터 가능)"
            else "이미 ${other.label} 요청이 있습니다 (${readyText(context)}부터 가능). 한 번에 하나만 요청할 수 있으니, 먼저 그 요청을 쓰거나 취소하세요"
        }
        val r = RecoveryWindow.plan(kind, System.currentTimeMillis())
        s.recoveryKind = kind.word
        s.recoveryReadyAt = r.readyAt
        s.recoveryUntil = r.until
        schedule(context, r.readyAt)
        val what = when (kind) {
            Kind.LINK -> "보호자 연결 복구를 요청했습니다. ${readyText(context)}부터 자녀 폰에서 새 보호자 앱을 연결할 수 있게 됩니다."
            Kind.RELEASE -> "비상 코드로 KidGuard 완전 해제를 요청했습니다. ${readyText(context)}부터 자녀 폰 화면에서 모든 보호를 지우고 앱을 삭제할 수 있게 됩니다."
        }
        Emergency.notifyParents(context, "$how 에서 $what 요청한 적이 없다면 비상 코드나 OTP로 'KG RECOVER CANCEL'을 보내 취소하세요")
        return when (kind) {
            Kind.LINK -> "복구를 요청했습니다. ${readyText(context)}부터 ${untilText(context)}까지 자녀 폰에서 새로 연결할 수 있습니다. 보호자에게 알렸습니다."
            Kind.RELEASE -> "완전 해제를 요청했습니다. ${readyText(context)}부터 ${untilText(context)}까지 첫 화면에서 완전 해제할 수 있습니다. 보호자에게 알렸습니다."
        }
    }

    fun cancel(context: Context, how: String): String {
        if (phase(context) == Phase.NONE) return "요청된 복구·완전 해제가 없습니다"
        val kind = kind(context)
        clear(context)
        Emergency.notifyParents(context, "$how 에서 ${kind.label} 요청을 취소했습니다")
        return "${kind.label} 요청을 취소했습니다"
    }

    /** 복구로 새 연결을 마쳤을 때. */
    fun completed(context: Context) {
        clear(context)
        Emergency.notifyParents(context, "복구로 새 보호자 앱이 연결되었습니다. 이전 보호자 앱의 코드는 이제 쓸 수 없습니다")
    }

    /**
     * 요청해 둔 완전 해제를 한다 (READY 일 때만). 관리 권한이 사라지면 문자를 못 보낼 수 있으니 알림을 먼저 보낸다.
     * @return 결과 줄 (✓/✗)
     */
    fun release(context: Context): List<String> {
        if (phase(context) != Phase.READY || kind(context) != Kind.RELEASE) return listOf("✗ 지금은 완전 해제할 수 없습니다 (요청이 없거나 기다리는 중)")
        clear(context)
        Emergency.notifyParents(context, "비상 코드 요청에 따라 자녀 폰에서 KidGuard를 완전 해제했습니다. 모든 보호가 꺼지고 앱을 지울 수 있게 되었습니다")
        return PolicyManager(context).release()
    }

    private fun clear(context: Context) {
        val s = Store.get(context)
        s.recoveryReadyAt = 0
        s.recoveryUntil = 0
        s.recoveryKind = null
    }

    private fun fmt(ms: Long) = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(Date(ms))

    private fun schedule(context: Context, at: Long) {
        val pi = PendingIntent.getBroadcast(context, 5, Intent(context, Receiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** 부팅 뒤 대기 중인 알람을 다시 건다. */
    fun reschedule(context: Context) {
        if (phase(context) == Phase.WAITING) schedule(context, Store.get(context).recoveryReadyAt)
    }

    /** 가능해지는 시각에 보호자에게 한 번 더 알린다. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (phase(context) != Phase.READY) return
            val what = when (kind(context)) {
                Kind.LINK -> "이제 자녀 폰에서 보호자 연결 복구를 할 수 있습니다"
                Kind.RELEASE -> "이제 자녀 폰 화면에서 KidGuard를 완전 해제할 수 있습니다"
            }
            Emergency.notifyParents(context, "$what (${untilText(context)}까지). 요청한 적이 없다면 'KG RECOVER CANCEL'로 취소하세요")
        }
    }
}
