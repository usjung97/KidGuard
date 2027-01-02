package com.kidguard.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import kidguard.core.ReleaseNotice
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 완전 해제의 한 길. 어느 방법으로 해제하든(보호자 설정 화면, 문자·인터넷 RELEASE, 비상 코드) 여기를 거친다.
 * 관리 권한을 지우기 **전에** 모든 보호자에게 문자(확인 꼬리표 붙임)와 인터넷으로 같은 형식의 알림을 보낸다.
 * 보내지 못해도 해제는 그대로 한다.
 */
object Releaser {
    private val main = Handler(Looper.getMainLooper())

    /**
     * @param how 어디서 했는지 ("자녀 폰 보호자 설정에서", "보호자 앱(인터넷)", "010-… 문자", "비상 코드로 자녀 폰 화면에서")
     * @param replyTo 명령을 보낸 곳 (번호 또는 [Remote.FROM]). 그곳에는 명령 답장으로 같은 글이 가므로 따로 보내지 않는다.
     * @return 알림 본문 (명령 답장으로 쓴다)
     */
    fun start(context: Context, how: String, replyTo: String? = null, onDone: ((List<String>) -> Unit)? = null): String {
        val app = context.applicationContext
        val body = ReleaseNotice.body(how, SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(Date()))
        val full = "[KidGuard] RELEASE: $body"
        val store = Store.get(app)
        store.parentNumbers.filter { replyTo == null || !kidguard.core.PhoneNumbers.same(it, replyTo) }
            .forEach { StatusReport.send(app, it, full, forceTag = true) }
        Thread {
            // 인터넷 알림을 먼저 보내고(관리 권한이 지워지면 보호자 연결 서비스가 멈춤) 해제한다
            if (replyTo != Remote.FROM) runCatching { Remote.pushToParent(app, full) }
            val log = PolicyManager(app).release()
            onDone?.let { cb -> main.post { cb(log) } }
        }.start()
        return body
    }
}
