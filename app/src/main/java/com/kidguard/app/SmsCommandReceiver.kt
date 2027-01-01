package com.kidguard.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.util.Log
import kidguard.core.Command
import kidguard.core.RuleBook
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
                val ok = a.text.startsWith("관리 모드 열림") || a.text.startsWith("마스터키로 관리 모드") ||
                    a.text.startsWith("관리 모드를 닫았")
                store.addCommandLog(Store.CommandEntry(now, sender, mask(body), a.text.lineSequence().first(), ok))
            }
            is SmsAction.Run -> {
                currentSender = sender
                val result = runCatching { execute(context, a.command) }
                    .getOrElse { "오류 ${it.javaClass.simpleName}" }
                Log.i(TAG, "${a.command.verb} -> $result")
                StatusReport.send(context, sender, "[KidGuard] ${a.command.verb}: $result")
                val summary = if (a.command == Command.Status) "상태를 답장했습니다" else result.lineSequence().first()
                store.addCommandLog(Store.CommandEntry(now, sender, mask(body), "실행: $summary", !result.startsWith("오류")))
            }
        }
    }

    /** 문자로 받은 업데이트: 바로 "확인 중"을 답하고, 진행 상황과 결과는 따로 문자로 보낸다. */
    private fun startUpdate(context: Context, sender: String?): String {
        val app = context.applicationContext
        Updates.start(app, sender) { done, ok, text, _ ->
            // 중간 진행 문자는 "설치 중"만 보낸다 (문자가 너무 많지 않게)
            if (sender != null && (done || text.contains("설치 중"))) StatusReport.send(app, sender, "[KidGuard] UPDATE: $text")
            if (done) Store.get(app).addCommandLog(Store.CommandEntry(System.currentTimeMillis(), sender ?: "?", "KG UPDATE", (if (ok) "결과: " else "실패: ") + text, ok))
        }
        return "새 버전 확인 중 (지금 ${com.kidguard.ui.AppUpdater.installedVersionName(app)}). 결과는 따로 문자로 보냅니다"
    }

    private fun execute(context: Context, command: Command): String {
        val store = Store.get(context)
        val policy = PolicyManager(context)
        return when (command) {
            Command.Lock -> { policy.lockNow(); "화면 잠금" }
            is Command.OpenInternet -> { InternetGate.open(context, command.minutes); "OK ${command.minutes}분" }
            Command.CloseInternet -> { InternetGate.close(context); "OK" }
            is Command.AllowDomain -> store.allowlist().let { it.add(command.domain); store.saveAllowlist(it); "OK" }
            is Command.DenyDomain -> store.allowlist().let { it.remove(command.domain); store.saveAllowlist(it); "OK" }
            Command.Ring -> { ring(context); "OK" }
            Command.Status -> StatusReport.text(context)
            Command.Sites -> store.allowlist().all.joinToString(", ").ifEmpty { "없음" }
            Command.Rules -> RuleBook.numbered(store.rulesText)
            is Command.RuleAdd -> {
                store.rulesText = RuleBook.add(store.rulesText, command.rule)
                "추가함\n" + RuleBook.numbered(store.rulesText) + "\n지금: " + TimeLimits.describe(TimeLimits.enforce(context))
            }
            is Command.RuleDel -> RuleBook.delete(store.rulesText, command.number)?.let {
                store.rulesText = it
                "지움\n" + RuleBook.numbered(it) + "\n지금: " + TimeLimits.describe(TimeLimits.enforce(context))
            } ?: "${command.number}번 규칙이 없습니다"
            Command.MasterNew -> MailSender.renewByEmail(context)
            Command.Update -> startUpdate(context, currentSender)
            Command.Recover -> Recovery.request(context, "${currentSender ?: "알 수 없는"} 번호의 문자")
            Command.RecoverCancel -> Recovery.cancel(context, "${currentSender ?: "알 수 없는"} 번호의 문자")
            is Command.ExemptAdd -> {
                if (!policy.isInstalled(command.pkg)) "${command.pkg} 는 설치되어 있지 않습니다. KG APPLIST 로 확인"
                else { Apps.setExempt(context, store.exemptApps + command.pkg); "필터 제외: ${Apps.label(context, command.pkg)}" }
            }
            is Command.ExemptDel -> { Apps.setExempt(context, store.exemptApps - command.pkg); "필터 다시 적용: ${command.pkg}" }
            Command.Exempts -> Apps.exemptText(context)
            Command.AppList -> Apps.listText(context)
            Command.Blocked -> FilterVpnService.recentBlocked().take(15)
                .joinToString("\n") { (n, c) -> "$n ($c)" }.ifEmpty { "최근 차단 없음 (VPN이 꺼져 있거나 재시작 직후)" }
            is Command.Accounts -> policy.openAccounts(command.minutes)
            is Command.Suspend -> policy.suspend(command.minutes).first()
            Command.Resume -> policy.resume().let { log ->
                val fails = log.count { it.startsWith("✗") }
                if (fails == 0) "보호 기능을 다시 켰습니다" else "다시 켰지만 ${fails}개 항목 실패: " + log.filter { it.startsWith("✗") }.joinToString("; ")
            }
            Command.MasterOff -> { store.master = null; "남은 비상 마스터키를 모두 없앴습니다. 자녀 폰의 보호자 설정 → 비상 마스터키에서 새로 만드세요" }
            is Command.Report -> {
                store.reportMinute = command.minuteOfDay
                StatusReport.scheduleDaily(context)
                if (command.minuteOfDay < 0) "매일 보고 끔" else "매일 %02d:%02d 보고".format(command.minuteOfDay / 60, command.minuteOfDay % 60)
            }
            Command.Release -> policy.release().joinToString("; ")
            is Command.Bonus -> {
                store.bonusUntil = if (command.minutes == 0) 0 else System.currentTimeMillis() + command.minutes * 60_000L
                store.pauseUntil = 0
                TimeLimits.describe(TimeLimits.enforce(context))
            }
            is Command.Pause -> {
                store.pauseUntil = if (command.minutes == 0) 0 else System.currentTimeMillis() + command.minutes * 60_000L
                store.bonusUntil = 0
                TimeLimits.describe(TimeLimits.enforce(context))
            }
        }
    }

    private fun ring(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val ringtone = RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            ?: return
        ringtone.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        ringtone.play()
        Handler(Looper.getMainLooper()).postDelayed({ ringtone.stop() }, 30_000)
    }

    /** 지금 처리 중인 명령을 보낸 번호 (복구 알림에 씀). */
    private var currentSender: String? = null

    companion object {
        private const val TAG = "KidGuard"

        /** 기록에 남길 때 OTP 코드와 비상 코드는 가린다. */
        fun mask(body: String): String = body.trim()
            .replace(Regex("(?<![0-9])[0-9]{6}(?![0-9])"), "●●●●●●")
            .replace(Regex("(?i)\\b[2-9A-HJKMNP-Z]{5}-?[2-9A-HJKMNP-Z]{5}\\b"), "●●●●●-●●●●●")
    }
}
