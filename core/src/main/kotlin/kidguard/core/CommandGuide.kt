package kidguard.core

/**
 * 문자 명령 설명서 (한 곳에서 관리). 보호자 앱의 "명령 설명" 화면, 자녀 폰의 HELP 답장, docs/COMMANDS.md 가
 * 모두 이 목록에서 나온다. 테스트가 파서가 아는 모든 명령이 여기에 있는지, 모든 예시가 해석되는지 확인한다.
 */
object CommandGuide {
    data class Entry(
        /** 형식 ("OPEN 분"). */
        val format: String,
        /** 한 줄 뜻. */
        val meaning: String,
        /** 예시 (KG·코드 없이). */
        val examples: List<String>,
        val note: String? = null,
        /** 보내기 전에 확인 창을 띄울 명령. */
        val dangerous: Boolean = false,
        /** HELP 답장에 쓸 짧은 형식 (없으면 format). */
        val short: String? = null,
    )

    data class Group(val title: String, val entries: List<Entry>)

    val RULE_SYNTAX = """
        종류: DEVICE(휴대폰 잠금) · INTERNET(인터넷 차단) · APPS 패키지,…(앱 사용 금지 시간) · LIMIT 패키지,… 분(앱 하루 사용 시간)
        요일: 월~일, 매일, 월-금, 일-목, 토,일
        시간: 22:00-07:00 처럼. 자정을 넘는 시간은 시작하는 날 기준입니다 (월 22:00-07:00 = 월요일 밤부터 화요일 아침).
        보통은 보호자 앱의 '사용 시간 규칙 → 규칙 추가' 화면이 더 쉽습니다.
    """.trimIndent()

