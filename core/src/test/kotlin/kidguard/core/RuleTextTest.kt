package kidguard.core

import kidguard.core.RuleText.Kind
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RuleTextTest {
    private val weekdays = setOf(MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY)
    private val all = weekdays + SATURDAY + SUNDAY

    @Test fun `day labels`() {
        assertEquals("매일", RuleText.days(all))
        assertEquals("평일", RuleText.days(weekdays))
        assertEquals("주말", RuleText.days(setOf(SATURDAY, SUNDAY)))
        assertEquals("월·수·금", RuleText.days(setOf(MONDAY, WEDNESDAY, FRIDAY)))
        assertEquals("월~목", RuleText.days(setOf(MONDAY, TUESDAY, WEDNESDAY, THURSDAY)))
        assertEquals("일", RuleText.days(setOf(SUNDAY)))
        assertEquals("일~목", RuleText.days(setOf(SUNDAY, MONDAY, TUESDAY, WEDNESDAY, THURSDAY)))
        assertEquals("금~일", RuleText.days(setOf(FRIDAY, SATURDAY, SUNDAY)))
        assertEquals("일·월", RuleText.days(setOf(SUNDAY, MONDAY)))
    }

    @Test fun `day tokens round trip through the parser`() {
        listOf(all, weekdays, setOf(SATURDAY, SUNDAY), setOf(MONDAY, WEDNESDAY, THURSDAY, FRIDAY), setOf(SUNDAY)).forEach { d ->
            assertEquals(d, TimeRuleParser.parseDays(RuleText.daysToken(d)), RuleText.daysToken(d))
        }
        assertEquals("월,수-금", RuleText.daysToken(setOf(MONDAY, WEDNESDAY, THURSDAY, FRIDAY)))
        val sunToThu = setOf(SUNDAY, MONDAY, TUESDAY, WEDNESDAY, THURSDAY)
        assertEquals("일-목", RuleText.daysToken(sunToThu))
        assertEquals(sunToThu, TimeRuleParser.parseDays("일-목"))
        assertEquals(setOf(FRIDAY, SATURDAY, SUNDAY), TimeRuleParser.parseDays(RuleText.daysToken(setOf(FRIDAY, SATURDAY, SUNDAY))))
    }

    @Test fun `describes every rule kind`() {
        val yt = "com.google.android.youtube"
        val label = { p: String -> if (p == yt) "YouTube" else p }
        fun d(line: String) = RuleText.describeLine(line, label)
        assertEquals("평일 22:00 ~ 다음날 07:00 휴대폰 잠금", d("DEVICE 월-금 22:00-07:00"))
        assertEquals("매일 00:00 ~ 06:00 인터넷 차단", d("INTERNET 매일 00:00-06:00"))
        assertEquals("평일 08:00 ~ 16:00 YouTube 사용 금지", d("APPS $yt 월-금 08:00-16:00"))
        assertEquals("YouTube 하루 1시간 30분까지", d("LIMIT $yt 90"))
        assertEquals("YouTube 사용 금지 (하루 종일)", d("LIMIT $yt 0"))
        assertEquals("일 하루 종일 휴대폰 잠금", d("DEVICE 일 00:00-24:00"))
        assertEquals("a.b, c.d 외 1개 하루 30분까지", d("LIMIT a.b,c.d,e.f 30"))
        assertEquals("이상한 줄", d("이상한 줄"))
        assertEquals("일~목 23:00 ~ 다음날 07:00 휴대폰 잠금", d("DEVICE 일-목 23:00-07:00"))
        val rule = { line: String -> TimeRuleParser.parse(line).single() }
        assertEquals("YouTube · 평일 08:00 ~ 16:00", RuleText.detail(rule("APPS $yt 월-금 08:00-16:00"), label))
        assertEquals("YouTube · 하루 1시간", RuleText.detail(rule("LIMIT $yt 60"), label))
    }

    @Test fun `builds valid lines from form input`() {
        assertEquals("DEVICE 월-금 22:00-07:00", RuleText.build(Kind.DEVICE, weekdays, 22 * 60, 7 * 60))
        assertEquals("INTERNET 토,일 00:00-24:00", RuleText.build(Kind.INTERNET, setOf(SATURDAY, SUNDAY), 0, 0))
        assertEquals("APPS a.b,x.y 매일 08:00-16:00", RuleText.build(Kind.APPS, all, 8 * 60, 16 * 60, setOf("x.y", "a.b")))
        assertEquals("LIMIT a.b 45", RuleText.build(Kind.LIMIT, packages = setOf("a.b"), minutesPerDay = 45))
        assertFailsWith<IllegalArgumentException> { RuleText.build(Kind.DEVICE, emptySet(), 0, 60) }
        assertFailsWith<IllegalArgumentException> { RuleText.build(Kind.APPS, all, 0, 60) }
    }

    @Test fun `parses replies`() {
        val r = ReplyParser.parse("[KidGuard] RULE ADD: 추가함\n1) DEVICE 월-금 22:00-07:00\n2) LIMIT a.b 30\n지금: 제한 없음")
        assertEquals("RULE ADD", r.verb)
        assertEquals(listOf("DEVICE 월-금 22:00-07:00", "LIMIT a.b 30"), ReplyParser.rules(r.body))
        assertEquals(listOf("ebs.co.kr", "ebsi.co.kr"), ReplyParser.sites(ReplyParser.parse("[KidGuard] SITES: ebs.co.kr, ebsi.co.kr").body))
        assertEquals(emptyList(), ReplyParser.sites("없음"))
        assertEquals(listOf("KB 스타뱅킹" to "com.kbstar.kbbank", "a=b" to "x.y"), ReplyParser.apps("KB 스타뱅킹=com.kbstar.kbbank\na=b=x.y\n없음"))
        assertEquals(listOf("youtube.com" to 3), ReplyParser.blocked("youtube.com (3)\n엉뚱한 줄"))
        assertEquals(null, ReplyParser.parse("[KidGuard] 관리 모드 열림 (15분)").verb)
    }

    @Test fun `commands and replies in plain words`() {
        fun c(m: String) = ReplyParser.describeCommand(m)
        assertEquals("인터넷 열기 (30분)", c("KG 123456 OPEN 30"))
        assertEquals("잠금 풀기", c("KG PAUSE 0"))
        assertEquals("보호 잠시 끄기 (다시 켤 때까지)", c("KG SUSPEND ALL"))
        assertEquals("규칙 추가: 평일 22:00 ~ 다음날 07:00 휴대폰 잠금", c("KG RULE ADD DEVICE 월-금 22:00-07:00"))
        assertEquals("필터에서 빼기: com.kbstar.kbbank", c("KG EXEMPT ADD com.kbstar.kbbank"))
        assertEquals("관리 모드 열기", c("KG 123456"))
        assertEquals("비상 코드로 관리 모드 열기", c("KG ABCDE-FGHJK"))
        assertEquals("상태 확인", c("KG STATUS"))
        assertEquals("복구·해제 요청 취소", c("KG RECOVER CANCEL"))
        assertEquals("앱 업데이트", c("KG UPDATE"))
        assertEquals("0.6-poc", ReplyParser.updatedVersion("[KidGuard] UPDATE: 완료 0.5-poc → 0.6-poc"))
        assertEquals(null, ReplyParser.updatedVersion("[KidGuard] UPDATE: 0.5-poc → 0.6-poc 설치 중"))
        assertEquals("앱 업데이트: 0.3-poc → 0.4-poc 설치 중", ReplyParser.describeReply("[KidGuard] UPDATE: 0.3-poc → 0.4-poc 설치 중"))
        assertEquals("상태 확인", c("KG ●●●●●● STATUS"))
        assertEquals("비상 코드로 관리 모드 열기", c("KG ●●●●●-●●●●●"))
        assertEquals("연결 복구 요청: 접수", ReplyParser.describeReply("[KidGuard] RECOVER: 접수"))
        assertEquals("인터넷 열기: OK 30분", ReplyParser.describeReply("[KidGuard] OPEN: OK 30분"))
        assertEquals("상태: 제한 없음 · 필터 켜짐 · 비상 코드 7개 · 자녀 폰 시각 16:05",
            ReplyParser.describeReply("[KidGuard] STATUS: [KidGuard] 폰시각 16:05 | DO=예 | VPN=켜짐 | 마스터키 7개 | 지금: 제한 없음"))
        assertEquals("관리 모드 열림 (15분)", ReplyParser.describeReply("[KidGuard] 관리 모드 열림 (15분)"))
    }
}
