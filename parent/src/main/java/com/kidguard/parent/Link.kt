package com.kidguard.parent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import kidguard.core.Base32
import kidguard.core.KidStatus
import kidguard.core.ParentLink
import kidguard.core.PhoneNumbers
import kidguard.core.ReplyParser
import kidguard.core.Totp
import org.json.JSONArray
import org.json.JSONObject

/** 부모 앱 저장소: 아들 폰 번호, OTP 키, 전송 상태, 주고받은 문자 기록, 마지막 상태. */
class ParentStore private constructor(private val prefs: SharedPreferences) {
    var kidNumber: String
        get() = prefs.getString("kid_number", "")!!
        set(v) = prefs.edit().putString("kid_number", v).apply()

    /** 자녀 이름 (첫 화면 표시용). */
    var kidName: String
        get() = prefs.getString("kid_name", null)?.takeIf { it.isNotBlank() } ?: "자녀 폰"
        set(v) = prefs.edit().putString("kid_name", v.trim()).apply()

    /** 아들 폰과 같은 OTP 키. 이 폰이 곧 열쇠이므로 화면 잠금을 꼭 걸어 두어야 한다. */
    var secret: ByteArray?
        get() = prefs.getString("secret", null)?.let { Base32.decode(it) }?.takeIf { it.isNotEmpty() }
        set(v) = prefs.edit().putString("secret", v?.let { Base32.encode(it) }).apply()

    val isConfigured get() = secret != null && kidNumber.isNotBlank()

    var link: ParentLink.State
        @android.annotation.SuppressLint("ApplySharedPref") set(v) {
            prefs.edit().putLong("last_step", v.lastUsedStep).putLong("session_until", v.sessionUntilMs)
                .putString("last_cmd", v.lastCommand).putLong("last_sent", v.lastSentAtMs)
                .putBoolean("retried", v.retried).commit() // 같은 코드를 두 번 쓰지 않도록 즉시 기록
        }
        get() = ParentLink.State(
            prefs.getLong("last_step", -1), prefs.getLong("session_until", 0),
            prefs.getString("last_cmd", null), prefs.getLong("last_sent", 0), prefs.getBoolean("retried", false),
        )

    /**
     * 자녀 폰에서 받은 새 비상 코드 (QR 또는 인터넷 제어). 보호자가 메일·메모로 보관하고
     * "다 보관했습니다"를 누를 때까지만 둔다. 이 앱도 화면 잠금 확인 뒤에만 열린다.
     */
    var receivedCodes: List<String>
        get() = prefs.getString("received_codes", "")!!.split(' ').filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("received_codes", v.joinToString(" ")).putLong("received_codes_at", System.currentTimeMillis()).apply()
    val receivedCodesAt: Long get() = prefs.getLong("received_codes_at", 0)

    /**
     * 잠시 끄기·다시 켜기 답장으로 안 보호 상태 (ReplyParser.protectionUntil 값)와 받은 시각.
     * 상태 문자보다 새로우면 이것을 쓴다 (답장이 오면 '지금 상태 확인' 없이도 바로 보이게).
     */
    var protectionUntil: Long
        get() = prefs.getLong("protection_until", 0)
        set(v) = prefs.edit().putLong("protection_until", v).putLong("protection_at", System.currentTimeMillis()).apply()
    val protectionAt: Long get() = prefs.getLong("protection_at", 0)

    /** 마지막으로 받은 상태 문자와 받은 시각. */
    var lastStatusText: String
        get() = prefs.getString("status_text", "")!!
        set(v) = prefs.edit().putString("status_text", v).apply()
    var lastStatusAt: Long
        get() = prefs.getLong("status_at", 0)
        set(v) = prefs.edit().putLong("status_at", v).apply()
    val lastStatus: KidStatus? get() = KidStatus.parse(lastStatusText)

    /** 자녀 폰 앱 버전: 업데이트 완료 알림이 상태 문자보다 새로우면 그 버전. */
    var kidVersionFromUpdate: String?
        get() = prefs.getString("kid_version_update", null)?.takeIf { prefs.getLong("kid_version_update_at", 0) > lastStatusAt }
        set(v) = prefs.edit().putString("kid_version_update", v).putLong("kid_version_update_at", System.currentTimeMillis()).apply()
    val kidVersion: String? get() = kidVersionFromUpdate ?: lastStatus?.version

