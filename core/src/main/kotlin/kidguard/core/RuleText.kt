package kidguard.core

import java.time.DayOfWeek

/**
 * 규칙을 사람이 읽는 문장으로 바꾸고, 화면 입력(종류·요일·시간·앱)으로 규칙 한 줄을 만든다.
 * 두 앱 모두 규칙을 문장으로 보여 주고, 사용자는 규칙 문법을 몰라도 된다.
 */
object RuleText {
    enum class Kind(val token: String, val title: String, val help: String) {
        DEVICE("DEVICE", "휴대폰 잠금", "정한 시간에 휴대폰 전체를 잠급니다. 전화만 걸 수 있습니다."),
        INTERNET("INTERNET", "인터넷 차단", "정한 시간에 허용 사이트까지 모든 인터넷을 막습니다."),
        APPS("APPS", "앱 사용 금지 시간", "정한 시간에 고른 앱을 열 수 없게 합니다."),
        LIMIT("LIMIT", "앱 하루 사용 시간", "고른 앱들을 합쳐 하루에 쓸 수 있는 시간을 정합니다."),
    }

    private val KOREAN = "월화수목금토일"
    private fun name(d: DayOfWeek) = KOREAN[d.value - 1].toString()

    /** 화면 표시용: "매일", "평일", "주말", "월·수·금", "일~목" */
    fun days(days: Set<DayOfWeek>): String {
        val values = days.map { it.value }.sorted()
        return when {
            values.size == 7 -> "매일"
            values == (1..5).toList() -> "평일"
            values == listOf(6, 7) -> "주말"
            else -> runs(days).joinToString("·") { r -> if (r.size >= 3) "${name(r.first())}~${name(r.last())}" else r.joinToString("·") { name(it) } }
        }
    }

    /** 규칙 한 줄에 쓰는 요일 표기: "매일", "월-금", "토,일", "일-목", "월,수-금" */
    fun daysToken(days: Set<DayOfWeek>): String {
        require(days.isNotEmpty()) { "요일을 하나 이상 골라 주세요" }
        if (days.size == 7) return "매일"
        return runs(days).joinToString(",") { r -> if (r.size >= 3) "${name(r.first())}-${name(r.last())}" else r.joinToString(",") { name(it) } }
    }

    /**
     * 연속된 요일 묶음. 주는 돌고 도므로 "일·월·화"도 한 묶음이다 (일요일부터 시작하는 묶음은 일요일이 맨 앞).
     */
    private fun runs(days: Set<DayOfWeek>): List<List<DayOfWeek>> {
        // 앞 요일이 빠진 날에서 묶음을 시작한다. 월요일부터 순서대로 보되, 일요일로 시작하는 묶음은 맨 앞에 둔다.
        val starts = DayOfWeek.entries.filter { it in days && it.minus(1) !in days }
        val out = starts.map { start ->
            generateSequence(start) { it.plus(1) }.takeWhile { it in days }.take(7).toList()
        }
        return out.sortedBy { if (it.first() == DayOfWeek.SUNDAY) 0 else it.first().value }
    }

    fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

    /** "22:00 ~ 다음날 07:00", "08:00 ~ 16:00", "하루 종일" */
    fun span(startMin: Int, endMin: Int): String = when {
        startMin == endMin -> "하루 종일"
        endMin < startMin -> "${clock(startMin)} ~ 다음날 ${clock(endMin)}"
        else -> "${clock(startMin)} ~ ${clock(endMin)}"
    }

    /** 앱 목록 표시: 이름 2개까지, 나머지는 "외 n개" */
    fun apps(packages: Set<String>, label: (String) -> String): String {
        val names = packages.map(label).sorted()
        return if (names.size <= 2) names.joinToString(", ") else "${names.take(2).joinToString(", ")} 외 ${names.size - 2}개"
    }

    fun kindOf(rule: TimeRule): Kind = when (rule) {
        is TimeRule.Limit -> Kind.LIMIT
        is TimeRule.Window -> when (rule.target) {
            TimeRule.Target.Device -> Kind.DEVICE
            TimeRule.Target.Internet -> Kind.INTERNET
            is TimeRule.Target.Apps -> Kind.APPS
        }
    }

