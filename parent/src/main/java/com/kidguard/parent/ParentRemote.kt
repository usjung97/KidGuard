package com.kidguard.parent

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import kidguard.core.RemoteCrypto
import kidguard.core.ReplayGuard
import kidguard.core.RtdbClient

/**
 * 인터넷 제어 (보호자 앱 쪽). 명령을 암호화해 Firebase 실시간 데이터베이스의 자녀 폰 우편함에 넣고,
 * 앱이 열려 있는 동안 답장 우편함을 지켜본다. 닫혀 있던 동안 온 답장은 다음에 열 때 받는다.
 */
object ParentRemote {
    private const val TAG = "KidGuardParent"
    private val main = Handler(Looper.getMainLooper())

    val url: String get() = BuildConfig.FIREBASE_URL
    val configured: Boolean get() = RtdbClient.valid(url)

    fun enabled(context: Context) = configured && ParentStore.get(context).netEnabled && ParentStore.get(context).secret != null

    @Volatile var connected = false
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile private var listening: Thread? = null
    @Volatile private var stopFlag = false

    private fun paths(secret: ByteArray) = RemoteCrypto.channelId(secret).let { "ch/$it/toKid" to "ch/$it/toParent" }

    /** 명령을 넣는다. 넣은 항목의 키 (나중에 거둬들일 때 씀). 실패하면 예외. */
    fun push(context: Context, command: String): String {
        val secret = ParentStore.get(context).secret ?: error("키 없음")
        return RtdbClient(url).push(paths(secret).first, RemoteCrypto.seal(secret, RemoteCrypto.Direction.TO_KID, command, System.currentTimeMillis()))
    }

    /** 아직 자녀 폰이 가져가지 않은 명령이면 지우고 true. 이미 가져갔거나 확인할 수 없으면 false. */
    fun withdraw(context: Context, key: String): Boolean = runCatching {
        val secret = ParentStore.get(context).secret ?: return false
        val c = RtdbClient(url)
        val box = paths(secret).first
        if (key !in c.list(box)) return@runCatching false
        c.delete("$box/$key"); true
    }.getOrDefault(true) // 인터넷 자체가 안 되면 자녀 폰도 못 받았을 가능성이 크다 → 문자로

    /** 답장 우편함을 한 번 확인한다 (백그라운드 스레드에서). */
    fun fetchReplies(context: Context) {
        val secret = ParentStore.get(context).secret ?: return
        runCatching {
            val c = RtdbClient(url)
            val box = paths(secret).second
            c.list(box).forEach { (k, v) -> handle(context, c, secret, box, k, v) }
        }
    }

    /** 화면이 열려 있는 동안 답장을 실시간으로 받는다. */
    @Synchronized fun startListening(context: Context) {
        if (!enabled(context) || listening?.isAlive == true) { stopFlag = false; return }
        val app = context.applicationContext
        stopFlag = false
        listening = Thread({
            var backoff = 3_000L
            while (!stopFlag) {
                val secret = ParentStore.get(app).secret ?: break
                val c = RtdbClient(url)
                val box = paths(secret).second
                try {
                    c.stream(box, { stopFlag }) { items ->
                        connected = true; lastError = null; backoff = 3_000L
                        items.forEach { (k, v) -> handle(app, c, secret, box, k, v) }
                    }
                } catch (e: Exception) {
                    connected = false; lastError = e.message ?: e.javaClass.simpleName
                    Log.i(TAG, "remote: $lastError")
                    if (!stopFlag) Thread.sleep(backoff)
                    backoff = (backoff * 2).coerceAtMost(60_000L)
                }
            }
            connected = false
        }, "KidGuard-remote").apply { isDaemon = true; start() }
    }

    fun stopListening() { stopFlag = true }

    @Synchronized
    private fun handle(context: Context, c: RtdbClient, secret: ByteArray, box: String, key: String, sealed: String) {
        runCatching { c.delete("$box/$key") }
        val m = RemoteCrypto.open(secret, RemoteCrypto.Direction.TO_PARENT, sealed) ?: return
        val store = ParentStore.get(context)
        val guard = ReplayGuard(store.netSeen)
        // 답장은 앱을 늦게 열어도 받아야 하므로 시각은 따지지 않고 중복만 막는다
        if (!guard.accept(m, System.currentTimeMillis(), checkAge = false)) return
        store.netSeen = guard.save()
        // 새 비상 코드 (MASTER NEW APP): 기록에 남기지 않고 따로 보관해 보여 준다
        kidguard.core.MasterTransfer.parse(m.body)?.let { codes ->
            store.receivedCodes = codes
            main.post { Link.notice = "새 비상 코드 ${codes.size}개가 도착했습니다"; Link.listener?.invoke() }
            return
        }
        main.post { Link.onReply(context, m.body, net = true) }
    }

    fun stateText(context: Context): String = when {
        !configured -> "설정 안 됨 (문자로만)"
        !ParentStore.get(context).netEnabled -> "꺼짐 (문자로만)"
        connected -> "연결됨"
        lastError != null -> "끊김: 문자로 보냅니다"
        else -> "연결 중…"
    }
}
