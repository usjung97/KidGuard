package kidguard.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TotpTest {
    private val rfcSecret = "12345678901234567890".toByteArray()

    @Test fun `rfc 6238 sha1 test vectors`() {
        // RFC 6238 부록 B (8자리)
        val vectors = mapOf(59L to "94287082", 1111111109L to "07081804", 1111111111L to "14050471",
            1234567890L to "89005924", 2000000000L to "69279037", 20000000000L to "65353130")
        vectors.forEach { (t, code) -> assertEquals(code, Totp.code(rfcSecret, t / 30, digits = 8), "t=$t") }
        assertEquals("287082", Totp.code(rfcSecret, 59 / 30)) // 6자리는 끝 6자리
    }

    @Test fun `base32 round trip and known value`() {
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Base32.encode(rfcSecret))
        assertContentEquals(rfcSecret, Base32.decode("gezd gnbv gy3t qojq gezd gnbv gy3t qojq"))
        val random = Totp.newSecret()
        assertContentEquals(random, Base32.decode(Base32.encode(random)))
        assertNull(Base32.decode("ABC1"))
    }

    @Test fun `verify accepts window and rejects reuse`() {
        val now = 1_800_000_000_000L
        val step = Totp.step(now)
        val code = Totp.code(rfcSecret, step)
        assertEquals(step, Totp.verify(rfcSecret, code, now, -1, 10, 2))
        assertNull(Totp.verify(rfcSecret, code, now, step, 10, 2))            // 이미 쓴 코드
        val old = Totp.code(rfcSecret, step - 10)
        assertEquals(step - 10, Totp.verify(rfcSecret, old, now, -1, 10, 2))  // 5분 전 코드 (문자 지연)
        assertNull(Totp.verify(rfcSecret, Totp.code(rfcSecret, step - 11), now, -1, 10, 2))
        assertNull(Totp.verify(rfcSecret, "12345", now, -1, 10, 2))
    }

    @Test fun `otpauth uri`() {
        val uri = Totp.uri(rfcSecret, "아들 폰")
        assertTrue(uri.startsWith("otpauth://totp/KidGuard:%EC%95%84%EB%93%A4%20%ED%8F%B0?secret=GEZDGNBV"), uri)
        assertTrue(uri.contains("&digits=6&period=30"))
    }
}

class SmsGateTest {
    private val secret = Totp.newSecret()
    private val mom = "010-1234-5678"
    private val dad = "010-2222-3333"
    private val parents = listOf(mom, dad)
    private val t0 = 1_800_000_000_000L
    private fun code(at: Long = t0) = Totp.code(secret, Totp.step(at))

    private fun send(body: String, from: String = "+821012345678", at: Long = t0, state: SessionState = SessionState()) =
        SmsGate.handle(body, from, at, secret, parents, state)

    private fun reply(o: SmsOutcome) = assertIs<SmsAction.Reply>(o.action).text
    private fun run(o: SmsOutcome) = assertIs<SmsAction.Run>(o.action).command

    @Test fun `ordinary texts and strangers are ignored`() {
        assertEquals(SmsAction.Ignore, send("엄마 오늘 늦어").action)
        assertEquals(SmsAction.Ignore, send("KG ${code()}", from = "01099998888").action)
        // 모르는 번호가 틀린 코드를 보내도 실패 횟수가 늘지 않는다
        assertEquals(SessionState(), send("KG 000000", from = "01099998888").state)
    }

    @Test fun `code opens session then plain commands work`() {
        val opened = send("KG ${code()}")
        assertTrue(reply(opened).startsWith("관리 모드 열림"))
        val s = opened.state
        assertEquals(Command.OpenInternet(30), run(send("kg open 30", at = t0 + 60_000, state = s)))
        assertEquals(Command.RuleAdd("DEVICE 월-금 22:00-07:00"),
            run(send("KG RULE ADD DEVICE 월-금 22:00-07:00", state = s)))
    }

    @Test fun `code with command in one message`() {
        val o = send("KG ${code()} PAUSE 60")
        assertEquals(Command.Pause(60), run(o))
        assertEquals("+821012345678", o.state.sender)
    }

    @Test fun `commands without session need a code`() {
        assertTrue(reply(send("KG OPEN 30")).startsWith("관리 모드가 아닙니다"))
    }

    @Test fun `session belongs to the sender only`() {
        val s = send("KG ${code()}", from = mom).state
        assertTrue(reply(send("KG OPEN 30", from = dad, state = s)).startsWith("관리 모드가 아닙니다"))
    }

