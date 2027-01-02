package kidguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModesTest {
    private fun cmd(text: String) = Command.parse(text.split(' '))!!

    @Test fun `strong mode does everything`() {
        // 강한 모드의 동작은 바뀌지 않는다: 어떤 명령도 거절하지 않는다
        CommandGuide.entries.flatMap { it.examples }.mapNotNull { Command.parse(it.split(' ')) }.forEach { c ->
            assertNull(ModeTable.refusal(ProtectionMode.STRONG, c), c.verb)
            assertEquals(Level.FULL, ModeTable.support(ProtectionMode.STRONG, c).level, c.verb)
        }
    }

    @Test fun `light mode refuses only what needs the management permission`() {
        val refused = CommandGuide.entries.flatMap { it.examples }.mapNotNull { Command.parse(it.split(' ')) }
            .filter { ModeTable.refusal(ProtectionMode.LIGHT, it) != null }.map { it.verb }.toSet()
        assertEquals(setOf("ACCOUNTS"), refused)
        val r = ModeTable.refusal(ProtectionMode.LIGHT, cmd("ACCOUNTS 10"))!!
        assertTrue(r.startsWith("가벼운 모드에서는 할 수 없습니다") && r.contains("Family Link"), r)
        // 원격 제어·보고·비상 코드·필터 제외·완전 해제는 그대로
        listOf("OPEN 30", "CLOSE", "BONUS 30", "STATUS", "REPORT 21:00", "RING", "EXEMPT ADD com.kbstar.kbbank", "RELEASE", "SUSPEND 60", "MASTER NEW APP")
            .forEach { assertNull(ModeTable.refusal(ProtectionMode.LIGHT, cmd(it)), it) }
    }

    @Test fun `rules map to the feature they need`() {
        assertEquals(Feature.APP_LIMITS, ModeTable.feature(cmd("RULE ADD LIMIT com.google.android.youtube 60")))
        assertEquals(Feature.APP_LIMITS, ModeTable.feature(cmd("RULE ADD APPS com.kakao.talk 월-금 08:00-16:00")))
        assertEquals(Feature.LOCK, ModeTable.feature(cmd("RULE ADD DEVICE 월-금 22:00-07:00")))
        assertEquals(Feature.REMOTE, ModeTable.feature(cmd("RULE ADD INTERNET 매일 00:00-06:00")))
        assertEquals(Level.FULL, ModeTable.support(ProtectionMode.LIGHT, cmd("OPEN 30")).level)
        assertEquals(Feature.LOCK, ModeTable.feature(cmd("PAUSE 60")))
        // 명령 설명: RULE ADD 는 예시 중 가장 약한 쪽 (LIMIT 은 접근성이 있어야 함)
        val ruleAdd = CommandGuide.entries.first { it.format.startsWith("RULE ADD") }
        assertEquals(Level.PARTIAL, CommandGuide.lightSupport(ruleAdd).level)
        assertEquals(Level.NONE, CommandGuide.lightSupport(CommandGuide.entries.first { it.format.startsWith("ACCOUNTS") }).level)
        assertEquals(Level.FULL, CommandGuide.lightSupport(CommandGuide.entries.first { it.format == "HELP" }).level)
    }

    @Test fun `every feature explains both modes`() {
        Feature.entries.forEach { f ->
            assertTrue(f.strong.how.isNotBlank() && f.light.how.isNotBlank(), f.name)
            if (f.light.level != Level.FULL) assertTrue(f.familyLink != null || f == Feature.UPDATE, "${f.name}: Family Link 안내")
        }
        assertEquals(Level.NONE, Feature.SETTINGS_BYPASS.light.level)
    }

    @Test fun `status carries mode and missing permissions`() {
        val granted = setOf(LightPermissions.Key.SMS, LightPermissions.Key.DEVICE_ADMIN, LightPermissions.Key.OVERLAY, LightPermissions.Key.USAGE,
            LightPermissions.Key.NOTIFICATIONS, LightPermissions.Key.BATTERY)
        val part = LightPermissions.statusPart(granted)
        assertEquals("빠짐=VPN,접근성", part)
        val s = KidStatus.parse("[KidGuard] 폰시각 10:00 | DO=아니오 | VPN=꺼짐 | 버전 0.9 | 모드=가벼운 | $part | 마스터키 8개 | 지금: 제한 없음")!!
        assertTrue(s.isLight)
        assertEquals(listOf(LightPermissions.Key.VPN, LightPermissions.Key.ACCESSIBILITY), s.missing)
        assertEquals("제한 없음", s.now)
        assertTrue(ReplyParser.describeReply("[KidGuard] 폰시각 10:00 | 모드=가벼운 | $part").contains("빠진 권한: VPN 연결"))
        // 예전 버전·강한 모드: 모드 없음
        val old = KidStatus.parse("[KidGuard] 폰시각 10:00 | DO=예 | VPN=켜짐")!!
        assertNull(old.mode); assertNull(old.missing); assertTrue(!old.isLight)
        assertEquals(emptyList(), LightPermissions.parseMissing("빠짐=없음"))
        assertEquals("빠짐=없음", LightPermissions.statusPart(LightPermissions.Key.entries.toSet()))
    }

    @Test fun `alerts name what was lost`() {
        val all = LightPermissions.Key.entries.toSet()
        val now = all - LightPermissions.Key.VPN - LightPermissions.Key.ACCESSIBILITY
        val lost = LightPermissions.lost(all, now)
        assertEquals(listOf(LightPermissions.Key.VPN, LightPermissions.Key.ACCESSIBILITY), lost)
        assertEquals(emptyList(), LightPermissions.lost(now, now)) // 같은 상태는 다시 알리지 않는다
        val body = LightPermissions.alertBody(lost, now)
        assertTrue(body.startsWith("빠짐=VPN,접근성 | VPN 연결 (사이트 필터) 꺼짐"), body)
        val reply = ReplyParser.parse("[KidGuard] ALERT: $body")
        assertEquals("ALERT", reply.verb)
        assertEquals(lost, LightPermissions.parseMissing(reply.body))
        assertTrue(ReplyParser.describeReply("[KidGuard] ALERT: $body").startsWith("⚠️ 우회 감지: VPN 연결"))
        assertEquals("우회 감지", ReplyParser.NAMES["ALERT"])
    }

    @Test fun `mode words round trip`() {
        ProtectionMode.entries.forEach { assertEquals(it, ProtectionMode.fromWord(it.word)) }
        assertNull(ProtectionMode.fromWord(null)); assertNull(ProtectionMode.fromWord("?"))
    }

    /** docs/MODES.md 를 표에서 다시 만든다 (COMMANDS.md 처럼 테스트 때 갱신). */
    @Test fun `write modes doc`() {
        val md = ModeTable.markdown()
        assertTrue(md.contains("| 사이트 필터 (폰 전체) |") && md.contains("`ACCOUNTS 분`"))
        assertNotNull(Regex("기기 관리자 \\| 예").find(md))
        val f = java.io.File("../docs/MODES.md")
        if (f.parentFile.exists()) f.writeText(md)
        assertTrue(CommandGuide.markdown().contains("| 가벼운 모드 |"))
    }
}
