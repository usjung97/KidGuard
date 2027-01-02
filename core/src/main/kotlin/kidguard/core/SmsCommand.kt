package kidguard.core

/**
 * 부모가 문자로 보내는 제어 명령.
 *
 * 부모 폰에는 OTP 앱(Google Authenticator 등)만 있으면 된다. 흐름:
 *
 *   KG 123456                 OTP 코드로 관리 모드를 연다 (15분, 명령마다 연장)
 *   KG OPEN 30                관리 모드 중에는 코드 없이 명령만
 *   KG RULE ADD DEVICE 월-금 22:00-07:00
 *   KG END                    관리 모드를 닫는다
 *
 *   KG 123456 PAUSE 60        코드와 명령을 한 번에 보내도 된다
 *
 *   KG 482913                 부모 폰이 없을 때: 종이에 적어 둔 1회용 비상 코드 6자리 (빌린 폰에서도 됨)
 *
 * 관리 모드는 코드를 보낸 그 번호에만 열린다. OTP 코드는 등록된 부모 번호에서만 받고,
 * 그 밖의 번호는 마스터키로 연 관리 모드가 아니면 무시한다.
 */
sealed class Command(val verb: String) {
    data object Lock : Command("LOCK")
    data class OpenInternet(val minutes: Int) : Command("OPEN")
    data object CloseInternet : Command("CLOSE")
    /** 사이트 허용 / 허용 취소. [pkg] 가 있으면 그 앱에만 (앱별 허용), 없으면 모든 앱 공통. */
    data class AllowDomain(val domain: String, val pkg: String? = null) : Command("ALLOW")
    data class DenyDomain(val domain: String, val pkg: String? = null) : Command("DENY")
    data object Sites : Command("SITES")
    /**
     * 앱별 허용 사이트: [pkg] 가 null 이면 모든 앱의 목록("SITES APPS"), 아니면 그 앱의 목록("SITES 패키지").
     * [ownOnly] 가 있으면 그 앱이 공통 목록도 쓸지 바꾼다 ("SITES 패키지 ONLY" / "SITES 패키지 ALL").
     */
    data class AppSites(val pkg: String?, val ownOnly: Boolean? = null) : Command("APP SITES")
    /**
     * 알람 울리기: [seconds] 초 동안 [mode] (소리·진동·둘 다). "RING" 만 보내면 30초 동안 소리.
     * 예: "RING 60 VIBRATE", "RING 10 BOTH".
     */
    data class Ring(val seconds: Int = DEFAULT_RING_SECONDS, val mode: RingMode = RingMode.SOUND) : Command("RING")
    /** 울리고 있는 알람을 멈춘다. */
    data object RingStop : Command("RING STOP")
    data object Status : Command("STATUS")
    /** 모든 제한을 풀고 Device Owner를 해제한다. 기술 검증 중 기기를 되돌리기 위한 비상 탈출구. */
    data object Release : Command("RELEASE")
    /** n분 동안 시간제한 규칙을 풀어 준다. 0 이면 취소. (허용 도메인 필터는 그대로) */
    data class Bonus(val minutes: Int) : Command("BONUS")
    /** n분 동안 즉시 기기 잠금. 0 이면 취소. */
    data class Pause(val minutes: Int) : Command("PAUSE")
    data object Rules : Command("RULES")
    data class RuleAdd(val rule: String) : Command("RULE ADD")
    data class RuleDel(val number: Int) : Command("RULE DEL")
    /** 매일 보고 시각 (0시부터 분). -1 이면 끄기. */
    data class Report(val minuteOfDay: Int) : Command("REPORT")
    /** 남은 마스터키를 모두 없앤다 (적어 둔 종이를 잃어버렸을 때). 새로 만드는 건 폰 화면에서만. */
    data object MasterOff : Command("MASTER OFF")
    /**
     * 새 마스터키를 만들어 보낸다 (자녀 폰 화면에는 표시하지 않음). 보내지 못하면 이전 키 유지.
     * [toApp] 이 false 면 보호자 이메일로, true 면 인터넷 제어로 보호자 앱에 암호화해 보낸다 ("MASTER NEW APP").
     */
    data class MasterNew(val toApp: Boolean = false) : Command("MASTER NEW")
    /** 이 앱을 VPN 필터에서 뺀다 (금융 앱, 삼성페이 등). 그 앱은 필터 없이 인터넷을 쓴다. */
    data class ExemptAdd(val pkg: String) : Command("EXEMPT ADD")
    data class ExemptDel(val pkg: String) : Command("EXEMPT DEL")
    data object Exempts : Command("EXEMPTS")
    /** 설치된 앱 이름과 패키지 이름 목록 (EXEMPT, APPS, LIMIT 에 쓸 이름 찾기). */
    data object AppList : Command("APPLIST")
    /** 최근 차단된 사이트 목록 (어떤 주소를 허용해야 앱이 동작하는지 찾기). */
    data object Blocked : Command("BLOCKED")
    /**
     * 보호 기능을 잠시 모두 끈다 (관리 권한은 유지하므로 RESUME 이나 폰 화면의 "다시 켜기"로 되돌릴 수 있다).
     * minutes 가 null 이면 다시 켤 때까지.
     */
    data class Suspend(val minutes: Int?) : Command("SUSPEND")
    data object Resume : Command("RESUME")
    /**
     * 보호자 연결 복구 요청 (보호자 앱의 연결 키를 잃었을 때). 24시간 뒤부터 자녀 폰에서 코드 없이 새로 연결할 수 있다.
     * 요청과 가능해질 때 보호자에게 알림이 가고, 그 사이 [RecoverCancel] 로 취소할 수 있다.
     */
    data object Recover : Command("RECOVER")
    data object RecoverCancel : Command("RECOVER CANCEL")
    /** GitHub 릴리스에서 새 버전을 받아 설치한다 (Wi-Fi·데이터 연결 필요). 같은 서명 키의 APK만 설치된다. */
    data object Update : Command("UPDATE")
    /** 보호자 번호 추가·지우기·목록 (보호자 번호가 바뀌었을 때 멀리서 고치기). */
    data class ParentAdd(val number: String) : Command("PARENT ADD")
    data class ParentDel(val number: String) : Command("PARENT DEL")
    data object Parents : Command("PARENTS")
    /**
     * 연결 시험 성공 알림: 보호자 앱이 자녀 폰의 답장을 [replyNet] (true 인터넷 / false 문자)으로 받았다.
     * 보호자 앱이 연결 시험 뒤 자동으로 보낸다. 자녀 폰은 명령·답장 양쪽이 확인된 뒤에 보호를 시작한다.
     */
    data class LinkOk(val replyNet: Boolean) : Command("LINK OK")
    /** n분 동안 계정 추가를 허용 (삼성페이용 삼성 계정 등록). 0 이면 바로 닫기. */
    data class Accounts(val minutes: Int) : Command("ACCOUNTS")

