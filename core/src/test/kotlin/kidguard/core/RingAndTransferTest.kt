package kidguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RingAndTransferTest {
    private fun p(s: String) = Command.parse(s.split(" "))

    @Test fun `ring options`() {
        assertEquals(Command.Ring(30, RingMode.SOUND), p("RING"))
        assertEquals(Command.Ring(60, RingMode.SOUND), p("RING 60"))
        assertEquals(Command.Ring(10, RingMode.VIBRATE), p("ring 10 vibrate"))
        assertEquals(Command.Ring(30, RingMode.BOTH), p("RING BOTH"))
        assertEquals(Command.RingStop, p("RING STOP"))
        assertEquals(Command.RingStop, p("RING OFF"))
        assertNull(p("RING 2"))
        assertNull(p("RING 301"))
        assertNull(p("RING LOUD"))
        assertNull(p("RING 10 SOUND X"))
    }

    @Test fun `ring is described in korean`() {
        assertEquals("알람 울리기 (60초 · 진동)", ReplyParser.describeCommand("KG 123456 RING 60 VIBRATE"))
        assertEquals("알람 울리기 (30초 · 소리)", ReplyParser.describeCommand("RING"))
        assertEquals("알람 멈추기", ReplyParser.describeCommand("RING STOP"))
        assertEquals("RING STOP", ReplyParser.parse("[KidGuard] RING STOP: 멈췄습니다").verb)
        assertEquals("새 비상 코드 (보호자 앱으로)", ReplyParser.describeCommand("MASTER NEW APP"))
    }

    @Test fun `master new app`() {
        assertEquals(Command.MasterNew(toApp = true), p("MASTER NEW APP"))
        assertEquals(Command.MasterNew(), p("MASTER NEW"))
        assertNull(p("MASTER NEW MAIL"))
    }

    @Test fun `codes move by encrypted qr`() {
        val secret = Totp.newSecret()
        val (codes, book) = MasterCodes.generate()
        val qr = MasterTransfer.qr(secret, codes, 1_000L)
        assertTrue(MasterTransfer.isQr(qr))
        codes.forEach { assertTrue(it.replace("-", "") !in qr) }
        val opened = MasterTransfer.openQr(secret, qr)!!
        assertEquals(codes, opened)
        assertEquals(0, MasterCodes.match(opened[0], book))
        assertNull(MasterTransfer.openQr(Totp.newSecret(), qr))
        assertNull(MasterTransfer.openQr(secret, "otpauth://totp/x?secret=AAAA"))
    }

    @Test fun `codes message and share text`() {
        val (codes, _) = MasterCodes.generate()
        assertEquals(codes, MasterTransfer.parse(MasterTransfer.message(codes)))
        assertNull(MasterTransfer.parse("[KidGuard] STATUS: ok"))
        assertNull(MasterTransfer.parse(MasterTransfer.MESSAGE_PREFIX + "hello"))
        val t = MasterTransfer.shareText(codes, "2027-01-01")
        assertTrue(t.contains("8. ${codes[7]}"))
    }
}

class RecoveryWindowTest {
    @Test fun `link recovery opens now for two hours`() {
        val r = RecoveryWindow.plan(RecoveryWindow.Kind.LINK, 1_000L)
        val h = 3_600_000L
        assertEquals(RecoveryWindow.Phase.READY, RecoveryWindow.phase(r.readyAt, r.until, 1_000L))
        assertEquals(RecoveryWindow.Phase.READY, RecoveryWindow.phase(r.readyAt, r.until, 1_000L + 2 * h - 1))
        assertEquals(RecoveryWindow.Phase.NONE, RecoveryWindow.phase(r.readyAt, r.until, 1_000L + 2 * h))
        assertEquals(RecoveryWindow.Phase.NONE, RecoveryWindow.phase(0, 0, 5))
    }

    @Test fun `old saved requests are link recovery`() {
        assertEquals(RecoveryWindow.Kind.LINK, RecoveryWindow.Kind.of(null))
        assertEquals(RecoveryWindow.Kind.RELEASE, RecoveryWindow.Kind.of("RELEASE"))
    }