    val GROUPS = listOf(
        Group("인터넷", listOf(
            Entry("OPEN 분", "정한 시간 동안 인터넷 전체 허용 (허용 사이트와 상관없이)", listOf("OPEN 30", "OPEN 120"), "최대 240분"),
            Entry("CLOSE", "인터넷 전체 허용을 끝내고 허용 사이트만", listOf("CLOSE")),
        )),
        Group("사용 시간", listOf(
            Entry("BONUS 분", "사용 시간 규칙을 잠시 풀어 줌 (시간 더 주기)", listOf("BONUS 30", "BONUS 0"), "0 이면 취소"),
            Entry("PAUSE 분", "지금 바로 휴대폰 잠그기", listOf("PAUSE 60", "PAUSE 0"), "0 이면 잠금 풀기"),
            Entry("LOCK", "화면만 끄기 (잠금 규칙과는 별개)", listOf("LOCK")),
        )),
        Group("규칙", listOf(
            Entry("RULES", "사용 시간 규칙 목록 (번호와 함께)", listOf("RULES")),
            Entry("RULE ADD 규칙", "규칙 추가", listOf("RULE ADD DEVICE 월-금 22:00-07:00", "RULE ADD LIMIT com.google.android.youtube 60"), RULE_SYNTAX, short = "RULE ADD 규칙"),
            Entry("RULE DEL 번호", "RULES 의 번호로 규칙 지우기", listOf("RULE DEL 2")),
        )),
        Group("사이트", listOf(
            Entry("ALLOW 주소 [패키지]", "사이트 허용. 패키지를 쓰면 그 앱에서만", listOf("ALLOW ebs.co.kr", "ALLOW kakao.com com.kakao.talk"), "www., m. 같은 하위 주소도 함께 열립니다"),
            Entry("DENY 주소 [패키지]", "허용 취소", listOf("DENY ebs.co.kr", "DENY kakao.com com.kakao.talk")),
            Entry("SITES", "모든 앱 공통 허용 사이트", listOf("SITES")),
            Entry("SITES 패키지 | APPS", "그 앱의 앱별 허용 / 모든 앱별 허용", listOf("SITES com.kakao.talk", "SITES APPS")),
            Entry("SITES 패키지 ONLY|ALL", "그 앱이 공통 목록을 안 씀(자기 목록만) / 씀", listOf("SITES com.kakao.talk ONLY", "SITES com.kakao.talk ALL")),
            Entry("BLOCKED", "최근 막힌 사이트 (앱을 알면 @패키지)", listOf("BLOCKED"), "앱이 안 될 때 어떤 주소를 허용해야 하는지 찾기"),
        )),
        Group("앱", listOf(
            Entry("APPLIST", "설치된 앱 이름과 패키지", listOf("APPLIST")),
            Entry("EXEMPT ADD 패키지", "앱을 사이트 필터에서 빼기 (금융·결제 앱)", listOf("EXEMPT ADD com.kbstar.kbbank"), "사용 시간 규칙은 그대로 적용"),
            Entry("EXEMPT DEL 패키지", "다시 필터 적용", listOf("EXEMPT DEL com.kbstar.kbbank")),
            Entry("EXEMPTS", "필터에서 뺀 앱 목록", listOf("EXEMPTS")),
            Entry("ACCOUNTS 분", "계정 추가 허용 (Google·삼성 계정 로그인)", listOf("ACCOUNTS 10", "ACCOUNTS 0"), "끝나면 0 으로 닫기. 최대 60분"),
        )),
        Group("보호 켜고 끄기", listOf(
            Entry("SUSPEND 분 | ALL", "보호 잠시 끄기 (정한 시간 / 다시 켤 때까지)", listOf("SUSPEND 60", "SUSPEND ALL"), "관리 권한과 문자 명령은 그대로. ALL 은 RESUME 까지", dangerous = true),
            Entry("RESUME", "보호 다시 켜기", listOf("RESUME")),
        )),
        Group("보고·상태", listOf(
            Entry("STATUS", "지금 상태 (시계, 필터, 사용량, 번호)", listOf("STATUS")),
            Entry("REPORT HH:MM | OFF", "매일 상태 보고 시각 / 끄기", listOf("REPORT 21:00", "REPORT OFF")),
            Entry("RING [초] [SOUND|VIBRATE|BOTH]", "알람 울리기 (폰 찾기)", listOf("RING", "RING 60 VIBRATE"), "5~300초, 기본 30초 소리"),
            Entry("RING STOP", "알람 멈추기", listOf("RING STOP")),
        )),
        Group("연결·번호", listOf(
            Entry("PARENT ADD 번호", "보호자 번호 추가 (번호가 바뀌었을 때)", listOf("PARENT ADD 010-1234-5678")),
            Entry("PARENT DEL 번호", "보호자 번호 지우기 (마지막 하나는 못 지움)", listOf("PARENT DEL 010-1234-5678")),
            Entry("PARENTS", "보호자 번호 목록", listOf("PARENTS")),
            Entry("LINK OK SMS | NET", "연결 시험 성공 알림 (보호자 앱이 답장을 문자 / 인터넷으로 받음)", listOf("LINK OK SMS", "LINK OK NET"), "보호자 앱이 연결 시험 뒤 자동으로 보냅니다. 자녀 폰은 이것을 받아야 처음 설정의 '보호 시작'을 권합니다"),
            Entry("RECOVER | RECOVER CANCEL", "2시간 동안 자녀 폰 첫 화면에 '새 보호자 앱 연결' 열기 / 닫기", listOf("RECOVER", "RECOVER CANCEL")),
        )),
        Group("비상 코드", listOf(
            Entry("MASTER NEW", "새 비상 코드 8개를 이메일로", listOf("MASTER NEW"), "메일이 실패하면 이전 코드 유지"),
            Entry("MASTER NEW APP", "새 비상 코드를 보호자 앱으로 (인터넷 제어)", listOf("MASTER NEW APP")),
            Entry("MASTER OFF", "남은 비상 코드 모두 없애기", listOf("MASTER OFF"), "적어 둔 종이를 잃어버렸을 때", dangerous = true),
        )),
        Group("업데이트", listOf(
            Entry("UPDATE", "자녀 폰 앱을 새 버전으로 (Wi-Fi·데이터 필요)", listOf("UPDATE")),
        )),
        Group("관리 모드", listOf(
            Entry("HELP", "짧은 명령 목록 (자녀 폰 답장)", listOf("HELP")),
            Entry("END", "문자 관리 모드 닫기 (안 보내도 15분 뒤 닫힘)", listOf("END")),
        )),
        Group("위험", listOf(
            Entry("RELEASE", "완전 해제: 모든 제한과 관리 권한 삭제", listOf("RELEASE"), "되돌릴 수 없습니다. 다시 쓰려면 초기화(또는 계정 삭제) 후 재등록", dangerous = true),
        )),
    )

