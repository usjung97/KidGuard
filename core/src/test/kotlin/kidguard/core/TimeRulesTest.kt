package kidguard.core

import kidguard.core.UsageCalculator.Event
import kidguard.core.UsageCalculator.Kind
import java.time.DayOfWeek
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TimeRulesTest {
    // 2026-12-14 은 월요일
    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, day, h, m)
    private val MON = 14; private val FRI = 18; private val SAT = 19; private val SUN = 20

    private val YT = "com.google.android.youtube"
    private val rules = TimeRuleParser.parse(
        """
        # 평일 밤 잠금
        DEVICE   월-금 22:00-07:00
        INTERNET 매일 00:00-06:00
        APPS     $YT 월-금 08:00-16:00   # 학교 시간
        LIMIT    $YT,com.kakao.talk 60
        """.trimIndent(),
    )

    @Test fun `parses all rule kinds`() {
        assertEquals(4, rules.size)
        val device = rules[0] as TimeRule.Window
        assertEquals(DayOfWeek.entries.take(5).toSet(), device.days)
        assertEquals(22 * 60 to 7 * 60, device.startMin to device.endMin)
        assertEquals(TimeRule.Limit(setOf(YT, "com.kakao.talk"), 60, 5), rules[3])
    }

    @Test fun `day syntax variants`() {
        assertEquals(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), TimeRuleParser.parseDays("토,일"))
        assertEquals(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), TimeRuleParser.parseDays("SAT-SUN"))
        assertEquals(setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY), TimeRuleParser.parseDays("일-월")) // 주를 넘는 범위
        assertEquals(7, TimeRuleParser.parseDays("DAILY")?.size)
        assertEquals(null, TimeRuleParser.parseDays("월요일"))
    }

    @Test fun `bad lines report their line number`() {
        val e = assertFailsWith<RuleParseException> { TimeRuleParser.parse("DEVICE 매일 22:00-07:00\nDEVICE 매일 25:00-07:00") }
        assertEquals(2, e.line)
        assertFailsWith<RuleParseException> { TimeRuleParser.parse("APPS youtube 매일 08:00-09:00") }
        assertFailsWith<RuleParseException> { TimeRuleParser.parse("SLEEP 매일 22:00-07:00") }
        assertFailsWith<RuleParseException> { TimeRuleParser.parse("LIMIT $YT -5") }
    }

    @Test fun `overnight device lock uses start day`() {
        fun locked(t: LocalDateTime) = TimeLimitEngine.evaluate(rules, t).deviceLocked
        assertTrue(locked(at(MON, 22, 0)))
        assertTrue(locked(at(MON + 1, 6, 59)))  // 화요일 새벽: 월요일 밤 규칙
        assertFalse(locked(at(MON + 1, 7, 0)))
        assertFalse(locked(at(MON, 21, 59)))
        assertTrue(locked(at(SAT, 3, 0)))       // 금요일 밤 규칙이 토요일 아침까지
        assertFalse(locked(at(SAT, 23, 0)))     // 토요일 밤은 규칙 없음
        assertFalse(locked(at(MON, 3, 0)))      // 일요일 밤 규칙 없음 → 월요일 새벽 자유
    }

    @Test fun `all day window`() {
        val r = TimeRuleParser.parse("DEVICE 일 00:00-24:00")
        assertTrue(TimeLimitEngine.evaluate(r, at(SUN, 0, 0)).deviceLocked)
        assertTrue(TimeLimitEngine.evaluate(r, at(SUN, 23, 59)).deviceLocked)
        assertFalse(TimeLimitEngine.evaluate(r, at(MON, 0, 0)).deviceLocked)
    }

    @Test fun `internet and app windows`() {
        val d = TimeLimitEngine.evaluate(rules, at(FRI, 9, 0))
        assertFalse(d.deviceLocked); assertFalse(d.internetBlocked)
        assertEquals(setOf(YT), d.suspendedApps)
        assertTrue(TimeLimitEngine.evaluate(rules, at(SAT, 5, 0)).internetBlocked)
    }

    @Test fun `daily limit sums app group`() {
        val t = at(SAT, 12, 0)
        assertEquals(emptySet(), TimeLimitEngine.evaluate(rules, t, usageMinutes = mapOf(YT to 30, "com.kakao.talk" to 29)).suspendedApps)
        assertEquals(setOf(YT, "com.kakao.talk"),
            TimeLimitEngine.evaluate(rules, t, usageMinutes = mapOf(YT to 30, "com.kakao.talk" to 30)).suspendedApps)
    }

    @Test fun `unknown usage fails closed`() {
        val d = TimeLimitEngine.evaluate(rules, at(SAT, 12, 0), usageMinutes = null)
        assertEquals(setOf(YT, "com.kakao.talk"), d.suspendedApps)
    }

    @Test fun `bonus lifts everything and pause locks everything`() {
        val t = at(MON, 23, 0)
        val bonus = TimeLimitEngine.evaluate(rules, t, bonusUntil = t.plusMinutes(30), usageMinutes = mapOf(YT to 999))
        assertEquals(Decision(false, false, emptySet(), bonus.reasons), bonus)
        assertTrue(TimeLimitEngine.evaluate(rules, t, bonusUntil = t.minusMinutes(1)).deviceLocked) // 지난 보너스
        val paused = TimeLimitEngine.evaluate(emptyList(), at(SAT, 12), pauseUntil = at(SAT, 13))
        assertTrue(paused.deviceLocked && paused.internetBlocked)
    }

    @Test fun `next change finds boundaries`() {
        assertEquals(at(MON, 8, 0), TimeLimitEngine.nextChange(rules, at(MON, 7, 30)))
        assertEquals(at(MON + 1, 0, 0), TimeLimitEngine.nextChange(rules, at(MON, 22, 30))) // 인터넷 차단 시작
        assertEquals(at(MON, 12, 10), TimeLimitEngine.nextChange(emptyList(), at(MON, 12, 0), pauseUntil = at(MON, 12, 10)))
        assertEquals(null, TimeLimitEngine.nextChange(emptyList(), at(MON, 12, 0)))
    }

    @Test fun `usage calculator`() {
        val day = 0L
        val min = 60_000L
        val events = listOf(
            Event("a", Kind.PAUSED, 10 * min),          // 자정 전부터 켜져 있던 앱
            Event("b", Kind.RESUMED, 20 * min),
            Event("b", Kind.PAUSED, 25 * min),
            Event("a", Kind.RESUMED, 30 * min),
            Event("a", Kind.RESUMED, 31 * min),         // 같은 앱 안에서 화면 전환
            Event("x", Kind.SCREEN_OFF, 40 * min),
            Event("b", Kind.RESUMED, 50 * min),         // 지금까지 사용 중
        )
        val ms = UsageCalculator.foregroundMs(events, day, 60 * min)
        assertEquals(20 * min, ms["a"])
        assertEquals(15 * min, ms["b"])
    }
}
