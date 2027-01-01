package kidguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 부모 앱의 전송 계획이 아들 폰의 SmsGate 와 실제로 맞물리는지 함께 돌려 본다. */
class ParentLinkTest {
    private val secret = Totp.newSecret()
    private val parent = "010-1234-5678"
    private val t0 = 1_800_000_000_000L

    private class Kid(val secret: ByteArray, val parent: String) {
        var state = SessionState()
        fun receive(msg: String, at: Long): SmsAction {
            val o = SmsGate.handle(msg, parent, at, secret, listOf(parent), state)
            state = o.state
            return o.action
        }
    }

    @Test fun `first command carries the code, next ones do not`() {
        val kid = Kid(secret, parent)
        val p1 = ParentLink.plan(secret, t0, ParentLink.State(), "STATUS")!!
        assertTrue(Regex("^KG \\d{6} STATUS$").matches(p1.message), p1.message)
        assertEquals(Command.Status, assertIs<SmsAction.Run>(kid.receive(p1.message, t0 + 5000)).command)

        val p2 = ParentLink.plan(secret, t0 + 10_000, p1.state, "OPEN 30")!!
        assertEquals("KG OPEN 30", p2.message)
        assertEquals(Command.OpenInternet(30), assertIs<SmsAction.Run>(kid.receive(p2.message, t0 + 15_000)).command)
    }

    @Test fun `after END a new code within the same 30 seconds uses the next step`() {
        val kid = Kid(secret, parent)
        val p1 = ParentLink.plan(secret, t0, ParentLink.State(), "")!!
        kid.receive(p1.message, t0)
        kid.receive("KG END", t0 + 1000)
        val closed = p1.state.copy(sessionUntilMs = 0)
        val p2 = ParentLink.plan(secret, t0 + 2000, closed, "RING")!!
        assertTrue(p2.state.lastUsedStep > p1.state.lastUsedStep)
        assertEquals(Command.Ring(), assertIs<SmsAction.Run>(kid.receive(p2.message, t0 + 3000)).command)
    }

    @Test fun `no code available when two steps are already used`() {
        val step = Totp.step(t0)
        assertNull(ParentLink.plan(secret, t0, ParentLink.State(lastUsedStep = step + 1), "RING"))
    }

    @Test fun `expired session triggers one automatic resend with code`() {
        val kid = Kid(secret, parent)
        val p1 = ParentLink.plan(secret, t0, ParentLink.State(), "STATUS")!!
        kid.receive(p1.message, t0)
        // 부모 앱은 열려 있다고 믿지만 아들 폰은 이미 관리 모드가 끝난 상황
        val late = t0 + 14 * 60_000L
        kid.state = kid.state.copy(untilMs = 0)
        val p2 = ParentLink.plan(secret, late, p1.state.copy(sessionUntilMs = late + 60_000), "CLOSE")!!
        assertEquals("KG CLOSE", p2.message)
        val reply = assertIs<SmsAction.Reply>(kid.receive(p2.message, late + 1000)).text
        val effect = ParentLink.onReply(secret, late + 2000, p2.state, reply)
        val resend = assertNotNull(effect.resend)
        assertTrue(Regex("^KG \\d{6} CLOSE$").matches(resend.message))
        assertEquals(Command.CloseInternet, assertIs<SmsAction.Run>(kid.receive(resend.message, late + 3000)).command)
        // 두 번째 실패에는 다시 보내지 않는다
        assertNull(ParentLink.onReply(secret, late + 4000, effect.state, reply).resend)
    }

    @Test fun `code rejected because kid phone used it locally is retried with next code`() {
        val kid = Kid(secret, parent)
        kid.state = kid.state.copy(lastUsedStep = Totp.step(t0)) // 아들 폰 화면에서 이 코드를 이미 씀
        val p = ParentLink.plan(secret, t0, ParentLink.State(), "RING")!!
        val reply = assertIs<SmsAction.Reply>(kid.receive(p.message, t0)).text
        val effect = ParentLink.onReply(secret, t0 + 1000, p.state, reply)
        assertEquals(Command.Ring(), assertIs<SmsAction.Run>(kid.receive(effect.resend!!.message, t0 + 2000)).command)
    }

    @Test fun `parses status reply`() {
        val text = "[KidGuard] STATUS: [KidGuard] 폰시각 21:03 | DO=예 | VPN=켜짐 | 인터넷전체허용 12분 | 마스터키 7개 | " +
            "지금: 앱정지 1개 (4번째 규칙) | 사용량: youtube 35/60분"
        val s = assertNotNull(KidStatus.parse(text))
        assertEquals(KidStatus("21:03", true, true, 12, 7, "앱정지 1개 (4번째 규칙)", "youtube 35/60분"), s)
        assertNull(KidStatus.parse("[KidGuard] OPEN: OK 30분"))
        assertEquals("14:30까지", KidStatus.parse("[KidGuard] 폰시각 13:00 | DO=예 | 일시해제 14:30까지 | 지금: 일시 해제 중")?.suspended)
    }

    @Test fun `clock drift across midnight`() {
        assertEquals(2, KidStatus.clockDriftMinutes("21:05", 21, 3))
        assertEquals(-3, KidStatus.clockDriftMinutes("23:58", 0, 1))
        assertEquals(1, KidStatus.clockDriftMinutes("00:00", 23, 59))
    }

    @Test fun `status carries the app version`() {
        val st = KidStatus.parse("[KidGuard] 폰시각 16:05 | DO=예 | VPN=켜짐 | 버전 0.4-poc | 마스터키 7개")!!
        assertEquals("0.4-poc", st.version)
        assertEquals(7, st.masterLeft)
    }
}
