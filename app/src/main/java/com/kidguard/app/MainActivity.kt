package com.kidguard.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.kidguard.ui.ButtonStyle
import com.kidguard.ui.Dialogs
import com.kidguard.ui.Navigator
import com.kidguard.ui.Navigator.Screen
import com.kidguard.ui.Palette
import com.kidguard.ui.PermissionHelp
import com.kidguard.ui.RuleEditor
import com.kidguard.ui.Tone
import com.kidguard.ui.Ui
import com.kidguard.ui.ruleList
import kidguard.core.Base32
import kidguard.core.Domains
import kidguard.core.MasterCodes
import kidguard.core.MasterMail
import kidguard.core.RuleBook
import kidguard.core.RuleText
import kidguard.core.SmtpClient
import kidguard.core.Totp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 자녀 폰 화면.
 *  - 첫 화면: 누구나 볼 수 있는 상태, "보호자 설정"(6자리 코드), "보호자 휴대폰을 쓸 수 없을 때"(비상 코드)
 *  - 처음 설정: 4단계 안내 (보호자 연락처 → 보호자 휴대폰 연결 → 비상 마스터키 → 보호 시작)
 *  - 보호자 설정: 목적별 메뉴. 코드를 넣으면 10분 동안 열리고, 화면을 떠나면 닫힌다.
 */
class MainActivity : Activity() {
    lateinit var store: Store
    /** 지금 모드의 정책 (가벼운 모드를 고르면 바뀌므로 매번 새로 본다). */
    val policy: Protection get() = Protection.of(this)
    lateinit var ui: Ui
    lateinit var nav: Navigator

    private val handler = Handler(Looper.getMainLooper())
    private var guardianOpen = false
    /** 설정 앱 등 우리가 연 화면에 다녀오는 중이면 보호자 설정을 닫지 않는다. */
    private var expectingReturn = false
    /** 화면에 보이는 동안만 메모리에 두는 마스터키 원문 (메일 다시 보내기용). */
    internal var shownCodes: List<String> = emptyList()
    private val autoLock = Runnable { closeGuardian("보호자 설정을 자동으로 닫았습니다") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        ui = Ui(this)
        nav = Navigator(this, ui)
        nav.onNavigate = { if (guardianOpen) bumpGuardianTimer() }
        // 연결 키(QR)와 비상 코드가 화면에 나오므로 화면 캡처·최근 앱 미리보기를 막는다.
        window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(nav.root)
        // adb 등록 직후에도 문자 권한을 바로 갖게 (처음 설정 2단계의 연결 시험 전에)
        if (policy.isDeviceOwner && PermissionHelp.smsMissing(this)) policy.grantRuntimePermissions()
        nav.setRoot(homeScreen())
    }

    /** 이 화면을 연 뒤 처음 설정으로 한 번 보냈는지 (돌아올 때마다 다시 보내지 않게). */
    private var autoSetupShown = false

    /**
     * 관리 권한은 있는데 처음 설정 전이면 첫 화면을 거치지 않고 처음 설정 1단계로.
     * QR 등록 뒤(QrSetup)뿐 아니라 아이콘으로 열었을 때도 같다.
     */
    internal fun continueAfterQr() {
        if (store.continueSetup) { store.continueSetup = false; QrSetup.dismiss(this) }
        if (autoSetupShown || store.isConfigured || !policy.isDeviceOwner || nav.depth > 1) return
        autoSetupShown = true
        resumeSetup()
    }

    /** 처음 설정 중 연결만 다시: 새 QR로 2단계부터. 관리 권한 등록은 다시 하지 않는다. */
    private fun relinkDuringSetup() {
        Dialogs.confirm(this, "연결만 다시 하기", "새 QR을 만들어 2단계부터 다시 합니다. 보호자 앱(연결 다시 하기)과 Google OTP 모두 새 QR로 다시 찍어야 합니다. 관리 권한은 그대로입니다.", "다시 하기") {
            store.pendingSecret = Totp.newSecret(); nav.home(); nav.push(setupLink(first = true))
        }
    }

    /** 처음 설정을 멈춘 단계부터 이어서. 2단계는 같은 QR(키를 새로 만들지 않음), 3단계는 비상 코드를 새로 만든다. */
    internal fun resumeSetup() {
        // 관리 권한이 없으면 먼저 모드를 고른다: 가벼운 모드(Family Link와 함께) 또는 관리 권한 등록
        if (!policy.isActive) { nav.push(modeChoiceScreen()); return }
        when (store.setupStep) {
            1 -> nav.push(setupLink(first = true))
            2 -> { if (shownCodes.isEmpty()) { val (codes, book) = MasterCodes.generate(); store.saveNewMaster(book); shownCodes = codes }; nav.push(setupMaster()) }
            3 -> nav.push(setupStart())
            else -> nav.push(setupContacts())
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        nav.refresh(force = true)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (!nav.back()) super.onBackPressed() }

    override fun onResume() {
        super.onResume()
        expectingReturn = false
        nav.refresh()
        continueAfterQr()
        // 문자 명령(보호 다시 켜기, 인터넷 열기 등)이나 알람으로 상태가 바뀌면 열려 있는 화면에 바로 반영한다
        store.listen(storeListener)
        Remote.start(this)
        Watchdog.check(this) // 가벼운 모드: 설정에서 권한을 바꾸고 돌아왔을 수 있다
        handler.postDelayed(periodicRefresh, REFRESH_MS)
    }

    /** 설정이 바뀌면 잠깐 모았다가 한 번만 다시 그린다 (명령 하나가 여러 값을 바꾸므로). */
    private val storeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        handler.removeCallbacks(refreshNow); handler.postDelayed(refreshNow, 300)
    }
    private val refreshNow = Runnable { nav.refresh() }

    /** 시간이 지나 바뀌는 것(일시 해제 종료, 인터넷 허용 시간, VPN 상태)을 위해 주기적으로도 다시 그린다. */
    private val periodicRefresh = object : Runnable {
        override fun run() { nav.refresh(); handler.postDelayed(this, REFRESH_MS) }
    }

