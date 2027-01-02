package kidguard.core

/**
 * 보호 모드. 한 폰에는 관리자(Device Owner)가 하나뿐이라, Family Link로 감독되는 계정을 쓰는 폰에는
 * KidGuard 관리 권한을 둘 수 없다. 그런 폰은 일반 권한만으로 도는 [LIGHT]로 쓴다.
 *  - [STRONG]: 관리 권한(Device Owner). 공장 초기화 후 QR 또는 adb로 등록 (지금까지의 동작).
 *  - [LIGHT]: 관리 권한 없이 일반 권한(문자, VPN 연결, 기기 관리자, 접근성 등). Family Link와 함께 쓴다.
 */
enum class ProtectionMode(val word: String, val label: String, val detail: String) {
    STRONG("강한", "강한 모드", "관리 권한"),
    LIGHT("가벼운", "가벼운 모드", "Family Link와 함께");

    companion object {
        /** 상태 문자의 "모드=가벼운". 예전 버전(모드 없음)은 null. */
        fun fromWord(word: String?): ProtectionMode? = entries.firstOrNull { it.word == word?.trim() }
    }
}

/** 기능이 모드에서 어떻게 되는지. */
enum class Level(val mark: String, val label: String) { FULL("✅", "됨"), PARTIAL("⚠️", "일부"), NONE("❌", "안 됨") }

/** [short] 은 명령 설명(보호자 앱, docs/COMMANDS.md)에 쓰는 짧은 말. */
data class Support(val level: Level, val how: String, val short: String = how)

/**
 * 모드별 기능 표 (README "두 가지 모드", docs/MODES.md, 보호자 앱 명령 설명이 모두 여기서 나온다).
 * [familyLink] 는 가벼운 모드에서 Family Link로 나눠 맡을 것.
 */
enum class Feature(val title: String, val strong: Support, val light: Support, val familyLink: String? = null) {
    SITE_FILTER("사이트 필터 (폰 전체)",
        Support(Level.FULL, "상시 VPN + 락다운을 관리 권한으로 켬. 자녀가 끌 수 없음"),
        Support(Level.PARTIAL, "VPN 연결 허용으로 켬. 자녀가 끌 수 있지만 끄면 바로 보호자에게 알림 (인터넷·문자). 설정의 '상시 VPN'을 켜 두면 재부팅 뒤에도 자동으로 켜짐",
            "자녀가 VPN을 끌 수 있음 (끄면 알림)"),
        "Family Link 웹 필터는 Chrome 중심이라 KidGuard 사이트 필터와 함께 씁니다"),
    APP_LIMITS("앱 사용 금지 시간·하루 사용 시간",
        Support(Level.FULL, "앱 정지(setPackagesSuspended)"),
        Support(Level.PARTIAL, "접근성 서비스가 켜져 있으면 막힌 앱을 닫고 안내를 띄움. 접근성이 없으면 동작하지 않음",
            "앱 제한은 접근성이 있어야 함"),
        "앱별 하루 시간·앱 차단은 Family Link에서 하는 것이 더 단단합니다"),
    LOCK("지금 잠그기·잠금 시간·화면 끄기",
        Support(Level.FULL, "Lock Task 잠금 화면 (전화만 가능)"),
        Support(Level.PARTIAL, "기기 관리자로 화면을 끄고, 잠금을 풀면 덮개 화면을 띄움 (전화는 가능). 접근성이 있으면 다른 앱으로 나가도 다시 덮음",
            "기기 관리자·덮개 화면으로 잠금"),
        "Family Link의 '잠금'·취침 시간도 함께 쓸 수 있습니다"),
    SETTINGS_BYPASS("설정 우회 막기 (초기화, 안전 모드, 개발자 옵션, 다른 VPN, 사용자 추가)",
        Support(Level.FULL, "사용자 제한으로 막음"),
        Support(Level.NONE, "KidGuard는 막을 수 없음"),
        "개발자 옵션·출처 모를 앱 설치·앱 설치 승인은 Family Link 설정에서 막습니다. 다른 VPN·안전 모드·초기화는 막을 수 없습니다 (한계)"),
    UNINSTALL_BLOCK("KidGuard 삭제 막기",
        Support(Level.FULL, "삭제 차단(setUninstallBlocked)"),
        Support(Level.PARTIAL, "기기 관리자가 켜져 있으면 바로 삭제되지 않음. 기기 관리자를 끄려 하면 보호자에게 마지막 알림",
            "기기 관리자로 삭제 지연"),
        "Family Link에서 KidGuard를 '항상 허용' 앱으로 두세요"),
    REMOTE("문자·인터넷 원격 제어 (인터넷 열기·닫기, 시간 더 주기, 알람, 규칙, 상태, 매일 보고, 비상 코드)",
        Support(Level.FULL, "그대로"),
        Support(Level.FULL, "그대로 (문자 권한이 있어야 함)")),
    EXEMPT_APPS("금융 앱 필터 제외",
        Support(Level.FULL, "VPN에서 그 앱을 뺌 (addDisallowedApplication)"),
        Support(Level.FULL, "그대로 (VPN에서 그 앱을 뺌)")),
    ACCOUNTS("계정 추가 허용·삼성페이 준비",
        Support(Level.FULL, "관리 권한으로 계정 추가를 잠시 허용"),
        Support(Level.NONE, "가벼운 모드에서는 필요 없습니다 (계정을 막지 않음)",
            "필요 없음 (계정은 Family Link)"),
        "계정 추가·삭제는 Family Link가 관리합니다"),
    UPDATE("앱 업데이트 (UPDATE)",
        Support(Level.FULL, "관리 권한으로 바로 설치"),
        Support(Level.PARTIAL, "자녀 폰 화면에서 '설치'를 눌러야 할 수 있음. Family Link가 출처 모를 앱 설치를 막으면 안 됨 (검증 0-1)",
            "자녀 폰에서 설치 확인이 필요할 수 있음")),
    RELEASE("완전 해제",
        Support(Level.FULL, "모든 제한과 관리 권한을 지움 → 앱 삭제 가능"),
        Support(Level.FULL, "필터·규칙을 끄고 기기 관리자를 해제 → 앱 삭제 가능")),
    ;