    @Test fun `session expires and slides with each command`() {
        val s = send("KG ${code()}").state
        val later = t0 + SmsGate.SESSION_MS - 1000
        val s2 = send("KG STATUS", at = later, state = s).state
        assertIs<SmsAction.Run>(send("KG STATUS", at = later + 10 * 60_000, state = s2).action) // 연장됨
        assertIs<SmsAction.Reply>(send("KG STATUS", at = t0 + SmsGate.SESSION_MS + 1, state = s).action)
    }

    @Test fun `end closes session`() {
        val s = send("KG ${code()}").state
        val ended = send("KG END", state = s)
        assertEquals("관리 모드를 닫았습니다", reply(ended))
        assertTrue(reply(send("KG OPEN 30", state = ended.state)).startsWith("관리 모드가 아닙니다"))
    }

    @Test fun `same code cannot be used twice`() {
        val c = code()
        val s = send("KG $c").state
        val ended = send("KG END", state = s).state
        assertTrue(reply(send("KG $c", state = ended)).startsWith("코드가 맞지 않습니다"))
    }

    @Test fun `delayed sms within five minutes is accepted`() {
        val c = code(t0)
        assertTrue(reply(send("KG $c", at = t0 + 4 * 60_000)).startsWith("관리 모드 열림"))
        assertTrue(reply(send("KG $c", at = t0 + 6 * 60_000)).startsWith("코드가 맞지 않습니다"))
    }

    @Test fun `five wrong codes lock out for thirty minutes`() {
        var s = SessionState()
        repeat(5) { s = send("KG 000000", state = s).state }
        assertTrue(s.lockoutUntilMs > t0)
        assertTrue(reply(send("KG ${code()}", state = s)).contains("뒤에 다시"))
        val after = t0 + SmsGate.LOCKOUT_MS + 1
        assertTrue(reply(send("KG ${code(after)}", at = after, state = s)).startsWith("관리 모드 열림"))
    }

    @Test fun `unknown command gets help hint`() {
        val s = send("KG ${code()}").state
        assertTrue(reply(send("KG DANCE", state = s)).startsWith("이해하지 못한 명령"))
        assertEquals(SmsGate.HELP, reply(send("KG HELP", state = s)))
    }

    @Test fun `command parsing`() {
        fun p(s: String) = Command.parse(s.split(" "))
        assertEquals(Command.Report(21 * 60 + 30), p("REPORT 21:30"))
        assertEquals(Command.Report(-1), p("report off"))
        assertNull(p("REPORT 25:00"))
        assertNull(p("REPORT 21:75"))
        assertEquals(Command.RuleDel(2), p("RULE DEL 2"))
        assertNull(p("RULE ADD SLEEP 매일 22:00-07:00"))
        assertNull(p("RULE ADD DEVICE 매일 22:00-07:00 INTERNET 매일 00:00-01:00"))
        assertEquals(Command.AllowDomain("ebs.co.kr"), p("ALLOW EBS.co.kr"))
        assertNull(p("OPEN 9999"))
        assertEquals(Command.Bonus(0), p("BONUS 0"))
        assertNull(p("LOCK now"))
        assertEquals(Command.ExemptAdd("com.kbstar.kbbank"), p("EXEMPT ADD com.kbstar.kbbank"))
        assertEquals(Command.ExemptDel("com.samsung.android.spay"), p("exempt del com.samsung.android.spay"))
        assertNull(p("EXEMPT ADD 국민은행"))
        assertNull(p("EXEMPT ADD a.b c.d"))
        assertEquals(Command.Exempts, p("EXEMPTS"))
        assertEquals(Command.AppList, p("applist"))
        assertEquals(Command.Blocked, p("BLOCKED"))
        assertEquals(Command.Accounts(10), p("ACCOUNTS 10"))
        assertEquals(Command.Accounts(0), p("ACCOUNTS 0"))
        assertNull(p("ACCOUNTS 120"))
        assertEquals(Command.Suspend(30), p("SUSPEND 30"))
        assertEquals(Command.Suspend(null), p("suspend all"))
        assertNull(p("SUSPEND"))
        assertNull(p("SUSPEND 2000"))
        assertEquals(Command.Resume, p("RESUME"))
        assertEquals(Command.Recover, p("RECOVER"))
        assertEquals(Command.RecoverCancel, p("recover cancel"))
        assertNull(p("RECOVER NOW"))
        assertEquals(Command.Update, p("update"))
        assertNull(p("UPDATE NOW"))
    }