    companion object {
        const val MAX_OPEN_MINUTES = 240
        const val MAX_BONUS_MINUTES = 240
        const val MAX_PAUSE_MINUTES = 720
        const val MAX_ACCOUNT_MINUTES = 60
        const val MAX_SUSPEND_MINUTES = 1440
        const val DEFAULT_RING_SECONDS = 30
        const val MIN_RING_SECONDS = 5
        const val MAX_RING_SECONDS = 300

        /** "OPEN 30" 같은 명령 부분을 해석한다. 이해할 수 없으면 null. */
        fun parse(tokens: List<String>): Command? {
            if (tokens.isEmpty()) return null
            val verb = tokens[0].uppercase()
            val args = tokens.drop(1)
            fun noArg(c: Command) = if (args.isEmpty()) c else null
            fun minutes(range: IntRange) = args.singleOrNull()?.toIntOrNull()?.takeIf { it in range }
            return when (verb) {
                "LOCK" -> noArg(Lock)
                "CLOSE" -> noArg(CloseInternet)
                "SITES" -> when {
                    args.isEmpty() -> Sites
                    args.size == 1 && args[0].uppercase() == "APPS" -> AppSites(null)
                    args.size == 1 && Packages.isValid(args[0]) -> AppSites(args[0])
                    args.size == 2 && Packages.isValid(args[0]) && args[1].uppercase() == "ONLY" -> AppSites(args[0], true)
                    args.size == 2 && Packages.isValid(args[0]) && args[1].uppercase() == "ALL" -> AppSites(args[0], false)
                    else -> null
                }
                "RING" -> parseRing(args)
                "STATUS" -> noArg(Status)
                "UPDATE" -> noArg(Update)
                "RELEASE" -> noArg(Release)
                "RULES" -> noArg(Rules)
                "OPEN" -> minutes(1..MAX_OPEN_MINUTES)?.let { OpenInternet(it) }
                "BONUS" -> minutes(0..MAX_BONUS_MINUTES)?.let { Bonus(it) }
                "PAUSE" -> minutes(0..MAX_PAUSE_MINUTES)?.let { Pause(it) }
                "ALLOW", "DENY" -> {
                    val d = args.firstOrNull()?.let { Domains.normalize(it) }
                    val pkg = args.getOrNull(1)?.takeIf { Packages.isValid(it) }
                    when {
                        d == null || args.size > 2 || (args.size == 2 && pkg == null) -> null
                        verb == "ALLOW" -> AllowDomain(d, pkg)
                        else -> DenyDomain(d, pkg)
                    }
                }
                "REPORT" -> args.singleOrNull()?.let { a ->
                    if (a.uppercase() == "OFF") Report(-1)
                    else Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(a)?.destructured
                        ?.let { (h, m) -> h.toInt() * 60 + m.toInt() }
                        ?.takeIf { it in 0 until 1440 && a.substringAfter(':').toInt() < 60 }?.let { Report(it) }
                }
                "RESUME" -> noArg(Resume)
                "RECOVER" -> when (args.singleOrNull()?.uppercase()) {
                    null -> if (args.isEmpty()) Recover else null
                    "CANCEL" -> RecoverCancel
                    else -> null
                }
                "SUSPEND" -> when {
                    args.singleOrNull()?.uppercase() == "ALL" -> Suspend(null)
                    else -> minutes(1..MAX_SUSPEND_MINUTES)?.let { Suspend(it) }
                }
                "PARENTS" -> noArg(Parents)
                "LINK" -> when (args.map { it.uppercase() }) {
                    listOf("OK", "NET") -> LinkOk(true)
                    listOf("OK", "SMS") -> LinkOk(false)
                    else -> null
                }
                "PARENT" -> {
                    val n = args.getOrNull(1)?.takeIf { args.size == 2 && PhoneNumbers.normalize(it).length in 9..13 }
                    when (args.firstOrNull()?.uppercase()) {
                        "ADD" -> n?.let { ParentAdd(it) }
                        "DEL" -> n?.let { ParentDel(it) }
                        else -> null
                    }
                }
                "EXEMPTS" -> noArg(Exempts)
                "APPLIST" -> noArg(AppList)
                "BLOCKED" -> noArg(Blocked)
                "ACCOUNTS" -> minutes(0..MAX_ACCOUNT_MINUTES)?.let { Accounts(it) }
                "EXEMPT" -> {
                    val pkg = args.getOrNull(1)?.takeIf { args.size == 2 && Packages.isValid(it) }
                    when (args.firstOrNull()?.uppercase()) {
                        "ADD" -> pkg?.let { ExemptAdd(it) }
                        "DEL" -> pkg?.let { ExemptDel(it) }
                        else -> null
                    }
                }
                "MASTER" -> when (args.joinToString(" ").uppercase()) {
                    "OFF" -> MasterOff
                    "NEW" -> MasterNew()
                    "NEW APP" -> MasterNew(toApp = true)
                    else -> null
                }
                "RULE" -> when (args.firstOrNull()?.uppercase()) {
                    "ADD" -> args.drop(1).joinToString(" ").takeIf { line ->
                        runCatching { TimeRuleParser.parse(line).size == 1 }.getOrDefault(false)
                    }?.let { RuleAdd(it) }
                    "DEL" -> args.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 1 && args.size == 2 }?.let { RuleDel(it) }
                    else -> null
                }
                else -> null
            }
        }
    }
}