    /** 규칙 한 개를 문장으로. [label] 은 패키지 이름 → 앱 이름 (모르면 패키지 이름 그대로). */
    fun describe(rule: TimeRule, label: (String) -> String = { it }): String = when (rule) {
        is TimeRule.Limit ->
            if (rule.minutesPerDay == 0) "${apps(rule.packages, label)} 사용 금지 (하루 종일)"
            else "${apps(rule.packages, label)} 하루 ${duration(rule.minutesPerDay)}까지"
        is TimeRule.Window -> {
            val whenText = "${days(rule.days)} ${span(rule.startMin, rule.endMin)}"
            when (val t = rule.target) {
                TimeRule.Target.Device -> "$whenText 휴대폰 잠금"
                TimeRule.Target.Internet -> "$whenText 인터넷 차단"
                is TimeRule.Target.Apps -> "$whenText ${apps(t.packages, label)} 사용 금지"
            }
        }
    }

    /** 규칙 종류를 뺀 자세한 내용: "평일 22:00 ~ 다음날 07:00", "YouTube · 평일 08:00 ~ 16:00", "YouTube · 하루 1시간" */
    fun detail(rule: TimeRule, label: (String) -> String = { it }): String = when (rule) {
        is TimeRule.Limit -> "${apps(rule.packages, label)} · " + if (rule.minutesPerDay == 0) "하루 종일 금지" else "하루 ${duration(rule.minutesPerDay)}"
        is TimeRule.Window -> {
            val whenText = "${days(rule.days)} ${span(rule.startMin, rule.endMin)}"
            when (val t = rule.target) {
                is TimeRule.Target.Apps -> "${apps(t.packages, label)} · $whenText"
                else -> whenText
            }
        }
    }

    /** 규칙 원문 한 줄을 문장으로. 해석할 수 없으면 원문 그대로. */
    fun describeLine(line: String, label: (String) -> String = { it }): String =
        runCatching { TimeRuleParser.parse(line).singleOrNull() }.getOrNull()?.let { describe(it, label) } ?: line

    fun duration(minutes: Int): String = when {
        minutes < 60 -> "${minutes}분"
        minutes % 60 == 0 -> "${minutes / 60}시간"
        else -> "${minutes / 60}시간 ${minutes % 60}분"
    }

    /**
     * 화면 입력으로 규칙 한 줄을 만든다. 만든 줄은 [TimeRuleParser] 로 다시 확인한다.
     * @throws IllegalArgumentException 입력이 모자라거나 맞지 않을 때 (사용자에게 보여 줄 문구)
     */
    fun build(
        kind: Kind,
        days: Set<DayOfWeek> = emptySet(),
        startMin: Int = 0,
        endMin: Int = 0,
        packages: Set<String> = emptySet(),
        minutesPerDay: Int = 0,
    ): String {
        val line = when (kind) {
            Kind.DEVICE, Kind.INTERNET -> "${kind.token} ${daysToken(days)} ${clock(startMin)}-${endToken(startMin, endMin)}"
            Kind.APPS -> {
                require(packages.isNotEmpty()) { "앱을 하나 이상 골라 주세요" }
                "APPS ${packages.sorted().joinToString(",")} ${daysToken(days)} ${clock(startMin)}-${endToken(startMin, endMin)}"
            }
            Kind.LIMIT -> {
                require(packages.isNotEmpty()) { "앱을 하나 이상 골라 주세요" }
                require(minutesPerDay in 0..1440) { "하루 사용 시간은 0분~24시간입니다" }
                "LIMIT ${packages.sorted().joinToString(",")} $minutesPerDay"
            }
        }
        TimeRuleParser.parse(line) // 형식 확인 (실패하면 RuleParseException)
        return line
    }

    /** 끝 시각: 하루 종일(시작=끝=0)은 24:00 으로 쓴다. */
    private fun endToken(start: Int, end: Int) = if (start == end && end == 0) "24:00" else clock(end)
}

/** 자녀 폰 답장 읽기: "[KidGuard] RULES: 1) ..." → (RULES, "1) ...") */
object ReplyParser {
    data class Reply(val verb: String?, val body: String)

    private val VERBS = listOf(
        "APP SITES", "RULE ADD", "RULE DEL", "EXEMPT ADD", "EXEMPT DEL", "MASTER NEW", "MASTER OFF", "RECOVER CANCEL", "RING STOP", "PARENT ADD", "PARENT DEL", "PARENTS",
        "LOCK", "OPEN", "CLOSE", "ALLOW", "DENY", "SITES", "RING", "STATUS", "RELEASE", "BONUS", "PAUSE",
        "RULES", "REPORT", "EXEMPTS", "APPLIST", "BLOCKED", "ACCOUNTS", "SUSPEND", "RESUME", "RECOVER", "UPDATE", "ALERT",
    )

