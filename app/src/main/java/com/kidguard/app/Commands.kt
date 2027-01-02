package com.kidguard.app

import android.content.Context
import kidguard.core.Command
import kidguard.core.RuleBook

/** 보호자 명령 실행 (문자와 인터넷 공통). */
object Commands {
    /** 업데이트: 바로 "확인 중"을 답하고, 진행 상황과 결과는 [reply] 로 따로 보낸다. */
    private fun startUpdate(context: Context, from: String, reply: (String) -> Unit): String {
        val app = context.applicationContext
        Updates.start(app, from) { done, ok, text, _ ->
            // 중간 진행은 "설치 중"만 보낸다 (문자가 너무 많지 않게)
            if (done || text.contains("설치 중")) reply("[KidGuard] UPDATE: $text")
            if (done) Store.get(app).addCommandLog(Store.CommandEntry(System.currentTimeMillis(), from, "KG UPDATE", (if (ok) "결과: " else "실패: ") + text, ok))
        }
        return "새 버전 확인 중 (지금 ${com.kidguard.ui.AppUpdater.installedVersionName(app)}). 결과는 따로 알려 드립니다"
    }

    /** 가벼운 모드에서 권한이 없어 규칙이 동작하지 않으면 덧붙이는 말. */
    private fun lightRuleNote(context: Context, rule: String): String {
        if (!Protection.isLight(context)) return ""
        val need = when (kidguard.core.ModeTable.ruleFeature(rule)) {
            kidguard.core.Feature.APP_LIMITS -> listOf(kidguard.core.LightPermissions.Key.ACCESSIBILITY) +
                (if (rule.trim().uppercase().startsWith("LIMIT")) listOf(kidguard.core.LightPermissions.Key.USAGE) else emptyList())
            kidguard.core.Feature.LOCK -> listOf(kidguard.core.LightPermissions.Key.OVERLAY, kidguard.core.LightPermissions.Key.DEVICE_ADMIN)
            else -> emptyList()
        }.filter { !LightState.has(context, it) }
        return if (need.isEmpty()) "" else "\n⚠️ 가벼운 모드: ${need.joinToString(", ") { it.label }} 권한이 없어 이 규칙이 제대로 동작하지 않습니다. Family Link에서 하거나 자녀 폰에서 권한을 켜 주세요"
    }