/** 알람 방식. */
enum class RingMode(val word: String, val label: String, val sound: Boolean, val vibrate: Boolean) {
    SOUND("SOUND", "소리", true, false),
    VIBRATE("VIBRATE", "진동", false, true),
    BOTH("BOTH", "소리와 진동", true, true);

    companion object {
        fun of(word: String) = entries.firstOrNull { it.word == word.uppercase() }
    }
}

/** "RING", "RING 60", "RING 60 VIBRATE", "RING VIBRATE", "RING STOP". */
private fun parseRing(args: List<String>): Command? {
    if (args.isEmpty()) return Command.Ring()
    if (args.size == 1 && args[0].uppercase() in setOf("STOP", "OFF")) return Command.RingStop
    if (args.size > 2) return null
    var seconds = Command.DEFAULT_RING_SECONDS
    var mode = RingMode.SOUND
    for ((i, a) in args.withIndex()) {
        val n = a.toIntOrNull()
        when {
            n != null && i == 0 -> seconds = n.takeIf { it in Command.MIN_RING_SECONDS..Command.MAX_RING_SECONDS } ?: return null
            RingMode.of(a) != null -> mode = RingMode.of(a)!!
            else -> return null
        }
    }
    return Command.Ring(seconds, mode)
}

/** 문자 관리 모드 상태. 앱이 저장해 두었다가 다음 문자 때 넘겨준다. */
data class SessionState(
    val sender: String? = null,
    val untilMs: Long = 0,
    val lastUsedStep: Long = -1,
    val failures: Int = 0,
    val lockoutUntilMs: Long = 0,
    /** 이 관리 모드가 마스터키로 열렸는지 (일부 명령 제한). */
    val viaMaster: Boolean = false,
    val masterFailures: Int = 0,
    val masterLockoutUntilMs: Long = 0,
) {
    fun isOpenFor(sender: String, nowMs: Long) =
        this.sender != null && nowMs < untilMs && PhoneNumbers.same(this.sender, sender)
}