    fun parse(text: String): Reply {
        val t = text.trim().removePrefix("[KidGuard]").trim()
        for (v in VERBS) if (t.startsWith("$v:")) return Reply(v, t.removePrefix("$v:").trim())
        return Reply(null, t)
    }

    /** 명령의 우리말 이름 (기록·답장 표시용). */
    val NAMES = mapOf(
        "OPEN" to "인터넷 열기", "CLOSE" to "인터넷 닫기", "BONUS" to "시간 더 주기", "PAUSE" to "지금 잠그기",
        "RING" to "알람 울리기", "RING STOP" to "알람 멈추기", "PARENT ADD" to "보호자 번호 추가", "PARENT DEL" to "보호자 번호 지우기", "PARENTS" to "보호자 번호 목록", "LOCK" to "화면 끄기", "STATUS" to "상태 확인", "RULES" to "규칙 목록",
        "RULE ADD" to "규칙 추가", "RULE DEL" to "규칙 지우기", "SITES" to "허용 사이트 목록", "APP SITES" to "앱별 허용 사이트", "ALLOW" to "사이트 허용",
        "DENY" to "사이트 허용 취소", "BLOCKED" to "막힌 사이트", "EXEMPTS" to "필터 제외 앱 목록",
        "EXEMPT ADD" to "필터에서 빼기", "EXEMPT DEL" to "다시 필터 적용", "APPLIST" to "앱 목록",
        "ACCOUNTS" to "계정 추가 허용", "SUSPEND" to "보호 잠시 끄기", "RESUME" to "보호 다시 켜기",
        "REPORT" to "매일 보고 설정", "MASTER NEW" to "새 비상 코드", "MASTER OFF" to "비상 코드 없애기",
        "RELEASE" to "완전 해제", "HELP" to "명령 목록", "END" to "관리 모드 닫기",
        "RECOVER" to "연결 복구 열기", "RECOVER CANCEL" to "연결 복구 닫기", "UPDATE" to "앱 업데이트",
        "ALERT" to "우회 감지",
    )

    /**
     * 보낸 명령을 사람이 읽는 말로: "KG 123456 OPEN 30" → "인터넷 열기 (30분)",
     * "RULE ADD DEVICE 월-금 22:00-07:00" → "규칙 추가: 평일 22:00 ~ 다음날 07:00 휴대폰 잠금".
     */
    fun describeCommand(message: String): String {
        var t = message.trim().split(Regex("\\s+")).toMutableList()
        if (t.firstOrNull()?.uppercase() == "KG") t.removeAt(0)
        // 기록에서는 코드를 ●로 가려 두므로 가린 코드도 코드로 본다
        if (t.firstOrNull()?.let { it.length == 6 && (it.all(Char::isDigit) || it.all { c -> c == '●' }) } == true) t.removeAt(0)
        if (t.firstOrNull()?.let { MasterCodes.looksLike(it) || it == "●●●●●-●●●●●" } == true) { t.removeAt(0); if (t.isEmpty()) return "비상 코드로 관리 모드 열기" }
        if (t.isEmpty()) return "관리 모드 열기"
        val two = t.take(2).joinToString(" ").uppercase()
        val verb = if (two in NAMES) two else t[0].uppercase()
        val args = t.drop(verb.split(' ').size)
        val name = NAMES[verb] ?: return t.joinToString(" ")
        val n = args.singleOrNull()?.toIntOrNull()
        return when {
            verb == "PAUSE" && n == 0 -> "잠금 풀기"
            verb == "BONUS" && n == 0 -> "추가 시간 취소"
            verb == "SUSPEND" && args.singleOrNull()?.uppercase() == "ALL" -> "$name (다시 켤 때까지)"
            verb in setOf("OPEN", "BONUS", "PAUSE", "SUSPEND", "ACCOUNTS") && n != null -> "$name (${RuleText.duration(n)})"
            verb == "REPORT" && args.singleOrNull()?.uppercase() == "OFF" -> "매일 보고 끄기"
            verb == "RING" -> (Command.parse(listOf("RING") + args) as? Command.Ring)
                ?.let { "$name (${it.seconds}초 · ${it.mode.label})" } ?: args.joinToString(" ").let { if (it.isEmpty()) name else "$name: $it" }
            verb == "MASTER NEW" && args.joinToString(" ").uppercase() == "APP" -> "새 비상 코드 (보호자 앱으로)"
            verb == "RULE ADD" -> "$name: ${RuleText.describeLine(args.joinToString(" "))}"
            verb == "RULE DEL" && n != null -> "$name: ${n}번"
            args.isNotEmpty() -> "$name: ${args.joinToString(" ")}"
            else -> name
        }
    }

