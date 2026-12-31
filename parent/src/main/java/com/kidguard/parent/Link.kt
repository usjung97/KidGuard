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
import kidguard.core.Totp
import org.json.JSONArray
import org.json.JSONObject

/** 부모 앱 저장소: 아들 폰 번호, OTP 키, 전송 상태, 주고받은 문자 기록, 마지막 상태. */
class ParentStore private constructor(private val prefs: SharedPreferences) {
    var kidNumber: String
        get() = prefs.getString("kid_number", "")!!
        set(v) = prefs.edit().putString("kid_number", v).apply()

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

    /** 마지막으로 받은 상태 문자와 받은 시각. */
    var lastStatusText: String
        get() = prefs.getString("status_text", "")!!
        set(v) = prefs.edit().putString("status_text", v).apply()
    var lastStatusAt: Long
        get() = prefs.getLong("status_at", 0)
        set(v) = prefs.edit().putLong("status_at", v).apply()
    val lastStatus: KidStatus? get() = KidStatus.parse(lastStatusText)

    data class Entry(val atMs: Long, val outgoing: Boolean, val text: String)

    fun log(): List<Entry> {
        val arr = JSONArray(prefs.getString("log", "[]"))
        return List(arr.length()) { i -> arr.getJSONObject(i).let { Entry(it.getLong("t"), it.getBoolean("o"), it.getString("x")) } }
    }

    @Synchronized
    fun addLog(e: Entry) {
        val list = (log() + e).takeLast(MAX_LOG)
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("t", it.atMs).put("o", it.outgoing).put("x", it.text)) }
        prefs.edit().putString("log", arr.toString()).apply()
    }

    fun clearLog() = prefs.edit().putString("log", "[]").apply()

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
    fun send(context: Context, command: String, forceCode: Boolean = false): String {
        val store = ParentStore.get(context)
        val secret = store.secret ?: return "먼저 설정에서 OTP 키를 넣어 주세요"
        val now = System.currentTimeMillis()
        val plan = ParentLink.plan(secret, now, store.link, command, forceCode)
        if (plan == null) {
            val wait = Totp.STEP_SECONDS * 1000 - now % (Totp.STEP_SECONDS * 1000) + 500
            main.postDelayed({ send(context, command, forceCode) }, wait)
            return "다음 코드가 나오면 ${wait / 1000}초 뒤 자동으로 보냅니다"
        }
        store.link = plan.state
        sms(context, store.kidNumber, plan.message)
        store.addLog(ParentStore.Entry(now, true, plan.message))
        listener?.invoke()
        return "보냄: ${plan.message}"
    }

    /** 아들 폰에서 온 답장 처리. */
    fun onReply(context: Context, text: String) {
        val store = ParentStore.get(context)
        val now = System.currentTimeMillis()
        store.addLog(ParentStore.Entry(now, false, text))
        if (text.contains("폰시각")) { store.lastStatusText = text; store.lastStatusAt = now }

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