sealed class SmsAction {
    /** 명령 문자가 아니거나 부모 번호가 아님: 아무것도 하지 않는다. */
    data object Ignore : SmsAction()
    /** 이 내용으로 답장만 한다. */
    data class Reply(val text: String) : SmsAction()
    /** 명령을 실행하고 결과를 답장한다. */
    data class Run(val command: Command) : SmsAction()
}

/** @param usedMasterIndex 이번에 쓴 마스터키 위치. 호출자가 저장소에서 지워야 한다. */
data class SmsOutcome(val state: SessionState, val action: SmsAction, val usedMasterIndex: Int? = null)

object SmsGate {
    const val PREFIX = "KG"
    const val SESSION_MS = 15 * 60_000L
    const val MAX_FAILURES = 5
    const val LOCKOUT_MS = 30 * 60_000L
    /** 문자 지연과 시계 오차를 감안해 5분 전 코드까지 받는다. */
    const val PAST_STEPS = 10
    const val FUTURE_STEPS = 2
    /** 마스터키는 아무 번호에서나 받으므로 실패 횟수를 따로 센다 (아이가 부모의 OTP를 막지 못하게). */
    const val MASTER_MAX_FAILURES = 10
    const val MASTER_LOCKOUT_MS = 60 * 60_000L
    /**
     * 마스터키로 연 관리 모드에서는 쓸 수 없는 명령: 비상 코드로 비상 코드를 바꾸지 않는다.
     * 보호 끄기(SUSPEND)와 완전 해제(RELEASE)는 비상 코드로도 바로 할 수 있다 (보호자가 정한 방침).
     */
    val MASTER_FORBIDDEN = setOf("MASTER OFF", "MASTER NEW")

    /** 짧은 명령 목록 (설명서 [CommandGuide] 에서 만든다). */
    val HELP: String get() = CommandGuide.helpText()

