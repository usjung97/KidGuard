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
class ParentStore private constructor(
    private val prefs: SharedPreferences,
    /** 자녀와 상관없는 앱 설정 (인터넷 제어 켜기, 앱 업데이트 정보). */
    private val global: SharedPreferences,
    /** 이 저장소의 자녀 id ([Kids]). */
    val kidId: String,
) {
    var kidNumber: String
        get() = prefs.getString("kid_number", "")!!
        set(v) = prefs.edit().putString("kid_number", v).apply()

    /** 자녀 폰이 새 번호에서 보낸 것으로 확인된 번호 (보호자가 "새 번호로 바꾸기"를 누를 때까지). */
    var suggestedNumber: String?
        get() = prefs.getString("suggested_number", null)?.takeIf { !PhoneNumbers.same(it, kidNumber) }
        set(v) = prefs.edit().putString("suggested_number", v).apply()

    /** 자녀 폰이 완전 해제되었다는 알림 (어디서, 언제). 다시 등록해 관리 권한이 있는 상태 문자가 오면 지운다. */
    var released: kidguard.core.ReleaseNotice.Released?
        get() = prefs.getString("released_how", null)?.let { kidguard.core.ReleaseNotice.Released(it, prefs.getString("released_when", "")!!) }
        set(v) = prefs.edit().putString("released_how", v?.how).putString("released_when", v?.whenText).putLong("released_at", if (v == null) 0 else System.currentTimeMillis()).apply()
    val releasedAt: Long get() = prefs.getLong("released_at", 0)

    /**
     * 연결 중인 단계 ("QR", "NUMBER", "OTP", "CODE", "TEST"). null 이면 연결됨(또는 예전 버전).
     * 앱을 닫았다 열어도 이어서 하거나 취소할 수 있다. 첫 연결 시험 성공(자녀 폰의 첫 답장)으로 null 이 된다.
     */
    var linkStep: String?
        get() = prefs.getString("link_step", null)
        set(v) = prefs.edit().putString("link_step", v).apply()
    /** 새 자녀를 연결하는 중인지 (아니면 기존 자녀의 연결 다시 하기). */
    var linkIsNew: Boolean
        get() = prefs.getBoolean("link_is_new", true)
        set(v) = prefs.edit().putBoolean("link_is_new", v).apply()
    /** 연결 다시 하기 중 새 키: 연결 시험 전까지 기존 키([secret])로 계속 동작한다. */
    var pendingSecret: ByteArray?
        get() = prefs.getString("pending_secret", null)?.let { Base32.decode(it) }?.takeIf { it.isNotEmpty() }
        set(v) = prefs.edit().putString("pending_secret", v?.let { Base32.encode(it) }).apply()
    /** 찍은 연결 QR에 실려 온 보호자 번호: 자녀 폰 번호 칸에 보호자 번호를 넣는 실수를 막는다. */
    var linkGuardians: List<String>
        get() = prefs.getString("link_guardians", "")!!.split(',').filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("link_guardians", v.joinToString(",")).apply()
    /** 찍은 연결 QR (Google OTP 에 넘길 때 쓴다). */
    var linkUri: String?
        get() = prefs.getString("link_uri", null)
        set(v) = prefs.edit().putString("link_uri", v).apply()
    /** Google OTP(예비 열쇠)에 등록했는지. "나중에"를 고르면 false 로 두고 첫 화면에 안내. */
    var otpBackup: Boolean
        get() = prefs.getBoolean("otp_backup", true)
        set(v) = prefs.edit().putBoolean("otp_backup", v).apply()

    /** 자녀 이름 (첫 화면 표시용). */
    var kidName: String
        get() = prefs.getString("kid_name", null)?.takeIf { it.isNotBlank() } ?: kidguard.core.KidDirectory.DEFAULT_NAME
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

    /** 가벼운 모드 자녀 폰의 마지막 우회 감지 알림 ("[KidGuard] ALERT: 빠짐=… | …")과 받은 시각. */
    var lastAlertText: String
        get() = prefs.getString("alert_text", "")!!
        set(v) = prefs.edit().putString("alert_text", v).putLong("alert_at", System.currentTimeMillis()).apply()
    val lastAlertAt: Long get() = prefs.getLong("alert_at", 0)

    /**
     * 지금 빠진 권한 (가벼운 모드): 상태 문자와 우회 감지 알림 중 새로운 쪽. 강한 모드·모르면 빈 목록.
     * 알림이 상태보다 새로우면 알림의 "빠짐=" 을 쓴다 (알림만 오고 상태 확인 전이어도 바로 보이게).
     */
    val bypass: List<kidguard.core.LightPermissions.Key>
        get() {
            val fromAlert = lastAlertText.takeIf { lastAlertAt > lastStatusAt }?.let { kidguard.core.LightPermissions.parseMissing(it) }
            return fromAlert ?: lastStatus?.missing.orEmpty()
        }

    /** 마지막으로 안 보호 모드 (상태 문자). 가벼운 모드 알림이 왔으면 가벼운 모드. */
    val mode: kidguard.core.ProtectionMode?
        get() = lastStatus?.mode ?: if (lastAlertAt > 0) kidguard.core.ProtectionMode.LIGHT
            else if (lastStatus?.deviceOwner == true) kidguard.core.ProtectionMode.STRONG else null

    /** 자녀 폰 앱 버전: 업데이트 완료 알림이 상태 문자보다 새로우면 그 버전. */
    var kidVersionFromUpdate: String?
        get() = prefs.getString("kid_version_update", null)?.takeIf { prefs.getLong("kid_version_update_at", 0) > lastStatusAt }
        set(v) = prefs.edit().putString("kid_version_update", v).putLong("kid_version_update_at", System.currentTimeMillis()).apply()
    val kidVersion: String? get() = kidVersionFromUpdate ?: lastStatus?.version

    /** 앱 업데이트: 마지막으로 받은 최신 릴리스 정보와 확인 시각. */
    var updateManifestText: String
        get() = global.getString("update_manifest", null) ?: legacy.getString("update_manifest", "")!!
        set(v) = global.edit().putString("update_manifest", v).apply()
    var updateCheckedAt: Long
        get() = global.getLong("update_checked_at", legacy.getLong("update_checked_at", 0))
        set(v) = global.edit().putLong("update_checked_at", v).apply()
    val updateManifest: kidguard.core.UpdateManifest? get() = kidguard.core.UpdateManifest.parse(updateManifestText)

    /** 기록 한 줄. [net] 이면 인터넷으로 주고받은 것 (아니면 문자). */
    data class Entry(val atMs: Long, val outgoing: Boolean, val text: String, val net: Boolean = false)

    fun log(): List<Entry> {
        val arr = JSONArray(prefs.getString("log", "[]"))
        return List(arr.length()) { i -> arr.getJSONObject(i).let { Entry(it.getLong("t"), it.getBoolean("o"), it.getString("x"), it.optBoolean("n", false)) } }
    }

    /** 인터넷 제어를 쓸지 (연결 설정에서 끌 수 있음). */
    var netEnabled: Boolean
        get() = global.getBoolean("net_enabled", legacy.getBoolean("net_enabled", true))
        set(v) = global.edit().putBoolean("net_enabled", v).apply()

    /** 예전(자녀 한 명) 버전이 앱 설정을 두던 곳. 옮기기 전 값을 읽을 때만 쓴다. */
    private val legacy: SharedPreferences get() = if (kidId == Kids.FIRST) prefs else global

    /** 이 자녀의 것을 모두 지운다 (자녀 삭제). */
    fun clearKid() = prefs.edit().clear().apply()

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
    /** 자녀 폰의 앱별 허용 사이트 (SITES APPS 답장과 앱별 ALLOW·DENY 답장으로 갱신). */
    val appSites: kidguard.core.SiteRules get() = kidguard.core.SiteRules.parseApps(kidguard.core.DomainAllowlist(), reply("APP SITES")?.body.orEmpty())

    /** 한 앱(또는 모든 앱)의 새 목록을 저장된 앱별 목록에 합친다. 답장에 없는 앱은 그대로 둔다. */
    fun mergeAppSites(body: String, onlyPkg: String?, atMs: Long) {
        val incoming = kidguard.core.SiteRules.parseApps(kidguard.core.DomainAllowlist(), body)
        var merged = if (onlyPkg == null) incoming else appSites
        if (onlyPkg != null) {
            merged = merged.withApp(onlyPkg, incoming.forApp(onlyPkg)).withOwnOnly(onlyPkg, onlyPkg in incoming.ownOnly)
        }
        saveReply("APP SITES", merged.appsText(), atMs)
    }
    val rules: List<String> get() = reply("RULES")?.let { ReplyParser.rules(it.body) } ?: emptyList()

    companion object {
        private const val MAX_LOG = 100

        /** 지금 고른 자녀의 저장소. */
        fun get(context: Context) = forKid(context, Kids.current(context))

        /**
         * 자녀별 저장소. 첫 자녀는 예전(한 명) 버전의 파일을 그대로 써서, 업데이트해도 연결이 그대로 이어진다.
         */
        fun forKid(context: Context, id: String): ParentStore {
            val app = context.applicationContext
            val name = if (id == Kids.FIRST) "kidguard_parent" else "kidguard_parent_k$id"
            return ParentStore(app.getSharedPreferences(name, Context.MODE_PRIVATE), Kids.prefs(app), id)
        }
    }
}