    val entries: List<Entry> get() = GROUPS.flatMap { it.entries }

    /** 관리 모드 명령(파서가 아닌 SmsGate 가 처리). */
    val GATE_COMMANDS = setOf("HELP", "END")

    /** 보내기 전에 확인할 명령인지 ("SUSPEND ALL", "RELEASE", "MASTER OFF"). 분을 정한 SUSPEND 는 확인하지 않는다. */
    fun isDangerous(command: String): Boolean {
        val c = command.trim().uppercase().split(Regex("\\s+")).joinToString(" ")
        return c == "RELEASE" || c == "MASTER OFF" || c == "SUSPEND ALL"
    }

    /** 자녀 폰 HELP 답장 (짧게: 묶음마다 한 줄). */
    fun helpText(): String = buildString {
        appendLine("KG <OTP코드>: 관리 모드 열기(15분)")
        GROUPS.forEach { g -> appendLine("[${g.title}] " + g.entries.joinToString(" / ") { it.short ?: it.format }) }
        append("자세한 설명: 보호자 앱 → 직접 명령 → 명령 설명")
    }.trim()

    /**
     * 이 명령이 가벼운 모드에서 어떻게 되는지 (보호자 앱 명령 설명의 표시). 예시 중 가장 약한 것
     * (예: RULE ADD 는 DEVICE 예시와 LIMIT 예시 중 LIMIT 쪽).
     */
    fun lightSupport(e: Entry): Support {
        val all = e.examples.map { ModeTable.lightSupport(it) }
        val worst = all.maxBy { it.level.ordinal }
        return worst.copy(short = all.filter { it.level != Level.FULL }.map { it.short }.distinct().joinToString("; ").ifEmpty { worst.short })
    }

    /** docs/COMMANDS.md */
    fun markdown(): String = buildString {
        appendLine("# KidGuard 문자 명령")
        appendLine()
        appendLine("> 이 파일은 `core/src/main/kotlin/kidguard/core/CommandGuide.kt`에서 만듭니다 (`./gradlew :core:test`). 직접 고치지 마세요.")
        appendLine()
        appendLine("- **보호자 앱**의 `직접 명령 (고급)`에서는 명령만 넣으면 됩니다. `KG`와 코드는 앱이 붙입니다.")
        appendLine("- **보호자 앱 없이 다른 폰에서** 보낼 때: `KG <OTP 6자리>`로 관리 모드(15분)를 열고 `KG 명령`, 또는 한 번에 `KG 123456 명령`. 비상 코드(숫자 6자리)로는 `KG 482913 명령` (빌린 폰에서도 됨) (`MASTER NEW`·`MASTER OFF` 제외).")
        appendLine("- **가벼운 모드** 열: ✅ 그대로 · ⚠️ 일부만 (권한에 따라) · ❌ 할 수 없음 (\"가벼운 모드에서는 할 수 없습니다\" 답장). 자세한 차이는 [MODES.md](MODES.md).")
        appendLine()
        GROUPS.forEach { g ->
            appendLine("## ${g.title}")
            appendLine()
            appendLine("| 명령 | 뜻 | 예시 | 가벼운 모드 |")
            appendLine("|---|---|---|---|")
            g.entries.forEach { e ->
                val note = e.note?.takeIf { e.format != "RULE ADD 규칙" }?.let { " (${it})" }.orEmpty()
                val light = lightSupport(e)
                appendLine("| `${e.format.replace("|", "\\|")}` | ${e.meaning}${note}${if (e.dangerous) " ⚠️" else ""} | ${e.examples.joinToString(" ") { "`$it`" }} | ${light.level.mark}${if (light.level == Level.FULL) "" else " " + light.short} |")
            }
            appendLine()
            if (g.title == "규칙") { appendLine("규칙 문법:"); appendLine(); RULE_SYNTAX.lines().forEach { appendLine("- $it") }; appendLine() }
        }
    }
}