    @Test fun `emergency codes can release but not renew codes by sms`() {
        assertTrue("RELEASE" !in SmsGate.MASTER_FORBIDDEN && "SUSPEND" !in SmsGate.MASTER_FORBIDDEN)
        assertTrue("MASTER NEW" in SmsGate.MASTER_FORBIDDEN && "MASTER OFF" in SmsGate.MASTER_FORBIDDEN)
    }
}

class ProtectionReplyTest {
    @Test fun `suspend and resume replies give the protection state`() {
        val now = 1_000_000L
        assertEquals(now + 30 * 60_000L, ReplyParser.protectionUntil("[KidGuard] SUSPEND: ✓ 보호 기능을 30분 동안 껐습니다", now))
        assertEquals(ReplyParser.SUSPENDED_FOREVER, ReplyParser.protectionUntil("[KidGuard] SUSPEND: ✓ 보호 기능을 다시 켤 때까지 껐습니다", now))
        assertEquals(0L, ReplyParser.protectionUntil("[KidGuard] RESUME: 보호 기능을 다시 켰습니다", now))
        assertEquals(0L, ReplyParser.protectionUntil("[KidGuard] RESUME: 다시 켰지만 1개 항목 실패: ✗ VPN", now))
        assertNull(ReplyParser.protectionUntil("[KidGuard] SUSPEND: ✗ Device Owner가 아님", now))
        assertNull(ReplyParser.protectionUntil("[KidGuard] OPEN: OK 30분", now))
    }
}

class PhoneFormatTest {
    @Test fun `numbers are shown with hyphens`() {
        assertEquals("010-1234-5678", PhoneNumbers.format("01012345678"))
        assertEquals("010-1234-5678", PhoneNumbers.format("+82 10-1234-5678"))
        assertEquals("011-123-4567", PhoneNumbers.format("0111234567"))
        assertEquals("02-123-4567", PhoneNumbers.format("021234567"))
        assertEquals("02-1234-5678", PhoneNumbers.format("0212345678"))
        assertEquals("1588", PhoneNumbers.format("1588"))
    }
}

class KidDirectoryTest {
    private val a = KidDirectory.Kid("1", "010-1111-2222", Totp.newSecret())
    private val b = KidDirectory.Kid("2", "01033334444", Totp.newSecret())

    @Test fun `replies go to the kid with that number or channel`() {
        assertEquals("2", KidDirectory.bySender(listOf(a, b), "+82 10-3333-4444")?.id)
        assertNull(KidDirectory.bySender(listOf(a, b), "010-9999-0000"))
        assertEquals("1", KidDirectory.byChannel(listOf(a, b), RemoteCrypto.channelId(a.secret!!))?.id)
        assertEquals("2", KidDirectory.bySecret(listOf(a, b), b.secret!!.copyOf())?.id)
        assertEquals("3", KidDirectory.nextId(listOf("1", "2")))
        assertEquals("1", KidDirectory.nextId(emptyList()))
    }

    @Test fun `child name comes from the qr account`() {
        val s = Totp.newSecret()
        assertEquals("첫째", KidDirectory.nameFromOtpUri(Totp.uri(s, "첫째")))
        assertEquals("Min Jun", KidDirectory.nameFromOtpUri(Totp.uri(s, "Min Jun")))
        assertNull(KidDirectory.nameFromOtpUri(Totp.uri(s, "자녀 폰")))
        assertNull(KidDirectory.nameFromOtpUri("https://x"))
    }
}

class NumberChangeTest {
    @Test fun `sms tag proves the child phone sent it`() {
        val k = Totp.newSecret()
        val text = SmsTag.append(k, "[KidGuard] STATUS: OK")
        assertEquals("[KidGuard] STATUS: OK", SmsTag.verify(k, text))
        assertNull(SmsTag.verify(Totp.newSecret(), text))
        assertNull(SmsTag.verify(k, "[KidGuard] STATUS: OK"))
        assertNull(SmsTag.verify(k, text.replace("OK", "NO")))
        assertEquals("[KidGuard] STATUS: OK", SmsTag.strip(text))
        assertEquals(8, text.length - "[KidGuard] STATUS: OK".length)
    }

    @Test fun `parent number commands`() {
        fun p(s: String) = Command.parse(s.split(" "))
        assertEquals(Command.ParentAdd("010-1111-2222"), p("PARENT ADD 010-1111-2222"))
        assertEquals(Command.ParentDel("01011112222"), p("parent del 01011112222"))
        assertEquals(Command.Parents, p("PARENTS"))
        assertNull(p("PARENT ADD 12"))
        assertNull(p("PARENT ADD"))
        assertEquals("PARENT ADD", ReplyParser.parse("[KidGuard] PARENT ADD: 보호자 번호: 010").verb)
    }