/** 보호자 앱에 등록한 자녀 폰 목록과 지금 고른 자녀. */
object Kids {
    const val FIRST = "1"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("kidguard_parent_kids", Context.MODE_PRIVATE)

    fun ids(context: Context): List<String> =
        prefs(context).getString("ids", null)?.split(',')?.filter { it.isNotBlank() }?.ifEmpty { null } ?: listOf(FIRST)

    fun current(context: Context): String = prefs(context).getString("current", null)?.takeIf { it in ids(context) } ?: ids(context).first()

    fun select(context: Context, id: String) = prefs(context).edit().putString("current", id).apply()

    fun all(context: Context): List<ParentStore> = ids(context).map { ParentStore.forKid(context, it) }

    /** 연결까지 마친 자녀만. */
    fun configured(context: Context): List<ParentStore> = all(context).filter { it.isConfigured }

    fun directory(context: Context) = all(context).map { kidguard.core.KidDirectory.Kid(it.kidId, it.kidNumber, it.secret) }

    /** 새 자녀를 만들고 고른다. */
    fun add(context: Context): String {
        val ids = ids(context)
        val id = kidguard.core.KidDirectory.nextId(ids)
        prefs(context).edit().putString("ids", (ids + id).joinToString(",")).putString("current", id).apply()
        return id
    }