    /** 앱 업데이트: 마지막으로 받은 최신 릴리스 정보와 확인 시각. */
    var updateManifestText: String
        get() = prefs.getString("update_manifest", "")!!
        set(v) = prefs.edit().putString("update_manifest", v).apply()
    var updateCheckedAt: Long
        get() = prefs.getLong("update_checked_at", 0)
        set(v) = prefs.edit().putLong("update_checked_at", v).apply()
    val updateManifest: kidguard.core.UpdateManifest? get() = kidguard.core.UpdateManifest.parse(updateManifestText)

    /** 기록 한 줄. [net] 이면 인터넷으로 주고받은 것 (아니면 문자). */
    data class Entry(val atMs: Long, val outgoing: Boolean, val text: String, val net: Boolean = false)

    fun log(): List<Entry> {
        val arr = JSONArray(prefs.getString("log", "[]"))
        return List(arr.length()) { i -> arr.getJSONObject(i).let { Entry(it.getLong("t"), it.getBoolean("o"), it.getString("x"), it.optBoolean("n", false)) } }
    }

    /** 인터넷 제어를 쓸지 (연결 설정에서 끌 수 있음). */
    var netEnabled: Boolean
        get() = prefs.getBoolean("net_enabled", true)
        set(v) = prefs.edit().putBoolean("net_enabled", v).apply()

    /** 마지막으로 자녀 폰 답장을 받은 시각 (인터넷·문자 모두). */
    var lastReplyAt: Long
        get() = prefs.getLong("last_reply_at", 0)
        set(v) = prefs.edit().putLong("last_reply_at", v).apply()

    /** 이미 받은 인터넷 답장 (중복 방지). */
    var netSeen: String
        get() = prefs.getString("net_seen", "")!!
        set(v) = prefs.edit().putString("net_seen", v).apply()

    @Synchronized
    fun addLog(e: Entry) {
        val list = (log() + e).takeLast(MAX_LOG)
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("t", it.atMs).put("o", it.outgoing).put("x", it.text).put("n", it.net)) }
        prefs.edit().putString("log", arr.toString()).apply()
    }

    fun clearLog() = prefs.edit().putString("log", "[]").apply()

    // ---------- 명령별 마지막 답장 (규칙 목록, 허용 사이트 등 화면에 보여 줄 내용) ----------

    data class Saved(val atMs: Long, val body: String)

    fun reply(verb: String): Saved? = JSONObject(prefs.getString("replies", "{}")!!).optJSONObject(verb)
        ?.let { Saved(it.getLong("t"), it.getString("b")) }

    @Synchronized
    fun saveReply(verb: String, body: String, atMs: Long) {
        val o = JSONObject(prefs.getString("replies", "{}")!!)
        o.put(verb, JSONObject().put("t", atMs).put("b", body))
        prefs.edit().putString("replies", o.toString()).apply()
    }

    /** 응답을 기다리는 명령 ("RULES" 등)과 보낸 시각. */
    var awaiting: String?
        get() = prefs.getString("awaiting", null)
        set(v) = prefs.edit().putString("awaiting", v).putLong("awaiting_at", if (v == null) 0 else System.currentTimeMillis()).apply()
    val awaitingSince: Long get() = prefs.getLong("awaiting_at", 0)

    /** 자녀 폰에서 받은 설치된 앱 목록 (이름, 패키지). */
    val apps: List<Pair<String, String>> get() = reply("APPLIST")?.let { ReplyParser.apps(it.body) } ?: emptyList()
    fun appLabel(pkg: String) = (apps + exempts).firstOrNull { it.second == pkg }?.first ?: pkg.substringAfterLast('.')
    val exempts: List<Pair<String, String>> get() = reply("EXEMPTS")?.let { ReplyParser.apps(it.body) } ?: emptyList()
    val sites: List<String> get() = reply("SITES")?.let { ReplyParser.sites(it.body) } ?: emptyList()
    val rules: List<String> get() = reply("RULES")?.let { ReplyParser.rules(it.body) } ?: emptyList()

    companion object {
        private const val MAX_LOG = 100
        fun get(context: Context) =
            ParentStore(context.applicationContext.getSharedPreferences("kidguard_parent", Context.MODE_PRIVATE))
    }
}