    /** 자녀 폰의 업데이트 완료 알림("UPDATE: 완료 0.5-poc → 0.6-poc")에서 새 버전. 아니면 null. */
    fun updatedVersion(text: String): String? =
        Regex("UPDATE:\\s*완료\\s+\\S+\\s*→\\s*(\\S+)").find(text)?.groupValues?.get(1)

    /**
     * 잠시 끄기·다시 켜기 답장에서 보호 상태: 일시 해제가 끝나는 시각(ms),
     * [SUSPENDED_FOREVER](다시 켤 때까지), 0(다시 켜짐). 해당 답장이 아니거나 실패했으면 null.
     */
    fun protectionUntil(text: String, nowMs: Long): Long? {
        val r = parse(text)
        return when (r.verb) {
            "SUSPEND" -> if (!r.body.startsWith("✓")) null
                else if (r.body.contains("다시 켤 때까지")) SUSPENDED_FOREVER
                else Regex("(\\d+)분 동안").find(r.body)?.groupValues?.get(1)?.toLong()?.let { nowMs + it * 60_000L }
            "RESUME" -> if (r.body.startsWith("보호 기능을 다시 켰습니다") || r.body.startsWith("다시 켰지만")) 0L else null
            else -> null
        }
    }

    const val SUSPENDED_FOREVER = -1L

    /** 자녀 폰 답장을 사람이 읽는 말로. 상태 문자는 요약해서. */
    fun describeReply(text: String): String {
        KidStatus.parse(text)?.let { s ->
            return listOfNotNull(
                s.mode?.takeIf { it == ProtectionMode.LIGHT }?.label,
                "상태: ${s.now ?: "-"}",
                s.suspended?.let { "일시 해제 ($it)" },
                s.usage?.let { "오늘 사용 $it" },
                s.vpnOn?.let { if (it) "필터 켜짐" else "⚠️ 필터 꺼짐" },
                s.masterLeft?.let { "비상 코드 ${it}개" },
                s.phoneClock?.let { "자녀 폰 시각 $it" },
                s.missing?.takeIf { it.isNotEmpty() }?.let { m -> "⚠️ 빠진 권한: " + m.joinToString(", ") { it.label } },
            ).joinToString(" · ")
        }
        val r = parse(text)
        if (r.verb == "ALERT") return "⚠️ 우회 감지: " + r.body.substringAfter(" | ", r.body)
        return r.verb?.let { "${NAMES[it] ?: it}: ${r.body}" } ?: r.body
    }

    /** "1) DEVICE ..." 줄들 → 규칙 원문 목록 (번호 순서). */
    fun rules(body: String): List<String> =
        body.lines().mapNotNull { Regex("^\\s*\\d+\\)\\s*(.+)$").find(it)?.groupValues?.get(1)?.trim() }

    /** "ebs.co.kr, ebsi.co.kr" → 목록 ("없음"은 빈 목록). */
    fun sites(body: String): List<String> =
        body.split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "없음" }

    /** "앱 이름=패키지" 줄들 → (이름, 패키지). */
    fun apps(body: String): List<Pair<String, String>> = body.lines().mapNotNull { line ->
        val i = line.lastIndexOf('=')
        if (i <= 0) null else (line.substring(0, i).trim() to line.substring(i + 1).trim()).takeIf { Packages.isValid(it.second) }
    }

    /** "youtube.com (3)" 줄들 → (주소, 횟수). */
    fun blocked(body: String): List<Pair<String, Int>> = blockedByApp(body).map { it.host to it.count }

    data class Blocked(val host: String, val pkg: String?, val count: Int)

    /** "kakaocdn.net @com.kakao.talk (12)" 줄들 (앱을 모르면 @ 없음). */
    fun blockedByApp(body: String): List<Blocked> = body.lines().mapNotNull { line ->
        Regex("^(\\S+)(?:\\s+@(\\S+))?\\s*\\((\\d+)\\)$").find(line.trim())?.let {
            Blocked(it.groupValues[1], it.groupValues[2].ifEmpty { null }, it.groupValues[3].toInt())
        }
    }
}
