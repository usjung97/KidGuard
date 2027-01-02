package com.kidguard.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import kidguard.core.Command
import kidguard.core.SmsAction
import kidguard.core.SmsGate

/**
 * 부모 문자 명령을 받는다. 인터넷이 막혀 있어도 동작하는 제어 경로.
 *
 * 참고: Android는 다른 앱이 문자를 가로채 숨기는 것을 허용하지 않아서,
 * 명령 문자는 아들 폰의 메시지 앱에도 그대로 보인다.
 */
class SmsCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        // 긴 문자는 여러 조각으로 오므로 발신번호별로 합친다.
        // MASTER NEW 는 이메일(네트워크)을 쓰므로 백그라운드 스레드에서 처리한다.
        val pending = goAsync()
        Thread {
            try {
                parts.groupBy { it.originatingAddress.orEmpty() }.forEach { (sender, msgs) ->
                    handle(context, sender, msgs.joinToString("") { it.messageBody.orEmpty() })
                }
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun handle(context: Context, sender: String, body: String) {
        val store = Store.get(context)
        val secret = store.secret ?: return
        val book = store.master
        val now = System.currentTimeMillis()
        val outcome = SmsGate.handle(body, sender, now, secret, store.parentNumbers, store.session, book)
        val isCommand = body.trim().uppercase().startsWith(SmsGate.PREFIX)
        store.session = outcome.state // 실행 전에 먼저 기록해 같은 코드가 두 번 쓰이지 않게 한다
        outcome.usedMasterIndex?.let { idx ->
            store.master = book?.without(idx) // 쓴 마스터키는 바로 지운다
            Emergency.notifyParents(context, "$sender 번호에서 마스터키로 문자 관리 모드를 열었습니다", except = sender)
        }
        when (val a = outcome.action) {
            SmsAction.Ignore -> if (isCommand) {
                // 일반 문자는 기록하지 않는다. KG 문자인데 무시된 것은 등록되지 않은 번호에서 온 것.
                store.addCommandLog(Store.CommandEntry(now, sender, mask(body), "무시: 등록된 보호자 번호가 아님", false))
            }
            is SmsAction.Reply -> {
                Log.i(TAG, "reply to $sender: ${a.text.lineSequence().first()}")
                StatusReport.send(context, sender, "[KidGuard] ${a.text}")
                val ok = a.text.startsWith("관리 모드 열림") || a.text.startsWith("비상 코드로 관리 모드") ||
                    a.text.startsWith("관리 모드를 닫았")
                store.addCommandLog(Store.CommandEntry(now, sender, mask(body), a.text.lineSequence().first(), ok))
            }
            is SmsAction.Run -> {
                val result = runCatching { Commands.execute(context, a.command, sender) { StatusReport.send(context, sender, it) } }
                    .getOrElse { "오류 ${it.javaClass.simpleName}" }
                Log.i(TAG, "${a.command.verb} -> $result")
                StatusReport.send(context, sender, "[KidGuard] ${a.command.verb}: $result")
                val summary = if (a.command == Command.Status) "상태를 답장했습니다" else result.lineSequence().first()
                store.addCommandLog(Store.CommandEntry(now, sender, mask(body), "실행: $summary", !result.startsWith("오류")))
            }
        }
    }

    companion object {
        private const val TAG = "KidGuard"

        /** 기록에 남길 때 OTP 코드와 비상 코드는 가린다. */
        fun mask(body: String): String = body.trim()
            .replace(Regex("(?<![0-9])[0-9]{6}(?![0-9])"), "●●●●●●")
            .replace(Regex("(?i)\\b[2-9A-HJKMNP-Z]{5}-?[2-9A-HJKMNP-Z]{5}\\b"), "●●●●●-●●●●●")
    }
}