    fun support(mode: ProtectionMode) = if (mode == ProtectionMode.STRONG) strong else light
}

object ModeTable {
    /** 명령이 속한 기능. 컴파일러가 모든 명령을 빠짐없이 다루는지 확인한다. */
    fun feature(command: Command): Feature = when (command) {
        Command.Lock, is Command.Pause -> Feature.LOCK
        // 사이트 필터 명령 자체는 그대로 된다 (필터가 자녀에게 꺼질 수 있다는 점은 기능 표의 사이트 필터 줄에)
        is Command.OpenInternet, Command.CloseInternet, is Command.AllowDomain, is Command.DenyDomain,
        Command.Sites, is Command.AppSites, Command.Blocked -> Feature.REMOTE
        is Command.RuleAdd -> ruleFeature(command.rule)
        is Command.ExemptAdd, is Command.ExemptDel, Command.Exempts, Command.AppList -> Feature.EXEMPT_APPS
        is Command.Accounts -> Feature.ACCOUNTS
        Command.Update -> Feature.UPDATE
        Command.Release -> Feature.RELEASE
        is Command.Ring, Command.RingStop, Command.Status, is Command.Bonus, Command.Rules, is Command.RuleDel,
        is Command.Report, Command.MasterOff, is Command.MasterNew, is Command.Suspend, Command.Resume,
        Command.Recover, Command.RecoverCancel, is Command.ParentAdd, is Command.ParentDel, Command.Parents,
        is Command.LinkOk -> Feature.REMOTE
    }

    /** 규칙 한 줄의 기능: APPS·LIMIT 은 앱 제한, DEVICE 는 잠그기, INTERNET 은 (필터로 하는) 원격 제어와 같다. */
    fun ruleFeature(rule: String): Feature = when (rule.trim().substringBefore(' ').uppercase()) {
        "APPS", "LIMIT" -> Feature.APP_LIMITS
        "DEVICE" -> Feature.LOCK
        else -> Feature.REMOTE
    }

    fun support(mode: ProtectionMode, command: Command): Support = feature(command).support(mode)

    /** 이 모드에서 할 수 없는 명령이면 답장 글, 할 수 있으면 null. */
    fun refusal(mode: ProtectionMode, command: Command): String? {
        val f = feature(command)
        val s = f.support(mode)
        if (s.level != Level.NONE) return null
        return "${mode.label}에서는 할 수 없습니다: ${s.how}" + (f.familyLink?.let { ". $it" } ?: "")
    }

    /** 명령 설명의 예시 하나로 본 가벼운 모드 지원 (파싱되지 않는 관리 모드 명령 HELP·END 는 그대로 됨). */
    fun lightSupport(example: String): Support =
        Command.parse(example.trim().split(Regex("\\s+")))?.let { support(ProtectionMode.LIGHT, it) } ?: Support(Level.FULL, "그대로")