    /** 비상 코드가 맞으면 (관리 모드를 연 상태, 쓴 코드 위치). 틀리거나 잠시 받지 않는 중이면 null. */
    private fun tryMaster(code: String, s: SessionState, master: MasterCodes.Book?, nowMs: Long, sender: String): Pair<SessionState, Int>? {
        if (nowMs < s.masterLockoutUntilMs) return null
        val idx = master?.let { MasterCodes.match(code, it) } ?: return null
        return s.copy(sender = sender, untilMs = nowMs + SESSION_MS, viaMaster = true, masterFailures = 0) to idx
    }

    private fun masterFailed(s: SessionState, nowMs: Long): SmsOutcome {
        if (nowMs < s.masterLockoutUntilMs) return SmsOutcome(s, SmsAction.Reply("비상 코드를 여러 번 틀려 잠시 받지 않습니다"))
        val fails = s.masterFailures + 1
        val next = if (fails >= MASTER_MAX_FAILURES) s.copy(masterFailures = 0, masterLockoutUntilMs = nowMs + MASTER_LOCKOUT_MS) else s.copy(masterFailures = fails)
        return SmsOutcome(next, SmsAction.Reply("비상 코드가 맞지 않습니다 (이미 쓴 코드일 수 있음)"))
    }

    private fun masterOpened(s: SessionState, master: MasterCodes.Book, idx: Int) =
        SmsOutcome(s, SmsAction.Reply("비상 코드로 관리 모드 열림 (15분, 남은 비상 코드 ${master.remaining - 1}개). 명령을 보내세요. KG HELP"), idx)

    fun handle(
        body: String,
        sender: String,
        nowMs: Long,
        secret: ByteArray,
        parents: Collection<String>,
        state: SessionState,
        master: MasterCodes.Book? = null,
    ): SmsOutcome {
        val tokens = body.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.firstOrNull()?.uppercase() != PREFIX) return SmsOutcome(state, SmsAction.Ignore)
        val isParent = parents.any { PhoneNumbers.same(it, sender) }

        var rest = tokens.drop(1)
        var s = state
        var usedMaster: Int? = null
        val first = rest.firstOrNull()

        when {
            // 1) 예전 10자리 비상 코드: 어느 번호에서든 받는다.
            first != null && MasterCodes.looksLikeLegacy(first) -> {
                val r = tryMaster(first, s, master, nowMs, sender) ?: return masterFailed(s, nowMs)
                s = r.first; usedMaster = r.second; rest = rest.drop(1)
                if (rest.isEmpty()) return masterOpened(s, master!!, r.second)
            }
            // 2) 6자리 숫자: 보호자 번호면 OTP 를 먼저, 아니면(또는 OTP 가 틀리면) 비상 코드.
            first != null && first.length == Totp.DIGITS && first.all(Char::isDigit) -> {
                val step = if (isParent && nowMs >= s.lockoutUntilMs) Totp.verify(secret, first, nowMs, s.lastUsedStep, PAST_STEPS, FUTURE_STEPS) else null
                if (step != null) {
                    s = s.copy(sender = sender, untilMs = nowMs + SESSION_MS, lastUsedStep = step, failures = 0, viaMaster = false)
                    rest = rest.drop(1)
                    if (rest.isEmpty()) return SmsOutcome(s, SmsAction.Reply("관리 모드 열림 (15분). 명령을 보내세요. 도움말: KG HELP"))
                } else {
                    // 비상 코드가 없는 폰이면 다른 번호의 6자리는 그냥 무시한다 (예전처럼 답장하지 않음)
                    if (!isParent && (master == null || master.remaining == 0)) return SmsOutcome(state, SmsAction.Ignore)
                    val r = tryMaster(first, s, master, nowMs, sender)
                    if (r == null) {
                        if (!isParent) return masterFailed(s, nowMs)
                        // 보호자 번호: OTP 가 틀린 것으로 센다 (비상 코드 실패 횟수는 그대로)
                        if (nowMs < s.lockoutUntilMs) {
                            val min = (s.lockoutUntilMs - nowMs + 59_999) / 60_000
                            return SmsOutcome(s, SmsAction.Reply("코드를 여러 번 틀려 ${min}분 뒤에 다시 시도하세요"))
                        }
                        val fails = s.failures + 1
                        s = if (fails >= MAX_FAILURES) s.copy(failures = 0, lockoutUntilMs = nowMs + LOCKOUT_MS)
                        else s.copy(failures = fails)
                        return SmsOutcome(s, SmsAction.Reply("코드가 맞지 않습니다 (이미 쓴 코드이거나 시간이 지남). 새 코드로 보내 주세요"))
                    }
                    s = r.first; usedMaster = r.second; rest = rest.drop(1)
                    if (rest.isEmpty()) return masterOpened(s, master!!, r.second)
                }
            }
            // 3) 열린 관리 모드 안의 명령.
            s.isOpenFor(sender, nowMs) -> s = s.copy(untilMs = nowMs + SESSION_MS) // 명령마다 15분 연장
            // 부모가 아닌 번호에는 답장하지 않는다 (부모 번호가 아닌 곳의 문자는 실패 횟수도 세지 않음).
            !isParent -> return SmsOutcome(state, SmsAction.Ignore)
            else -> return SmsOutcome(s, SmsAction.Reply("관리 모드가 아닙니다. 먼저 KG <OTP코드> 를 보내세요"))
        }