    @Test fun `korean phone number formats are equal`() {
        assertTrue(PhoneNumbers.same("+82 10-1234-5678", "01012345678"))
        assertTrue(!PhoneNumbers.same("01012345678", "01012345679"))
        assertTrue(!PhoneNumbers.same("", ""))
    }
}

class RuleBookTest {
    private val text = "# 주석\nDEVICE 월-금 22:00-07:00\n\nINTERNET 매일 00:00-06:00  # 새벽\nLIMIT a.b 30"

    @Test fun `numbered list skips comments`() {
        assertEquals("1) DEVICE 월-금 22:00-07:00\n2) INTERNET 매일 00:00-06:00\n3) LIMIT a.b 30", RuleBook.numbered(text))
        assertEquals("규칙 없음", RuleBook.numbered("# only comment"))
    }

    @Test fun `delete and add`() {
        val d = RuleBook.delete(text, 2)!!
        assertEquals(listOf("DEVICE 월-금 22:00-07:00", "LIMIT a.b 30"), RuleBook.rules(d))
        assertTrue(d.contains("# 주석"))
        assertNull(RuleBook.delete(text, 4))
        assertEquals(4, RuleBook.rules(RuleBook.add(text, "APPS x.y 매일 08:00-09:00")).size)
        assertEquals("DEVICE 매일 22:00-07:00", RuleBook.add("", "DEVICE 매일 22:00-07:00"))
    }
}

class MasterCodesTest {
    private val generated = MasterCodes.generate()
    private val codes = generated.first
    private val book = generated.second

    @Test fun `generates eight distinct well formed codes`() {
        assertEquals(8, codes.toSet().size)
        codes.forEach { assertTrue(Regex("^[0-9]{6}$").matches(it), it); assertTrue(!MasterCodes.weak(it)) }
        assertEquals(8, book.remaining)
        assertTrue(book.hashes.none { h -> codes.any { h.contains(it) } }) // 코드 자체는 저장 안 함
    }

    @Test fun `matching is forgiving about format`() {
        val c = codes[3]
        assertEquals(3, MasterCodes.match(c, book))
        assertEquals(3, MasterCodes.match(c.substring(0, 3) + " " + c.substring(3), book))
        assertNull(MasterCodes.match("ABCDE-FGHJK", book))
        assertTrue(MasterCodes.looksLike("123456") && !MasterCodes.looksLikeLegacy("123456"))
        assertTrue(!MasterCodes.looksLike("2345623456")) // 10자리 숫자는 비상 코드가 아님
        assertTrue(MasterCodes.weak("000000") && MasterCodes.weak("123456") && MasterCodes.weak("654321") && !MasterCodes.weak("482913"))
    }

    @Test fun `used code is gone`() {
        val left = book.without(MasterCodes.match(codes[0], book)!!)
        assertNull(MasterCodes.match(codes[0], left))
        assertEquals(7, left.remaining)
        assertEquals(1, MasterCodes.match(codes[2], left))
    }
}

class SmsGateMasterTest {
    private val secret = Totp.newSecret()
    private val parents = listOf("010-1234-5678")
    private val borrowed = "010-7777-8888"
    private val t0 = 1_800_000_000_000L
    private val generated = MasterCodes.generate()
    private val codes = generated.first
    private val book = generated.second

    private fun send(body: String, from: String = borrowed, at: Long = t0, state: SessionState = SessionState()) =
        SmsGate.handle(body, from, at, secret, parents, state, book)

    private fun reply(o: SmsOutcome) = assertIs<SmsAction.Reply>(o.action).text

    @Test fun `master code works from a borrowed phone`() {
        val o = send("KG ${codes[5]}")
        assertTrue(reply(o).startsWith("비상 코드로 관리 모드 열림"), reply(o))
        assertTrue(reply(o).contains("남은 비상 코드 7개"))
        assertEquals(5, o.usedMasterIndex)
        assertTrue(o.state.viaMaster)
        // 같은 빌린 폰에서 이어서 명령
        assertEquals(Command.OpenInternet(60), assertIs<SmsAction.Run>(send("KG OPEN 60", state = o.state).action).command)
    }