    /** docs/MODES.md (README "두 가지 모드"의 자세한 표). */
    fun markdown(): String = buildString {
        appendLine("# KidGuard 두 가지 모드")
        appendLine()
        appendLine("> 이 파일은 `core/src/main/kotlin/kidguard/core/Modes.kt`에서 만듭니다 (`./gradlew :core:test`). 직접 고치지 마세요.")
        appendLine()
        appendLine("| 기능 | 강한 모드 (관리 권한) | 가벼운 모드 (Family Link와 함께) | Family Link와 나눠 쓰기 |")
        appendLine("|---|---|---|---|")
        Feature.entries.forEach { f ->
            appendLine("| ${f.title} | ${f.strong.level.mark} ${f.strong.how} | ${f.light.level.mark} ${f.light.how} | ${f.familyLink ?: "-"} |")
        }
        appendLine()
        appendLine("## 가벼운 모드에 필요한 권한")
        appendLine()
        appendLine("| 권한 | 꼭 필요 | 켜지 않으면 못 쓰는 기능 |")
        appendLine("|---|---|---|")
        LightPermissions.Key.entries.forEach { k ->
            appendLine("| ${k.label} | ${if (k.required) "예" else "선택"} | ${k.breaks} |")
        }
        appendLine()
        appendLine("## 가벼운 모드에서 할 수 없는 명령")
        appendLine()
        CommandGuide.entries.filter { e -> e.examples.any { lightSupport(it).level == Level.NONE } }.forEach { e ->
            appendLine("- `${e.format}`: ${lightSupport(e.examples.first()).how}")
        }
    }
}

/**
 * 가벼운 모드의 권한 점검. 자녀 폰 권한 받기 화면, 상태 문자("빠짐=…"), 우회 감지 알림이 함께 쓴다.
 */
object LightPermissions {
    /**
     * @param word 상태 문자·알림에 쓰는 짧은 이름 (띄어쓰기·쉼표 없음)
     * @param critical 꺼지면 문자로도 바로 알릴 것 (아니면 인터넷만, 안 되면 문자)
     */
    enum class Key(val label: String, val word: String, val required: Boolean, val breaks: String, val critical: Boolean) {
        SMS("문자 받기·보내기", "문자", true, "문자로 보내는 보호자 명령과 답장, 인터넷이 없을 때의 알림·매일 보고", true),
        VPN("VPN 연결 (사이트 필터)", "VPN", true, "사이트 필터: 꺼져 있으면 모든 사이트가 열립니다", true),
        DEVICE_ADMIN("기기 관리자", "기기관리자", true, "지금 잠그기·잠금 시간의 화면 끄기, KidGuard 바로 삭제 막기", true),
        OVERLAY("다른 앱 위에 표시", "위에표시", true, "잠금 시간·지금 잠그기에 덮개 화면 띄우기", false),
        USAGE("사용 정보 접근", "사용정보", true, "앱 하루 사용 시간(LIMIT) 규칙", false),
        ACCESSIBILITY("접근성 서비스 (선택)", "접근성", false, "앱 사용 금지 시간·하루 사용 시간, 잠금 중 다른 앱으로 나가기 막기", true),
        NOTIFICATIONS("알림", "알림", false, "자녀 폰의 '필터 꺼짐' 안내 알림", false),
        BATTERY("배터리 최적화 제외", "배터리", false, "잠든 동안 명령·잠금 해제 알람이 늦어질 수 있음", false),
    }

    /** 빠진 권한 (꼭 필요한 것부터). */
    fun missing(granted: Set<Key>): List<Key> = Key.entries.filter { it !in granted }.sortedBy { if (it.required) 0 else 1 }

    /** 상태 문자 조각: "빠짐=VPN,접근성" / "빠짐=없음". */
    fun statusPart(granted: Set<Key>): String = "빠짐=" + missing(granted).joinToString(",") { it.word }.ifEmpty { "없음" }

    /** "빠짐=…" 조각을 읽는다. 없으면 null. */
    fun parseMissing(text: String): List<Key>? {
        val m = Regex("빠짐=([^\\s|]*)").find(text) ?: return null
        val words = m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "없음" }
        return words.mapNotNull { w -> Key.entries.firstOrNull { it.word == w } }
    }

    /** 보호자에게 알릴 변화: 전에 있었는데 지금 없는 것. */
    fun lost(previous: Set<Key>, now: Set<Key>): List<Key> = Key.entries.filter { it in previous && it !in now }

    /** 우회 감지 알림 본문 ("[KidGuard] ALERT: " 뒤). 보호자 앱이 "빠짐=" 으로 지금 빠진 것을 읽는다. */
    fun alertBody(lost: List<Key>, granted: Set<Key>, what: String? = null): String = buildString {
        append(statusPart(granted))
        append(" | ")
        append(what ?: (lost.joinToString(", ") { "${it.label} 꺼짐" } + " → 못 쓰는 기능: " + lost.joinToString("; ") { it.breaks }))
    }
}