        val outcome: SmsOutcome = when (rest.firstOrNull()?.uppercase()) {
            null -> SmsOutcome(s, SmsAction.Reply("명령이 비어 있습니다. KG HELP"))
            "END" -> SmsOutcome(s.copy(sender = null, untilMs = 0, viaMaster = false), SmsAction.Reply("관리 모드를 닫았습니다"))
            "HELP" -> SmsOutcome(s, SmsAction.Reply(HELP))
            else -> {
                val command = Command.parse(rest)
                when {
                    command == null ->
                        SmsOutcome(s, SmsAction.Reply("이해하지 못한 명령: ${rest.joinToString(" ")}. KG HELP"))
                    s.viaMaster && command.verb in MASTER_FORBIDDEN ->
                        SmsOutcome(s, SmsAction.Reply("마스터키로 연 관리 모드에서는 ${command.verb} 를 할 수 없습니다"))
                    else -> SmsOutcome(s, SmsAction.Run(command))
                }
            }
        }
        return outcome.copy(usedMasterIndex = usedMaster)
    }
}

object PhoneNumbers {
    /** "+82 10-1234-5678", "010-1234-5678", "01012345678" 을 같은 번호로 본다. */
    fun normalize(number: String): String {
        val digits = number.filter { it.isDigit() }
        return if (digits.startsWith("82") && digits.length >= 11) "0" + digits.substring(2) else digits
    }

    /** 보기 좋게: "01012345678" → "010-1234-5678", "0212345678" → "02-1234-5678". 모르는 형식은 그대로. */
    fun format(number: String): String {
        val d = normalize(number)
        return when {
            d.startsWith("02") && d.length in 9..10 -> "02-${d.substring(2, d.length - 4)}-${d.takeLast(4)}"
            d.startsWith("0") && d.length in 10..11 -> "${d.take(3)}-${d.substring(3, d.length - 4)}-${d.takeLast(4)}"
            else -> number.trim()
        }
    }

    fun same(a: String, b: String): Boolean {
        val na = normalize(a)
        return na.isNotEmpty() && na == normalize(b)
    }
}

/** 규칙 원문을 줄 번호로 다룬다 (문자로 목록 보기·추가·삭제). 주석과 빈 줄은 번호에서 뺀다. */
object RuleBook {
    fun rules(text: String): List<String> =
        text.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }

    fun numbered(text: String): String =
        rules(text).mapIndexed { i, r -> "${i + 1}) $r" }.joinToString("\n").ifEmpty { "규칙 없음" }

    fun add(text: String, rule: String): String = (text.trimEnd() + "\n" + rule.trim()).trimStart()

    /** n번째 규칙 줄을 지운다. 번호가 없으면 null. */
    fun delete(text: String, n: Int): String? {
        var count = 0
        val lines = text.lines()
        val idx = lines.indexOfFirst { line ->
            if (line.substringBefore('#').isNotBlank()) count++
            count == n && line.substringBefore('#').isNotBlank()
        }
        if (idx < 0) return null
        return lines.filterIndexed { i, _ -> i != idx }.joinToString("\n")
    }
}
