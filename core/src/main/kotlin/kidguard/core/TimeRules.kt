package kidguard.core

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * 시간제한 규칙. 부모가 설정 화면에서 아래 같은 텍스트로 입력한다 (# 뒤는 주석).
 *
 *   DEVICE   월-금 22:00-07:00            # 기기 전체 잠금 (전화만 가능)
 *   INTERNET 매일 00:00-06:00             # 인터넷 전부 차단 (허용 도메인 포함)
 *   APPS     com.google.android.youtube 월-금 08:00-16:00   # 이 시간에 앱 정지
 *   LIMIT    com.google.android.youtube,com.kakao.talk 60     # 여러 앱 합쳐 하루 60분
 *
 * 요일: 월 화 수 목 금 토 일 / MON..SUN / 매일 / DAILY, 범위(월-금)와 목록(토,일) 가능.
 * 시간: HH:MM-HH:MM. 끝이 시작보다 이르면 다음 날로 넘어간다 (요일은 시작하는 날 기준).
 */
sealed class TimeRule {
    abstract val line: Int

    data class Window(
        val target: Target,
        val days: Set<DayOfWeek>,
        val startMin: Int,
        val endMin: Int,
        override val line: Int,
    ) : TimeRule() {
        fun isActive(now: LocalDateTime): Boolean {
            val t = now.hour * 60 + now.minute
            val today = now.dayOfWeek
            val yesterday = today.minus(1)
            return if (startMin < endMin) {
                today in days && t >= startMin && t < endMin
            } else { // 자정을 넘는 구간 (또는 start == end: 24시간)
                (today in days && t >= startMin) || (yesterday in days && t < endMin)
            }
        }
    }

    data class Limit(val packages: Set<String>, val minutesPerDay: Int, override val line: Int) : TimeRule()

    sealed class Target {
        data object Device : Target()
        data object Internet : Target()
        data class Apps(val packages: Set<String>) : Target()
    }
}

object Packages {
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    fun isValid(name: String) = PACKAGE.matches(name)
}

class RuleParseException(val line: Int, message: String) : Exception("${line}번째 줄: $message")

object TimeRuleParser {
    private val DAY_NAMES: Map<String, DayOfWeek> = buildMap {
        "월화수목금토일".forEachIndexed { i, c -> put(c.toString(), DayOfWeek.of(i + 1)) }
        DayOfWeek.entries.forEach { put(it.name.take(3), it) }
    }
    private val TIME_RANGE = Regex("^(\\d{1,2}):(\\d{2})-(\\d{1,2}):(\\d{2})$")

    /** 모든 줄을 읽는다. 틀린 줄이 하나라도 있으면 예외 (부모가 저장할 때 바로 알 수 있게). */
    fun parse(text: String): List<TimeRule> = text.lines().mapIndexedNotNull { idx, raw ->
        val lineNo = idx + 1
        val tokens = raw.substringBefore('#').trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return@mapIndexedNotNull null
        fun fail(msg: String): Nothing = throw RuleParseException(lineNo, msg)

        when (tokens[0].uppercase()) {
            "DEVICE", "INTERNET" -> {
                if (tokens.size != 3) fail("형식: ${tokens[0]} <요일> <HH:MM-HH:MM>")
                val target = if (tokens[0].uppercase() == "DEVICE") TimeRule.Target.Device else TimeRule.Target.Internet
                val (s, e) = parseRange(tokens[2]) ?: fail("시간 형식이 틀림: ${tokens[2]}")
                TimeRule.Window(target, parseDays(tokens[1]) ?: fail("요일 형식이 틀림: ${tokens[1]}"), s, e, lineNo)
            }
            "APPS" -> {
                if (tokens.size != 4) fail("형식: APPS <패키지,...> <요일> <HH:MM-HH:MM>")
                val pkgs = parsePackages(tokens[1]) ?: fail("패키지 이름이 틀림: ${tokens[1]}")
                val (s, e) = parseRange(tokens[3]) ?: fail("시간 형식이 틀림: ${tokens[3]}")
                TimeRule.Window(TimeRule.Target.Apps(pkgs), parseDays(tokens[2]) ?: fail("요일 형식이 틀림: ${tokens[2]}"), s, e, lineNo)
            }
            "LIMIT" -> {
                if (tokens.size != 3) fail("형식: LIMIT <패키지,...> <하루 분>")
                val pkgs = parsePackages(tokens[1]) ?: fail("패키지 이름이 틀림: ${tokens[1]}")
                val minutes = tokens[2].toIntOrNull()?.takeIf { it in 0..1440 } ?: fail("분은 0~1440: ${tokens[2]}")
                TimeRule.Limit(pkgs, minutes, lineNo)
            }
            else -> fail("알 수 없는 규칙: ${tokens[0]} (DEVICE, INTERNET, APPS, LIMIT 중 하나)")
        }
    }

    internal fun parseDays(s: String): Set<DayOfWeek>? {
        if (s == "매일" || s.uppercase() == "DAILY") return DayOfWeek.entries.toSet()
        val out = mutableSetOf<DayOfWeek>()
        for (part in s.split(',')) {
            val ends = part.split('-')
            val a = DAY_NAMES[ends[0].uppercase()] ?: return null
            when (ends.size) {
                1 -> out += a
                2 -> {
                    val b = DAY_NAMES[ends[1].uppercase()] ?: return null
                    var d = a
                    while (true) { out += d; if (d == b) break; d = d.plus(1) }
                }
                else -> return null
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    internal fun parseRange(s: String): Pair<Int, Int>? {
        val m = TIME_RANGE.matchEntire(s) ?: return null
        val (h1, m1, h2, m2) = m.destructured.toList().map { it.toInt() }
        if (h1 > 23 || m1 > 59 || m2 > 59 || h2 > 24 || (h2 == 24 && m2 != 0)) return null
        return (h1 * 60 + m1) to ((h2 * 60 + m2) % 1440)
    }

    private fun parsePackages(s: String): Set<String>? =
        s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .takeIf { list -> list.isNotEmpty() && list.all { Packages.isValid(it) } }?.toSet()
}

/** 지금 무엇을 막아야 하는지. */
data class Decision(
    val deviceLocked: Boolean,
    val internetBlocked: Boolean,
    val suspendedApps: Set<String>,
    val reasons: List<String>,
)

/**
 * 규칙과 부모의 예외 명령(BONUS: 제한 잠시 풀기, PAUSE: 즉시 잠금)을 합쳐 판단한다.
 *
 * @param usageMinutes 오늘 앱별 사용 시간(분). null 이면 사용량을 읽을 수 없는 상태이며,
 *   이때 LIMIT 대상 앱은 정지한다 (권한을 꺼서 제한을 피하지 못하게).
 */
object TimeLimitEngine {
    fun evaluate(
        rules: List<TimeRule>,
        now: LocalDateTime,
        bonusUntil: LocalDateTime? = null,
        pauseUntil: LocalDateTime? = null,
        usageMinutes: Map<String, Int>? = emptyMap(),
    ): Decision {
        if (pauseUntil != null && now < pauseUntil) {
            return Decision(true, true, emptySet(), listOf("보호자가 잠금 (${hhmm(pauseUntil)}까지)"))
        }
        if (bonusUntil != null && now < bonusUntil) {
            return Decision(false, false, emptySet(), listOf("추가 시간 (${hhmm(bonusUntil)}까지)"))
        }
        var device = false
        var internet = false
        val apps = mutableSetOf<String>()
        val reasons = mutableListOf<String>()
        for (rule in rules) when (rule) {
            is TimeRule.Window -> if (rule.isActive(now)) {
                reasons += "${rule.line}번째 규칙"
                when (val t = rule.target) {
                    TimeRule.Target.Device -> device = true
                    TimeRule.Target.Internet -> internet = true
                    is TimeRule.Target.Apps -> apps += t.packages
                }
            }
            is TimeRule.Limit -> {
                val used = usageMinutes?.let { u -> rule.packages.sumOf { u[it] ?: 0 } }
                if (used == null || used >= rule.minutesPerDay) {
                    apps += rule.packages
                    reasons += if (used == null) "${rule.line}번째 규칙: 사용량 확인 불가" else "${rule.line}번째 규칙: 오늘 ${used}분 사용"
                }
            }
        }
        return Decision(device, internet, apps, reasons)
    }

    /**
     * 사용량을 빼고 결과가 바뀌는 다음 시각 (분 단위로 최대 이틀 앞까지 찾는다). 없으면 null.
     * 알람을 이 시각에 맞춘다.
     */
    fun nextChange(
        rules: List<TimeRule>,
        now: LocalDateTime,
        bonusUntil: LocalDateTime? = null,
        pauseUntil: LocalDateTime? = null,
    ): LocalDateTime? {
        val windowsOnly = rules.filterIsInstance<TimeRule.Window>()
        fun key(t: LocalDateTime) = evaluate(windowsOnly, t, bonusUntil, pauseUntil).let {
            Triple(it.deviceLocked, it.internetBlocked, it.suspendedApps)
        }
        val start = now.truncatedTo(ChronoUnit.MINUTES)
        val current = key(now)
        for (i in 1..2 * 24 * 60) {
            val t = start.plusMinutes(i.toLong())
            if (key(t) != current) return t
        }
        return null
    }

    /** 다음 날 0시 (일일 사용량이 초기화되는 시각). */
    fun nextMidnight(now: LocalDateTime): LocalDateTime = now.toLocalDate().plusDays(1).atStartOfDay()

    fun hhmm(t: LocalDateTime) = "%02d:%02d".format(t.hour, t.minute)
}

/** 앱 사용 기록(포그라운드 시작/끝)에서 앱별 사용 시간을 계산한다. */
object UsageCalculator {
    enum class Kind { RESUMED, PAUSED, SCREEN_OFF }
    data class Event(val pkg: String, val kind: Kind, val timeMs: Long)

    /** @return 앱별 사용 시간(ms). [dayStartMs]부터 [nowMs]까지. */
    fun foregroundMs(events: List<Event>, dayStartMs: Long, nowMs: Long): Map<String, Long> {
        val total = mutableMapOf<String, Long>()
        var current: String? = null
        var since = dayStartMs
        var first = true
        fun close(at: Long) {
            current?.let { total[it] = (total[it] ?: 0) + (at - since).coerceAtLeast(0) }
            current = null
        }
        for (e in events.sortedBy { it.timeMs }) {
            val at = e.timeMs.coerceIn(dayStartMs, nowMs)
            when (e.kind) {
                Kind.RESUMED -> { close(at); current = e.pkg; since = at }
                Kind.PAUSED -> {
                    // 자정 전부터 켜져 있던 앱은 첫 기록이 PAUSED 로 온다.
                    if (current == null && first) { current = e.pkg; since = dayStartMs }
                    if (current == e.pkg) close(at)
                }
                Kind.SCREEN_OFF -> close(at)
            }
            first = false
        }
        close(nowMs)
        return total
    }
}