    @Test fun `status carries the child's number`() {
        assertEquals("010-5555-6666", KidStatus.parse("[KidGuard] 폰시각 10:00 | DO=예 | 번호 010-5555-6666")?.phone)
    }
}

class SiteRulesTest {
    private val kakao = "com.kakao.talk"
    private val yt = "com.google.android.youtube"
    private val rules = SiteRules(
        DomainAllowlist(listOf("ebs.co.kr")),
        mapOf(kakao to DomainAllowlist(listOf("kakao.com", "kakaocdn.net")), yt to DomainAllowlist(listOf("youtube.com", "googlevideo.com"))),
    )

    @Test fun `common list works as before for every app`() {
        val one = SiteRules(DomainAllowlist(listOf("ebs.co.kr")))
        for (pk in listOf(null, emptySet(), setOf("x.y"))) {
            assertTrue(one.isAllowed("www.ebs.co.kr", pk))
            assertTrue(!one.isAllowed("youtube.com", pk))
        }
    }

    @Test fun `per app lists only open for that app`() {
        assertEquals(SiteRules.Via.APP, rules.decide("talk.kakao.com", setOf(kakao)))
        assertEquals(SiteRules.Via.NONE, rules.decide("www.youtube.com", setOf(kakao)))   // 카카오톡 링크로는 유튜브가 안 열림
        assertEquals(SiteRules.Via.APP, rules.decide("www.youtube.com", setOf(yt)))
        assertEquals(SiteRules.Via.COMMON, rules.decide("ebs.co.kr", setOf(kakao)))
        assertEquals(SiteRules.Via.NONE, rules.decide("kakao.com", setOf("com.android.chrome")))
        // shared UID: 하나라도 허용하면 통과
        assertEquals(SiteRules.Via.APP, rules.decide("youtube.com", setOf(kakao, yt)))
    }

    @Test fun `unknown app falls back to any list`() {
        assertEquals(SiteRules.Via.UNKNOWN_APP, rules.decide("youtube.com", null))
        assertEquals(SiteRules.Via.COMMON, rules.decide("ebs.co.kr", null))
        assertEquals(SiteRules.Via.NONE, rules.decide("naver.com", null))
    }

    @Test fun `own list only skips the common list`() {
        val r = rules.withOwnOnly(kakao, true)
        assertEquals(SiteRules.Via.NONE, r.decide("ebs.co.kr", setOf(kakao)))
        assertEquals(SiteRules.Via.APP, r.decide("kakao.com", setOf(kakao)))
        assertEquals(SiteRules.Via.COMMON, r.decide("ebs.co.kr", setOf(yt)))
    }

    @Test fun `apps text round trips`() {
        val r = rules.withOwnOnly(kakao, true)
        val back = SiteRules.parseApps(DomainAllowlist(), r.appsText())
        assertEquals(r.perApp.mapValues { it.value.all }, back.perApp.mapValues { it.value.all })
        assertEquals(setOf(kakao), back.ownOnly)
        assertTrue(r.withApp(kakao, DomainAllowlist()).perApp[kakao] == null)
    }

    @Test fun `site commands with an app`() {
        fun p(s: String) = Command.parse(s.split(" "))
        assertEquals(Command.AllowDomain("kakao.com", kakao), p("ALLOW kakao.com com.kakao.talk"))
        assertEquals(Command.AllowDomain("kakao.com"), p("ALLOW kakao.com"))
        assertEquals(Command.DenyDomain("kakao.com", kakao), p("DENY kakao.com com.kakao.talk"))
        assertNull(p("ALLOW kakao.com notapackage"))
        assertEquals(Command.Sites, p("SITES"))
        assertEquals(Command.AppSites(null), p("SITES APPS"))
        assertEquals(Command.AppSites(kakao), p("SITES com.kakao.talk"))
        assertEquals(Command.AppSites(kakao, true), p("SITES com.kakao.talk ONLY"))
        assertEquals("APP SITES", ReplyParser.parse("[KidGuard] APP SITES: com.kakao.talk=kakao.com").verb)
    }

