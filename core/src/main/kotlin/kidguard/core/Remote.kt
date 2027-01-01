package kidguard.core

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 인터넷 제어: 두 폰이 Firebase 실시간 데이터베이스(REST)를 우편함처럼 쓴다.
 *
 * ```
 * /ch/<채널>/toKid/<자동 키>    = 보호자 → 자녀 (명령)
 * /ch/<채널>/toParent/<자동 키> = 자녀 → 보호자 (답장)
 * ```
 * 채널 이름과 암호 키는 모두 연결 키(OTP 비밀키)에서 만든다. 서버에는 암호문만 있고,
 * AES-GCM 이 위조를 막으며, 보낸 시각과 1회용 번호로 같은 메시지를 다시 보내는 공격을 막는다.
 */
object RemoteCrypto {
    enum class Direction(val tag: String) { TO_KID("P2K"), TO_PARENT("K2P") }

    data class Message(val sentAtMs: Long, val nonce: String, val body: String)

    /** 메시지 유효 시간. 늦게 도착한 명령(예: 몇 시간 뒤의 "인터넷 열기")은 실행하지 않는다. */
    const val MAX_AGE_MS = 10 * 60_000L
    private const val MAX_FUTURE_MS = 3 * 60_000L

    private val random = SecureRandom()

    private fun hmac(secret: ByteArray, label: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }.doFinal(label.toByteArray())

    /** 데이터베이스 경로에 쓰는 채널 이름 (32자리 16진수, 키를 모르면 알 수 없음). */
    fun channelId(secret: ByteArray): String = hmac(secret, "kidguard-channel-v1").take(16).joinToString("") { "%02x".format(it) }

    fun seal(secret: ByteArray, dir: Direction, body: String, nowMs: Long, nonce: String = newNonce()): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hmac(secret, "kidguard-aead-v1"), "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(dir.tag.toByteArray())
        val ct = c.doFinal("$nowMs\n$nonce\n$body".toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(iv + ct)
    }

    /** 키가 다르거나, 방향이 다르거나, 변조됐으면 null. 시각 확인은 [ReplayGuard] 가 한다. */
    fun open(secret: ByteArray, dir: Direction, sealed: String): Message? = runCatching {
        val raw = Base64.getUrlDecoder().decode(sealed)
        if (raw.size < 12 + 16) return null
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(hmac(secret, "kidguard-aead-v1"), "AES"), GCMParameterSpec(128, raw, 0, 12))
        c.updateAAD(dir.tag.toByteArray())
        val text = String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        val (t, n, body) = text.split('\n', limit = 3)
        Message(t.toLong(), n, body)
    }.getOrNull()

    fun newNonce(): String = ByteArray(9).also { random.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    /** 보낸 시각이 유효 범위 안인지. */
    fun fresh(m: Message, nowMs: Long) = m.sentAtMs in (nowMs - MAX_AGE_MS)..(nowMs + MAX_FUTURE_MS)
}

/**
 * 이미 처리한 메시지를 기억한다 (최근 [RemoteCrypto.MAX_AGE_MS] 동안). 저장은 "시각:번호" 목록 문자열로 한다.
 */
class ReplayGuard(saved: String = "") {
    private val seen = LinkedHashMap<String, Long>()

    init {
        saved.split(',').forEach { e -> e.split(':', limit = 2).takeIf { it.size == 2 }?.let { (t, n) -> t.toLongOrNull()?.let { seen[n] = it } } }
    }

    /** 처음 보는 유효한 메시지면 기억하고 true. */
    fun accept(m: RemoteCrypto.Message, nowMs: Long, checkAge: Boolean = true): Boolean {
        seen.entries.removeIf { it.value < nowMs - KEEP_MS }
        while (seen.size > 500) seen.remove(seen.keys.first())
        if (checkAge && !RemoteCrypto.fresh(m, nowMs)) return false
        if (m.nonce in seen) return false
        seen[m.nonce] = maxOf(m.sentAtMs, nowMs - RemoteCrypto.MAX_AGE_MS) // 오래된 답장도 한동안 기억
        return true
    }

    private companion object { const val KEEP_MS = RemoteCrypto.MAX_AGE_MS + 60_000 }

    fun save(): String = seen.entries.joinToString(",") { "${it.value}:${it.key}" }
}

/** 실시간 데이터베이스 REST 응답을 읽을 만큼의 작은 JSON 해석기 (문자열, 객체, null, 숫자, 참/거짓, 배열). */
object MiniJson {
    fun parse(s: String): Any? = P(s).run { val v = value(); ws(); if (i != s.length) error("trailing"); v }