/** 아들 폰과 문자로 주고받는 일을 맡는다. */
object Link {
    private const val TAG = "KidGuardParent"
    private val main = Handler(Looper.getMainLooper())

    /** 화면이 열려 있으면 새 기록이 생길 때 다시 그린다. */
    @Volatile var listener: (() -> Unit)? = null

    /** 알림 문구 (화면 위쪽 안내줄). */
    @Volatile var notice: String? = null

    /**
     * 명령을 보낸다. [command] 는 "OPEN 30" 처럼 KG 뒤 부분 ("" 이면 관리 모드만 열기).
     * 지금 쓸 OTP 코드가 없으면(30초 안에 이미 두 번 씀) 다음 코드가 나올 때 자동으로 보낸다.
     */
    fun send(context: Context, command: String, forceCode: Boolean = false, forceSms: Boolean = false): String {
        val store = ParentStore.get(context)
        val secret = store.secret ?: return "먼저 설정에서 OTP 키를 넣어 주세요"
        val now = System.currentTimeMillis()
        if (!forceSms && !forceCode && ParentRemote.enabled(context) && command.trim().isNotEmpty()) return sendNet(context, command.trim())
        val plan = ParentLink.plan(secret, now, store.link, command, forceCode)
        if (plan == null) {
            val wait = Totp.STEP_SECONDS * 1000 - now % (Totp.STEP_SECONDS * 1000) + 500
            main.postDelayed({ send(context, command, forceCode) }, wait)
            return "다음 코드가 나오면 ${wait / 1000}초 뒤 자동으로 보냅니다"
        }
        store.link = plan.state
        store.awaiting = command.trim().ifEmpty { "관리 모드" }
        sms(context, store.kidNumber, plan.message)
        store.addLog(ParentStore.Entry(now, true, plan.message))
        listener?.invoke()
        return "보냄: ${plan.message}"
    }

    /** 인터넷에서 답이 없을 때 문자로 다시 보내기까지 기다리는 시간. */
    const val NET_FALLBACK_MS = 25_000L

    /**
     * 인터넷으로 보낸다. 보내지 못하거나 [NET_FALLBACK_MS] 안에 답장이 없으면 문자로 다시 보낸다
     * (보낸 인터넷 명령은 먼저 지워 두 번 실행되지 않게 한다).
     */
    private fun sendNet(context: Context, command: String): String {
        val app = context.applicationContext
        val store = ParentStore.get(app)
        val now = System.currentTimeMillis()
        store.link = store.link.copy(lastCommand = command, lastSentAtMs = now, retried = false) // 답장 해석(목록 반영)에 쓴다
        store.awaiting = command
        store.addLog(ParentStore.Entry(now, true, "KG $command", net = true))
        listener?.invoke()
        Thread {
            val key = runCatching { ParentRemote.push(app, command) }.getOrNull()
            if (key == null) {
                main.post { notice = "인터넷으로 보내지 못해 문자로 보냈습니다"; send(app, command, forceSms = true) }
                return@Thread
            }
            main.postDelayed({
                if (store.lastReplyAt >= now) return@postDelayed
                Thread {
                    ParentRemote.fetchReplies(app) // 듣기 연결이 늦었을 수도 있으니 한 번 직접 확인
                    if (store.lastReplyAt >= now) return@Thread
                    val withdrawn = ParentRemote.withdraw(app, key)
                    main.post {
                        if (store.lastReplyAt >= now) return@post
                        notice = if (withdrawn) "인터넷으로 답이 없어 문자로 다시 보냈습니다" else "인터넷 명령이 이미 전달됐을 수 있어 문자로는 보내지 않았습니다. 잠시 기다려 주세요"
                        if (withdrawn) send(app, command, forceSms = true) else listener?.invoke()
                    }
                }.start()
            }, NET_FALLBACK_MS)
        }.start()
        return "보냄(인터넷)"
    }

