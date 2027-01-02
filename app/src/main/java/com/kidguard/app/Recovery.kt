package com.kidguard.app

import android.content.Context
import kidguard.core.RecoveryWindow
import kidguard.core.RecoveryWindow.Kind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 보호자 연결 복구 창: 보호자 코드 없이 새 보호자 앱을 연결할 수 있는 시간 ([RecoveryWindow.WINDOW_MS], 2시간).
 *  - 비상 코드 문자 `RECOVER`(빌린 폰) → 지금부터 열림. 자녀 폰 첫 화면에 "새 보호자 앱 연결"이 나온다
 *  - 자녀 폰 화면에서 비상 코드로 "새 보호자 폰 연결"을 시작하면 바로 연결 화면으로 가고, 마치지 못하면 같은 창이 남는다
 *  - 열릴 때와 연결될 때 보호자 번호로 알림. `RECOVER CANCEL` 이나 보호자 설정 화면에서 닫을 수 있다
 *
 * 예전 버전의 "24시간 뒤" 요청(연결 복구·완전 해제)은 [migrate] 가 정리한다: 사용자가 정한 방침대로 비상 코드로는 기다리지 않고 바로 한다.
 */
object Recovery {
    const val WINDOW_MS = RecoveryWindow.WINDOW_MS

    enum class Phase { NONE, READY }

    fun phase(context: Context, now: Long = System.currentTimeMillis()): Phase {
        val s = Store.get(context)
        return if (RecoveryWindow.phase(s.recoveryReadyAt, s.recoveryUntil, now) == RecoveryWindow.Phase.NONE) Phase.NONE else Phase.READY
    }

    fun kind(@Suppress("UNUSED_PARAMETER") context: Context): Kind = Kind.LINK

    fun untilText(context: Context) = fmt(Store.get(context).recoveryUntil)

    /** 창을 연다 (이미 열려 있으면 시간을 늘린다). 알림은 부르는 쪽이 보낸다. */
    fun open(context: Context) {
        val s = Store.get(context)
        val r = RecoveryWindow.plan(Kind.LINK, System.currentTimeMillis())
        s.recoveryKind = Kind.LINK.word
        s.recoveryReadyAt = r.readyAt
        s.recoveryUntil = r.until
    }

    /** 문자 `RECOVER`. [how] 는 알림에 쓸 요청 경로. */
    fun request(context: Context, how: String): String {
        open(context)
        Emergency.notifyParents(context, "$how 에서 보호자 연결 복구를 열었습니다. ${untilText(context)}까지 자녀 폰 첫 화면에서 새 보호자 앱을 연결할 수 있습니다. " +
            "요청한 적이 없다면 비상 코드나 OTP로 'KG RECOVER CANCEL'을 보내 닫으세요")
        return "연결 복구를 열었습니다. ${untilText(context)}까지 자녀 폰 첫 화면의 '새 보호자 앱 연결'로 새로 연결할 수 있습니다. 보호자에게 알렸습니다."
    }

    fun cancel(context: Context, how: String): String {
        if (phase(context) == Phase.NONE) return "열려 있는 연결 복구가 없습니다"
        clear(context)
        Emergency.notifyParents(context, "$how 에서 보호자 연결 복구를 닫았습니다")
        return "연결 복구를 닫았습니다"
    }

    /** 복구로 새 연결을 마쳤을 때. */
    fun completed(context: Context) {
        clear(context)
        Emergency.notifyParents(context, "새 보호자 앱이 연결되었습니다. 이전 보호자 앱과 Google OTP의 코드는 이제 쓸 수 없습니다")
    }

    /**
     * 앱 업데이트 뒤: 예전 버전의 "24시간 기다리는" 요청을 정리한다.
     * 기다리던 연결 복구는 지금부터 바로 열고, 완전 해제 요청은 지운다 (이제 비상 코드로 바로 할 수 있음).
     */
    fun migrate(context: Context, now: Long = System.currentTimeMillis()) {
        val s = Store.get(context)
        if (s.recoveryReadyAt <= 0) return
        when {
            Kind.of(s.recoveryKind) == Kind.RELEASE || now >= s.recoveryUntil -> clear(context)
            now < s.recoveryReadyAt -> open(context)
        }
    }

    private fun clear(context: Context) {
        val s = Store.get(context)
        s.recoveryReadyAt = 0
        s.recoveryUntil = 0
        s.recoveryKind = null
    }

    private fun fmt(ms: Long) = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(Date(ms))
}