    /** 자녀를 지운다. 마지막 한 명이면 목록은 남기고 그 자녀의 것(연결·번호·기록)만 지운다. */
    fun remove(context: Context, id: String) {
        ParentStore.forKid(context, id).clearKid()
        val rest = ids(context) - id
        if (rest.isEmpty()) return
        prefs(context).edit().putString("ids", rest.joinToString(",")).putString("current", rest.first()).apply()
    }

    /** 연결을 마치지 않은 채 남은 빈 자녀를 정리한다 (고른 자녀는 빼고). */
    fun dropEmpty(context: Context) {
        val cur = current(context)
        all(context).filter { it.kidId != cur && it.secret == null && it.kidNumber.isBlank() }.forEach { remove(context, it.kidId) }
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
    fun send(context: Context, command: String, forceCode: Boolean = false, forceSms: Boolean = false, kidId: String = Kids.current(context)): String {
        val store = ParentStore.forKid(context, kidId)
        val secret = store.secret ?: return "먼저 설정에서 OTP 키를 넣어 주세요"
        val now = System.currentTimeMillis()
        if (!forceSms && !forceCode && ParentRemote.enabled(context, kidId) && command.trim().isNotEmpty()) return sendNet(context, command.trim(), kidId)
        val plan = ParentLink.plan(secret, now, store.link, command, forceCode)
        if (plan == null) {
            val wait = Totp.STEP_SECONDS * 1000 - now % (Totp.STEP_SECONDS * 1000) + 500
            main.postDelayed({ send(context, command, forceCode, kidId = kidId) }, wait)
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
    private fun sendNet(context: Context, command: String, kidId: String): String {
        val app = context.applicationContext
        val store = ParentStore.forKid(app, kidId)
        val now = System.currentTimeMillis()
        store.link = store.link.copy(lastCommand = command, lastSentAtMs = now, retried = false) // 답장 해석(목록 반영)에 쓴다
        store.awaiting = command
        store.addLog(ParentStore.Entry(now, true, "KG $command", net = true))
        listener?.invoke()
        Thread {
            val key = runCatching { ParentRemote.push(app, command, kidId) }.getOrNull()
            if (key == null) {
                main.post { notice = "인터넷으로 보내지 못해 문자로 보냈습니다"; send(app, command, forceSms = true, kidId = kidId) }
                return@Thread
            }
            main.postDelayed({
                if (store.lastReplyAt >= now) return@postDelayed
                Thread {
                    ParentRemote.fetchReplies(app, kidId) // 듣기 연결이 늦었을 수도 있으니 한 번 직접 확인
                    if (store.lastReplyAt >= now) return@Thread
                    val withdrawn = ParentRemote.withdraw(app, key, kidId)
                    main.post {
                        if (store.lastReplyAt >= now) return@post
                        notice = if (withdrawn) "인터넷으로 답이 없어 문자로 다시 보냈습니다" else "인터넷 명령이 이미 전달됐을 수 있어 문자로는 보내지 않았습니다. 잠시 기다려 주세요"
                        if (withdrawn) send(app, command, forceSms = true, kidId = kidId) else listener?.invoke()
                    }
                }.start()
            }, NET_FALLBACK_MS)
        }.start()
        return "보냄(인터넷)"
    }

    /** 아들 폰에서 온 답장 처리. */
    fun onReply(context: Context, raw: String, net: Boolean = false, kidId: String = Kids.current(context)) {
        val store = ParentStore.forKid(context, kidId)
        val now = System.currentTimeMillis()
        val text = kidguard.core.SmsTag.strip(raw) // 문자 끝의 확인 꼬리표는 보이지 않게
        // 자녀 폰이 읽은 자기 번호가 저장된 번호와 다르면 바꾸기를 권한다
        KidStatus.parse(text)?.phone?.let { if (!PhoneNumbers.same(it, store.kidNumber)) store.suggestedNumber = it }
        store.lastReplyAt = now
        store.addLog(ParentStore.Entry(now, false, text, net))
        if (text.contains("폰시각")) { store.lastStatusText = text; store.lastStatusAt = now }
        // 가벼운 모드의 우회 감지 (VPN 끊김, 권한 꺼짐, 기기 관리자 해제): 저장하고 알림을 띄운다
        if (ReplyParser.parse(text).verb == "ALERT") {
            store.lastAlertText = text
            notice = "⚠️ ${store.kidName}: " + ReplyParser.describeReply(text).removePrefix("⚠️ ").take(80)
            Alerts.show(context, store.kidName, ReplyParser.describeReply(text).removePrefix("⚠️ "))
        }
        // 완전 해제 알림(어느 방법이든 같은 형식)이면 그 자녀를 "완전 해제됨"으로. 다시 등록한 상태 문자가 오면 되돌린다
        kidguard.core.ReleaseNotice.parse(text)?.let { store.released = it }
        if (KidStatus.parse(text)?.deviceOwner == true && store.released != null) store.released = null
        ReplyParser.updatedVersion(text)?.let { store.kidVersionFromUpdate = it } // 업데이트가 끝나면 바로 새 버전 표시
        ReplyParser.protectionUntil(text, now)?.let { store.protectionUntil = it } // 잠시 끄기·다시 켜기 결과를 바로 표시
        remember(store, text, now)
        store.awaiting = null
        if (store.linkStep == "TEST" || store.linkStep == "CODE") store.linkStep = null // 자녀 폰의 첫 답장 = 연결됨

        store.secret?.let { secret ->
            val effect = ParentLink.onReply(secret, now, store.link, text)
            store.link = effect.state
            effect.note?.let { notice = it }
            // 자녀가 여럿이면 다른 자녀의 답장·알림은 이름을 붙여 알린다
            if (kidId != Kids.current(context) && Kids.ids(context).size > 1) notice = "${store.kidName}: ${ReplyParser.describeReply(text).lineSequence().first().take(60)}"
            effect.resend?.let { plan ->
                sms(context, store.kidNumber, plan.message)
                store.addLog(ParentStore.Entry(now, true, plan.message + "  (자동 재전송)"))
            }
        }
        listener?.invoke()
    }

    /**
     * 받은 문자 하나. 등록된 자녀 폰 번호면 그 자녀의 답장으로 받는다. 모르는 번호라도 연결 키로 만든 꼬리표가 맞으면
     * 번호가 바뀐 자녀 폰이므로 받아 두고 "새 번호로 바꾸기"를 권한다. 그 밖의 문자는 무시한다.
     */
    fun onSms(context: Context, sender: String, body: String) {
        if (!body.contains("[KidGuard]")) return
        val kids = Kids.directory(context)
        kidguard.core.KidDirectory.bySender(kids, sender)?.let { onReply(context, body, kidId = it.id); return }
        val kid = kids.firstOrNull { k -> k.secret?.let { kidguard.core.SmsTag.verify(it, body) } != null } ?: return
        val store = ParentStore.forKid(context, kid.id)
        store.suggestedNumber = sender
        notice = "${store.kidName}의 번호가 바뀐 것 같습니다 (${PhoneNumbers.format(sender)})"
        onReply(context, body, kidId = kid.id)
    }

    /** 목록 답장은 저장하고, 허용·제외 같은 단건 답장은 저장된 목록에 바로 반영한다. */
    private fun remember(store: ParentStore, text: String, now: Long) {
        val r = ReplyParser.parse(text)
        val verb = r.verb ?: return
        val arg = store.link.lastCommand?.split(' ')?.drop(if (verb.contains(' ')) 2 else 1)?.joinToString(" ").orEmpty()
        when (verb) {
            "RULES", "SITES", "EXEMPTS", "APPLIST", "BLOCKED" -> store.saveReply(verb, r.body, now)
            "PARENTS", "PARENT ADD", "PARENT DEL" -> r.body.substringAfter("보호자 번호:", "").takeIf { it.isNotBlank() }
                ?.let { store.saveReply("PARENTS", "보호자 번호:$it", now) }
            // 규칙 추가·삭제 답장에는 새 목록이 들어 있다
            "RULE ADD", "RULE DEL" -> if (ReplyParser.rules(r.body).isNotEmpty() || r.body.contains("규칙 없음"))
                store.saveReply("RULES", r.body.lines().filter { Regex("^\\d+\\)").containsMatchIn(it) || it.contains("규칙 없음") }.joinToString("\n"), now)
            // "ALLOW 주소 패키지" 는 앱별: 답장에 그 앱의 새 목록이 들어 있다
            "ALLOW", "DENY" -> if (r.body.startsWith("OK") && arg.contains(' ')) store.mergeAppSites(r.body.removePrefix("OK").trim(), arg.substringAfter(' ').trim(), now)
                else if (r.body.startsWith("OK") && arg.isNotEmpty()) {
                    if (verb == "ALLOW") store.saveReply("SITES", (store.sites + arg).distinct().sorted().joinToString(", "), now)
                    else store.saveReply("SITES", (store.sites - arg).joinToString(", ").ifEmpty { "없음" }, now)
                }
            "APP SITES" -> store.link.lastCommand?.split(' ')?.getOrNull(1)?.takeIf { it.uppercase() != "APPS" }
                .let { pkg -> store.mergeAppSites(r.body, pkg, now) }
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

/** 등록된 자녀 폰 번호에서 온 "[KidGuard]" 문자만 받아, 보낸 번호로 어느 자녀 것인지 찾는다. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        parts.groupBy { it.originatingAddress.orEmpty() }.forEach { (sender, msgs) ->
            Link.onSms(context, sender, msgs.joinToString("") { it.messageBody.orEmpty() })
        }
    }
}