    override fun onPause() {
        super.onPause()
        store.unlisten(storeListener)
        handler.removeCallbacks(refreshNow); handler.removeCallbacks(periodicRefresh)
        if (!expectingReturn && guardianOpen) closeGuardian(null)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) InternetGate.apply(this)
        if (requestCode == REQ_VPN && startAfterVpn) { startAfterVpn = false; startProtection() }
        nav.refresh(force = true)
    }

    /** 가벼운 모드 '보호 시작': VPN 허용 창에서 돌아오면 이어서 시작한다. */
    private var startAfterVpn = false

    /** 다른 화면(설정 앱 등)을 열되 보호자 설정은 열어 둔다. */
    fun openExternal(intent: Intent, request: Int? = null) {
        expectingReturn = true
        if (request != null) startActivityForResult(intent, request) else startActivity(intent)
    }

    // ================= 첫 화면 =================

    internal fun homeScreen(): Screen = Screen("KidGuard", "이 휴대폰은 보호자가 관리합니다") {
        val s = state()
        addView(ui.hero(s.title, s.subtitle, s.tone, s.emoji))
        addSetupWarnings(this)
        addRecoveryStatus(this)

        if (!store.isConfigured) {
            addView(ui.card {
                addView(ui.heading("처음 설정"))
                addView(ui.body("보호자가 이 휴대폰에서 직접 설정합니다. 보호자 휴대폰도 함께 준비해 주세요. 4단계, 약 5분 걸립니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
                addView(ui.button(if (store.setupStep in 0..3) "처음 설정 이어서 하기 (${store.setupStep + 1}/4단계)" else "처음 설정 시작") { resumeSetup() })
            })
            addVersionFooter(this)
            return@Screen
        }

        if (store.setupStep in 0..3) addView(ui.card {
            background = ui.rounded(Tone.DANGER.bg, 16)
            addView(ui.text("⛔  아직 보호가 켜지지 않았습니다 (${store.setupStep + 1}/4단계)", 17f, Tone.DANGER.fg, bold = true))
            addView(ui.body(if (store.setupStep <= 2) "비상 마스터키를 보관하고 '보호 시작'까지 해야 사이트 필터와 제한이 켜집니다." else "'보호 시작'을 눌러야 사이트 필터와 제한이 켜집니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
            addView(ui.button("이어서 하기") { resumeSetup() })
        })
        addView(ui.sectionLabel("지금 상태"))
        addView(ui.card {
            policy.mode?.let { addView(ui.fact("모드", "${it.label} (${it.detail})")) }
            addView(ui.fact("인터넷", internetText()))
            addView(ui.fact("사용 시간", store.lastDecisionText.ifEmpty { "제한 없음" }))
            addView(ui.fact("규칙", "${RuleBook.rules(store.rulesText).size}개"))
            addView(ui.fact("보호자", "${store.parentNumbers.size}명 연결됨"))
            addView(ui.fact("보호자 문자", lastCommandText()))
            addView(ui.fact("인터넷 제어", Remote.stateText()))
            addView(ui.fact("앱 버전", com.kidguard.ui.AppUpdater.installedVersionName(this@MainActivity)))
        })

        if (store.parentNumbers.isNotEmpty()) {
            addView(ui.sectionLabel("보호자 연락처"))
            addView(ui.listCard(store.parentNumbers.mapIndexed { i, n ->
                ui.row(if (store.parentNumbers.size > 1) "보호자 ${i + 1}" else "보호자", kidguard.core.PhoneNumbers.format(n), "전화 걸기", "📞", Tone.SUCCESS, Palette.PRIMARY) {
                    openExternal(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + kidguard.core.PhoneNumbers.normalize(n))))
                }
            }))
        }

        addView(ui.sectionLabel("보호자"))
        addView(ui.listCard(listOf(
            ui.row("보호자 설정", "보호자 앱의 6자리 코드로 엽니다", null, "🔐") { askGuardianCode() },
            ui.row("보호자 휴대폰을 쓸 수 없을 때", "보호자에게 받은 비상 코드로 잠시 풀기", null, "🆘", Tone.WARNING) {
                nav.push(emergencyScreen())
            },
        )))
        addView(ui.caption("사용 시간이나 사이트에 대한 문의는 보호자에게 해 주세요.").apply { setPadding(ui.dp(4), ui.dp(16), 0, 0) })
        addVersionFooter(this)
    }

    /** 첫 화면 맨 아래: 앱 버전 (처음 설정 전에도 보인다). */
    private fun addVersionFooter(target: LinearLayout) {
        target.addView(ui.caption("KidGuard 버전 ${com.kidguard.ui.AppUpdater.installedVersionName(this@MainActivity)}").apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(20), 0, ui.dp(4))
        })
    }

    data class State(val title: String, val subtitle: String, val tone: Tone, val emoji: String, val short: String)

    /** 관리 권한·문자 권한이 없으면 첫 화면 위쪽에 안내 카드. */
    private fun addSetupWarnings(target: LinearLayout) {
        if (!policy.isActive) target.addView(ui.card {
            background = ui.rounded(Tone.DANGER.bg, 16)
            addView(ui.text("🛠️  관리 권한이 없습니다", 17f, Tone.DANGER.fg, bold = true))
            addView(ui.body("한 번 등록해야 보호 기능을 쓸 수 있습니다. 공장 초기화 후 QR로 등록(권장)하거나, PC(adb)로 등록합니다. " +
                "Family Link로 감독되는 계정을 쓰는 폰은 관리 권한을 둘 수 없으니 '가벼운 모드'로 설정하세요.").apply { setPadding(0, ui.dp(6), 0, 0) })
            addView(ui.buttons(
                ui.button("관리 권한 등록 방법") { nav.push(ownerGuideScreen()) },
                ui.button("가벼운 모드", ButtonStyle.SECONDARY) { nav.push(modeChoiceScreen()) },
            ))
        })
        if (Protection.isLight(this@MainActivity)) addLightWarning(target)
        if (store.isConfigured && !SimWatch.hasSim(this@MainActivity)) target.addView(ui.notice("유심이 없습니다. 보호자 문자 명령을 받을 수 없고, 인터넷이 있을 때만 제어됩니다.", Tone.DANGER, "📵"))
        if (store.isConfigured && policy.isDeviceOwner && !UsageReader.hasAccess(this@MainActivity)) target.addView(ui.card {
            background = ui.rounded(Tone.DANGER.bg, 16)
            addView(ui.text("📊  사용 시간 측정 권한이 없습니다", 17f, Tone.DANGER.fg, bold = true))
            addView(ui.body("앱 하루 사용 시간 규칙이 동작하지 않습니다. 설정에서 KidGuard를 켜 주세요.").apply { setPadding(0, ui.dp(6), 0, 0) })
            addView(ui.button("사용 시간 측정 권한 켜기") { openExternal(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) })
        })
        if (PermissionHelp.smsMissing(this@MainActivity)) target.addView(PermissionHelp.card(ui, this@MainActivity,
            "보호자의 명령 문자를 받고 답장하려면 필요합니다. 관리 권한을 등록하고 '보호 시작'을 누르면 자동으로 허용됩니다.", REQ_SMS) { openExternal(it) })
    }

    /** 마지막으로 받은 보호자 명령 문자 (연결 문제를 찾을 때). */
    private fun lastCommandText(): String {
        val e = store.commandLog().lastOrNull() ?: return "아직 없음"
        val ago = (System.currentTimeMillis() - e.atMs) / 60_000
        val whenText = when { ago < 1 -> "방금"; ago < 60 -> "${ago}분 전"; ago < 1440 -> "${ago / 60}시간 전"; else -> "${ago / 1440}일 전" }
        return "$whenText · ${if (e.ok) "처리함" else e.result.substringBefore(':').ifEmpty { "처리 못함" }}"
    }

    /** 보호자 연결 복구 창 (문자 RECOVER, 또는 비상 코드로 시작한 새 연결을 마치지 않았을 때). */
    private fun addRecoveryStatus(target: LinearLayout) {
        if (Recovery.phase(this) != Recovery.Phase.READY) return
        target.addView(ui.card {
            background = ui.rounded(Tone.WARNING.bg, 16)
            addView(ui.text("🔁  보호자 연결 복구", 17f, Tone.WARNING.fg, bold = true))
            addView(ui.body("${Recovery.untilText(this@MainActivity)}까지 보호자 코드 없이 새 보호자 앱을 연결할 수 있습니다. 보호자가 직접 해 주세요.").apply { setPadding(0, ui.dp(6), 0, 0) })
            addView(ui.button("새 보호자 앱 연결") { nav.push(emergencyNumbersScreen()) })
        })
    }

    fun state(): State {
        val now = System.currentTimeMillis()
        return when {
            !store.isConfigured -> State("처음 설정이 필요합니다", "보호자가 직접 설정해 주세요", Tone.INFO, "👋", "설정 전")
            !policy.isActive -> State("보호 꺼짐", "아래 안내대로 설정을 마쳐 주세요", Tone.NEUTRAL, "⚪", "꺼짐")
            store.setupStep in 0..3 -> State("보호 시작 전", "처음 설정의 '보호 시작'까지 마쳐 주세요", Tone.DANGER, "⛔", "보호 시작 전")
            store.isSuspended(now) -> State("보호 일시 해제 중", if (store.suspendUntil == Store.SUSPEND_FOREVER) "보호자가 다시 켤 때까지" else "${suspendText()} · 그때 자동으로 켜집니다", Tone.WARNING, "⏸️", "일시 해제")
            store.deviceLocked -> State("지금은 사용 제한 시간", store.lastDecisionText, Tone.WARNING, "🔒", "보호 중")
            store.isOpen(now) -> State("보호 중 · 인터넷 전체 허용", "${minutesLeft(store.openUntil)}분 남음", Tone.INFO, "🌐", "보호 중")
            FilterVpnService.running == null -> State("사이트 필터가 꺼져 있습니다",
                if (Protection.isLight(this)) "아래 '권한 받기'에서 VPN 연결을 다시 허용해 주세요 (보호자에게 알렸습니다)" else "보호자 설정 → 보호 상태에서 다시 적용해 주세요", Tone.WARNING, "⚠️", "필터 꺼짐")
            Protection.isLight(this) && kidguard.core.LightPermissions.missing(LightState.granted(this)).any { it.required } ->
                State("보호 중 · 권한이 빠졌습니다", "일부 기능이 동작하지 않습니다. 아래 '권한 받기'를 봐 주세요", Tone.WARNING, "⚠️", "권한 빠짐")
            else -> State("보호 중", "허용된 사이트만 열립니다", Tone.SUCCESS, "🛡️", "보호 중")
        }
    }

    private fun suspendText() = if (store.suspendUntil == Store.SUSPEND_FOREVER) "다시 켤 때까지" else "${hhmm(store.suspendUntil)}까지"

    private fun internetText(): String = when {
        store.isSuspended() -> "제한 없음 (일시 해제)"
        store.isOpen() -> "전체 허용 (${minutesLeft(store.openUntil)}분 남음)"
        store.internetBlocked -> "모두 차단 (사용 시간 규칙)"
        else -> "허용 사이트만 (${store.allowlist().all.size}개)"
    }

    // ================= 보호자 설정 열기·닫기 =================

    private fun askGuardianCode() {
        Dialogs.code(this, "보호자 설정 열기", "보호자 앱(또는 Google OTP)에 보이는 6자리 코드를 넣어 주세요.") { code ->
            when (store.checkLocalCode(code)) {
                Store.CodeResult.OK -> { guardianOpen = true; bumpGuardianTimer(); nav.push(guardianMenu()) }
                Store.CodeResult.WRONG -> Dialogs.info(this, "코드가 맞지 않습니다", "보호자 앱의 새 코드로 다시 해 보세요.\n5번 틀리면 30분 동안 입력할 수 없습니다.")
                Store.CodeResult.LOCKED_OUT -> Dialogs.info(this, "잠시 후 다시 시도하세요", "코드를 여러 번 틀려 30분 동안 입력할 수 없습니다.")
            }
        }
    }

    private fun bumpGuardianTimer() {
        handler.removeCallbacks(autoLock)
        handler.postDelayed(autoLock, 10 * 60_000L)
    }

    private fun closeGuardian(message: String?) {
        guardianOpen = false
        shownCodes = emptyList()
        handler.removeCallbacks(autoLock)
        nav.home()
        message?.let { Dialogs.toast(this, it) }
    }

    /** 보호자 설정이 열려 있을 때만 화면 이동. */
    private fun guarded(screen: () -> Screen) {
        if (guardianOpen) nav.push(screen()) else askGuardianCode()
    }

    // ================= 처음 설정 (4단계) =================

    private val steps get() = listOf("보호자 연락처", "보호자 휴대폰 연결", "비상 마스터키", if (Protection.isLight(this)) "권한 받기·보호 시작" else "보호 시작")

    internal fun setupContacts(): Screen = Screen("처음 설정", autoRefresh = false) {
        addView(ui.steps(0, steps))
        if (policy.isDeviceOwner) policy.grantRuntimePermissions()
        if (PermissionHelp.smsMissing(this@MainActivity)) addView(PermissionHelp.card(ui, this@MainActivity,
            "문자 권한이 없어 보호자 명령을 받을 수 없습니다. 허용한 뒤 다음으로 가세요 (관리 권한이 있으면 자동으로 허용됩니다).", REQ_SMS) { openExternal(it) })
        if (!SimWatch.hasSim(this@MainActivity)) addView(ui.notice("유심이 없거나 읽을 수 없습니다. 유심이 없으면 문자로 제어할 수 없고, 인터넷이 없을 때 보호자 명령이 닿지 않습니다. 유심을 넣고 다시 켠 뒤 진행하세요.", Tone.DANGER, "📵"))
        addView(ui.notice("보호자 휴대폰 번호를 넣어 주세요. 이 번호에서 온 문자로만 이 휴대폰을 제어할 수 있고, 매일 상태 보고도 이 번호로 갑니다.", Tone.INFO, "📞"))
        val f = ui.field("보호자 휴대폰 번호", "010-1234-5678", store.parentNumbers.joinToString(", "), InputType.TYPE_CLASS_PHONE,
            "보호자가 여러 명이면 쉼표(,)로 나눠 넣으세요.")
        addView(f.view)
        val name = ui.field("자녀 이름 (선택)", "예: 첫째", store.childName, InputType.TYPE_CLASS_TEXT,
            "보호자 앱과 Google OTP에서 이 이름으로 보입니다. 자녀가 여럿이면 꼭 넣어 주세요.")
        addView(name.view)
        val own = ui.field("이 폰 번호 (자녀 폰)", "010-0000-0000", store.ownNumber.ifBlank { SimWatch.ownNumber(this@MainActivity)?.let { kidguard.core.PhoneNumbers.format(it) }.orEmpty() },
            InputType.TYPE_CLASS_PHONE, "연결 QR에 들어가 보호자 앱이 따로 입력하지 않아도 됩니다. 비어 있으면 보호자 앱에서 넣습니다.")
        addView(own.view)
        store.setupStep = maxOf(store.setupStep, 0)
        addView(ui.button("다음") {
            if (PermissionHelp.smsMissing(this@MainActivity)) {
                Dialogs.info(this@MainActivity, "문자 권한이 필요합니다", "보호자 폰과 문자로 주고받으려면 문자 권한이 있어야 합니다. 위 안내의 '권한 요청'으로 허용해 주세요.")
                PermissionHelp.request(this@MainActivity, REQ_SMS); return@button
            }
            checkNumbers(f.value, own = own.value.ifBlank { null }, confirm = true) { numbers ->
                store.parentNumbers = numbers
                store.childName = name.value
                store.ownNumber = own.value
                if (store.pendingSecret == null) store.pendingSecret = Totp.newSecret()
                nav.push(setupLink(first = true))
            }
        })
    }

    /**
     * 보호자 번호 확인: 형식·중복·이 폰 자신의 번호는 막고, 휴대폰 번호가 아닌 것 같으면 묻는다.
     * [confirm] 이면 문제가 없어도 "이 번호가 맞나요?"로 한 번 더 확인한다 (처음 설정).
     */
    private fun checkNumbers(text: String, own: String? = null, confirm: Boolean = false, onOk: (List<String>) -> Unit) {
        val numbers = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val check = kidguard.core.SetupChecks.guardianNumbers(numbers, own ?: store.ownNumber.ifBlank { SimWatch.ownNumber(this).orEmpty() }.ifBlank { null })
        if (!check.ok) { Dialogs.info(this, "번호를 확인해 주세요", check.errors.joinToString("\n") + "\n\n여러 명이면 쉼표(,)로 나눕니다."); return }
        if (!confirm && check.warnings.isEmpty()) { onOk(numbers); return }
        Dialogs.confirm(this, "이 번호가 맞나요?", numbers.joinToString("\n") { "📞 " + kidguard.core.PhoneNumbers.format(it) } +
            "\n\n이 번호에서 온 문자로만 이 휴대폰을 제어할 수 있습니다. 한 자리만 틀려도 보호자 명령이 무시됩니다." +
            (if (check.warnings.isEmpty()) "" else "\n\n⚠️ " + check.warnings.joinToString("\n⚠️ ")), "맞습니다") { onOk(numbers) }
    }

    /** 보호자 휴대폰 연결 (처음 설정 2단계, 또는 보호자 앱 다시 연결). */
    internal fun setupLink(first: Boolean, recovery: Boolean = false): Screen = Screen(
        when { first -> "처음 설정"; recovery -> "보호자 연결 복구"; else -> "보호자 앱 다시 연결 (새 키)" }, autoRefresh = false,
    ) {
        if (first) { addView(ui.steps(1, steps)); store.setupStep = 1 }
        // 6자리는 시각으로 만든다: 자동 시간을 먼저 켜 둔다 (관리 권한이 있으면)
        if (policy.isDeviceOwner) policy.ensureAutoTime()
        // 나갔다 와도 같은 QR (키를 새로 만들지 않음): 보호자 앱이 이미 찍은 키가 그대로 맞는다
        val secret = store.pendingSecret ?: Totp.newSecret().also { store.pendingSecret = it }
        addView(ui.notice("보호자 휴대폰의 'KidGuard 보호자' 앱에서 'QR 찍기'를 눌러 아래 QR을 찍으세요. (휴대폰 기본 카메라로 찍어 그 앱으로 열어도 됩니다)", Tone.INFO, "📷"))
        addView(ui.card {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(this@MainActivity).apply { setImageBitmap(qr(kidguard.core.OtpLink.build(secret, store.childName, store.ownNumber.ifBlank { SimWatch.ownNumber(this@MainActivity).orEmpty() }, store.parentNumbers), 640)); adjustViewBounds = true },
                LinearLayout.LayoutParams(ui.dp(240), ui.dp(240)))
            addView(ui.caption("QR이 안 되면 보호자 앱 '연결 설정'에 이 키를 직접 넣으세요").apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(8), 0, ui.dp(4)) })
            val groups = Base32.encode(secret).chunked(4)
            addView(ui.text(groups.chunked((groups.size + 1) / 2).joinToString("\n") { it.joinToString(" ") }, 15f, Palette.TEXT, bold = true).apply {
                gravity = Gravity.CENTER; typeface = android.graphics.Typeface.MONOSPACE
            })
        })
        addView(ui.caption("같은 QR을 보호자 폰의 Google OTP(+ → QR 코드 스캔)에도 꼭 등록하세요. 보호자 앱을 쓸 수 없을 때 예비 열쇠가 됩니다.").apply { setPadding(ui.dp(4), ui.dp(10), 0, 0) })
        val code = ui.field("보호자 앱에 보이는 6자리 코드", "000000", "", InputType.TYPE_CLASS_NUMBER, "보호자 앱의 '자녀 폰 화면용 코드'에 30초마다 바뀌는 숫자가 나옵니다.")
        addView(code.view)
        addView(ui.button("연결 확인") {
            when (store.confirmPending(code.value)) {
                Store.CodeResult.OK -> {
                    Remote.wake(this@MainActivity) // 인터넷 명령을 바로 받기 시작 (연결 시험이 25초 안에 인터넷으로 되게)
                    policy.grantRuntimePermissions() // 문자로 넘어가도 답장할 수 있게
                    if (first) {
                        guardianOpen = true; bumpGuardianTimer()
                        // 처음 설정 때는 항상 새 비상 코드를 만들어 보여 준다 (예전 코드는 무효)
                        val (codes, book) = MasterCodes.generate(); store.saveNewMaster(book); shownCodes = codes
                        nav.push(setupMaster())
                    } else {
                        if (recovery) { Recovery.completed(this@MainActivity); nav.home() } else nav.back()
                        Dialogs.result(this@MainActivity, if (recovery) "보호자 연결 복구" else "보호자 앱 다시 연결",
                            listOf("✓ 새 보호자 앱과 연결했습니다", "이전 보호자 앱과 Google OTP의 코드는 이제 쓸 수 없습니다. Google OTP도 새 QR로 다시 등록하세요.",
                                "보호자 앱에서 '연결 시험'으로 문자가 오가는지 확인하세요."))
                    }
                }
                Store.CodeResult.WRONG -> Dialogs.info(this@MainActivity, "코드가 맞지 않습니다", "QR을 찍은 보호자 앱에 지금 보이는 숫자를 넣어 주세요. 숫자는 30초마다 바뀝니다.\n\n" + clockText())
                Store.CodeResult.LOCKED_OUT -> Dialogs.info(this@MainActivity, "잠시 후 다시 시도하세요", "여러 번 틀려 30분 동안 입력할 수 없습니다.")
            }
        })
        addView(ui.button("새 QR 만들기", ButtonStyle.TEXT) {
            Dialogs.confirm(this@MainActivity, "새 QR을 만들까요?", "⚠️ 지금 QR은 바로 쓸 수 없게 됩니다. 이 QR을 이미 찍은 보호자 앱과 Google OTP의 6자리는 더 이상 맞지 않습니다.\n\n" +
                "만든 뒤에는:\n1. 보호자 앱: 연결 취소 → 연결 시작으로 새 QR 찍기\n2. Google OTP: 예전 'KidGuard' 항목을 지우고(길게 누르기 → 삭제) 새 QR 등록\n\n" +
                "6자리가 맞지 않는 이유가 시각 때문일 수도 있습니다. " + clockText(), "새로 만들기") {
                store.pendingSecret = Totp.newSecret()
                nav.replace(setupLink(first, recovery))
            }
        })
        if (!first && !recovery) addView(ui.caption("확인하기 전까지는 지금 쓰는 보호자 앱이 그대로 동작합니다.").apply { setPadding(ui.dp(4), ui.dp(10), 0, 0) })
    }

    internal fun setupMaster(): Screen = Screen("처음 설정", autoRefresh = false) {
        addView(ui.steps(2, steps))
        store.setupStep = 2
        addView(ui.button(if (Protection.isLight(this@MainActivity)) "연결만 다시 하기 (2단계로)" else "연결만 다시 하기 (2단계로, 관리 권한은 그대로)", ButtonStyle.TEXT) { relinkDuringSetup() })
        addView(ui.notice("보호자 휴대폰과 연결되었습니다. 이제 보호자 앱에서 '연결 시험'을 해 보세요 (인터넷이 없으면 문자로 확인합니다).", Tone.SUCCESS, "📡"))
        addView(ui.notice("보호자 휴대폰을 잃어버리거나 쓸 수 없을 때 쓰는 1회용 비상 코드입니다. 지금만 보입니다. 종이에 적거나, 보호자 앱으로 받아 보호자의 메일·메모에 보관하세요.", Tone.WARNING, "🗝️"))
        addCodes(this)
        var written = false
        lateinit var next: android.view.View
        addView(ui.button("📷 보호자 앱으로 받기 (QR)", ButtonStyle.SECONDARY) { nav.push(codesQrScreen()) })
        addView(ui.button("자녀 폰에서 이메일로 보내기 (선택)", ButtonStyle.TEXT) { nav.push(mailScreen(sendShownAfterSave = true)) })
        val check = ui.chips(listOf(ui.chip("✓ 보관했습니다 (종이 또는 보호자 앱)", false) {}))
        addView(check)
        (check.getChildAt(0)).setOnClickListener {
            written = !written
            (it as android.widget.TextView).apply {
                setTextColor(if (written) Color.WHITE else Palette.TEXT)
                background = ui.rounded(if (written) Palette.PRIMARY else Palette.SURFACE, 20, if (written) null else Palette.LINE)
            }
            next.alpha = if (written) 1f else 0.4f
        }
        next = ui.button("다음") {
            if (!written) Dialogs.info(this@MainActivity, "먼저 보관해 두세요", "비상 코드는 이 화면을 지나면 다시 볼 수 없습니다. 종이에 적거나 '보호자 앱으로 받기'로 보관한 뒤 '보관했습니다'를 눌러 주세요.")
            else { shownCodes = emptyList(); nav.push(setupStart()) }
        }.apply { alpha = 0.4f }
        addView(next)
    }

    /** 이 폰의 시각과 자동 시간 (6자리가 맞지 않을 때 보여 준다). */
    private fun clockText(): String {
        val now = System.currentTimeMillis()
        val net = if (android.os.Build.VERSION.SDK_INT >= 33) runCatching { android.os.SystemClock.currentNetworkTimeClock().millis() }.getOrNull() else null
        val auto = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.AUTO_TIME) == 1 }.getOrDefault(false)
        val skew = kidguard.core.SetupChecks.clockSkewMinutes(now, net)
        return "이 폰 시각: ${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date(now))} (자동 시간 ${if (auto) "켜짐" else "꺼짐"})" +
            when { skew != null && skew >= 1 -> "\n⚠️ 실제 시각과 ${skew}분 어긋납니다. 설정 → 일반 → 날짜 및 시간 → 자동 시간을 켜세요."
                   !auto -> "\n보호자 폰 시각과 1분 이상 다르면 6자리가 맞지 않습니다. 자동 시간을 켜세요."
                   else -> "" }
    }

    internal fun setupStart(): Screen = Screen("처음 설정") {
        addView(ui.steps(3, steps))
        store.setupStep = maxOf(store.setupStep, 3)
        addView(ui.button(if (Protection.isLight(this@MainActivity)) "연결만 다시 하기 (2단계로)" else "연결만 다시 하기 (2단계로, 관리 권한은 그대로)", ButtonStyle.TEXT) { relinkDuringSetup() })
        val link = store.linkCheck
        addView(linkCheckCard(link))
        addView(ui.notice("아래 항목을 확인한 뒤 '보호 시작'을 누르세요. 결과가 팝업으로 나옵니다.", Tone.INFO, "✅"))
        if (Protection.isLight(this@MainActivity)) {
            addView(ui.notice("가벼운 모드입니다 (관리 권한 없이, Family Link와 함께). 권한을 하나씩 켜 주세요. 빨간 것은 꼭 필요하고, 켜지 않으면 적힌 기능을 쓸 수 없습니다.", Tone.NEUTRAL, "🍃"))
            addLightPermissionRows(this)
        } else {
        val usage = UsageReader.hasAccess(this@MainActivity)
        val owner = policy.isDeviceOwner
        val sms = !PermissionHelp.smsMissing(this@MainActivity)
        addView(ui.listCard(listOf(
            ui.row("관리 권한", if (owner) "보호 기능을 쓰는 데 필요합니다" else "눌러서 등록 방법 보기 (QR 또는 PC)", if (owner) "확인됨" else "없음", "🛠️",
                if (owner) Tone.SUCCESS else Tone.DANGER, if (owner) Tone.SUCCESS.fg else Tone.DANGER.fg) { if (!owner) nav.push(ownerGuideScreen()) },
            ui.row("문자 권한", if (sms) "보호자 명령을 받고 답장하는 데 필요" else if (owner) "보호 시작을 누르면 자동으로 허용됩니다" else "눌러서 허용하기",
                if (sms) "있음" else "없음", "💬", if (sms) Tone.SUCCESS else Tone.WARNING, if (sms) Tone.SUCCESS.fg else Tone.WARNING.fg) {
                if (!sms) PermissionHelp.request(this@MainActivity, REQ_SMS)
            },
            ui.row("사용 시간 측정 권한", if (usage) "앱 하루 사용 시간 규칙에 필요" else "눌러서 KidGuard를 켜 주세요", if (usage) "있음" else "없음", "📊",
                if (usage) Tone.SUCCESS else Tone.WARNING, if (usage) Tone.SUCCESS.fg else Tone.WARNING.fg) {
                openExternal(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            },
            batteryRow(),
        )))
        }
        addView(ui.button("보호 시작") {
            when {
                !link.verified -> Dialogs.confirm(this@MainActivity, "보호자 폰 제어를 먼저 확인하세요",
                    "보호자 앱이 이 폰을 제어할 수 있는지 아직 확인되지 않았습니다. 확인 없이 시작했다가 연결이 잘못돼 있으면, 비상 코드 없이는 보호를 풀거나 바꿀 수 없습니다.\n\n" +
                        "보호자 앱 '연결 시험'을 하면 이 화면의 '보호자 폰 제어'가 ✓로 바뀝니다.", "확인 없이 시작") { startProtection() }
                !link.smsVerified -> Dialogs.confirm(this@MainActivity, "문자 제어가 확인되지 않았습니다",
                    "인터넷으로는 제어됩니다. 하지만 문자로는 아직 확인되지 않아, 이 폰이 인터넷에 연결되지 않았을 때는 보호자 명령이 닿지 않을 수 있습니다.\n\n" +
                        "보호자 앱 연결 시험 결과 화면의 '문자로도 시험'으로 확인할 수 있습니다.", "그래도 시작") { startProtection() }
                else -> startProtection()
            }
        }.apply { alpha = if (link.verified) 1f else 0.5f })
        if (!link.verified) addView(ui.caption("보호자 폰 제어가 확인되면 '보호 시작'이 켜집니다.").apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(8), 0, 0) })
    }

    private fun startProtection() {
        // 가벼운 모드: VPN 연결 허용이 없으면 먼저 묻는다 (돌아오면 이어서 시작)
        if (Protection.isLight(this)) VpnService.prepare(this)?.let { startAfterVpn = true; openExternal(it, REQ_VPN); return }
        run {
            val log = policy.applyBaseline()
            Dialogs.result(this@MainActivity, "보호 시작", log)
            // 관리 권한이 없으면 보통 계정이 남아 등록 명령이 실패한 것: 등록 전 점검으로 안내
            if (log.none { it.startsWith("✗ 관리 권한") }) { store.setupStep = 4; nav.home() } else nav.push(ownerGuideScreen())
        }
    }

    /** 보호자 폰 제어 확인 (처음 설정 4단계): 명령이 닿는 길과 답장이 닿는 길. */
    private fun linkCheckCard(c: Store.LinkCheck): android.view.View {
        fun mark(ok: Boolean) = if (ok) "✓" else "–"
        val tone = when { c.smsVerified -> Tone.SUCCESS; c.verified -> Tone.WARNING; else -> Tone.DANGER }
        return ui.card {
            background = ui.rounded(tone.bg, 16)
            addView(ui.text(when {
                c.smsVerified && c.netVerified -> "📡  보호자 폰 제어 확인됨 (문자·인터넷)"
                c.smsVerified -> "📡  보호자 폰 제어 확인됨 (문자)"
                c.verified -> "📡  인터넷으로만 확인됨 · 문자는 아직"
                c.cmdSms || c.cmdNet -> "📡  명령은 받았습니다 · 보호자 앱의 결과를 기다리는 중"
                else -> "📡  보호자 폰 제어를 확인해 주세요"
            }, 17f, tone.fg, bold = true))
            addView(ui.body(if (c.verified) "보호자 앱이 보낸 명령이 이 폰에 닿고, 이 폰의 답장이 보호자 앱에 닿는 것을 확인했습니다."
                else "보호자 앱 → 연결 시험하기를 눌러 주세요. 명령과 답장이 모두 오간 것을 확인한 뒤에 보호를 시작합니다. 이 화면은 결과가 오면 저절로 바뀝니다.").apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) })
            addView(ui.fact("명령 받음", "문자 ${mark(c.cmdSms)}   인터넷 ${mark(c.cmdNet)}"))
            addView(ui.fact("답장 닿음", "문자 ${mark(c.replySms)}   인터넷 ${mark(c.replyNet)}"))
        }
    }

    /** 배터리 최적화 제외: 잠든 동안에도 보호자 명령·잠금 해제 알람이 늦지 않게. */
    @android.annotation.SuppressLint("BatteryLife") // 보호 앱이 잠든 동안에도 명령을 받아야 하는 정당한 경우
    private fun batteryRow(): android.view.View {
        val ok = getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        return ui.row("배터리 최적화 제외", if (ok) "잠든 동안에도 명령을 바로 받습니다" else "눌러서 '허용' (명령·잠금 해제가 늦지 않게)", if (ok) "제외됨" else "켜짐", "🔋",
            if (ok) Tone.SUCCESS else Tone.WARNING, if (ok) Tone.SUCCESS.fg else Tone.WARNING.fg) {
            if (!ok) openExternal(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
        }
    }

    // ================= 보호자 설정 메뉴 =================

    internal fun guardianMenu(): Screen = Screen("보호자 설정", "10분 동안 열려 있습니다") {
        val s = state()
        addView(ui.sectionLabel("보호"))
        val light = Protection.isLight(this@MainActivity)
        val missing = if (light) kidguard.core.LightPermissions.missing(LightState.granted(this@MainActivity)) else emptyList()
        addView(ui.listCard(listOfNotNull(
            ui.row("보호 상태", "보호 켜기, 잠시 끄기, 다시 켜기", s.short, "🛡️", s.tone) { guarded { protectionScreen() } },
            ui.row("모드", if (light) "가벼운 모드 · Family Link와 나눠 쓰기, 강한 모드로 바꾸기" else "강한 모드 · 두 모드의 차이",
                policy.mode?.label, "🧭", Tone.INFO) { guarded { modeScreen() } },
            if (light) ui.row("권한 받기", "가벼운 모드에 필요한 권한", if (missing.isEmpty()) "모두 켜짐" else "${missing.size}개 빠짐", "🔑",
                if (missing.any { it.required }) Tone.DANGER else Tone.SUCCESS, if (missing.any { it.required }) Tone.DANGER.fg else Tone.SUCCESS.fg) { guarded { lightPermissionsScreen() } } else null,
        )))
        addView(ui.sectionLabel("사용 관리"))
        addView(ui.listCard(listOf(
            ui.row("사용 시간 규칙", "잠금 시간, 인터넷 차단, 앱 사용 시간", "${RuleBook.rules(store.rulesText).size}개", "⏰") { guarded { rulesScreen() } },
            ui.row("허용 사이트", "보호 중에도 열리는 사이트", "${store.allowlist().all.size}개", "🌐") { guarded { sitesScreen() } },
            ui.row("금융·결제 앱", "은행 앱, 삼성페이가 동작하게 하기", "${store.exemptApps.size}개", "💳") { guarded { appsScreen() } },
        )))
        addView(ui.sectionLabel("보호자 연락"))
        addView(ui.listCard(listOf(
            ui.row("매일 상태 보고", "보호자에게 매일 문자로 상태 알림", reportText(), "📨") { guarded { reportScreen() } },
            ui.row("보호자 연락처와 연결", "번호 바꾸기, 보호자 앱 다시 연결", "${store.parentNumbers.size}명", "👪") { guarded { connectionScreen() } },
            ui.row("비상 마스터키", "보호자 휴대폰이 없을 때 쓰는 1회용 코드", "${store.masterRemaining}개 남음", "🗝️",
                if (store.masterRemaining <= 2) Tone.WARNING else Tone.INFO) { guarded { masterScreen() } },
        )))
        addView(ui.sectionLabel("기타"))
        addView(ui.listCard(listOf(
            ui.row("받은 명령 기록", "보호자 문자가 왔는지, 어떻게 처리됐는지", "${store.commandLog().size}건", "📜", Tone.NEUTRAL) { guarded { commandLogScreen() } },
            ui.row("앱 업데이트", "새 버전 확인과 설치", com.kidguard.ui.AppUpdater.installedVersionName(this@MainActivity), "⬆️", Tone.NEUTRAL) { guarded { updateScreen() } },
            ui.row("고급 설정", "VPN 락다운, 권한, 시험용 기능", null, "⚙️", Tone.NEUTRAL) { guarded { advancedScreen() } },
        )))
        addView(ui.button("보호자 설정 닫기", ButtonStyle.SECONDARY) { closeGuardian("보호자 설정을 닫았습니다") })
    }

    private fun reportText() = store.reportMinute.takeIf { it >= 0 }?.let { RuleText.clock(it) } ?: "끔"

    // ---------- 보호 상태 ----------

    internal fun protectionScreen(): Screen = Screen("보호 상태") {
        val s = state()
        addView(ui.hero(s.title, s.subtitle, s.tone, s.emoji))
        addView(ui.card {
            if (Protection.isLight(this@MainActivity)) {
                addView(ui.fact("모드", "가벼운 모드 (Family Link와 함께)"))
                val admin = LightState.has(this@MainActivity, kidguard.core.LightPermissions.Key.DEVICE_ADMIN)
                addView(ui.fact("기기 관리자", if (admin) "켜짐" else "꺼짐", if (admin) Palette.TEXT else Tone.DANGER.fg))
            } else addView(ui.fact("관리 권한", if (policy.isDeviceOwner) "있음" else "없음", if (policy.isDeviceOwner) Palette.TEXT else Tone.DANGER.fg))
            addView(ui.fact("사이트 필터", if (FilterVpnService.running != null) "동작 중" else "꺼짐"))
            addView(ui.fact("인터넷", internetText()))
            addView(ui.fact("사용 시간", store.lastDecisionText.ifEmpty { "제한 없음" }))
        })
        if (store.isSuspended()) {
            addView(ui.button("다시 켜기") { Dialogs.result(this@MainActivity, "다시 켜기", policy.resume()); nav.refresh() })
        } else {
            addView(ui.button("보호 기능 다시 적용") { Dialogs.result(this@MainActivity, "보호 적용", policy.applyBaseline()); nav.refresh() })
            addView(ui.button("잠시 끄기 (일시 해제)", ButtonStyle.SECONDARY) {
                Dialogs.duration(this@MainActivity, "얼마 동안 끌까요?", listOf(30, 60, 120, 240), 1440, "다시 켤 때까지") { m ->
                    val go = { Dialogs.result(this@MainActivity, "일시 해제", policy.suspend(m)); nav.refresh() }
                    if (m == null) Dialogs.confirm(this@MainActivity, "다시 켤 때까지 끕니다", "'다시 켜기'를 누르거나 보호자 앱에서 다시 켤 때까지 보호 기능이 꺼집니다.", "끄기") { go() }
                    else go()
                }
            })
        }
        if (Protection.isLight(this@MainActivity)) {
            addView(ui.notice("잠시 끄면 사이트 필터와 사용 시간 규칙이 꺼집니다. 기기 관리자, 보호자 문자 명령, 우회 감지는 그대로입니다.", Tone.NEUTRAL, "ℹ️"))
            addView(ui.sectionLabel("완전 해제"))
            addView(ui.button("완전 해제 (필터·규칙 끄고 기기 관리자 해제)", ButtonStyle.DANGER) {
                Dialogs.confirm(this@MainActivity, "완전 해제", "사이트 필터와 규칙을 끄고 기기 관리자를 해제합니다. 그다음 설정 → 애플리케이션에서 KidGuard를 지울 수 있습니다. 보호자에게 알림이 갑니다.", "완전 해제") {
                    Releaser.start(this@MainActivity, "자녀 폰 보호자 설정에서") { log -> Dialogs.result(this@MainActivity, "완전 해제", log + "보호자에게 알렸습니다"); nav.home() }
                }
            })
        } else
        addView(ui.notice("잠시 끄면 사이트 필터, 사용 시간 규칙, 설정 제한이 꺼집니다. 관리 권한과 앱 삭제·초기화 차단, 보호자 문자 명령은 그대로 유지됩니다.", Tone.NEUTRAL, "ℹ️"))
    }

    // ---------- 사용 시간 규칙 ----------

    private fun appLabel(pkg: String) = Apps.label(this, pkg).takeIf { it != "설치 안 됨" } ?: pkg

    internal fun rulesScreen(): Screen = Screen("사용 시간 규칙", "잠금 시간, 인터넷 차단, 앱 사용 시간") {
        addView(ui.notice("규칙은 바로 적용되고, 여러 개를 함께 쓸 수 있습니다. 지우려면 규칙을 누르세요.", Tone.NEUTRAL, "ℹ️"))
        addView(ui.sectionLabel("지금 규칙"))
        addView(ui.ruleList(RuleBook.rules(store.rulesText), ::appLabel) { n, desc ->
            Dialogs.confirm(this@MainActivity, "규칙 지우기", "'$desc' 규칙을 지울까요?", "지우기") {
                RuleBook.delete(store.rulesText, n)?.let { store.rulesText = it }
                val d = TimeLimits.enforce(this@MainActivity)
                Dialogs.result(this@MainActivity, "규칙 지우기", listOf("✓ 지웠습니다: $desc", "지금: ${TimeLimits.describe(d)}"))
                nav.refresh()
            }
        })
        addView(ui.button("규칙 추가") { nav.push(ruleEditorScreen()) })
    }

    internal fun ruleEditorScreen(): Screen = Screen("규칙 추가", autoRefresh = false) {
        RuleEditor(ui, apps = { Apps.launchable(this@MainActivity) }) { line, desc ->
            store.rulesText = RuleBook.add(store.rulesText, line)
            val d = TimeLimits.enforce(this@MainActivity)
            nav.back()
            nav.refresh(force = true)
            Dialogs.result(this@MainActivity, "규칙 추가", listOf("✓ $desc", "지금: ${TimeLimits.describe(d)}"))
        }.attach(this)
    }

    // ---------- 허용 사이트 ----------

    internal fun sitesScreen(): Screen = Screen("허용 사이트", "보호 중에도 열리는 사이트") {
        addView(ui.notice("보호 중에는 여기 있는 사이트만 열립니다. www., m. 같은 하위 주소도 함께 열립니다.", Tone.NEUTRAL, "ℹ️"))
        val sites = store.allowlist().all.toList()
        addView(ui.sectionLabel("허용한 사이트 ${sites.size}개"))
        if (sites.isEmpty()) addView(ui.notice("허용한 사이트가 없습니다.", Tone.NEUTRAL))
        else addView(ui.listCard(sites.map { site ->
            ui.row(site, null, "빼기", "🌐", Tone.INFO, Tone.DANGER.fg) {
                Dialogs.confirm(this@MainActivity, "허용 취소", "$site 를 허용 목록에서 뺄까요?", "빼기") {
                    store.allowlist().let { it.remove(site); store.saveAllowlist(it) }
                    Dialogs.toast(this@MainActivity, "$site 를 뺐습니다"); nav.refresh()
                }
            }
        }))
        addView(ui.button("사이트 추가 (모든 앱)") { askAddSite("") })

        // 앱별 허용: 그 앱에서만 열리는 사이트 (예: 카카오톡 → kakao.com, 유튜브 앱 → youtube.com)
        val rules = store.siteRules()
        addView(ui.sectionLabel("앱별 허용 (그 앱에서만 열림)"))
        addView(ui.listCard(rules.perApp.keys.sortedBy { Apps.label(this@MainActivity, it) }.map { pkg ->
            ui.row(Apps.label(this@MainActivity, pkg), rules.forApp(pkg).all.joinToString(", ").take(60) + if (pkg in rules.ownOnly) " · 자기 목록만" else "",
                "${rules.forApp(pkg).all.size}개", "📱") { nav.push(appSitesScreen(pkg)) }
        } + ui.row("앱 추가", "앱을 골라 그 앱에만 허용할 사이트를 넣습니다", null, "➕") { pickAppForSites() }))

        val blocked = FilterVpnService.recentBlockedByApp().take(12)
        if (blocked.isNotEmpty()) {
            addView(ui.sectionLabel("최근 막힌 사이트 (눌러서 허용)"))
            addView(ui.listCard(blocked.map { b ->
                ui.row(b.host, (b.pkg?.let { Apps.label(this@MainActivity, it) } ?: "앱 미상") + " · ${b.count}번 막힘", "허용", "⛔", Tone.NEUTRAL, Palette.PRIMARY) {
                    val pkg = b.pkg
                    if (pkg == null) askAddSite(b.host)
                    else android.app.AlertDialog.Builder(this@MainActivity).setTitle("${b.host} 허용")
                        .setItems(arrayOf("${Apps.label(this@MainActivity, pkg)}에만 허용", "모든 앱에 허용")) { _, i ->
                            if (i == 0) { Dialogs.result(this@MainActivity, "앱별 허용", listOf("✓ " + SiteEdits.allowForApp(this@MainActivity, b.host, pkg).lineSequence().first() + ": ${b.host} → ${Apps.label(this@MainActivity, pkg)}")); nav.refresh() }
                            else askAddSite(b.host)
                        }.setNegativeButton("취소", null).show()
                }
            }))
        }
    }

    private fun pickAppForSites() {
        val apps = Apps.launchable(this)
        android.app.AlertDialog.Builder(this).setTitle("어느 앱에 허용할까요?")
            .setItems(apps.map { it.first }.toTypedArray()) { _, i -> nav.push(appSitesScreen(apps[i].second)) }
            .setNegativeButton("취소", null).show()
    }

    /** 한 앱의 앱별 허용 사이트. */
    internal fun appSitesScreen(pkg: String): Screen = Screen(Apps.label(this, pkg), "이 앱에서만 열리는 사이트") {
        val rules = store.siteRules()
        val list = rules.forApp(pkg).all.toList()
        addView(ui.notice("여기 넣은 사이트는 이 앱에서만 열립니다. 예를 들어 카카오톡에 카카오 주소만 넣고 youtube.com 을 공통 목록에 두지 않으면, 채팅방의 유튜브 링크는 열리지 않습니다.", Tone.NEUTRAL, "ℹ️"))
        addView(ui.listCard(listOf(
            ui.row("자기 목록만", "켜면 모든 앱 공통 사이트도 이 앱에서는 막힙니다", if (pkg in rules.ownOnly) "켜짐" else "꺼짐", "🔒", Tone.INFO, Palette.PRIMARY) {
                if (list.isEmpty()) { Dialogs.toast(this@MainActivity, "먼저 사이트를 넣어 주세요"); return@row }
                store.saveAppSites(rules.withOwnOnly(pkg, pkg !in rules.ownOnly)); nav.refresh(force = true)
            },
        )))
        addView(ui.sectionLabel("허용한 사이트 ${list.size}개"))
        if (list.isEmpty()) addView(ui.notice("아직 없습니다. '최근 막힌 사이트'에서 이 앱의 주소를 고르거나 직접 넣으세요.", Tone.NEUTRAL))
        else addView(ui.listCard(list.map { d ->
            ui.row(d, null, "빼기", "🌐", Tone.INFO, Tone.DANGER.fg) { SiteEdits.denyForApp(this@MainActivity, d, pkg); nav.refresh(force = true) }
        }))
        addView(ui.button("사이트 추가") {
            Dialogs.input(this@MainActivity, "이 앱에만 허용", "주소만 넣으세요 (예: kakao.com)", "kakao.com", "", InputType.TYPE_TEXT_VARIATION_URI, "허용") { v ->
                val d = Domains.normalize(v.removePrefix("https://").removePrefix("http://").substringBefore('/'))
                if (d == null) Dialogs.info(this@MainActivity, "주소를 확인해 주세요", "kakao.com 처럼 사이트 주소만 넣어 주세요.")
                else { SiteEdits.allowForApp(this@MainActivity, d, pkg); nav.refresh(force = true) }
            }
        })
        val mine = FilterVpnService.recentBlockedByApp().filter { it.pkg == pkg }.take(10)
        if (mine.isNotEmpty()) {
            addView(ui.sectionLabel("이 앱에서 최근 막힌 사이트"))
            addView(ui.listCard(mine.map { b ->
                ui.row(b.host, "${b.count}번 막힘", "허용", "⛔", Tone.NEUTRAL, Palette.PRIMARY) { SiteEdits.allowForApp(this@MainActivity, b.host, pkg); nav.refresh(force = true) }
            }))
        }
    }

    private fun askAddSite(initial: String) {
        Dialogs.input(this, "사이트 허용", "주소만 넣으세요 (예: ebs.co.kr)", "ebs.co.kr", initial, InputType.TYPE_TEXT_VARIATION_URI, "허용") { v ->
            val d = Domains.normalize(v.removePrefix("https://").removePrefix("http://").substringBefore('/'))
            if (d == null) Dialogs.info(this, "주소를 확인해 주세요", "ebs.co.kr 처럼 사이트 주소만 넣어 주세요.")
            else { store.allowlist().let { it.add(d); store.saveAllowlist(it) }; Dialogs.result(this, "사이트 허용", listOf("✓ $d 를 허용했습니다")); nav.refresh() }
        }
    }

    // ---------- 금융·결제 앱 ----------

    internal fun appsScreen(): Screen = Screen("금융·결제 앱", "은행 앱, 삼성페이가 동작하게 하기") {
        addView(ui.notice("은행·결제 앱은 사이트 필터 때문에 연결이 안 될 수 있습니다. 여기서 고른 앱은 필터 없이 인터넷을 씁니다. 사용 시간 규칙은 그대로 적용됩니다.", Tone.NEUTRAL, "ℹ️"))
        val exempt = store.exemptApps.toList()
        addView(ui.sectionLabel("필터 없이 쓰는 앱 ${exempt.size}개"))
        if (exempt.isEmpty()) addView(ui.notice("아직 없습니다. 아래 '앱 고르기'로 추가하세요.", Tone.NEUTRAL))
        else addView(ui.listCard(exempt.map { pkg ->
            ui.row(appLabel(pkg), pkg, "빼기", "💳", Tone.INFO, Tone.DANGER.fg) {
                Apps.setExempt(this@MainActivity, store.exemptApps - pkg); Dialogs.toast(this@MainActivity, "다시 필터를 적용합니다"); nav.refresh()
            }
        }))
        addView(ui.button("앱 고르기") {
            Dialogs.multiPick(this@MainActivity, "필터 없이 쓸 앱", Apps.launchable(this@MainActivity), store.exemptApps) { chosen ->
                Apps.setExempt(this@MainActivity, chosen)
                Dialogs.result(this@MainActivity, "금융·결제 앱", listOf("✓ ${chosen.size}개 앱을 필터 없이 쓰도록 했습니다"))
                nav.refresh()
            }
        })

        if (Protection.isLight(this@MainActivity)) {
            addView(ui.sectionLabel("삼성페이 준비"))
            addView(ui.notice("가벼운 모드에서는 필요 없습니다 (계정을 막지 않으므로 삼성 계정은 그냥 로그인하면 됩니다). 삼성 월렛이 연결되지 않으면 위 '앱 고르기'에서 삼성 월렛을 필터에서 빼세요.", Tone.NEUTRAL, "ℹ️"))
            return@Screen
        }
        addView(ui.sectionLabel("삼성페이 준비 (처음 한 번)"))
        val accountsOpen = store.accountsUntil > System.currentTimeMillis()
        addView(ui.listCard(listOf(
            ui.row("1. 삼성페이 관련 앱 추가", "삼성 월렛, 삼성 계정 등 설치된 것만", "실행", "1️⃣", Tone.INFO, Palette.PRIMARY) {
                Dialogs.result(this@MainActivity, "삼성페이 준비", listOf(Apps.exemptSamsungPay(this@MainActivity))); nav.refresh()
            },
            ui.row("2. 삼성 계정 로그인 허용", if (accountsOpen) "${hhmm(store.accountsUntil)}까지 허용 중 · 눌러서 다시 막기" else "10분 동안 계정 추가를 허용합니다",
                if (accountsOpen) "허용 중" else "허용", "2️⃣", if (accountsOpen) Tone.WARNING else Tone.INFO, Palette.PRIMARY) {
                Dialogs.result(this@MainActivity, "삼성 계정", listOf(policy.openAccounts(if (accountsOpen) 0 else 10)) +
                    if (accountsOpen) emptyList() else listOf("설정 → 계정 및 백업 → 계정 관리에서 삼성 계정으로 로그인하세요.", "비밀번호는 보호자만 알고 있어야 합니다."))
                nav.refresh()
            },
            ui.row("3. 삼성 월렛에서 카드 등록", "삼성 월렛 앱을 열어 카드를 등록하고 결제해 보세요", null, "3️⃣", Tone.NEUTRAL),
        )))
    }

    // ---------- 매일 상태 보고 ----------

    internal fun reportScreen(): Screen = Screen("매일 상태 보고", "보호자에게 매일 문자로 상태 알림") {
        addView(ui.notice("정한 시각에 보호자 번호로 상태 문자를 보냅니다. 보고가 오지 않으면 휴대폰이 꺼졌거나 초기화됐을 수 있습니다.", Tone.NEUTRAL, "ℹ️"))
        val on = store.reportMinute >= 0
        addView(ui.listCard(listOf(
            ui.row("매일 보고", if (on) "켜짐" else "꺼짐", if (on) "끄기" else "켜기", "📨", if (on) Tone.SUCCESS else Tone.NEUTRAL, Palette.PRIMARY) {
                store.reportMinute = if (on) -1 else 21 * 60
                StatusReport.scheduleDaily(this@MainActivity); nav.refresh()
            },
            ui.row("보낼 시각", null, if (on) RuleText.clock(store.reportMinute) else "-", "🕘", Tone.INFO, Palette.PRIMARY) {
                Dialogs.time(this@MainActivity, store.reportMinute.takeIf { it >= 0 } ?: (21 * 60)) { m ->
                    store.reportMinute = m; StatusReport.scheduleDaily(this@MainActivity)
                    Dialogs.toast(this@MainActivity, "매일 ${RuleText.clock(m)}에 보냅니다"); nav.refresh()
                }
            },
        )))
        addView(ui.button("지금 한 번 보내기", ButtonStyle.SECONDARY) {
            val text = StatusReport.text(this@MainActivity)
            store.parentNumbers.forEach { StatusReport.send(this@MainActivity, it, text) }
            Dialogs.result(this@MainActivity, "상태 보내기", listOf("✓ 보호자 ${store.parentNumbers.size}명에게 보냈습니다", text.removePrefix("[KidGuard] ")))
        })
    }

    // ---------- 보호자 연락처와 연결 ----------

    internal fun connectionScreen(): Screen = Screen("보호자 연락처와 연결") {
        addView(ui.listCard(listOf(
            ui.row("보호자 번호", store.parentNumbers.joinToString(", "), "바꾸기", "📞", Tone.INFO, Palette.PRIMARY) {
                Dialogs.input(this@MainActivity, "보호자 번호", "여러 명이면 쉼표로 나눕니다", "010-1234-5678",
                    store.parentNumbers.joinToString(", "), InputType.TYPE_CLASS_PHONE, "저장") { v ->
                    checkNumbers(v, confirm = true) { store.parentNumbers = it; Dialogs.toast(this@MainActivity, "저장했습니다"); nav.refresh() }
                }
            },
            ui.row("보호자 휴대폰 추가 · 앱 다시 설치", "지금 연결 그대로 다른 보호자 폰에도 연결", "QR 보기", "➕", Tone.INFO, Palette.PRIMARY) {
                nav.push(shareKeyScreen())
            },
            ui.row("보호자 앱 다시 연결 (새 키)", "보호자 휴대폰을 잃어버렸을 때 · 이전 연결은 모두 끊김", null, "🔁") {
                store.pendingSecret = Totp.newSecret(); nav.push(setupLink(first = false))
            },
        )))
        addView(ui.notice("휴대폰을 추가하거나 앱을 다시 설치했다면 'QR 보기'를 쓰세요 (기존 보호자 폰도 계속 동작). " +
            "휴대폰을 잃어버렸다면 '새 키'로 다시 연결해 잃어버린 폰을 끊으세요.", Tone.NEUTRAL, "ℹ️"))
        if (Recovery.phase(this@MainActivity) != Recovery.Phase.NONE) {
            val label = Recovery.kind(this@MainActivity).label
            addView(ui.sectionLabel(label))
            addView(ui.notice("$label 가 열려 있습니다 (${Recovery.untilText(this@MainActivity)}까지 보호자 코드 없이 새로 연결 가능). 요청한 적이 없다면 닫으세요.", Tone.WARNING, "⏳"))
            addView(ui.button("$label 닫기", ButtonStyle.DANGER) {
                Dialogs.result(this@MainActivity, "요청 취소", listOf("✓ " + Recovery.cancel(this@MainActivity, "자녀 폰 보호자 설정"))); nav.refresh()
            })
        }
    }

    /** 지금 연결 키의 QR (보호자 폰 추가, 보호자 앱 재설치). 2분 뒤 자동으로 닫힌다. */
    internal fun shareKeyScreen(): Screen = Screen("보호자 휴대폰 추가", autoRefresh = false) {
        val secret = store.secret ?: return@Screen
        addView(ui.notice("이 QR을 가진 사람은 이 휴대폰을 제어할 수 있습니다. 자녀가 보지 않을 때 여세요. 2분 뒤 자동으로 닫힙니다.", Tone.DANGER, "⚠️"))
        addView(ui.card {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(this@MainActivity).apply { setImageBitmap(qr(Totp.uri(secret, store.childName.ifBlank { kidguard.core.KidDirectory.DEFAULT_NAME }), 640)); adjustViewBounds = true },
                LinearLayout.LayoutParams(ui.dp(240), ui.dp(240)))
            addView(ui.caption("새 보호자 폰의 KidGuard 보호자 앱 → 연결 시작(또는 연결 설정 → 연결 다시 하기) → QR 찍기").apply {
                gravity = Gravity.CENTER; setPadding(0, ui.dp(8), 0, 0)
            })
        })
        val number = ui.field("새 보호자 폰 번호 (문자 명령을 보낼 폰)", "010-1234-5678", "", InputType.TYPE_CLASS_PHONE,
            "다른 사람의 폰을 추가하면 번호를 넣어 주세요. 같은 폰에 앱만 다시 설치했다면 비워 두세요.")
        addView(number.view)
        addView(ui.button("완료") {
            val n = number.value
            if (n.isNotEmpty()) {
                var added = false
                checkNumbers(n) { parsed -> added = true; store.parentNumbers = (store.parentNumbers + parsed).distinctBy { kidguard.core.PhoneNumbers.normalize(it) } }
                if (!added) return@button
            }
            nav.back()
            Dialogs.result(this@MainActivity, "보호자 휴대폰 추가", listOfNotNull(
                "✓ QR을 닫았습니다",
                if (n.isNotEmpty()) "보호자 번호에 $n 를 추가했습니다" else null,
                "새 보호자 앱에서 '연결 시험'으로 확인하세요.",
            ))
        })
        val shown = nav.current
        this@MainActivity.handler.postDelayed({ if (nav.current === shown) { nav.back(); Dialogs.toast(this@MainActivity, "QR을 자동으로 닫았습니다") } }, 2 * 60_000L)
    }

    /** 관리 권한(Device Owner) 등록 방법: QR(권장, PC 없음)과 PC(adb). */
    internal fun ownerGuideScreen(): Screen = Screen("관리 권한 등록 방법") {
        val owner = policy.isDeviceOwner
        addView(ui.notice(if (owner) "관리 권한이 등록되어 있습니다. 이제 '보호 시작'을 누르세요." else
            "관리 권한은 처음 한 번만 등록합니다. 두 방법 중 하나를 고르세요. 휴대폰에 계정이 하나라도 있으면 등록이 실패하므로, 둘 다 공장 초기화한 폰에서 시작합니다.",
            if (owner) Tone.SUCCESS else Tone.INFO, if (owner) "✅" else "🛠️"))
        fun code(text: String) = ui.text(text, 13f, Palette.TEXT).apply {
            typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true)
            background = ui.rounded(0xFFEDEFF3.toInt(), 8); setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
        }
        addView(ui.notice("관리 권한이 이미 있으면(확인됨) 다시 등록하지 마세요. 연결이 안 될 때는 처음 설정의 '연결만 다시 하기'로 연결 키만 새로 만듭니다. " +
            "QR 등록(시작 화면 6번 누르기)은 공장 초기화 직후에만 되고, PC(adb) 등록은 계정이 없을 때 언제든 됩니다.", Tone.NEUTRAL, "ℹ️"))
        if (!owner) addView(ui.card {
            addView(ui.heading("완전 해제 뒤 다시 등록할 때"))
            addView(ui.body("완전 해제 직후에는 USB 디버깅을 다시 켤 수 있고 초기화도 막혀 있지 않습니다. 두 길 중 하나를 고르세요.\n" +
                "① 계정(Google·삼성·카카오톡 등)을 모두 지우고 PC(adb)로 바로 다시 등록\n" +
                "② 공장 초기화 후 계정 없이 시작해 QR로 등록\n" +
                "등록한 뒤 Google 계정은 '계정 추가 허용'(보호자 앱 ACCOUNTS 10, 또는 금융·결제 앱 → 삼성 계정 로그인 허용) 동안 다시 로그인하면 됩니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
        })
        if (Protection.isLight(this@MainActivity)) addView(strongModeCard())
        addView(ui.sectionLabel("QR로 등록 (권장, PC 없음)"))
        addView(ui.card {
            addView(ui.heading("보호자 앱의 QR로 등록"))
            addView(ui.body("1. 보호자 폰의 'KidGuard 보호자' 앱 → 기타 → '자녀 폰 등록 QR'을 엽니다.\n" +
                "2. 이 폰을 공장 초기화합니다 (설정 → 일반 → 초기화). 지금 이 앱과 데이터는 지워집니다.\n" +
                "3. 초기화 후 첫 '시작' 화면의 빈 곳을 6번 빠르게 누릅니다. QR 리더가 열립니다.\n" +
                "4. 보호자 앱의 QR을 찍고, 안내에 따라 진행합니다 (Wi-Fi 연결 → KidGuard 내려받기 → 관리 권한 등록).\n" +
                "5. 휴대폰 기본 설정이 끝나면 KidGuard가 열리고 처음 설정 4단계가 이어집니다.").apply { setPadding(0, ui.dp(6), 0, ui.dp(8)) })
            addView(ui.caption("QR 리더가 안 열리면: 첫 화면(언어 선택)에서만 됩니다. Wi-Fi·계정 화면으로 넘어갔다면 다시 초기화하세요. " +
                "보호자 앱이 없으면 릴리스의 kidguard-provisioning-qr.png를 PC 화면이나 종이에 띄워 찍어도 됩니다."))
        })
        addView(ui.sectionLabel("PC(adb)로 등록"))
        if (!owner) addPrecheck(this)
        addView(ui.card {
            addView(ui.heading("1. 계정 지우기"))
            addView(ui.body("설정 → 계정 및 백업 → 계정 관리에서 모든 계정을 지웁니다. 카카오톡 같은 앱이 만든 계정은 그 앱을 지워야 없어집니다. PC에서 남은 계정을 확인하세요 (Accounts: 0 만 나와야 함):").apply { setPadding(0, ui.dp(6), 0, ui.dp(8)) })
            // 폰 안에서 grep 으로 찾는다 (Windows findstr 은 띄어쓰기를 "또는"으로 읽고 한글 출력에서 오류가 남)
            addView(code("adb shell \"dumpsys account | grep -E 'Accounts:|Account \\{'\""))
            addView(ui.caption("Account {name=…} 줄이 나오면 그 계정이 남아 있는 것입니다.").apply { setPadding(0, ui.dp(8), 0, 0) })
        })
        addView(ui.card {
            addView(ui.heading("2. 관리 권한 등록"))
            addView(ui.body("휴대폰의 USB 디버깅을 켜고 PC에 연결한 뒤:").apply { setPadding(0, ui.dp(6), 0, ui.dp(8)) })
            addView(code("adb shell dpm set-device-owner com.kidguard.app/.KidGuardAdminReceiver"))
            addView(ui.caption("\"Success: Device owner set\"가 나오면 성공입니다. 처음 한 번만 하면 되고, 앱 업데이트 뒤에도 그대로 남습니다.").apply { setPadding(0, ui.dp(8), 0, ui.dp(10)) })
            addView(ui.body("(선택) 앱 하루 사용 시간 규칙을 쓸 때만:"))
            addView(code("adb shell appops set com.kidguard.app GET_USAGE_STATS allow").apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(6) })
            addView(ui.caption("adb 대신 처음 설정 4단계(또는 고급 설정)의 '사용 시간 측정 권한'을 눌러 켜도 됩니다.").apply { setPadding(0, ui.dp(8), 0, 0) })
        })
        addView(ui.card {
            addView(ui.heading("흔한 오류"))
            addView(ui.body("• \"already some accounts\": 계정이 남아 있습니다 → 1번을 다시\n• \"several users\": Secure Folder나 듀얼 메신저가 있습니다 → 지우거나 초기화\n• 그래도 안 되면 공장 초기화 후 계정 없이 시작하고, 등록 전에는 다른 앱을 설치하지 마세요").apply { setPadding(0, ui.dp(6), 0, 0) })
        })
        addView(ui.button("다시 확인") {
            nav.refresh(force = true)
            Dialogs.toast(this@MainActivity, if (policy.isDeviceOwner) "관리 권한이 확인되었습니다" else "아직 관리 권한이 없습니다")
        })
    }

    /** 관리 권한 등록 전 점검 카드: 보이는 계정, 계정을 만드는 앱, 프로필 수. */
    /** 등록 전 점검: 맨 위에 결론(🔴 막힘 / 🟡 직접 확인 / 🟢 등록 가능), 항목마다 색. */
    internal var precheckGoogle = false
    internal var precheckSamsung = false

    private fun addPrecheck(parent: LinearLayout) {
        val r = OwnerPrecheck.run(this)
        val v = kidguard.core.OwnerVerdict.of(r.visibleAccounts, r.accountApps, r.profiles, precheckGoogle, precheckSamsung)
        val tone = when (v.level) { kidguard.core.OwnerVerdict.Level.BLOCKED -> Tone.DANGER; kidguard.core.OwnerVerdict.Level.CHECK -> Tone.WARNING; else -> Tone.SUCCESS }
        val dot = when (v.level) { kidguard.core.OwnerVerdict.Level.BLOCKED -> "🔴"; kidguard.core.OwnerVerdict.Level.CHECK -> "🟡"; else -> "🟢" }
        parent.addView(ui.notice(kidguard.core.OwnerVerdict.headline(v), tone, dot))
        parent.addView(ui.card {
            addView(ui.heading("등록 전 점검"))
            addView(ui.caption("계정이 하나라도 있거나 보안 폴더·듀얼 메신저가 있으면 등록이 실패합니다.").apply { setPadding(0, ui.dp(4), 0, ui.dp(8)) })
            addView(ui.fact("프로필", if (r.profiles <= 1) "1개 ✓ (정상: 이 폰 사용자 하나)" else "${r.profiles}개 ✗ (보안 폴더·듀얼 메신저·업무 프로필 지우기)",
                if (r.profiles <= 1) Tone.SUCCESS.fg else Tone.DANGER.fg))
            addView(ui.fact("앱에 보이는 계정", if (r.visibleAccounts.isEmpty()) "없음 (Google·삼성 계정은 확인 불가)" else r.visibleAccounts.joinToString("\n") + " ✗",
                if (r.visibleAccounts.isEmpty()) Palette.SUBTEXT else Tone.DANGER.fg))
            addView(ui.fact("계정을 만드는 앱", if (r.accountApps.isEmpty()) "없음 ✓" else r.accountApps.joinToString(", ") + " ✗ (등록이 끝날 때까지 지우기)",
                if (r.accountApps.isEmpty()) Tone.SUCCESS.fg else Tone.DANGER.fg))
            addView(ui.fact("Google 계정", if (precheckGoogle) "없음 ✓ (직접 확인함)" else "확인 불가 ⚠️ 직접 확인", if (precheckGoogle) Tone.SUCCESS.fg else Tone.WARNING.fg))
            addView(ui.fact("삼성 계정", if (precheckSamsung) "없음 ✓ (직접 확인함)" else "확인 불가 ⚠️ 직접 확인", if (precheckSamsung) Tone.SUCCESS.fg else Tone.WARNING.fg))
            addView(ui.caption("Android는 다른 앱의 계정(Google·삼성)을 보여 주지 않습니다. '계정 관리 열기'에서 확인하고 지운 뒤 아래를 누르세요. 마지막 확인은 PC의 dumpsys 명령입니다.").apply { setPadding(0, ui.dp(8), 0, ui.dp(6)) })
            addView(ui.chips(listOf(
                ui.chip(if (precheckGoogle) "✓ Google 계정 없음" else "Google 계정 없음 (지웠습니다)", precheckGoogle) { precheckGoogle = !precheckGoogle; nav.refresh(force = true) },
                ui.chip(if (precheckSamsung) "✓ 삼성 계정 없음" else "삼성 계정 없음 (지웠습니다)", precheckSamsung) { precheckSamsung = !precheckSamsung; nav.refresh(force = true) },
            )))
            addView(ui.buttons(
                ui.button("계정 관리 열기", ButtonStyle.SECONDARY) { runCatching { openExternal(Intent(Settings.ACTION_SYNC_SETTINGS)) } },
                ui.button("다시 점검", ButtonStyle.SECONDARY) { nav.refresh(force = true) },
            ))
        })
    }

    /** 받은 명령 기록 (KG 문자만, 코드는 가려서). */
    internal fun commandLogScreen(): Screen = Screen("받은 명령 기록", "보호자 문자가 왔는지, 어떻게 처리됐는지") {
        addView(ui.notice("KG로 시작하는 문자만 기록합니다 (일반 문자는 기록하지 않음). 코드는 가려서 보여 줍니다.", Tone.NEUTRAL, "ℹ️"))
        val log = store.commandLog().reversed()
        if (log.isEmpty()) { addView(ui.notice("아직 받은 명령이 없습니다. 보호자 앱에서 '지금 상태 확인'을 눌러 보세요.", Tone.INFO)); return@Screen }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.KOREA)
        log.take(50).forEach { e ->
            addView(ui.card(12) {
                addView(ui.caption("${fmt.format(Date(e.atMs))} · ${e.from}", if (e.ok) Tone.SUCCESS.fg else Tone.DANGER.fg))
                addView(ui.text(kidguard.core.ReplyParser.describeCommand(e.text), 15f, bold = true).apply { setPadding(0, ui.dp(4), 0, 0) })
                addView(ui.caption((if (e.ok) "✓ " else "✗ ") + e.result, Palette.TEXT).apply { setPadding(0, ui.dp(2), 0, 0) })
            })
        }
    }

    // ---------- 앱 업데이트 ----------

    /** 업데이트 진행 상황 (화면에 표시). */
    internal var updateMessage: Pair<Boolean, String>? = null
    internal var updateLatest: kidguard.core.UpdateManifest? = null

    internal fun updateScreen(): Screen = Screen("앱 업데이트", "새 버전 확인과 설치") {
        val current = com.kidguard.ui.AppUpdater.installedVersionName(this@MainActivity)
        addView(ui.notice("새 버전을 GitHub 릴리스에서 받아 설치합니다. 관리 권한이 있어 확인 창 없이 설치되고, 설정은 그대로 남습니다. " +
            "인터넷 제한 중에도 이 앱은 받을 수 있지만 Wi-Fi나 데이터 연결은 필요합니다.", Tone.NEUTRAL, "ℹ️"))
        addView(ui.card {
            addView(ui.fact("지금 버전", current))
            addView(ui.fact("최신 버전", updateLatest?.versionName ?: "확인 전"))
            addView(ui.fact("받는 곳", Updates.repo.ifEmpty { "설정 안 됨 (직접 빌드한 앱)" }))
        })
        updateMessage?.let { (ok, text) -> addView(ui.notice(text, if (ok) Tone.INFO else Tone.DANGER, if (ok) "⏳" else "✗")) }
        val newer = updateLatest?.isNewerThan(com.kidguard.ui.AppUpdater.installedVersionCode(this@MainActivity)) == true
        if (newer) addView(ui.button("${updateLatest!!.versionName}(으)로 업데이트") {
            Dialogs.confirm(this@MainActivity, "업데이트할까요?", "$current → ${updateLatest!!.versionName}\n설치하는 동안 앱이 잠시 닫혔다가 다시 열립니다. 끝나면 보호자에게 완료 문자가 갑니다.", "업데이트") {
                runUpdate(onlyCheck = false)
            }
        })
        addView(ui.button("새 버전 확인", if (newer) ButtonStyle.SECONDARY else ButtonStyle.PRIMARY) { runUpdate(onlyCheck = true) })
        addView(ui.caption("보호자 앱의 '앱 업데이트 → 자녀 폰 업데이트'(문자 UPDATE)로 멀리서도 할 수 있습니다.").apply { setPadding(ui.dp(4), ui.dp(12), 0, 0) })
    }

    private fun runUpdate(onlyCheck: Boolean) {
        updateMessage = true to (if (onlyCheck) "확인 중…" else "시작하는 중…")
        nav.refresh(force = true)
        Updates.start(this, notify = null, onlyCheck = onlyCheck) { _, ok, text, m ->
            runOnUiThread {
                if (m != null) updateLatest = m
                updateMessage = ok to text
                nav.refresh(force = true)
            }
        }
    }

    // ---------- 비상 마스터키 ----------

    internal fun masterScreen(): Screen = Screen("비상 마스터키", "보호자 휴대폰이 없을 때 쓰는 1회용 코드") {
        addView(ui.notice("보호자 휴대폰을 쓸 수 없을 때, 빌린 휴대폰에서 'KG 코드' 문자를 보내거나 자녀에게 코드 하나를 불러 주어 이 휴대폰에 넣게 합니다. 각 코드는 한 번만 쓸 수 있습니다.", Tone.NEUTRAL, "ℹ️"))
        addView(ui.card {
            addView(ui.fact("남은 코드", "${store.masterRemaining}개", if (store.masterRemaining <= 2) Tone.WARNING.fg else Palette.TEXT))
            addView(ui.fact("받을 이메일", if (MailSender.isConfigured(this@MainActivity)) MailSender.mask(store.mailTo) else "설정 안 됨"))
        })
        addView(ui.button("새 코드 8개 만들기") {
            Dialogs.confirm(this@MainActivity, "새 코드 만들기", "새 코드를 만들면 남은 코드는 모두 쓸 수 없게 됩니다.", "만들기") {
                val (codes, book) = MasterCodes.generate(); store.saveNewMaster(book); shownCodes = codes
                nav.push(codesScreen())
            }
        })
        addView(ui.button("이메일 설정", ButtonStyle.SECONDARY) { nav.push(mailScreen(sendShownAfterSave = false)) })
    }

    private fun addCodes(target: LinearLayout) {
        target.addView(ui.card {
            shownCodes.chunked(2).forEachIndexed { r, pair ->
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    pair.forEachIndexed { c, code ->
                        addView(ui.text("${r * 2 + c + 1}. $code", 17f, Palette.TEXT, bold = true).apply {
                            typeface = android.graphics.Typeface.MONOSPACE; setPadding(0, ui.dp(6), 0, ui.dp(6))
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                })
            }
        })
    }

    internal fun codesScreen(): Screen = Screen("새 비상 마스터키", autoRefresh = false) {
        addView(ui.notice("지금만 보입니다. 종이에 적거나, 보호자 앱으로 받거나, 이메일로 받은 뒤 '다 보관했습니다'를 누르세요.", Tone.WARNING, "🗝️"))
        addCodes(this)
        val status = ui.caption("")
        addView(status)
        addView(ui.button("📷 보호자 앱으로 받기 (QR)", ButtonStyle.SECONDARY) { nav.push(codesQrScreen()) })
        if (MailSender.isConfigured(this@MainActivity)) emailShownCodes(status)
        addView(ui.button(if (MailSender.isConfigured(this@MainActivity)) "이메일 다시 보내기" else "이메일로 받기", ButtonStyle.SECONDARY) {
            if (MailSender.isConfigured(this@MainActivity)) emailShownCodes(status) else nav.push(mailScreen(sendShownAfterSave = true))
        })
        addView(ui.button("다 보관했습니다") { shownCodes = emptyList(); nav.back(); nav.refresh(force = true) })
    }

    /**
     * 비상 코드를 보호자 앱으로 옮기는 QR (연결 키로 암호화). 인터넷·메일 계정이 없어도 된다.
     * 보호자 앱이 받은 코드를 보호자 폰의 메일·메모 앱으로 보관하게 한다.
     */
    internal fun codesQrScreen(): Screen = Screen("보호자 앱으로 받기", autoRefresh = false) {
        val secret = store.secret
        if (secret == null || shownCodes.isEmpty()) {
            addView(ui.notice("보여 줄 비상 코드가 없습니다. 비상 마스터키에서 새 코드를 만들어 주세요.", Tone.WARNING)); return@Screen
        }
        addView(ui.notice("보호자 앱 → 비상 마스터키 → '📷 자녀 폰의 비상 코드 QR 찍기'로 아래 QR을 찍으세요. " +
            "보호자 앱이 코드를 보여 주고, 보호자 폰의 메일·메모로 보관할 수 있게 합니다. 인터넷은 필요 없습니다.", Tone.INFO, "📷"))
        addView(ui.card {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(this@MainActivity).apply {
                setImageBitmap(qr(kidguard.core.MasterTransfer.qr(secret, shownCodes, System.currentTimeMillis()), 720)); adjustViewBounds = true
            }, LinearLayout.LayoutParams(ui.dp(260), ui.dp(260)))
            addView(ui.caption("연결된 보호자 앱만 읽을 수 있게 암호화되어 있습니다").apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(8), 0, 0) })
        })
        addView(ui.button("다 찍었습니다") { nav.back() })
    }

    private fun emailShownCodes(status: android.widget.TextView?) {
        val codes = shownCodes
        if (codes.isEmpty()) return
        status?.text = "이메일 보내는 중…"
        Thread {
            val r = MailSender.sendCodes(this, codes)
            runOnUiThread {
                val line = r.fold({ "✓ ${MailSender.mask(store.mailTo)} 로 보냈습니다. 메일이 왔는지 확인하세요." },
                    { "✗ 메일을 보내지 못했습니다: ${it.message ?: it.javaClass.simpleName}" })
                status?.text = line
                Dialogs.result(this, "마스터키 이메일", listOf(line) + if (r.isFailure) listOf("Wi-Fi나 데이터 연결을 확인하거나, 종이에 적어 두세요.") else emptyList())
            }
        }.start()
    }

    /** 마스터키를 받을 이메일 설정. */
    internal fun mailScreen(sendShownAfterSave: Boolean): Screen = Screen("마스터키 이메일", autoRefresh = false) {
        addView(ui.notice("새 마스터키를 만들 때 보호자 이메일로 자동으로 보냅니다. 보내는 계정은 이 용도로만 쓰는 Gmail을 권장합니다 (비밀번호가 이 휴대폰에 저장되기 때문).", Tone.NEUTRAL, "ℹ️"))
        val to = ui.field("받을 이메일 (보호자)", "parent@example.com", store.mailTo, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val user = ui.field("보내는 Gmail 주소", "sender@gmail.com", store.smtpUser, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val pass = ui.field("보내는 계정의 앱 비밀번호", if (store.smtpPassword.isEmpty()) "16자리" else "저장됨 (바꿀 때만 입력)", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            "Google 계정 → 보안 → 2단계 인증을 켠 뒤 '앱 비밀번호'에서 만듭니다.")
        addView(to.view); addView(user.view); addView(pass.view)
        addView(ui.button("저장하고 시험 메일 보내기") {
            if (!MasterMail.isEmail(to.value) || !MasterMail.isEmail(user.value)) {
                Dialogs.info(this@MainActivity, "이메일 주소를 확인해 주세요", "받을 이메일과 보내는 Gmail 주소를 모두 넣어 주세요."); return@button
            }
            val p = pass.value.replace(" ", "")
            if (p.isEmpty() && store.smtpPassword.isEmpty()) { Dialogs.info(this@MainActivity, "앱 비밀번호가 필요합니다", "보내는 계정의 앱 비밀번호를 넣어 주세요."); return@button }
            store.mailTo = to.value; store.smtpUser = user.value; if (p.isNotEmpty()) store.smtpPassword = p
            pass.edit.text.clear()
            Dialogs.toast(this@MainActivity, "시험 메일 보내는 중…")
            Thread {
                val r = MailSender.send(this@MainActivity, SmtpClient.Mail(user.value, to.value, "KidGuard 시험 메일",
                    "자녀 폰의 KidGuard가 이 주소로 비상 마스터키를 보낼 수 있습니다."))
                runOnUiThread {
                    Dialogs.result(this@MainActivity, "시험 메일", listOf(r.fold({ "✓ 보냈습니다. 받은편지함(또는 스팸함)을 확인하세요." },
                        { "✗ 보내지 못했습니다: ${it.message ?: it.javaClass.simpleName}" })))
                    if (r.isSuccess && sendShownAfterSave && shownCodes.isNotEmpty()) emailShownCodes(null)
                }
            }.start()
        })
    }

    // ---------- 고급 설정 ----------

    internal fun advancedScreen(): Screen = Screen("고급 설정", "VPN 락다운, 권한, 시험용 기능") {
        val usage = UsageReader.hasAccess(this@MainActivity)
        addView(ui.listCard(listOf(
            // 앱별 허용이 실제 폰에서 되는지: DNS 질의를 보낸 앱을 알아내는 비율 (검증 2-5)
            ui.row("앱 구분 시험", FilterVpnService.Stats.text(), if (FilterVpnService.Stats.probe) "켜짐" else "꺼짐", "🔍", Tone.NEUTRAL, Palette.PRIMARY) {
                FilterVpnService.Stats.probe = !FilterVpnService.Stats.probe; nav.refresh(force = true)
            },
            if (Protection.isLight(this@MainActivity)) ui.row("상시 VPN (설정)", "가벼운 모드: 설정 → VPN → KidGuard 톱니 → 상시 VPN", null, "🔐", Tone.NEUTRAL) {
                openExternal(Intent(Settings.ACTION_VPN_SETTINGS))
            } else
            ui.row("VPN 락다운", "필터가 꺼지면 인터넷을 모두 막습니다", if (store.lockdown) "켜짐" else "꺼짐", "🔐",
                if (store.lockdown) Tone.SUCCESS else Tone.NEUTRAL, Palette.PRIMARY) {
                Dialogs.confirm(this@MainActivity, "VPN 락다운 ${if (store.lockdown) "끄기" else "켜기"}",
                    "락다운을 켜면 허용 사이트도 열리지 않을 수 있습니다 (검증 2-3). 바꿀까요?", "바꾸기") {
                    store.lockdown = !store.lockdown; InternetGate.apply(this@MainActivity)
                    Dialogs.toast(this@MainActivity, "락다운 ${if (store.lockdown) "켬" else "끔"}"); nav.refresh()
                }
            },
            ui.row("사용 시간 측정 권한", "앱 하루 사용 시간 규칙에 필요", if (usage) "있음" else "없음", "📊",
                if (usage) Tone.SUCCESS else Tone.WARNING, Palette.PRIMARY) { openExternal(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
            ui.row("VPN 연결 허용", "관리 권한 없이 시험할 때만", null, "🔌", Tone.NEUTRAL) {
                val consent = VpnService.prepare(this@MainActivity)
                if (consent != null) openExternal(consent, REQ_VPN) else { InternetGate.apply(this@MainActivity); Dialogs.toast(this@MainActivity, "이미 허용되어 있습니다") }
            },
        )))
        if (BuildConfig.DEBUG) {
            addView(ui.sectionLabel("시험용"))
            addView(ui.button("완전 해제 (관리 권한까지 삭제)", ButtonStyle.DANGER) {
                Dialogs.confirm(this@MainActivity, "완전 해제",
                    "관리 권한까지 지웁니다. 이 앱에서는 다시 켤 수 없고, USB 디버깅으로 다시 등록하거나 초기화해야 합니다.\n\n잠시 끄려면 '보호 상태 → 잠시 끄기'를 쓰세요.", "완전 해제") {
                    Releaser.start(this@MainActivity, "자녀 폰 보호자 설정에서") { log -> Dialogs.result(this@MainActivity, "완전 해제", log + "보호자에게 알렸습니다"); nav.refresh(force = true) }
                }
            })
        }
    }

    // ================= 모드 (강한 모드 / 가벼운 모드) =================

    /** 처음 설정 전: 관리 권한이 없으면 모드를 고른다. */
    internal fun modeChoiceScreen(): Screen = Screen("어떻게 보호할까요?", "처음 한 번 고릅니다", autoRefresh = false) {
        addView(ui.notice("이 폰에는 KidGuard 관리 권한이 없습니다. Family Link로 감독되는 Google 계정을 쓰는 폰은 관리 권한을 둘 수 없습니다 (한 폰에 관리자는 하나뿐). 그런 폰은 가벼운 모드로 설정하세요.", Tone.INFO, "🧭"))
        addView(ui.card {
            addView(ui.heading("🍃  가벼운 모드 (Family Link와 함께)"))
            addView(ui.body("초기화 없이 지금 폰에 바로 설정합니다. Family Link가 폰 관리·앱 설치 승인·사용 시간·위치를 맡고, KidGuard는 폰 전체 사이트 필터, 문자로 원격 제어, 인터넷 열기·닫기, 시간 더 주기, 지금 잠그기, 알람, 매일 보고를 맡습니다.").apply { setPadding(0, ui.dp(6), 0, ui.dp(4)) })
            addView(ui.caption("한계: 자녀가 설정에서 VPN을 끊거나 권한을 끌 수 있습니다 (끄면 보호자에게 바로 알림). 초기화·안전 모드·다른 VPN은 막지 못합니다."))
            addView(ui.button("가벼운 모드로 설정") {
                store.mode = Store.MODE_LIGHT
                store.lightGranted = null
                nav.home(); resumeSetup()
            })
        })
        addView(ui.card {
            addView(ui.heading("🛡️  강한 모드 (관리 권한)"))
            addView(ui.body("공장 초기화 후 QR(또는 PC)로 관리 권한을 등록합니다. 설정 우회(초기화, 안전 모드, 개발자 옵션, 다른 VPN)까지 막고, 자녀가 필터를 끌 수 없습니다. Family Link 감독 계정과는 함께 쓸 수 없습니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
            addView(ui.button("관리 권한 등록 방법", ButtonStyle.SECONDARY) { nav.push(ownerGuideScreen()) })
        })
        addView(ui.caption("두 모드의 자세한 차이는 저장소의 docs/MODES.md 에 있습니다. 나중에 감독을 끝내면 초기화 후 강한 모드로 바꿀 수 있습니다.").apply { setPadding(ui.dp(4), ui.dp(12), 0, 0) })
    }

    /** 보호자 설정 → 모드: 지금 모드, 두 모드의 차이, Family Link와 나눠 쓰기, 강한 모드로 바꾸기. */
    internal fun modeScreen(): Screen = Screen("모드", "강한 모드와 가벼운 모드") {
        val mode = policy.mode
        addView(ui.hero(mode?.label ?: "보호 꺼짐", mode?.detail ?: "모드를 고르지 않았습니다", if (mode == null) Tone.NEUTRAL else Tone.INFO, if (mode == kidguard.core.ProtectionMode.LIGHT) "🍃" else "🛡️"))
        val light = mode == kidguard.core.ProtectionMode.LIGHT
        if (light) addView(ui.button("권한 받기", ButtonStyle.SECONDARY) { nav.push(lightPermissionsScreen()) })
        addView(ui.sectionLabel(if (light) "가벼운 모드에서 되는 것" else "두 모드의 차이"))
        kidguard.core.Feature.entries.forEach { f ->
            val sup = f.support(mode ?: kidguard.core.ProtectionMode.STRONG)
            addView(ui.card(12) {
                addView(ui.text("${sup.level.mark}  ${f.title}", 15f, bold = true))
                addView(ui.caption(sup.how).apply { setPadding(0, ui.dp(4), 0, 0) })
                if (!light) addView(ui.caption("가벼운 모드: ${f.light.level.mark} ${f.light.how}").apply { setPadding(0, ui.dp(4), 0, 0) })
                if (light) f.familyLink?.let { addView(ui.caption("Family Link: $it", Tone.INFO.fg).apply { setPadding(0, ui.dp(4), 0, 0) }) }
            }.apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(6) })
        }
        if (light) addView(strongModeCard())
    }

    /** 가벼운 모드 → 강한 모드로 바꾸는 길 (Family Link 감독을 끝냈을 때). */
    private fun strongModeCard() = ui.card {
        background = ui.rounded(Tone.NEUTRAL.bg, 16)
        addView(ui.heading("강한 모드로 바꾸기"))
        addView(ui.body("자녀가 14세가 되어 감독을 끝내거나 Family Link를 그만두면 강한 모드로 바꿀 수 있습니다.\n" +
            "1. 보호자 설정 → 보호 상태 → 완전 해제 (또는 보호자 앱에서 RELEASE)\n" +
            "2. Family Link에서 감독 끝내기, 폰의 계정 백업 (사진·연락처·카카오톡 채팅)\n" +
            "3. 공장 초기화 → 첫 화면 6번 누르기 → 보호자 앱의 '자녀 폰 등록 QR'로 등록 (관리 권한 등록 방법 참고)\n" +
            "4. 처음 설정을 다시 하고, Google 계정은 '계정 추가 허용' 중에 로그인").apply { setPadding(0, ui.dp(6), 0, ui.dp(4)) })
        addView(ui.button("관리 권한 등록 방법", ButtonStyle.SECONDARY) { nav.push(ownerGuideScreen()) })
    }

    /** 첫 화면: 가벼운 모드에서 꼭 필요한 권한이 빠졌으면 빨간 카드. */
    private fun addLightWarning(target: LinearLayout) {
        if (!store.isConfigured || store.setupStep in 0..3) return
        val missing = kidguard.core.LightPermissions.missing(LightState.granted(this)).filter { it.required }
        if (missing.isEmpty()) return
        target.addView(ui.card {
            background = ui.rounded(Tone.DANGER.bg, 16)
            addView(ui.text("🔑  권한이 빠졌습니다: ${missing.joinToString(", ") { it.label }}", 17f, Tone.DANGER.fg, bold = true))
            addView(ui.body("못 쓰는 기능: " + missing.joinToString("; ") { it.breaks } + ". 보호자에게 알렸습니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
            addView(ui.button("권한 받기") { nav.push(lightPermissionsScreen()) })
        })
    }

    /** 가벼운 모드 권한 받기 화면 (처음 설정 4단계와 보호자 설정에서). 누구나 열 수 있다 (권한을 켜는 것만 함). */
    internal fun lightPermissionsScreen(): Screen = Screen("권한 받기", "가벼운 모드에 필요한 권한") {
        addView(ui.notice("하나씩 눌러 켜 주세요. 빨간 것은 꼭 필요하고, 켜지 않으면 적힌 기능을 쓸 수 없습니다. 켜 둔 권한이 꺼지면 보호자에게 바로 알립니다.", Tone.INFO, "🔑"))
        addLightPermissionRows(this)
        addView(ui.sectionLabel("Family Link에서 할 일 (보호자 폰)"))
        addView(ui.card {
            addView(ui.body("• KidGuard를 '항상 허용' 앱으로 (사용 시간이 끝나도 막히지 않게)\n" +
                "• 개발자 옵션 막기, 출처를 알 수 없는 앱 설치 막기 (KidGuard 설치·업데이트 때만 잠시 허용)\n" +
                "• 앱 설치 승인, 앱별 사용 시간, 위치\n" +
                "• 자녀가 KidGuard 권한을 끄지 못하게 할 수 있는지는 기기마다 다릅니다 (검증 0-3)").apply { setPadding(0, ui.dp(4), 0, 0) })
        })
    }

    /** 권한 한 줄씩: 켜짐(초록) / 꺼짐(꼭 필요하면 빨강, 선택이면 노랑) + 못 쓰는 기능. 누르면 그 설정으로. */
    private fun addLightPermissionRows(target: LinearLayout) {
        val granted = LightState.granted(this)
        val k = kidguard.core.LightPermissions.Key.entries
        val missingRequired = k.count { it.required && it !in granted }
        target.addView(ui.notice(if (missingRequired == 0) "꼭 필요한 권한이 모두 켜져 있습니다" else "꼭 필요한 권한 ${missingRequired}개가 꺼져 있습니다",
            if (missingRequired == 0) Tone.SUCCESS else Tone.DANGER, if (missingRequired == 0) "✅" else "⛔"))
        target.addView(ui.listCard(k.map { key ->
            val on = key in granted
            val tone = when { on -> Tone.SUCCESS; key.required -> Tone.DANGER; else -> Tone.WARNING }
            ui.row(key.label, if (on) "켜짐" else "꺼지면 못 씀: ${key.breaks}", if (on) "켜짐" else "켜기", LIGHT_ICONS[key], tone, tone.fg) { openLightPermission(key) }
        }))
        target.addView(ui.listCard(listOf(
            ui.row("상시 VPN 켜기 (권장)", "설정 → VPN → KidGuard 톱니 → '상시 VPN'. 재부팅 뒤에도 필터가 저절로 켜집니다", null, "🔁", Tone.INFO) {
                openExternal(Intent(Settings.ACTION_VPN_SETTINGS))
            },
            ui.row("'제한된 설정' 허용", "문자·접근성이 회색으로 눌리지 않을 때: 앱 정보 → ⋮ → 제한된 설정 허용", null, "🧩", Tone.NEUTRAL) {
                openExternal(PermissionHelp.appInfoIntent(this@MainActivity))
            },
        )).apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(8) })
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun openLightPermission(key: kidguard.core.LightPermissions.Key) {
        val pkgUri = android.net.Uri.parse("package:$packageName")
        runCatching {
            when (key) {
                kidguard.core.LightPermissions.Key.SMS -> PermissionHelp.request(this, REQ_SMS)
                kidguard.core.LightPermissions.Key.VPN -> VpnService.prepare(this)?.let { openExternal(it, REQ_VPN) }
                    ?: run { InternetGate.apply(this); Dialogs.toast(this, "VPN 연결이 이미 허용되어 있습니다. 필터를 켭니다") }
                kidguard.core.LightPermissions.Key.DEVICE_ADMIN -> openExternal(Intent(android.app.admin.DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(android.app.admin.DevicePolicyManager.EXTRA_DEVICE_ADMIN, KidGuardAdminReceiver.component(this))
                    .putExtra(android.app.admin.DevicePolicyManager.EXTRA_ADD_EXPLANATION, "보호자의 '지금 잠그기'로 화면을 끄고, KidGuard를 바로 지우지 못하게 합니다. 끄면 보호자에게 알림이 갑니다."))
                kidguard.core.LightPermissions.Key.OVERLAY -> openExternal(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri))
                kidguard.core.LightPermissions.Key.USAGE -> openExternal(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                kidguard.core.LightPermissions.Key.ACCESSIBILITY -> {
                    Dialogs.info(this, "접근성 켜기", "설정 → 접근성 → 설치된 앱(설치된 서비스) → 'KidGuard 앱 시간 제한' → 켜기.\n\n회색으로 켜지지 않으면 '제한된 설정' 허용을 먼저 하세요. KidGuard는 앞에 열린 앱 이름만 보고 화면 내용은 읽지 않습니다.")
                    openExternal(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                kidguard.core.LightPermissions.Key.NOTIFICATIONS ->
                    if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
                    else openExternal(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                kidguard.core.LightPermissions.Key.BATTERY -> openExternal(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
            }
        }.onFailure { Dialogs.info(this, key.label, "설정 화면을 열 수 없습니다: ${it.message}. 설정 앱에서 직접 켜 주세요.") }
    }

    // ================= 비상 코드 (보호자 휴대폰을 쓸 수 없을 때) =================

    internal fun emergencyScreen(): Screen = Screen("보호자 휴대폰을 쓸 수 없을 때", autoRefresh = false) {
        addView(ui.notice("보호자 휴대폰을 쓸 수 없을 때 6자리 비상 코드로 바로 합니다. 코드는 한 번만 쓸 수 있고, 쓰면 보호자 번호로 알림 문자가 갑니다.", Tone.WARNING, "🆘"))
        addView(ui.sectionLabel("무엇을 할까요?"))
        addView(ui.chips(EmergencyAction.entries.map { a -> ui.chip(a.label, a == emergencyAction) { emergencyAction = a; nav.refresh(force = true) } }))
        addView(ui.caption(emergencyAction.help).apply { setPadding(ui.dp(4), ui.dp(8), 0, ui.dp(4)) })
        when (emergencyAction) {
            // 잠시 풀기는 잠금 화면과 같은 화면을 쓴다 (코드 입력, 시간, 인터넷)
            EmergencyAction.UNLOCK -> Emergency.build(ui, this) { lines ->
                Dialogs.result(this@MainActivity, "비상 해제", lines)
                if (lines.any { it.startsWith("✓") }) nav.home()
            }
            else -> {
                var minutes: Int? = 60
                if (emergencyAction == EmergencyAction.SUSPEND) {
                    val box = ui.column()
                    fun draw() {
                        box.removeAllViews()
                        box.addView(ui.chips(listOf<Int?>(30, 60, 120, 240, null).map { m ->
                            ui.chip(m?.let { kidguard.core.RuleText.duration(it) } ?: "다시 켤 때까지", m == minutes) { minutes = m; draw() }
                        }))
                    }
                    draw(); addView(box)
                }
                val code = Emergency.masterField(ui)
                addView(code.view)
                addView(ui.button(emergencyAction.button, if (emergencyAction == EmergencyAction.RELEASE) ButtonStyle.DANGER else ButtonStyle.PRIMARY) {
                    val run = {
                        when (store.useMasterLocally(code.value)) {
                            Store.CodeResult.OK -> { code.edit.text.clear(); runEmergency(emergencyAction, minutes) }
                            Store.CodeResult.WRONG -> Dialogs.result(this@MainActivity, emergencyAction.label, listOf("✗ 비상 코드가 맞지 않습니다 (이미 쓴 코드일 수 있습니다)"))
                            Store.CodeResult.LOCKED_OUT -> Dialogs.result(this@MainActivity, emergencyAction.label, listOf("✗ 여러 번 틀려 1시간 동안 입력할 수 없습니다"))
                        }
                    }
                    if (emergencyAction == EmergencyAction.RELEASE) Dialogs.confirm(this@MainActivity, "완전 해제",
                        "모든 제한과 관리 권한을 지웁니다. 이 앱에서는 다시 켤 수 없고, 다시 쓰려면 초기화 후 처음부터 등록해야 합니다.", "완전 해제") { run() }
                    else run()
                })
            }
        }
    }

    /** 비상 코드로 바로 하는 일. */
    enum class EmergencyAction(val label: String, val button: String, val help: String) {
        UNLOCK("잠시 풀기", "비상 코드로 풀기", "정한 시간(최대 4시간) 동안 사용 시간 규칙을 풉니다. 원하면 인터넷도 전체로 엽니다."),
        NEW_PARENT("새 보호자 폰 연결", "비상 코드로 새로 연결",
            "보호자 휴대폰을 잃어버렸거나 연결 키가 없을 때: 보호자 번호를 확인하고 새 QR로 연결합니다. 이전 보호자 앱과 Google OTP의 코드는 쓸 수 없게 됩니다."),
        ADD_PARENT("보호자 폰 추가", "비상 코드로 QR 보기", "지금 연결 그대로 다른 보호자 폰(또는 다시 설치한 보호자 앱)에 연결할 QR을 보여 줍니다. 기존 보호자 폰도 계속 동작합니다."),
        SUSPEND("보호 끄기", "비상 코드로 보호 끄기", "사이트 필터, 사용 시간 규칙, 설정 제한을 끕니다. 관리 권한과 문자 명령은 그대로라 나중에 다시 켤 수 있습니다."),
        RELEASE("완전 해제", "비상 코드로 완전 해제", "관리 권한까지 지워 앱을 삭제할 수 있게 합니다. 되돌릴 수 없습니다."),
    }

    internal var emergencyAction = EmergencyAction.UNLOCK

    private fun runEmergency(action: EmergencyAction, minutes: Int?) {
        when (action) {
            EmergencyAction.UNLOCK -> Unit
            EmergencyAction.NEW_PARENT -> {
                Emergency.notifyParents(this, "자녀 폰 화면에서 비상 코드로 새 보호자 폰 연결을 시작했습니다")
                Recovery.open(this) // 새 연결을 마칠 때까지(최대 2시간) 첫 화면에서도 이어 할 수 있게
                nav.push(emergencyNumbersScreen())
            }
            EmergencyAction.ADD_PARENT -> {
                Emergency.notifyParents(this, "자녀 폰 화면에서 비상 코드로 보호자 폰 추가 QR을 열었습니다")
                nav.push(shareKeyScreen())
            }
            EmergencyAction.SUSPEND -> {
                val lines = policy.suspend(minutes)
                Emergency.notifyParents(this, "자녀 폰 화면에서 비상 코드로 보호를 " + (minutes?.let { "${kidguard.core.RuleText.duration(it)} 동안" } ?: "다시 켤 때까지") + " 껐습니다")
                Dialogs.result(this, "보호 끄기", lines); nav.home()
            }
            EmergencyAction.RELEASE -> {
                Releaser.start(this, "비상 코드로 자녀 폰 화면에서") { log ->
                    Dialogs.result(this, "완전 해제", log + "설정 → 애플리케이션 → KidGuard 에서 앱을 지울 수 있습니다"); nav.home(); nav.refresh(force = true)
                }
            }
        }
    }

    /** 새 보호자 폰 연결 1단계: 보호자 번호 확인 (새 폰이면 번호가 다를 수 있음). */
    internal fun emergencyNumbersScreen(): Screen = Screen("새 보호자 폰 연결", autoRefresh = false) {
        addView(ui.notice("새 보호자 폰의 번호가 맞는지 확인하세요. 이 번호에서 온 문자로만 제어할 수 있습니다.", Tone.INFO, "📞"))
        val f = ui.field("보호자 휴대폰 번호", "010-1234-5678", store.parentNumbers.joinToString(", "), InputType.TYPE_CLASS_PHONE, "여러 명이면 쉼표(,)로 나눠 넣으세요.")
        addView(f.view)
        addView(ui.button("다음: 새 QR로 연결") {
            checkNumbers(f.value, confirm = true) { numbers ->
                store.parentNumbers = numbers
                store.pendingSecret = Totp.newSecret()
                nav.replace(setupLink(first = false, recovery = true))
            }
        })
    }

    // ================= 도우미 =================

    private fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun minutesLeft(until: Long) = ((until - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)
    private fun hhmm(ms: Long) = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(ms))

    companion object {
        private const val REQ_VPN = 1
        private const val REQ_SMS = 2
        private const val REQ_NOTIFY = 3
        private val LIGHT_ICONS = mapOf(
            kidguard.core.LightPermissions.Key.SMS to "💬", kidguard.core.LightPermissions.Key.VPN to "🌐",
            kidguard.core.LightPermissions.Key.DEVICE_ADMIN to "🛠️", kidguard.core.LightPermissions.Key.OVERLAY to "📌",
            kidguard.core.LightPermissions.Key.USAGE to "📊", kidguard.core.LightPermissions.Key.ACCESSIBILITY to "♿",
            kidguard.core.LightPermissions.Key.NOTIFICATIONS to "🔔", kidguard.core.LightPermissions.Key.BATTERY to "🔋",
        )
        private const val REFRESH_MS = 30_000L
    }
}