    @Test fun `six digits from a guardian number try otp first then the emergency code`() {
        val otp = Totp.code(secret, Totp.step(t0))
        val o1 = send("KG $otp", from = parents[0])
        assertTrue(reply(o1).startsWith("관리 모드 열림")); assertNull(o1.usedMasterIndex)
        val o2 = send("KG ${codes[4]} OPEN 30", from = parents[0])
        assertEquals(4, o2.usedMasterIndex); assertTrue(o2.state.viaMaster)
        // 둘 다 틀리면 OTP 실패로만 센다
        val o3 = send("KG 999999", from = parents[0])
        assertEquals(1, o3.state.failures); assertEquals(0, o3.state.masterFailures)
        // 다른 번호의 6자리는 비상 코드로만 본다 (OTP 가 맞아도 열리지 않음)
        val o4 = send("KG $otp")
        assertTrue(reply(o4).startsWith("비상 코드가 맞지 않습니다")); assertEquals(1, o4.state.masterFailures)
    }

    @Test fun `legacy ten character codes still work`() {
        val salt = ByteArray(16)
        val legacy = MasterCodes.Book(salt, emptyList())
        // 예전 형식 문자는 예전 분기로 가고, 없는 코드면 비상 코드 실패
        val o = SmsGate.handle("KG ABCDE-FGHJK", borrowed, t0, secret, parents, SessionState(), legacy)
        assertTrue(reply(o).startsWith("비상 코드가 맞지 않습니다"))
    }

    @Test fun `master code with inline command`() {
        val o = send("KG ${codes[0].lowercase()} BONUS 30")
        assertEquals(Command.Bonus(30), assertIs<SmsAction.Run>(o.action).command)
        assertEquals(0, o.usedMasterIndex)
    }

    @Test fun `master session can pause or release but cannot change master codes`() {
        val s = send("KG ${codes[1]}").state
        assertTrue(reply(send("KG MASTER OFF", state = s)).contains("할 수 없습니다"))
        assertTrue(reply(send("KG MASTER NEW", state = s)).contains("할 수 없습니다"))
        assertTrue(reply(send("KG MASTER NEW APP", state = s)).contains("할 수 없습니다"))
        // 보호자가 정한 방침: 비상 코드로 보호를 바로 끄거나 완전 해제할 수 있다
        assertEquals(Command.Release, assertIs<SmsAction.Run>(send("KG RELEASE", state = s).action).command)
        assertEquals(Command.Suspend(null), assertIs<SmsAction.Run>(send("KG SUSPEND ALL", state = s).action).command)
        assertEquals(Command.Recover, assertIs<SmsAction.Run>(send("KG RECOVER", state = s).action).command)
        assertEquals(Command.RecoverCancel, assertIs<SmsAction.Run>(send("KG RECOVER CANCEL", state = s).action).command)
        assertEquals(Command.Resume, assertIs<SmsAction.Run>(send("KG RESUME", state = s).action).command)
        assertEquals(Command.ParentAdd("01022223333"), assertIs<SmsAction.Run>(send("KG PARENT ADD 01022223333", state = s).action).command)
    }

    @Test fun `parent otp session can wipe master codes`() {
        val code = Totp.code(secret, Totp.step(t0))
        val s = send("KG $code", from = parents[0]).state
        assertEquals(Command.MasterOff, assertIs<SmsAction.Run>(send("KG MASTER OFF", from = parents[0], state = s).action).command)
        assertEquals(Command.MasterNew(), assertIs<SmsAction.Run>(send("KG master new", from = parents[0], state = s).action).command)
    }

    @Test fun `strangers still cannot use otp or plain commands`() {
        // 다른 번호의 6자리는 비상 코드로만 본다: OTP 가 맞아도 관리 모드는 열리지 않는다
        val o = send("KG ${Totp.code(secret, Totp.step(t0))}")
        assertTrue(reply(o).startsWith("비상 코드가 맞지 않습니다")); assertTrue(!o.state.isOpenFor(borrowed, t0))
        assertEquals(SmsAction.Ignore, send("KG OPEN 30").action)
    }

    @Test fun `wrong master codes lock only the master path`() {
        var s = SessionState()
        repeat(10) { s = send("KG 999999", state = s).state }
        assertTrue(s.masterLockoutUntilMs > t0)
        assertTrue(reply(send("KG ${codes[0]}", state = s)).contains("잠시 받지 않습니다"))
        // 부모 OTP는 영향 없음
        val otp = Totp.code(secret, Totp.step(t0))
        assertTrue(reply(send("KG $otp", from = parents[0], state = s)).startsWith("관리 모드 열림"))
    }

    @Test fun `otp after master session clears master restriction`() {
        val s = send("KG ${codes[2]}", from = parents[0]).state
        val otp = Totp.code(secret, Totp.step(t0))
        val s2 = send("KG $otp", from = parents[0], state = s).state
        assertTrue(!s2.viaMaster)
    }
}