    @Test fun `blocked lines carry the app`() {
        val b = ReplyParser.blockedByApp("kakaocdn.net @com.kakao.talk (12)\nyoutube.com (3)")
        assertEquals(ReplyParser.Blocked("kakaocdn.net", kakao, 12), b[0])
        assertEquals(ReplyParser.Blocked("youtube.com", null, 3), b[1])
        assertEquals(listOf("kakaocdn.net" to 12, "youtube.com" to 3), ReplyParser.blocked("kakaocdn.net @com.kakao.talk (12)\nyoutube.com (3)"))
    }
}

class ReleaseNoticeTest {
    @Test fun `release notice round trips`() {
        val text = "[KidGuard] RELEASE: " + ReleaseNotice.body("자녀 폰 보호자 설정에서", "1월 2일 18:30")
        assertEquals(ReleaseNotice.Released("자녀 폰 보호자 설정에서", "1월 2일 18:30"), ReleaseNotice.parse(text))
        assertEquals(ReleaseNotice.Released("010-1234-5678 문자", "1월 2일 18:30"),
            ReleaseNotice.parse(SmsTag.strip(SmsTag.append(Totp.newSecret(), "[KidGuard] RELEASE: " + ReleaseNotice.body("010-1234-5678 문자", "1월 2일 18:30")))))
        assertNull(ReleaseNotice.parse("[KidGuard] RELEASE: ✗ 아직 Device Owner"))
        assertEquals("RELEASE", ReplyParser.parse(text).verb)
    }
}

class OwnerVerdictTest {
    @Test fun `verdict is red only for sure blockers, yellow until google and samsung are checked`() {
        val blocked = OwnerVerdict.of(listOf("com.google: a@gmail.com"), emptyList(), 1, true, true)
        assertEquals(OwnerVerdict.Level.BLOCKED, blocked.level)
        assertTrue(OwnerVerdict.headline(blocked).contains("a@gmail.com"))
        assertEquals(OwnerVerdict.Level.BLOCKED, OwnerVerdict.of(emptyList(), emptyList(), 2, true, true).level)
        assertEquals(OwnerVerdict.Level.BLOCKED, OwnerVerdict.of(emptyList(), listOf("카카오톡"), 1, true, true).level)
        val check = OwnerVerdict.of(emptyList(), emptyList(), 1, false, true)
        assertEquals(OwnerVerdict.Level.CHECK, check.level)
        assertEquals(listOf("Google 계정"), check.toCheck)
        assertEquals(OwnerVerdict.Level.OK, OwnerVerdict.of(emptyList(), emptyList(), 1, true, true).level)
    }
}

class CommandGuideTest {
    /** 파서(Command.parse)가 아는 첫 낱말 전부. 새 명령을 만들면 여기와 설명서에 함께 넣는다. */
    private val parserVerbs = listOf("LOCK", "CLOSE", "SITES", "RING", "STATUS", "UPDATE", "RELEASE", "RULES", "OPEN", "BONUS", "PAUSE",
        "ALLOW", "DENY", "REPORT", "RESUME", "RECOVER", "SUSPEND", "EXEMPTS", "APPLIST", "BLOCKED", "ACCOUNTS", "EXEMPT", "MASTER", "RULE",
        "PARENTS", "PARENT")

    @Test fun `every command is explained`() {
        val formats = CommandGuide.entries.map { it.format.split(' ').first() }.toSet()
        parserVerbs.forEach { v -> assertTrue(v in formats, "$v 설명 없음") }
        CommandGuide.GATE_COMMANDS.forEach { assertTrue(it in formats) }
    }

    @Test fun `every example parses`() {
        CommandGuide.entries.flatMap { it.examples }.filter { it !in CommandGuide.GATE_COMMANDS }.forEach { ex ->
            kotlin.test.assertNotNull(Command.parse(ex.split(' ')), "예시가 해석되지 않음: $ex")
        }
    }

    @Test fun `dangerous commands ask first`() {
        assertTrue(CommandGuide.isDangerous("release") && CommandGuide.isDangerous("SUSPEND  ALL") && CommandGuide.isDangerous("MASTER OFF"))
        assertTrue(!CommandGuide.isDangerous("SUSPEND 30") && !CommandGuide.isDangerous("OPEN 30"))
        assertTrue(SmsGate.HELP.contains("[인터넷]"))
    }