    /** 아들 폰에서 온 답장 처리. */
    fun onReply(context: Context, text: String, net: Boolean = false) {
        val store = ParentStore.get(context)
        val now = System.currentTimeMillis()
        store.lastReplyAt = now
        store.addLog(ParentStore.Entry(now, false, text, net))
        if (text.contains("폰시각")) { store.lastStatusText = text; store.lastStatusAt = now }
        ReplyParser.updatedVersion(text)?.let { store.kidVersionFromUpdate = it } // 업데이트가 끝나면 바로 새 버전 표시
        ReplyParser.protectionUntil(text, now)?.let { store.protectionUntil = it } // 잠시 끄기·다시 켜기 결과를 바로 표시
        remember(store, text, now)
        store.awaiting = null

        store.secret?.let { secret ->
            val effect = ParentLink.onReply(secret, now, store.link, text)
            store.link = effect.state
            effect.note?.let { notice = it }
            effect.resend?.let { plan ->
                sms(context, store.kidNumber, plan.message)
                store.addLog(ParentStore.Entry(now, true, plan.message + "  (자동 재전송)"))
            }
        }
        listener?.invoke()
    }

    /** 목록 답장은 저장하고, 허용·제외 같은 단건 답장은 저장된 목록에 바로 반영한다. */
    private fun remember(store: ParentStore, text: String, now: Long) {
        val r = ReplyParser.parse(text)
        val verb = r.verb ?: return
        val arg = store.link.lastCommand?.split(' ')?.drop(if (verb.contains(' ')) 2 else 1)?.joinToString(" ").orEmpty()
        when (verb) {
            "RULES", "SITES", "EXEMPTS", "APPLIST", "BLOCKED" -> store.saveReply(verb, r.body, now)
            // 규칙 추가·삭제 답장에는 새 목록이 들어 있다
            "RULE ADD", "RULE DEL" -> if (ReplyParser.rules(r.body).isNotEmpty() || r.body.contains("규칙 없음"))
                store.saveReply("RULES", r.body.lines().filter { Regex("^\\d+\\)").containsMatchIn(it) || it.contains("규칙 없음") }.joinToString("\n"), now)
            "ALLOW" -> if (r.body.startsWith("OK") && arg.isNotEmpty()) store.saveReply("SITES", (store.sites + arg).distinct().sorted().joinToString(", "), now)
            "DENY" -> if (r.body.startsWith("OK") && arg.isNotEmpty()) store.saveReply("SITES", (store.sites - arg).joinToString(", ").ifEmpty { "없음" }, now)
            "EXEMPT ADD" -> if (r.body.startsWith("필터 제외") && arg.isNotEmpty())
                store.saveReply("EXEMPTS", (store.exempts.filter { it.second != arg } + (store.appLabel(arg) to arg)).joinToString("\n") { "${it.first}=${it.second}" }, now)
            "EXEMPT DEL" -> if (arg.isNotEmpty())
                store.saveReply("EXEMPTS", store.exempts.filter { it.second != arg }.joinToString("\n") { "${it.first}=${it.second}" }.ifEmpty { "없음" }, now)
        }
    }

    private fun sms(context: Context, to: String, text: String) {
        runCatching {
            val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            sms.sendMultipartTextMessage(to, null, sms.divideMessage(text), null, null)
        }.onFailure {
            Log.w(TAG, "send failed: $it")
            notice = "문자를 보내지 못했습니다: ${it.message ?: it.javaClass.simpleName} (문자 권한 확인)"
        }
    }
}

/** 아들 폰 번호에서 온 "[KidGuard]" 문자만 받는다. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val kid = ParentStore.get(context).kidNumber
        if (kid.isBlank()) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        parts.groupBy { it.originatingAddress.orEmpty() }.forEach { (sender, msgs) ->
            if (!PhoneNumbers.same(sender, kid)) return@forEach
            val body = msgs.joinToString("") { it.messageBody.orEmpty() }
            if (body.contains("[KidGuard]")) Link.onReply(context, body)
        }
    }
}