    /**
     * 명령을 실행하고 답장 내용을 돌려준다. [from] 은 보낸 곳(전화번호 또는 [Remote.FROM]),
     * [reply] 는 나중에 따로 알릴 것(업데이트 진행)을 보낼 방법.
     */
    fun execute(context: Context, command: Command, from: String, reply: (String) -> Unit): String {
        val store = Store.get(context)
        val policy = Protection.of(context)
        store.noteLinkCommand(net = from == Remote.FROM) // 이 길로 보호자 명령이 닿는다
        // 지금 모드에서 할 수 없는 명령 (가벼운 모드의 ACCOUNTS 등). 강한 모드는 모두 된다
        policy.mode?.let { m -> kidguard.core.ModeTable.refusal(m, command)?.let { return it } }
        return when (command) {
            Command.Lock -> policy.lockNow()
            is Command.OpenInternet -> { InternetGate.open(context, command.minutes); "OK ${command.minutes}분" }
            Command.CloseInternet -> { InternetGate.close(context); "OK" }
            is Command.AllowDomain -> command.pkg?.let { SiteEdits.allowForApp(context, command.domain, it) }
                ?: store.allowlist().let { it.add(command.domain); store.saveAllowlist(it); "OK" }
            is Command.DenyDomain -> command.pkg?.let { SiteEdits.denyForApp(context, command.domain, it) }
                ?: store.allowlist().let { it.remove(command.domain); store.saveAllowlist(it); "OK" }
            is Command.AppSites -> {
                val pkg = command.pkg
                val only = command.ownOnly
                if (pkg != null && only != null) store.saveAppSites(store.siteRules().withOwnOnly(pkg, only))
                SiteEdits.appsText(context, pkg)
            }
            is Command.Ring -> Ringer.start(context, command.seconds, command.mode)
            Command.RingStop -> Ringer.stop()
            Command.Status -> StatusReport.text(context)
            Command.Sites -> store.allowlist().all.joinToString(", ").ifEmpty { "없음" }
            Command.Rules -> RuleBook.numbered(store.rulesText)
            is Command.RuleAdd -> {
                store.rulesText = RuleBook.add(store.rulesText, command.rule)
                "추가함\n" + RuleBook.numbered(store.rulesText) + "\n지금: " + TimeLimits.describe(TimeLimits.enforce(context)) + lightRuleNote(context, command.rule)
            }
            is Command.RuleDel -> RuleBook.delete(store.rulesText, command.number)?.let {
                store.rulesText = it
                "지움\n" + RuleBook.numbered(it) + "\n지금: " + TimeLimits.describe(TimeLimits.enforce(context))
            } ?: "${command.number}번 규칙이 없습니다"
            is Command.MasterNew -> if (command.toApp) MasterToApp.renew(context, from) else MailSender.renewByEmail(context)
            Command.Update -> startUpdate(context, from, reply)
            Command.Recover -> Recovery.request(context, (if (from == Remote.FROM) "보호자 앱(인터넷)" else "$from 번호의 문자"))
            Command.RecoverCancel -> Recovery.cancel(context, (if (from == Remote.FROM) "보호자 앱(인터넷)" else "$from 번호의 문자"))
            is Command.ExemptAdd -> {
                if (!policy.isInstalled(command.pkg)) "${command.pkg} 는 설치되어 있지 않습니다. KG APPLIST 로 확인"
                else { Apps.setExempt(context, store.exemptApps + command.pkg); "필터 제외: ${Apps.label(context, command.pkg)}" }
            }
            is Command.ExemptDel -> { Apps.setExempt(context, store.exemptApps - command.pkg); "필터 다시 적용: ${command.pkg}" }
            Command.Exempts -> Apps.exemptText(context)
            is Command.LinkOk -> {
                store.noteLinkReply(net = command.replyNet)
                val c = store.linkCheck
                "제어 확인됨 (명령: ${listOfNotNull("문자".takeIf { c.cmdSms }, "인터넷".takeIf { c.cmdNet }).joinToString("·")}, " +
                    "답장: ${listOfNotNull("문자".takeIf { c.replySms }, "인터넷".takeIf { c.replyNet }).joinToString("·")})"
            }
            Command.Parents -> "보호자 번호: " + store.parentNumbers.joinToString(", ") { kidguard.core.PhoneNumbers.format(it) }.ifEmpty { "없음" }
            is Command.ParentAdd -> {
                if (store.parentNumbers.none { kidguard.core.PhoneNumbers.same(it, command.number) }) store.parentNumbers = store.parentNumbers + command.number
                "추가함. 보호자 번호: " + store.parentNumbers.joinToString(", ") { kidguard.core.PhoneNumbers.format(it) }
            }
            is Command.ParentDel -> {
                val rest = store.parentNumbers.filterNot { kidguard.core.PhoneNumbers.same(it, command.number) }
                when {
                    rest.size == store.parentNumbers.size -> "${kidguard.core.PhoneNumbers.format(command.number)} 는 등록된 번호가 아닙니다"
                    rest.isEmpty() -> "마지막 보호자 번호는 지울 수 없습니다. 먼저 PARENT ADD 로 새 번호를 넣으세요"
                    else -> { store.parentNumbers = rest; "지움. 보호자 번호: " + rest.joinToString(", ") { kidguard.core.PhoneNumbers.format(it) } }
                }
            }
            Command.AppList -> Apps.listText(context)
            // 앱을 알면 "주소 @패키지 (횟수)" (문자가 너무 길지 않게 12개까지)
            Command.Blocked -> FilterVpnService.recentBlockedByApp().take(12)
                .joinToString("\n") { b -> b.host + (b.pkg?.let { " @$it" } ?: "") + " (${b.count})" }.ifEmpty { "최근 차단 없음 (VPN이 꺼져 있거나 재시작 직후)" }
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
            Command.Release -> Releaser.start(context, if (from == Remote.FROM) "보호자 앱(인터넷)에서" else "${kidguard.core.PhoneNumbers.format(from)} 문자로", replyTo = from)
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
}
