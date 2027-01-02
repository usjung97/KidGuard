package com.kidguard.app

import android.content.Context
import android.util.Log
import kidguard.core.Command
import kidguard.core.RemoteCrypto
import kidguard.core.ReplayGuard
import kidguard.core.RtdbClient
import kidguard.core.SmsGate

/**
 * 인터넷 제어 (자녀 폰 쪽). Firebase 실시간 데이터베이스의 우편함을 지켜보다가
 * 보호자 앱이 넣은 암호화된 명령을 실행하고, 답장도 우편함으로 보낸다.
 *
 * KidGuard 자신은 사이트 필터에서 빠져 있어, 인터넷이 막힌 상태에서도 Wi-Fi·데이터만 있으면 동작한다.
 * 인터넷이 없으면 보호자 앱이 알아서 문자로 다시 보낸다.
 */
// commit(): 명령을 실행하기 전에 "처리함" 기록을 디스크에 남겨, 도중에 앱이 꺼져도 두 번 실행되지 않게 한다
@android.annotation.SuppressLint("ApplySharedPref")
object Remote {
    private const val TAG = "KidGuard"
    /** 인터넷으로 온 명령의 "보낸 곳" 표시. */
    const val FROM = "보호자 앱(인터넷)"
    private const val PREFS = "kidguard_remote"

    val url: String get() = BuildConfig.FIREBASE_URL
    val configured: Boolean get() = RtdbClient.valid(url)

    /** 연결 상태 (화면 표시용). */
    @Volatile var connected = false
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var lastMessageAt = 0L
        private set

    @Volatile private var thread: Thread? = null

    private fun prefs(context: Context) =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val lock = Any()

    /** 연결 키가 막 저장됐을 때: 기다리던 루프를 깨우고, 필요하면 보호자 연결 서비스도 켠다. */
    fun wake(context: Context) {
        start(context)
        synchronized(lock) { (lock as Object).notifyAll() }
        RemoteService.update(context)
    }

    /** 우편함 지켜보기를 시작한다 (이미 돌고 있으면 그대로). */
    @Synchronized fun start(context: Context) {
        if (!configured || thread?.isAlive == true) return
        val app = context.applicationContext
        thread = Thread({ loop(app) }, "KidGuard-remote").apply { isDaemon = true; start() }
    }

    private fun loop(context: Context) {
        var backoff = 5_000L
        while (true) {
            val secret = Store.get(context).secret
            // 연결 키가 생기면(처음 설정 2단계) [wake] 로 바로 깨운다. 그래도 5초마다 본다
            if (secret == null) { connected = false; synchronized(lock) { (lock as Object).wait(5_000) }; continue }
            val client = RtdbClient(url)
            val box = "ch/${RemoteCrypto.channelId(secret)}/toKid"
            try {
                client.stream(box, stop = { Store.get(context).secret?.contentEquals(secret) != true }) { items ->
                    connected = true; lastError = null; backoff = 5_000L
                    items.forEach { (key, sealed) -> handle(context, client, secret, box, key, sealed) }
                }
                connected = false
            } catch (e: Exception) {
                connected = false
                lastError = e.message ?: e.javaClass.simpleName
                Log.i(TAG, "remote: $lastError (retry in ${backoff / 1000}s)")
                Thread.sleep(backoff)
                backoff = (backoff * 2).coerceAtMost(120_000L)
            }
        }
    }

    private fun handle(context: Context, client: RtdbClient, secret: ByteArray, box: String, key: String, sealed: String) {
        runCatching { client.delete("$box/$key") } // 먼저 지워 같은 명령이 두 번 실행되지 않게 한다
        val now = System.currentTimeMillis()
        val m = RemoteCrypto.open(secret, RemoteCrypto.Direction.TO_KID, sealed)
        if (m == null) { Log.w(TAG, "remote: 열 수 없는 메시지 무시"); return }
        val p = prefs(context)
        val guard = ReplayGuard(p.getString("seen", "").orEmpty())
        val fresh = guard.accept(m, now)
        p.edit().putString("seen", guard.save()).commit()
        val store = Store.get(context)
        if (!fresh) {
            store.addCommandLog(Store.CommandEntry(now, FROM, m.body, "무시: 오래됐거나 이미 처리한 명령", false))
            return
        }
        lastMessageAt = now
        val body = m.body.trim()
        val text = when (body.uppercase()) {
            "", "END" -> "OK" // 문자 방식의 "관리 모드 열기·닫기"는 인터넷에서는 필요 없다
            "HELP" -> SmsGate.HELP
            else -> {
                val command = Command.parse(body.split(Regex("\\s+")))
                if (command == null) "이해하지 못한 명령: $body"
                else {
                    val result = runCatching { Commands.execute(context, command, FROM) { sendToParent(context, it) } }
                        .getOrElse { "오류 ${it.javaClass.simpleName}" }
                    store.addCommandLog(Store.CommandEntry(now, FROM, body, "실행: " + (if (command == Command.Status) "상태를 답장했습니다" else result.lineSequence().first()), !result.startsWith("오류")))
                    sendToParent(context, "[KidGuard] ${command.verb}: $result")
                    return
                }
            }
        }
        store.addCommandLog(Store.CommandEntry(now, FROM, body, text.lineSequence().first(), true))
        sendToParent(context, "[KidGuard] $text")
    }

    /** 보호자 앱으로 답장. 인터넷으로 못 보내면 첫 보호자 번호로 문자를 보낸다. */
    fun sendToParent(context: Context, text: String) {
        if (!pushToParent(context, text)) Store.get(context).parentNumbers.firstOrNull()?.let { StatusReport.send(context, it, text) }
    }

    /** 인터넷으로만 보낸다. 보냈으면 true. 네트워크를 쓰므로 메인 스레드에서 부르지 않는다. */
    fun pushToParent(context: Context, text: String): Boolean {
        val secret = Store.get(context).secret
        return secret != null && configured && runCatching {
            RtdbClient(url).push("ch/${RemoteCrypto.channelId(secret)}/toParent",
                RemoteCrypto.seal(secret, RemoteCrypto.Direction.TO_PARENT, text, System.currentTimeMillis()))
        }.onFailure { Log.w(TAG, "remote reply failed: $it") }.isSuccess
    }

    /** 화면 표시용 한 줄. */
    fun stateText(): String = when {
        !configured -> "설정 안 됨 (문자로만 제어)"
        connected -> "연결됨"
        lastError != null -> "끊김 (문자로 제어)"
        else -> "연결 중…"
    }
}