    private class P(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun error(m: String): Nothing = throw IllegalArgumentException("json $m at $i")
        fun value(): Any? {
            ws()
            if (i >= s.length) error("eof")
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                'n' -> lit("null", null)
                't' -> lit("true", true)
                'f' -> lit("false", false)
                else -> num()
            }
        }
        fun lit(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) error("literal"); i += w.length; return v }
        fun num(): Any {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(st, i).let { it.toLongOrNull() ?: it.toDoubleOrNull() ?: error("number") }
        }
        fun str(): String {
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) error("string")
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        val e = s[i++]
                        when (e) {
                            'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b'); 'f' -> b.append('\u000C')
                            'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> b.append(e)
                        }
                    }
                    else -> b.append(c)
                }
            }
        }
        fun obj(): Map<String, Any?> {
            i++; val m = LinkedHashMap<String, Any?>(); ws()
            if (s[i] == '}') { i++; return m }
            while (true) {
                ws(); val k = str(); ws(); if (s[i++] != ':') error(":")
                m[k] = value(); ws()
                when (s[i++]) { ',' -> continue; '}' -> return m; else -> error("obj") }
            }
        }
        fun arr(): List<Any?> {
            i++; val l = ArrayList<Any?>(); ws()
            if (s[i] == ']') { i++; return l }
            while (true) {
                l += value(); ws()
                when (s[i++]) { ',' -> continue; ']' -> return l; else -> error("arr") }
            }
        }
    }

    fun quote(s: String) = buildString {
        append('"')
        s.forEach { c ->
            when {
                c == '"' -> append("\\\""); c == '\\' -> append("\\\\"); c == '\n' -> append("\\n")
                c < ' ' -> append("\\u%04x".format(c.code)); else -> append(c)
            }
        }
        append('"')
    }
}

/**
 * Firebase 실시간 데이터베이스 REST 클라이언트 (SDK 없이). [baseUrl] 예: https://이름-default-rtdb.firebaseio.com
 * 보안 규칙은 저장소의 firebase/database.rules.json 을 쓴다.
 */
class RtdbClient(baseUrl: String) {
    val base = baseUrl.trim().trimEnd('/')

    init { require(valid(base)) { "데이터베이스 주소가 올바르지 않습니다: $baseUrl" } }

    private fun conn(path: String, method: String, timeoutMs: Int = 15_000): HttpURLConnection =
        (URL("$base/$path.json").openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = timeoutMs; readTimeout = timeoutMs
            setRequestProperty("User-Agent", "KidGuard")
        }

    private fun HttpURLConnection.check(): HttpURLConnection {
        val code = responseCode
        if (code !in 200..299) { val msg = runCatching { errorStream?.bufferedReader()?.readText() }.getOrNull(); disconnect(); throw IOException("HTTP $code ${msg.orEmpty().take(200)}") }
        return this
    }

    /** 새 항목을 추가한다 (자동 키). 키를 돌려준다. */
    fun push(path: String, value: String): String {
        val c = conn(path, "POST").apply { doOutput = true; setRequestProperty("Content-Type", "application/json") }
        c.outputStream.use { it.write(MiniJson.quote(value).toByteArray()) }
        val body = c.check().inputStream.bufferedReader().use { it.readText() }
        return (MiniJson.parse(body) as? Map<*, *>)?.get("name") as? String ?: throw IOException("응답에 키가 없습니다")
    }

    fun delete(path: String) { conn(path, "DELETE").check().inputStream.close() }

    /** 경로 아래의 문자열 항목들 (키 → 값). 없으면 빈 맵. */
    fun list(path: String): Map<String, String> {
        val body = conn(path, "GET").check().inputStream.bufferedReader().use { it.readText() }
        return strings(MiniJson.parse(body))
    }

    /**
     * 경로를 실시간으로 지켜본다 (Server-Sent Events). 연결이 끊기거나 [stop] 이 true 가 되면 돌아온다.
     * 처음 연결 때 지금 있는 항목들도 [onItems] 로 한 번 온다.
     */
    fun stream(path: String, stop: () -> Boolean, onItems: (Map<String, String>) -> Unit) {
        val c = conn(path, "GET", timeoutMs = 60_000).apply { setRequestProperty("Accept", "text/event-stream") }
        c.check()
        try {
            BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                var event: String? = null
                while (!stop()) {
                    val line = r.readLine() ?: return
                    when {
                        line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            val data = line.removePrefix("data:").trim()
                            when (event) {
                                "put", "patch" -> (MiniJson.parse(data) as? Map<*, *>)?.let { m ->
                                    val p = (m["path"] as? String ?: "/").trim('/')
                                    val items = if (p.isEmpty()) strings(m["data"]) else (m["data"] as? String)?.let { mapOf(p.substringBefore('/') to it) } ?: emptyMap()
                                    if (items.isNotEmpty()) onItems(items)
                                }
                                "cancel", "auth_revoked" -> throw IOException("서버가 연결을 끊었습니다: $data")
                            }
                        }
                    }
                }
            }
        } finally { c.disconnect() }
    }

    private fun strings(v: Any?): Map<String, String> =
        (v as? Map<*, *>)?.entries?.mapNotNull { (k, x) -> (k as? String)?.let { key -> (x as? String)?.let { key to it } } }?.toMap() ?: emptyMap()

    companion object {
        /** https 의 Firebase 주소만 받는다 (시험용으로 localhost 의 http 는 허용). */
        fun valid(url: String): Boolean {
            val u = url.trim().trimEnd('/')
            return Regex("^https://[a-z0-9-]+(\\.[a-z0-9-]+)*\\.(firebaseio\\.com|firebasedatabase\\.app)$").matches(u) ||
                Regex("^http://(localhost|127\\.0\\.0\\.1):[0-9]{2,5}$").matches(u)
        }
    }
}