    /** docs/COMMANDS.md 를 설명서에서 다시 만든다 (화면 그림처럼 테스트 때 갱신). */
    @Test fun `write commands doc`() {
        val f = java.io.File("../docs/COMMANDS.md")
        if (f.parentFile.exists()) f.writeText(CommandGuide.markdown())
        assertTrue(CommandGuide.markdown().contains("## 위험"))
    }
}

class OtpLinkTest {
    @Test fun `qr carries name and number`() {
        val s = Totp.newSecret()
        val uri = OtpLink.build(s, "첫째", "010-1234-5678")
        val p = OtpLink.parse(uri)!!
        assertTrue(p.secret.contentEquals(s))
        assertEquals("첫째", p.name)
        assertEquals("01012345678", p.number)
        assertTrue("kgnum" !in OtpLink.forAuthenticator(uri))
        assertTrue(OtpLink.forAuthenticator(uri).startsWith(Totp.uri(s, "첫째")))
        // 번호를 못 읽은 폰, 예전 QR
        assertNull(OtpLink.parse(OtpLink.build(s, "", null))!!.number)
        assertNull(OtpLink.parse(Totp.uri(s, "자녀 폰"))!!.name)
        assertNull(OtpLink.parse("https://x"))
    }
}

class SetupChecksTest {
    @kotlin.test.Test fun guardianNumbers() {
        kotlin.test.assertTrue(SetupChecks.guardianNumbers(listOf("010-1234-5678"), "010-9999-0000").let { it.ok && it.warnings.isEmpty() })
        kotlin.test.assertFalse(SetupChecks.guardianNumbers(listOf("+82 10-9999-0000"), "01099990000").ok) // 자기 번호
        kotlin.test.assertFalse(SetupChecks.guardianNumbers(listOf("010-1234-5678", "01012345678"), null).ok) // 중복
        kotlin.test.assertFalse(SetupChecks.guardianNumbers(listOf("1234"), null).ok)
        kotlin.test.assertFalse(SetupChecks.guardianNumbers(emptyList(), null).ok)
        SetupChecks.guardianNumbers(listOf("02-1234-5678"), null).let { kotlin.test.assertTrue(it.ok); kotlin.test.assertEquals(1, it.warnings.size) } // 집 전화
    }

    @kotlin.test.Test fun childNumber() {
        kotlin.test.assertFalse(SetupChecks.childNumber("010-1111-2222", listOf("01011112222")).ok)
        kotlin.test.assertTrue(SetupChecks.childNumber("010-3333-4444", listOf("01011112222")).ok)
        kotlin.test.assertFalse(SetupChecks.childNumber("010-33", emptyList()).ok)
    }

    @kotlin.test.Test fun apkCheck() {
        kotlin.test.assertTrue(SetupChecks.apkCheck(200, "application/vnd.android.package-archive", 9_000_000).first)
        kotlin.test.assertFalse(SetupChecks.apkCheck(404, null, null).first)
        kotlin.test.assertFalse(SetupChecks.apkCheck(200, "text/html; charset=utf-8", 3000).first)
        kotlin.test.assertFalse(SetupChecks.apkCheck(null, null, null).first)
        kotlin.test.assertEquals(3L, SetupChecks.clockSkewMinutes(1_000_000, 1_000_000 + 3 * 60_000 + 5))
    }

    @kotlin.test.Test fun otpLinkGuardians() {
        val s = Totp.newSecret()
        val uri = OtpLink.build(s, "첫째", "010-2222-3333", listOf("010-1111-2222"))
        val p = OtpLink.parse(uri)!!
        kotlin.test.assertEquals(listOf("01011112222"), p.guardians)
        kotlin.test.assertFalse(OtpLink.forAuthenticator(uri).contains("kg"))
    }
}

class LinkOkTest {
    @kotlin.test.Test fun parses() {
        kotlin.test.assertEquals(Command.LinkOk(true), Command.parse(listOf("LINK", "OK", "NET")))
        kotlin.test.assertEquals(Command.LinkOk(false), Command.parse(listOf("link", "ok", "sms")))
        kotlin.test.assertNull(Command.parse(listOf("LINK", "OK")))
        kotlin.test.assertNull(Command.parse(listOf("LINK")))
    }
}
