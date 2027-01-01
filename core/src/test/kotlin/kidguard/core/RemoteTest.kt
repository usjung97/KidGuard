package kidguard.core

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteTest {
    private val secret = Totp.newSecret()
    private val now = 1_800_000_000_000L
    private val toKid = RemoteCrypto.Direction.TO_KID

    @Test fun `seal and open round trip`() {
        val s = RemoteCrypto.seal(secret, toKid, "OPEN 30", now)
        val m = assertNotNull(RemoteCrypto.open(secret, toKid, s))
        assertEquals("OPEN 30", m.body)
        assertEquals(now, m.sentAtMs)
        assertFalse(s.contains("OPEN"))
    }

    @Test fun `wrong key, wrong direction or tampering is rejected`() {
        val s = RemoteCrypto.seal(secret, toKid, "RELEASE", now)
        assertNull(RemoteCrypto.open(Totp.newSecret(), toKid, s))
        assertNull(RemoteCrypto.open(secret, RemoteCrypto.Direction.TO_PARENT, s)) // 자녀의 답장을 명령으로 되돌려 보내기 방지
        val flipped = s.substring(0, 20) + (if (s[20] == 'A') 'B' else 'A') + s.substring(21)
        assertNull(RemoteCrypto.open(secret, toKid, flipped))
        assertNull(RemoteCrypto.open(secret, toKid, "garbage!"))
    }

    @Test fun `channel id depends only on the key`() {
        assertEquals(RemoteCrypto.channelId(secret), RemoteCrypto.channelId(secret.copyOf()))
        assertEquals(32, RemoteCrypto.channelId(secret).length)
        assertTrue(RemoteCrypto.channelId(secret) != RemoteCrypto.channelId(Totp.newSecret()))
    }

    @Test fun `replay guard rejects repeats, stale and future messages and survives saving`() {
        val g = ReplayGuard()
        val m = RemoteCrypto.Message(now, "n1", "LOCK")
        assertTrue(g.accept(m, now + 1000))
        assertFalse(g.accept(m, now + 2000))
        val restored = ReplayGuard(g.save())
        assertFalse(restored.accept(m, now + 3000))
        assertFalse(g.accept(RemoteCrypto.Message(now - 11 * 60_000, "n2", "LOCK"), now))
        assertFalse(g.accept(RemoteCrypto.Message(now + 5 * 60_000, "n3", "LOCK"), now))
        assertTrue(g.accept(RemoteCrypto.Message(now - 60_000, "n4", "LOCK"), now))
    }

    @Test fun `mini json`() {
        assertEquals(mapOf("path" to "/", "data" to mapOf("-a" to "x\"y", "-b" to "한글")),
            MiniJson.parse("""{"path":"/","data":{"-a":"x\"y","-b":"\ud55c글"}}"""))
        assertNull(MiniJson.parse(" null "))
        assertEquals(listOf(1L, true, 2.5), MiniJson.parse("[1,true,2.5]"))
        assertEquals("a\nb\"c", MiniJson.parse(MiniJson.quote("a\nb\"c")))
    }

    @Test fun `only firebase https urls are accepted`() {
        assertTrue(RtdbClient.valid("https://kidguard-123-default-rtdb.firebaseio.com/"))
        assertTrue(RtdbClient.valid("https://kidguard-123-default-rtdb.asia-southeast1.firebasedatabase.app"))
        assertFalse(RtdbClient.valid("http://kidguard.firebaseio.com"))
        assertFalse(RtdbClient.valid("https://evil.example.com"))
        assertFalse(RtdbClient.valid(""))
    }

    @Test fun `client pushes, lists, streams and deletes`() = FakeRtdb().use { db ->
        val c = RtdbClient(db.url)
        val path = "ch/${RemoteCrypto.channelId(secret)}/toKid"
        val first = c.push(path, "one")
        assertEquals(mapOf(first to "one"), c.list(path))

        val got = java.util.concurrent.LinkedBlockingQueue<Map<String, String>>()
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val t = thread { runCatching { c.stream(path, { stop.get() }) { got.put(it) } } }
        assertEquals(mapOf(first to "one"), got.poll(5, java.util.concurrent.TimeUnit.SECONDS)) // 처음 연결 때 있던 항목
        val second = c.push(path, "two")
        assertEquals(mapOf(second to "two"), got.poll(5, java.util.concurrent.TimeUnit.SECONDS)) // 실시간으로 온 항목
        stop.set(true); t.join(5000)

        c.delete("$path/$first")
        assertEquals(setOf(second), c.list(path).keys)
    }

    @Test fun `full round trip through the mailbox, with a replayed command ignored`() = FakeRtdb().use { db ->
        val c = RtdbClient(db.url)
        val ch = RemoteCrypto.channelId(secret)
        val clock = System.currentTimeMillis()
        // 보호자: 명령을 넣는다
        val sealed = RemoteCrypto.seal(secret, toKid, "OPEN 30", clock)
        c.push("ch/$ch/toKid", sealed)
        // 자녀: 받아서 지우고, 처음 보는 명령만 실행한 뒤 답장한다
        val guard = ReplayGuard()
        fun kidPoll(): List<String> = c.list("ch/$ch/toKid").mapNotNull { (k, v) ->
            c.delete("ch/$ch/toKid/$k")
            RemoteCrypto.open(secret, toKid, v)?.takeIf { guard.accept(it, clock + 1000) }?.body
        }
        assertEquals(listOf("OPEN 30"), kidPoll())
        c.push("ch/$ch/toParent", RemoteCrypto.seal(secret, RemoteCrypto.Direction.TO_PARENT, "[KidGuard] OPEN: OK 30분", clock + 1500))
        // 누군가 같은 암호문을 다시 넣어도 실행되지 않는다
        c.push("ch/$ch/toKid", sealed)
        assertEquals(emptyList(), kidPoll())
        // 다른 키로 만든 명령도 실행되지 않는다
        c.push("ch/$ch/toKid", RemoteCrypto.seal(Totp.newSecret(), toKid, "RELEASE", clock))
        assertEquals(emptyList(), kidPoll())
        // 보호자: 답장을 읽는다
        val replies = c.list("ch/$ch/toParent").values.mapNotNull { RemoteCrypto.open(secret, RemoteCrypto.Direction.TO_PARENT, it)?.body }
        assertEquals(listOf("[KidGuard] OPEN: OK 30분"), replies)
    }
}
