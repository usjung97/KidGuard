package com.kidguard.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import kidguard.core.Base32
import kidguard.core.DomainAllowlist
import kidguard.core.MasterCodes
import kidguard.core.SessionState
import kidguard.core.SmsGate
import kidguard.core.Totp

/**
 * 설정과 상태 저장소.
 *
 * 재부팅 직후 잠금 해제 전에도 문자 명령과 VPN이 동작하도록 기기 보호 저장소(device-protected
 * storage)를 쓴다. 기술 검증용이다: 실제 제품에서는 비밀키를 Android Keystore로 감싸야 한다.
 */
class Store private constructor(private val prefs: SharedPreferences) {

    /** 설정이 바뀔 때 알림 (화면 갱신용). SharedPreferences 는 리스너를 약하게 잡으므로 부르는 쪽이 참조를 들고 있어야 한다. */
    fun listen(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.registerOnSharedPreferenceChangeListener(l)
    fun unlisten(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(l)

    /** OTP 비밀키 (160비트 무작위). 부모 폰의 OTP 앱과 같은 값. */
    var secret: ByteArray?
        get() = prefs.getString(K_SECRET, null)?.let { Base32.decode(it) }
        set(v) = prefs.edit().putString(K_SECRET, v?.let { Base32.encode(it) }).apply()

    /** 자녀 이름 (QR의 계정 이름: 보호자 앱·Google OTP에서 자녀를 구분). 비어 있으면 "자녀 폰". */
    var childName: String
        get() = prefs.getString("child_name", "")!!
        set(v) = prefs.edit().putString("child_name", v.trim()).apply()

    /** 이 폰(자녀 폰)의 번호: 처음 설정 1단계에서 확인. 연결 QR에 넣어 보호자 앱이 따로 입력하지 않게 한다. */
    var ownNumber: String
        get() = prefs.getString("own_number", "")!!
        set(v) = prefs.edit().putString("own_number", v.trim()).apply()

    /** 처음 설정 진행 단계: -1 시작 전, 0~3 그 단계에서 멈춤, 4 끝남. 다시 열면 그 단계로 돌아간다. */
    var setupStep: Int
        get() = prefs.getInt("setup_step", -1)
        set(v) = prefs.edit().putInt("setup_step", v).apply()

    /** 마지막으로 본 유심 구분 값 ([SimWatch]). */
    var simKey: String
        get() = prefs.getString("sim_key", "")!!
        set(v) = prefs.edit().putString("sim_key", v).apply()

    var parentNumbers: List<String>
        get() = prefs.getString(K_PARENTS, "")!!.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = prefs.edit().putString(K_PARENTS, v.joinToString(",")).apply()

    /** 문자 관리 모드 상태 + 이미 쓴 OTP 단계 + 실패 횟수. 재전송 방지에 쓰이므로 즉시 기록한다. */
    var session: SessionState
        get() = SessionState(
            sender = prefs.getString(K_S_SENDER, null),
            untilMs = prefs.getLong(K_S_UNTIL, 0),
            lastUsedStep = prefs.getLong(K_S_STEP, -1),
            failures = prefs.getInt(K_S_FAILS, 0),
            lockoutUntilMs = prefs.getLong(K_S_LOCKOUT, 0),
            viaMaster = prefs.getBoolean(K_S_VIA_MASTER, false),
            masterFailures = prefs.getInt(K_M_FAILS, 0),
            masterLockoutUntilMs = prefs.getLong(K_M_LOCKOUT, 0),
        )
        @SuppressLint("ApplySharedPref")
        set(v) {
            prefs.edit().putString(K_S_SENDER, v.sender).putLong(K_S_UNTIL, v.untilMs)
                .putLong(K_S_STEP, v.lastUsedStep).putInt(K_S_FAILS, v.failures)
                .putLong(K_S_LOCKOUT, v.lockoutUntilMs).putBoolean(K_S_VIA_MASTER, v.viaMaster)
                .putInt(K_M_FAILS, v.masterFailures).putLong(K_M_LOCKOUT, v.masterLockoutUntilMs).commit()
        }

    /** 인터넷 전체 허용(OPEN)이 끝나는 시각(ms). 0 이면 닫힘. */
    var openUntil by long(K_OPEN_UNTIL)
    /** 시간제한을 잠시 푸는(BONUS) 끝 시각(ms). */
    var bonusUntil by long(K_BONUS_UNTIL)
    /** 즉시 잠금(PAUSE) 끝 시각(ms). */
    var pauseUntil by long(K_PAUSE_UNTIL)

    /** 검증 항목: Always-on VPN 락다운을 켤지. 기본은 꺼 둔다(README의 검증 2-3 참고). */
    var lockdown: Boolean
        get() = prefs.getBoolean(K_LOCKDOWN, false)
        set(v) = prefs.edit().putBoolean(K_LOCKDOWN, v).apply()

    var upstreamDns: String
        get() = prefs.getString(K_UPSTREAM, "8.8.8.8")!!
        set(v) = prefs.edit().putString(K_UPSTREAM, v).apply()

    /** 시간제한 규칙 원문 (kidguard.core.TimeRuleParser 형식). */
    var rulesText: String
        get() = prefs.getString(K_RULES, DEFAULT_RULES)!!
        set(v) = prefs.edit().putString(K_RULES, v).apply()

    /** 매일 상태 보고 문자를 보낼 시각(0시부터 분). -1 이면 보내지 않음. */
    var reportMinute: Int
        get() = prefs.getInt(K_REPORT, 21 * 60)
        set(v) = prefs.edit().putInt(K_REPORT, v).apply()

    /** 시간제한 판단 결과: 인터넷 전부 차단 중인지 (VPN이 읽음). */
    var internetBlocked: Boolean
        get() = prefs.getBoolean(K_NET_BLOCKED, false)
        set(v) = prefs.edit().putBoolean(K_NET_BLOCKED, v).apply()

    /** 시간제한 판단 결과: 기기 전체 잠금 중인지 (잠금 화면이 읽음). */
    var deviceLocked: Boolean
        get() = prefs.getBoolean(K_DEVICE_LOCKED, false)
        set(v) = prefs.edit().putBoolean(K_DEVICE_LOCKED, v).apply()

    /** 이 앱이 정지시킨 앱들 (규칙이 바뀌면 풀어 주기 위해 기억). */
    var suspendedByUs: Set<String>
        get() = prefs.getStringSet(K_SUSPENDED, emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet(K_SUSPENDED, v).apply()

    /** 마지막 판단 요약 (상태 문자, 잠금 화면에 표시). */
    var lastDecisionText: String
        get() = prefs.getString(K_DECISION, "")!!
        set(v) = prefs.edit().putString(K_DECISION, v).apply()

    /** 폰 앞에서 OTP 코드로 부모 설정을 연다. 문자와 같은 "이미 쓴 코드"·실패 횟수를 공유한다. */
    fun checkLocalCode(code: String, now: Long = System.currentTimeMillis()): CodeResult {
        val key = secret ?: return CodeResult.WRONG
        val s = session
        if (now < s.lockoutUntilMs) return CodeResult.LOCKED_OUT
        // 폰 앞에서는 문자 지연이 없으므로 앞뒤 1단계(±30초)만 허용
        val step = Totp.verify(key, code, now, s.lastUsedStep, 1, 1)
        session = when {
            step != null -> s.copy(lastUsedStep = step, failures = 0)
            s.failures + 1 >= SmsGate.MAX_FAILURES -> s.copy(failures = 0, lockoutUntilMs = now + SmsGate.LOCKOUT_MS)
            else -> s.copy(failures = s.failures + 1)
        }
        return if (step != null) CodeResult.OK else CodeResult.WRONG
    }

    enum class CodeResult { OK, WRONG, LOCKED_OUT }

    /**
     * 새로 만든 OTP 키 (아직 부모 OTP 앱에 등록 확인 전). 확인되면 [secret] 을 대신한다.
     * 확인 전까지는 이전 키가 계속 유효하므로, 중간에 자리를 비워도 아이가 키를 가로챌 수 없다.
     */
    var pendingSecret: ByteArray?
        get() = prefs.getString(K_PENDING, null)?.let { Base32.decode(it) }
        set(v) = prefs.edit().putString(K_PENDING, v?.let { Base32.encode(it) }).apply()

    /** 부모 OTP 앱에 나온 코드로 새 키 등록을 확인한다. */
    fun confirmPending(code: String, now: Long = System.currentTimeMillis()): CodeResult {
        val key = pendingSecret ?: return CodeResult.WRONG
        val s = session
        if (now < s.lockoutUntilMs) return CodeResult.LOCKED_OUT
        val step = Totp.verify(key, code, now, -1, 1, 1)
        if (step == null) {
            session = if (s.failures + 1 >= SmsGate.MAX_FAILURES) s.copy(failures = 0, lockoutUntilMs = now + SmsGate.LOCKOUT_MS)
            else s.copy(failures = s.failures + 1)
            return CodeResult.WRONG
        }
        secret = key
        pendingSecret = null
        session = s.copy(sender = null, untilMs = 0, viaMaster = false, lastUsedStep = step, failures = 0) // 새 키: 관리 모드는 닫고 이 코드는 사용 처리
        resetLinkCheck() // 새 키로는 아직 제어가 확인되지 않았다
        return CodeResult.OK
    }

    /**
     * 보호자 폰 제어 확인: 이 연결 키로 보호자 명령을 받았는지(문자·인터넷), 보호자 앱이 답장을 받았는지(LINK OK).
     * 처음 설정의 '보호 시작'은 양쪽이 확인된 뒤에 권한다.
     */
    data class LinkCheck(val cmdSms: Boolean, val cmdNet: Boolean, val replySms: Boolean, val replyNet: Boolean) {
        /** 명령과 답장이 한 번이라도 오갔다 (LINK OK 를 받았다는 것 자체가 명령이 닿았다는 뜻). */
        val verified get() = replySms || replyNet
        /** 인터넷이 없을 때도 되는지: 문자로 명령을 받고 문자 답장이 보호자 앱에 닿았다. */
        val smsVerified get() = cmdSms && replySms
        val netVerified get() = cmdNet && replyNet
    }

    val linkCheck: LinkCheck get() = LinkCheck(prefs.getBoolean("lc_cmd_sms", false), prefs.getBoolean("lc_cmd_net", false),
        prefs.getBoolean("lc_reply_sms", false), prefs.getBoolean("lc_reply_net", false))

    fun noteLinkCommand(net: Boolean) { prefs.edit().putBoolean(if (net) "lc_cmd_net" else "lc_cmd_sms", true).apply() }
    fun noteLinkReply(net: Boolean) { prefs.edit().putBoolean(if (net) "lc_reply_net" else "lc_reply_sms", true).apply() }
    fun resetLinkCheck() { prefs.edit().remove("lc_cmd_sms").remove("lc_cmd_net").remove("lc_reply_sms").remove("lc_reply_net").apply() }

    /** VPN 필터에서 뺄 앱 (금융 앱, 삼성페이 등). */
    var exemptApps: Set<String>
        get() = prefs.getStringSet(K_EXEMPT, emptySet())!!.toSortedSet()
        set(v) = prefs.edit().putStringSet(K_EXEMPT, v).apply()

    /** 보호 기능 일시 해제가 끝나는 시각(ms). 0 이면 보호 중, [SUSPEND_FOREVER] 면 다시 켤 때까지. */
    var suspendUntil by long(K_SUSPEND_UNTIL)
    fun isSuspended(now: Long = System.currentTimeMillis()) = suspendUntil > now

    // --- 보호자 연결 복구 (연결 키 분실) ---
    /** 복구로 새로 연결할 수 있게 되는 시각(ms). 0 이면 요청 없음. */
    var recoveryReadyAt by long(K_RECOVERY_READY)
    /** 복구 창이 닫히는 시각(ms). */
    var recoveryUntil by long(K_RECOVERY_UNTIL)
    /** 요청 종류 (RecoveryWindow.Kind.word). 없으면 연결 복구 (예전 버전). */
    var recoveryKind: String?
        get() = prefs.getString(K_RECOVERY_KIND, null)
        set(v) = prefs.edit().putString(K_RECOVERY_KIND, v).apply()

    // --- 받은 명령 기록 (KG 문자만, 코드는 가려서) ---
    data class CommandEntry(val atMs: Long, val from: String, val text: String, val result: String, val ok: Boolean)

    fun commandLog(): List<CommandEntry> {
        val arr = org.json.JSONArray(prefs.getString(K_CMD_LOG, "[]"))
        return List(arr.length()) { i ->
            arr.getJSONObject(i).let { CommandEntry(it.getLong("t"), it.getString("f"), it.getString("x"), it.getString("r"), it.getBoolean("ok")) }
        }
    }

    /** Store 는 부를 때마다 새로 만들어지므로 모든 인스턴스가 같은 잠금을 쓴다 (알림 스레드와 동시에 쓸 때 기록이 사라지지 않게). */
    fun addCommandLog(e: CommandEntry) = synchronized(LOG_LOCK) {
        val arr = org.json.JSONArray()
        (commandLog() + e).takeLast(50).forEach {
            arr.put(org.json.JSONObject().put("t", it.atMs).put("f", it.from).put("x", it.text).put("r", it.result).put("ok", it.ok))
        }
        prefs.edit().putString(K_CMD_LOG, arr.toString()).apply()
    }

    /** 계정 추가 허용이 끝나는 시각(ms). 삼성페이용 삼성 계정 등록 때만 잠시 연다. */
    var accountsUntil by long(K_ACCOUNTS_UNTIL)

    // --- 마스터키 이메일 ---
    /** 마스터키를 받을 부모 이메일. */
    var mailTo by str(K_MAIL_TO)
    /** 보내는 Gmail 주소 (이 용도 전용 계정 권장). */
    var smtpUser by str(K_SMTP_USER)
    /** 보내는 계정의 앱 비밀번호. 검증용으로 그대로 저장한다 (제품에서는 Keystore로 감쌀 것). */
    var smtpPassword by str(K_SMTP_PASS)
    var smtpHost: String
        get() = prefs.getString(K_SMTP_HOST, "smtp.gmail.com")!!
        set(v) = prefs.edit().putString(K_SMTP_HOST, v).apply()
    var smtpPort: Int
        get() = prefs.getInt(K_SMTP_PORT, 465)
        set(v) = prefs.edit().putInt(K_SMTP_PORT, v).apply()

    /** 남은 1회용 마스터키 (해시만 저장). 없으면 null. */
    var master: MasterCodes.Book?
        get() {
            val salt = prefs.getString(K_M_SALT, null) ?: return null
            val hashes = prefs.getString(K_M_HASHES, "")!!.split(',').filter { it.isNotEmpty() }
            return MasterCodes.Book(Base32.decode(salt) ?: return null, hashes)
        }
        @SuppressLint("ApplySharedPref") // 쓴 코드는 바로 지워야 하므로 즉시 기록
        set(v) {
            if (v == null) prefs.edit().remove(K_M_SALT).remove(K_M_HASHES).commit()
            else prefs.edit().putString(K_M_SALT, Base32.encode(v.salt)).putString(K_M_HASHES, v.hashes.joinToString(",")).commit()
        }

    val masterRemaining get() = master?.remaining ?: 0

    /** 새로 만든 비상 코드 (6자리 숫자) 저장. */
    fun saveNewMaster(book: MasterCodes.Book) { master = book; prefs.edit().putBoolean("master_legacy", false).apply() }

    /**
     * 남은 비상 코드가 예전 10자리 영문·숫자 코드인지 (업데이트 전에 만든 코드). 입력칸을 영문 자판으로 보여 준다.
     * 새 코드를 만든 적이 없고 예전 코드가 남아 있으면 예전 코드다.
     */
    val masterLegacy: Boolean get() = prefs.getBoolean("master_legacy", master != null)

    /** 폰 화면에서 마스터키를 넣었을 때. 맞으면 그 코드를 지운다. */
    fun useMasterLocally(input: String, now: Long = System.currentTimeMillis()): CodeResult {
        val s = session
        if (now < s.masterLockoutUntilMs) return CodeResult.LOCKED_OUT
        val book = master
        val idx = book?.let { MasterCodes.match(input, it) }
        if (idx == null) {
            val fails = s.masterFailures + 1
            session = if (fails >= SmsGate.MASTER_MAX_FAILURES) s.copy(masterFailures = 0, masterLockoutUntilMs = now + SmsGate.MASTER_LOCKOUT_MS)
            else s.copy(masterFailures = fails)
            return CodeResult.WRONG
        }
        master = book.without(idx)
        session = s.copy(masterFailures = 0)
        return CodeResult.OK
    }

    fun allowlist(): DomainAllowlist =
        DomainAllowlist(prefs.getStringSet(K_ALLOW, null) ?: DEFAULT_ALLOW)

    fun saveAllowlist(list: DomainAllowlist) {
        prefs.edit().putStringSet(K_ALLOW, list.all).apply()
        allowlistVersion++
    }

    /** 공통 목록 + 앱별 허용 사이트 (앱별은 "패키지=도메인,…" 줄로 저장). 예전 버전의 목록은 그대로 공통 목록. */
    fun siteRules(): kidguard.core.SiteRules = kidguard.core.SiteRules.parseApps(allowlist(), prefs.getString("app_sites", "")!!)

    fun saveAppSites(rules: kidguard.core.SiteRules) {
        prefs.edit().putString("app_sites", rules.appsText()).apply()
        allowlistVersion++
    }

    fun isOpen(now: Long = System.currentTimeMillis()) = openUntil > now
    val isConfigured get() = secret != null && parentNumbers.isNotEmpty()

    /**
     * 보호 모드 선택 ([MODE_LIGHT], [MODE_LIGHT_RELEASED], 또는 ""). 관리 권한이 있으면 이 값과 상관없이 강한 모드다 ([Protection.of]).
     * 관리 권한 없이 처음 설정에서 "가벼운 모드로 설정"을 고르면 [MODE_LIGHT].
     */
    var mode: String
        get() = prefs.getString("protection_mode", "")!!
        set(v) = prefs.edit().putString("protection_mode", v).apply()

    /** 가벼운 모드: 마지막으로 확인한 켜진 권한 ([Watchdog] 이 비교해 꺼진 것을 알린다). null 이면 아직 확인 전. */
    var lightGranted: Set<kidguard.core.LightPermissions.Key>?
        get() = prefs.getStringSet("light_granted", null)?.mapNotNull { n -> kidguard.core.LightPermissions.Key.entries.firstOrNull { it.name == n } }?.toSet()
        set(v) = prefs.edit().putStringSet("light_granted", v?.map { it.name }?.toSet()).apply()

    /** QR 로 관리 권한을 막 등록함: 다음에 앱을 열면 처음 설정으로 바로 간다 (QrSetup). */
    var continueSetup: Boolean
        get() = prefs.getBoolean(K_CONTINUE_SETUP, false)
        set(v) = prefs.edit().putBoolean(K_CONTINUE_SETUP, v).apply()

    private fun str(key: String) = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getString(key, "")!!
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) =
            prefs.edit().putString(key, value).apply()
    }

    private fun long(key: String) = object : kotlin.properties.ReadWriteProperty<Any?, Long> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getLong(key, 0)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Long) =
            prefs.edit().putLong(key, value).apply()
    }

    companion object {
        private const val K_SECRET = "secret"
        private const val K_PARENTS = "parents"
        private const val K_S_SENDER = "session_sender"
        private const val K_S_UNTIL = "session_until"
        private const val K_S_STEP = "otp_last_step"
        private const val K_S_FAILS = "otp_failures"
        private const val K_S_LOCKOUT = "otp_lockout"
        private const val K_S_VIA_MASTER = "session_via_master"
        private const val K_M_FAILS = "master_failures"
        private const val K_M_LOCKOUT = "master_lockout"
        private const val K_M_SALT = "master_salt"
        private const val K_EXEMPT = "exempt_apps"
        private const val K_ACCOUNTS_UNTIL = "accounts_until"
        private const val K_SUSPEND_UNTIL = "suspend_until"
        private const val K_RECOVERY_READY = "recovery_ready"
        private const val K_RECOVERY_UNTIL = "recovery_until"
        private const val K_RECOVERY_KIND = "recovery_kind"
        private const val K_CMD_LOG = "command_log"
        const val SUSPEND_FOREVER = Long.MAX_VALUE
        const val MODE_LIGHT = "light"
        /** 가벼운 모드에서 완전 해제함: 필터·규칙을 다시 켜지 않는다. */
        const val MODE_LIGHT_RELEASED = "light-released"
        private const val K_MAIL_TO = "mail_to"
        private const val K_SMTP_USER = "smtp_user"
        private const val K_SMTP_PASS = "smtp_pass"
        private const val K_SMTP_HOST = "smtp_host"
        private const val K_SMTP_PORT = "smtp_port"
        private const val K_M_HASHES = "master_hashes"
        private const val K_PENDING = "pending_secret"
        private const val K_OPEN_UNTIL = "open_until"
        private const val K_BONUS_UNTIL = "bonus_until"
        private const val K_PAUSE_UNTIL = "pause_until"
        private const val K_LOCKDOWN = "lockdown"
        private const val K_UPSTREAM = "upstream_dns"
        private const val K_ALLOW = "allowlist"
        private const val K_RULES = "rules"
        private const val K_REPORT = "report_minute"
        private const val K_NET_BLOCKED = "net_blocked"
        private const val K_DEVICE_LOCKED = "device_locked"
        private const val K_SUSPENDED = "suspended"
        private const val K_DECISION = "decision"
        private const val K_CONTINUE_SETUP = "continue_setup"

        private val LOG_LOCK = Any()

        /** 검증용 기본 허용목록. */
        val DEFAULT_ALLOW = setOf("ebs.co.kr", "ebsi.co.kr")

        val DEFAULT_RULES = """
            # 예시 규칙입니다. 필요에 맞게 고치세요.
            # DEVICE   <요일> <시간>          기기 전체 잠금 (전화만 가능)
            # INTERNET <요일> <시간>          인터넷 전부 차단
            # APPS     <패키지,...> <요일> <시간>   그 시간에 앱 정지
            # LIMIT    <패키지,...> <하루 분>       여러 앱 합쳐 하루 사용량
            DEVICE 일-목 23:00-07:00
            DEVICE 금,토 23:30-08:00
        """.trimIndent()

        /** VPN 서비스가 허용목록을 다시 읽어야 하는지 알 수 있게 바뀔 때마다 증가. */
        @Volatile var allowlistVersion = 0

        fun get(context: Context): Store {
            val dp = context.applicationContext.createDeviceProtectedStorageContext()
            return Store(dp.getSharedPreferences("kidguard", Context.MODE_PRIVATE))
        }
    }
}
