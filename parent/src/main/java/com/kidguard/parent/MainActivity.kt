package com.kidguard.parent

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.kidguard.ui.AppUpdater
import com.kidguard.ui.ButtonStyle
import com.kidguard.ui.Dialogs
import com.kidguard.ui.Navigator
import com.kidguard.ui.Navigator.Screen
import com.kidguard.ui.Palette
import com.kidguard.ui.PermissionHelp
import com.kidguard.ui.RuleEditor
import com.kidguard.ui.Tone
import com.kidguard.ui.Ui
import com.kidguard.ui.bigCode
import com.kidguard.ui.ruleList
import kidguard.core.Base32
import kidguard.core.Domains
import kidguard.core.KidStatus
import kidguard.core.ParentLink
import kidguard.core.ProvisioningQr
import kidguard.core.ReplyParser
import kidguard.core.RuleText
import kidguard.core.Totp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 보호자 폰 화면: 자녀 폰 상태 보기와 제어.
 * 버튼을 누르면 OTP 코드를 붙인 명령 문자를 자녀 폰으로 보내고, 답장을 받아 화면을 갱신한다.
 */
class MainActivity : Activity() {
    /** 지금 고른 자녀의 저장소 (자녀를 바꾸면 따라 바뀐다). */
    private val store: ParentStore get() = ParentStore.get(this)
    private lateinit var ui: Ui
    internal lateinit var nav: Navigator
    private val handler = Handler(Looper.getMainLooper())
    private var authedAt = 0L
    private var authPending = false
    /** 코드 화면이 열려 있으면 1초마다 갱신할 글자. */
    private var codeView: TextView? = null
    private var codeLeftView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        nav = Navigator(this, ui)
        // 화면 캡처는 막지 않는다: 보호자 폰은 자녀가 몰래 보지 않는다고 본다 (보호자가 화면을 캡처해 기록·공유할 수 있게).
        setContentView(nav.root)
        nav.setRoot(homeScreen())
        askSmsPermission()
        handleOtpLink(intent)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (!nav.back()) super.onBackPressed() }

    // ---------------- 잠금: 이 휴대폰이 자녀 폰의 열쇠이므로 열 때마다 화면 잠금 확인 ----------------

    override fun onStart() {
        super.onStart()
        val km = getSystemService(KeyguardManager::class.java)
        if (km.isDeviceSecure && !authPending && System.currentTimeMillis() - authedAt > 60_000) {
            @Suppress("DEPRECATION")
            km.createConfirmDeviceCredentialIntent("KidGuard 보호자", "자녀 폰 관리를 열려면 화면 잠금을 확인하세요")
                ?.let { authPending = true; startActivityForResult(it, REQ_AUTH) }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_AUTH) {
            authPending = false
            if (resultCode == RESULT_OK) authedAt = System.currentTimeMillis() else finish()
        }
    }

    override fun onResume() {
        super.onResume()
        Link.listener = { runOnUiThread { Link.notice?.let { n -> Dialogs.toast(this, n); Link.notice = null }; nav.refresh() } }
        nav.refresh()
        tick()
        checkUpdateQuietly()
        ParentRemote.startListening(this) // 인터넷 답장 받기 (앱이 열려 있는 동안)
    }

    override fun onPause() {
        super.onPause()
        ParentRemote.stopListening()
        Link.listener = null
        handler.removeCallbacksAndMessages(null)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        nav.refresh(force = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOtpLink(intent)
    }

    /** 1초마다: 코드 화면의 숫자, 응답 대기 중이면 첫 화면의 경과 시간. */
    /** 코드 카드가 연결 중인 새 키의 숫자를 보일지 (연결 4단계). */
    private var codeUsesLinkKey = false

    private fun tick() {
        val secret = if (codeUsesLinkKey) linkSecret else store.secret
        codeView?.let { v ->
            if (secret != null) {
                val now = System.currentTimeMillis()
                val code = Totp.code(secret, Totp.step(now))
                v.text = "${code.substring(0, 3)} ${code.substring(3)}"
                codeLeftView?.text = "${Totp.STEP_SECONDS - (now / 1000) % Totp.STEP_SECONDS}초 뒤 바뀝니다"
            }
        }
        val s = System.currentTimeMillis() / 1000
        if (store.awaiting != null && (nav.depth == 1 || nav.current?.title == SUSPEND_TITLE) && s % 5 == 0L) nav.refresh()
        if (nav.current?.title == TEST_TITLE && s % 2 == 0L) nav.refresh()
        handler.postDelayed({ tick() }, 1000)
    }

    // ================= 첫 화면 =================

    internal fun homeScreen(): Screen = Screen("KidGuard 보호자", "자녀 폰 관리") {
        codeView = null
        codeUsesLinkKey = false
        addKidSwitcher(this)
        // 연결 중에 멈췄으면: 이어서 하기 / 취소
        store.linkStep?.let { step ->
            addView(ui.card {
                background = ui.rounded(Tone.WARNING.bg, 16)
                val n = when (step) { "QR" -> 1; "NUMBER" -> 2; "OTP" -> 3; "CODE" -> 4; else -> 4 }
                addView(ui.text(if (step == "TEST") "📡  ${store.kidName}: 연결 시험 전입니다" else "🧭  ${store.kidName} 연결을 마저 하세요 ($n/4)", 17f, Tone.WARNING.fg, bold = true))
                addView(ui.body(if (store.linkIsNew) "연결 시험에 성공해야 연결이 끝납니다." else "연결 다시 하기 중입니다. 연결 시험 전까지 지금 연결이 그대로 동작합니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
                addView(ui.buttons(
                    ui.button(if (step == "TEST") "연결 시험" else "이어서 하기") { resumeLink() },
                    ui.button("취소", ButtonStyle.SECONDARY) {
                        Dialogs.confirm(this@MainActivity, "연결 취소", if (store.linkIsNew) "연결 중인 ${store.kidName}을(를) 지웁니다. 다른 자녀에는 영향이 없습니다." else "새 키를 버리고 지금 연결을 그대로 씁니다.", "취소하기") { cancelLink() }
                    },
                ))
            })
        }
        // 예비 열쇠(Google OTP)를 나중에 하기로 했으면
        if (store.isConfigured && !store.otpBackup && store.linkStep == null) addView(ui.card(12) {
            addView(ui.notice("예비 열쇠(Google OTP)가 없습니다. 이 휴대폰을 잃으면 비상 코드 없이는 자녀 폰을 다시 열 수 없습니다.", Tone.WARNING, "🔑"))
            addView(ui.buttons(
                ui.button("Google OTP에 등록") { addToGoogleOtp() },
                ui.button("등록했어요", ButtonStyle.SECONDARY) { store.otpBackup = true; nav.refresh(force = true) },
            ))
        })
        if (PermissionHelp.smsMissing(this@MainActivity)) addView(PermissionHelp.card(ui, this@MainActivity,
            "자녀 폰으로 명령 문자를 보내고 답장을 읽으려면 필요합니다.", REQ_SMS))
        if (parentUpdateAvailable()) addView(ui.card(12) {
            addView(ui.notice("보호자 앱의 새 버전 ${store.updateManifest!!.versionName}이 있습니다.", Tone.INFO, "⬆️"))
            addView(ui.button("앱 업데이트 보기", ButtonStyle.SECONDARY) { nav.push(updateScreen()) })
        })
        if (!store.isConfigured) {
            addView(ui.hero("자녀 폰과 연결해 주세요", "처음 한 번만 하면 됩니다 (약 3분)", Tone.INFO, "👋"))
            addView(ui.card {
                addView(ui.heading("준비물"))
                addView(ui.body("• KidGuard가 설치된 자녀 폰\n• 이 휴대폰의 문자 권한\n• 이 휴대폰의 화면 잠금(PIN·지문)").apply { setPadding(0, ui.dp(6), 0, 0) })
                addView(ui.button("연결 시작") { withScreenLock { startLink() } })
            })
            addView(ui.card {
                addView(ui.heading("자녀 폰에 아직 KidGuard가 없다면"))
                addView(ui.body("PC 없이 QR로 설치하고 관리 권한까지 등록할 수 있습니다. 자녀 폰을 공장 초기화해야 합니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
                addView(ui.button("자녀 폰 등록 QR", ButtonStyle.SECONDARY) { nav.push(enrollQrScreen()) })
            })
            if (!getSystemService(KeyguardManager::class.java).isDeviceSecure)
                addView(ui.notice("이 휴대폰에 화면 잠금이 없습니다. 이 앱이 자녀 폰의 열쇠가 되므로 꼭 설정해 주세요.", Tone.DANGER, "⚠️"))
            // 자녀 폰이 없어도 쓰는 기능
            addView(ui.sectionLabel("기본 기능"))
            addView(ui.listCard(listOfNotNull(
                ui.row("앱 업데이트", "이 앱의 새 버전 받기", if (parentUpdateAvailable()) "새 버전" else AppUpdater.installedVersionName(this@MainActivity), "⬆️",
                    if (parentUpdateAvailable()) Tone.WARNING else Tone.NEUTRAL) { nav.push(updateScreen()) },
                ui.row("명령 설명", "자녀 폰에 보낼 수 있는 명령과 예시", null, "📖", Tone.NEUTRAL) { nav.push(commandGuideScreen()) },
                ui.row("Google OTP 열기", "예비 열쇠 앱 (없으면 설치 안내)", null, "🔑", Tone.NEUTRAL) { openGoogleOtp() },
                if (Kids.configured(this@MainActivity).isNotEmpty() || Kids.ids(this@MainActivity).size > 1)
                    ui.row("자녀 관리", "자녀 폰 고르기·추가·지우기", "${Kids.ids(this@MainActivity).size}대", "🧒", Tone.NEUTRAL) { nav.push(kidsScreen()) } else null,
            )))
            addView(ui.caption("KidGuard 보호자 버전 " + AppUpdater.installedVersionName(this@MainActivity)).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(16), 0, 0) })
            return@Screen
        }

        val h = childHero()
        addView(ui.hero(h.first, h.second, h.third, h.fourth))
        addModeCard(this)
        addView(kidNumberRow())
        store.released?.let {
            addView(ui.card(12) {
                addView(ui.notice("이 자녀 폰은 관리 권한이 지워져 명령이 동작하지 않습니다. 다시 쓰려면 자녀 폰을 초기화(또는 계정을 지움)하고 다시 등록하세요.", Tone.DANGER, "🔓"))
                addView(ui.buttons(
                    ui.button("연결 지우기", ButtonStyle.DANGER) { confirmRemoveKid() },
                    ui.button("다시 등록했어요", ButtonStyle.SECONDARY) { store.released = null; startConnectionTest() },
                ))
            })
            addView(ui.button("자녀 관리", ButtonStyle.TEXT) { nav.push(kidsScreen()) })
            return@Screen // 바로 하기·관리 버튼은 보내도 동작하지 않으므로 숨긴다
        }
        store.suggestedNumber?.let { n ->
            addView(ui.card(12) {
                addView(ui.notice("${store.kidName}의 번호가 바뀐 것 같습니다: ${kidguard.core.PhoneNumbers.format(store.kidNumber)} → ${kidguard.core.PhoneNumbers.format(n)}\n" +
                    "자녀 폰이 새 번호에서 연결 키로 확인된 문자를 보냈습니다. 바꾸면 명령 문자를 새 번호로 보냅니다.", Tone.WARNING, "📱"))
                addView(ui.buttons(
                    ui.button("새 번호로 바꾸기") { store.kidNumber = n; store.suggestedNumber = null; nav.refresh(force = true); Dialogs.toast(this@MainActivity, "새 번호로 바꿨습니다") },
                    ui.button("아니요", ButtonStyle.SECONDARY) { store.suggestedNumber = null; nav.refresh(force = true) },
                ))
            })
        }
        if (store.receivedCodes.isNotEmpty()) addView(ui.card(12) {
            addView(ui.notice("자녀 폰에서 새 비상 코드 ${store.receivedCodes.size}개를 받았습니다. 메일·메모에 보관해 주세요.", Tone.WARNING, "🗝️"))
            addView(ui.button("비상 코드 보기") { nav.push(receivedCodesScreen()) })
        })
        pendingOrLastReply(this, showLast = true)
        addView(ui.button("지금 상태 확인") { send("STATUS") })

        addView(ui.sectionLabel("바로 하기"))
        addView(ui.grid(listOf(
            ui.tile("🌐", "인터넷 열기", Tone.INFO) {
                Dialogs.duration(this@MainActivity, "인터넷을 얼마 동안 열까요?", listOf(15, 30, 60, 120), 240) { m -> send("OPEN $m") }
            },
            ui.tile("🚫", "인터넷 닫기", Tone.NEUTRAL) { send("CLOSE") },
            ui.tile("➕", "시간 더 주기", Tone.SUCCESS) {
                Dialogs.duration(this@MainActivity, "사용 시간 규칙을 얼마 동안 풀까요?", listOf(15, 30, 60, 120), 240) { m -> send("BONUS $m") }
            },
            ui.tile("🔒", "지금 잠그기", Tone.WARNING) {
                Dialogs.duration(this@MainActivity, "얼마 동안 잠글까요?", listOf(30, 60, 120, 240), 720) { m -> send("PAUSE $m") }
            },
            ui.tile("🔑", "잠금 풀기", Tone.SUCCESS) {
                Dialogs.info(this@MainActivity, "잠금 풀기", "'지금 잠그기'로 잠근 것을 풉니다.\n사용 시간 규칙으로 잠긴 것은 '시간 더 주기'로 푸세요.")
                send("PAUSE 0")
            },
            ui.tile("🔔", "알람 울리기", Tone.DANGER) { nav.push(ringScreen()) },
        )))

        val st = store.lastStatus
        addView(ui.sectionLabel("관리"))
        addView(ui.listCard(listOf(
            ui.row("사용 시간 규칙", "잠금 시간, 인터넷 차단, 앱 사용 시간", store.reply("RULES")?.let { "${store.rules.size}개" }, "⏰") { nav.push(rulesScreen()) },
            ui.row("허용 사이트", "보호 중에도 열리는 사이트", store.reply("SITES")?.let { "${store.sites.size}개" }, "🌐") { nav.push(sitesScreen()) },
            ui.row("금융·결제 앱", "은행 앱, 삼성페이가 동작하게 하기", store.reply("EXEMPTS")?.let { "${store.exempts.size}개" }, "💳") { nav.push(appsScreen()) },
            ui.row("보호 잠시 끄기", "모든 보호 기능 일시 해제와 다시 켜기", if (protection()?.suspended == true) "해제 중" else null, "⏸️",
                if (protection()?.suspended == true) Tone.WARNING else Tone.INFO) { nav.push(suspendScreen()) },
            ui.row("매일 상태 보고", "자녀 폰이 매일 보내는 상태 문자", null, "📨") { nav.push(reportScreen()) },
            ui.row("비상 마스터키", "이 휴대폰을 쓸 수 없을 때 쓰는 1회용 코드", st?.masterLeft?.let { "${it}개 남음" }, "🗝️",
                if ((st?.masterLeft ?: 9) <= 2) Tone.WARNING else Tone.INFO) { nav.push(masterScreen()) },
        )))
        addView(ui.sectionLabel("기타"))
        addView(ui.listCard(listOf(
            ui.row("자녀 폰 등록 QR", "PC 없이 새 폰에 KidGuard 설치·관리 권한 등록", null, "📲", Tone.NEUTRAL) { nav.push(enrollQrScreen()) },
            ui.row("자녀 폰 화면용 코드", "자녀 폰에서 보호자 설정을 열 때 넣는 6자리", null, "🔢") { nav.push(codeScreen()) },
            ui.row("주고받은 기록", "보낸 명령과 자녀 폰의 답장 (인터넷·문자)", "${store.log().size}건", "💬") { nav.push(historyScreen()) },
            ui.row("자녀 관리", "자녀 폰 고르기·추가·지우기", "${Kids.ids(this@MainActivity).size}대", "🧒", Tone.NEUTRAL) { nav.push(kidsScreen()) },
            ui.row("연결 설정", "자녀 폰 번호, 연결 다시 하기", null, "🔗", Tone.NEUTRAL) { nav.push(connectionScreen()) },
            ui.row("앱 업데이트", "이 앱과 자녀 폰 앱의 새 버전", if (parentUpdateAvailable()) "새 버전" else AppUpdater.installedVersionName(this@MainActivity), "⬆️",
                if (parentUpdateAvailable()) Tone.WARNING else Tone.NEUTRAL) { nav.push(updateScreen()) },
            ui.row("직접 명령 (고급)", "문자 명령을 직접 입력", null, "⌨️", Tone.NEUTRAL) { nav.push(advancedScreen()) },
        )))
    }

    // ---------- 앱 업데이트 ----------

    internal var updateMessage: Pair<Boolean, String>? = null
    @Volatile private var updateBusy = false

    private fun parentUpdateAvailable() =
        store.updateManifest?.isNewerThan(AppUpdater.installedVersionCode(this)) == true

    /** 앱을 열 때 12시간에 한 번 조용히 새 버전을 확인한다. */
    private fun checkUpdateQuietly() {
        if (!kidguard.core.UpdateManifest.validRepo(BuildConfig.UPDATE_REPO) || updateBusy) return
        if (System.currentTimeMillis() - store.updateCheckedAt < 12 * 3_600_000L) return
        checkUpdate(quiet = true)
    }

    private fun checkUpdate(quiet: Boolean) {
        updateBusy = true
        if (!quiet) { updateMessage = true to "확인 중…"; nav.refresh(force = true) }
        Thread {
            val r = runCatching { AppUpdater.check(BuildConfig.UPDATE_REPO) }
            runOnUiThread {
                updateBusy = false
                store.updateCheckedAt = System.currentTimeMillis()
                r.onSuccess { m ->
                    store.updateManifestText = m.toText()
                    if (!quiet) updateMessage = true to (if (parentUpdateAvailable()) "새 버전 ${m.versionName}이 있습니다" else "이 앱은 최신 버전입니다 (${m.versionName})")
                }.onFailure { if (!quiet) updateMessage = false to (it.message ?: "확인하지 못했습니다") }
                nav.refresh(force = true)
            }
        }.start()
    }

    private fun installParentUpdate() {
        val m = store.updateManifest ?: return
        updateBusy = true
        updateMessage = true to "내려받는 중…"; nav.refresh(force = true)
        Thread {
            try {
                var shown = -1
                val file = AppUpdater.download(this, BuildConfig.UPDATE_REPO, m, kidguard.core.UpdateManifest.App.PARENT) { pct ->
                    if (pct / 10 != shown / 10) { shown = pct; runOnUiThread { updateMessage = true to "내려받는 중… $pct%"; nav.refresh(force = true) } }
                }
                runOnUiThread {
                    updateMessage = true to "설치 확인 창에서 '업데이트'를 눌러 주세요"; nav.refresh(force = true)
                    AppUpdater.install(this, file) { ok, text ->
                        updateBusy = false
                        updateMessage = ok to text; nav.refresh(force = true)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { updateBusy = false; updateMessage = false to (e.message ?: "내려받지 못했습니다"); nav.refresh(force = true) }
            }
        }.start()
    }

    internal fun updateScreen(): Screen = Screen("앱 업데이트", "이 앱과 자녀 폰 앱의 새 버전", autoRefresh = false) {
        val latest = store.updateManifest
        if (!kidguard.core.UpdateManifest.validRepo(BuildConfig.UPDATE_REPO))
            addView(ui.notice("이 앱은 업데이트 받을 곳이 설정되지 않은 빌드입니다 (직접 빌드한 앱). 릴리스에서 받은 앱은 이 기능을 쓸 수 있습니다.", Tone.WARNING, "⚠️"))
        updateMessage?.let { (ok, text) -> addView(ui.notice(text, if (ok) Tone.INFO else Tone.DANGER, if (ok) "⏳" else "✗")) }
        addView(ui.card {
            addView(ui.heading("이 휴대폰 (보호자 앱)"))
            addView(ui.fact("지금 버전", AppUpdater.installedVersionName(this@MainActivity)))
            addView(ui.fact("최신 버전", latest?.versionName ?: "확인 전"))
            if (parentUpdateAvailable()) {
                addView(ui.button("${latest!!.versionName}(으)로 업데이트") { if (!updateBusy) installParentUpdate() })
                addView(ui.caption("처음 한 번은 Android가 'KidGuard 보호자'의 앱 설치를 허용할지 묻습니다. 허용을 켜고 돌아오면 업데이트 창이 뜹니다. 설정과 연결은 그대로 남습니다.").apply { setPadding(0, ui.dp(8), 0, 0) })
            }
        })
        if (!store.isConfigured) addView(ui.card {
            addView(ui.heading("자녀 폰 (KidGuard)"))
            addView(ui.body("자녀 폰과 연결한 뒤 이 화면에서 자녀 폰도 업데이트할 수 있습니다. 아직 KidGuard가 없는 자녀 폰은 '자녀 폰 등록 QR'로 최신 버전을 설치합니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
        }) else addView(ui.card {
            addView(ui.heading("자녀 폰 (KidGuard)"))
            addView(ui.fact("자녀 폰 버전", store.kidVersion ?: "알 수 없음"))
            addView(ui.body("자녀 폰이 직접 새 버전을 받아 확인 창 없이 설치합니다. 자녀 폰이 Wi-Fi나 데이터에 연결돼 있어야 하고, 끝나면 '업데이트 완료' 문자가 옵니다. 설정은 그대로 남습니다.").apply { setPadding(0, ui.dp(8), 0, ui.dp(4)) })
            if (store.kidVersion == null) addView(ui.caption("버전은 '지금 상태 확인'을 하면 보입니다 (0.4 이전 버전은 표시되지 않음).").apply { setPadding(0, 0, 0, ui.dp(4)) })
            val kids = Kids.configured(this@MainActivity)
            if (kids.size > 1) addView(ui.button("모든 자녀 폰 업데이트 (${kids.size}대)", ButtonStyle.SECONDARY) {
                Dialogs.confirm(this@MainActivity, "모든 자녀 폰 업데이트", kids.joinToString(", ") { it.kidName } + "에 새 버전을 받아 설치하라는 명령을 보냅니다.", "보내기") {
                    kids.forEach { Link.send(this@MainActivity, "UPDATE", kidId = it.kidId) }
                    Dialogs.toast(this@MainActivity, "${kids.size}대에 보냈습니다"); nav.refresh()
                }
            })
            addView(ui.button(if (kids.size > 1) "${store.kidName} 업데이트" else "자녀 폰 업데이트", ButtonStyle.SECONDARY) {
                Dialogs.confirm(this@MainActivity, "자녀 폰 업데이트", "자녀 폰에 새 버전을 받아 설치하라는 문자를 보냅니다. 설치하는 동안 자녀 폰의 KidGuard가 잠시 다시 시작됩니다.", "보내기") { send("UPDATE") }
            })
        })
        addView(ui.button("새 버전 확인") { if (!updateBusy) checkUpdate(quiet = false) })
    }

    // ---------- 자녀 폰 등록 QR (공장 초기화한 자녀 폰의 첫 화면을 6번 눌러 찍는다) ----------

    /** QR 에 넣을 Wi-Fi. 비밀번호는 저장하지 않고 이 화면이 열려 있는 동안만 메모리에 둔다. */
    private var wifi = ProvisioningQr.Wifi("", "", ProvisioningQr.Security.WPA)
    /** 시험(화면 미리보기)용: 업데이트 주소와 이 앱의 서명 체크섬. */
    internal var repoOverride: String? = null
    internal var ownChecksumOverride: String? = null

    private fun updateRepo() = repoOverride ?: BuildConfig.UPDATE_REPO

    /** 이 앱의 서명 인증서 체크섬. 릴리스는 두 앱을 같은 키로 서명하므로 자녀 폰 앱과 같다. */
    private fun ownChecksum(): String? = ownChecksumOverride ?: runCatching {
        val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()?.let { ProvisioningQr.signatureChecksum(it) }
    }.getOrNull()

    data class EnrollQr(val json: String, val version: String?, val checksumFromRelease: Boolean, val url: String)

    /**
     * 주소: 최신 릴리스 정보를 알면 그 버전의 파일, 모르면 "최신 릴리스" 고정 주소.
     * 체크섬: 릴리스 정보에 있으면 그 값 (임시 키로 서명된 릴리스도 맞음), 없으면 이 앱의 서명.
     */
    internal fun enrollQr(): EnrollQr? {
        val repo = updateRepo()
        if (!kidguard.core.UpdateManifest.validRepo(repo)) return null
        val m = store.updateManifest
        val url = m?.downloadUrl(repo, kidguard.core.UpdateManifest.App.CHILD) ?: ProvisioningQr.latestChildUrl(repo)
        val checksum = m?.childSignature ?: ownChecksum() ?: return null
        return EnrollQr(ProvisioningQr.json(url, checksum, wifi), m?.versionName, m?.childSignature != null, url)
    }

    internal fun enrollQrScreen(): Screen = Screen("자녀 폰 등록 QR", "PC 없이 KidGuard 설치와 관리 권한 등록", autoRefresh = false) {
        // 릴리스 정보(주소·서명)가 오래됐으면 조용히 새로 확인한다. 끝나면 화면이 다시 그려진다.
        if (kidguard.core.UpdateManifest.validRepo(updateRepo()) && !updateBusy && repoOverride == null &&
            System.currentTimeMillis() - store.updateCheckedAt > 10 * 60_000L) checkUpdate(quiet = true)
        addView(ui.notice("공장 초기화한 자녀 폰이 이 QR을 찍으면 KidGuard를 내려받아 관리 권한(Device Owner)까지 등록합니다. 계정을 추가하기 전에 진행되므로 계정 문제로 실패하지 않습니다.", Tone.INFO, "📲"))
        val qr = runCatching { enrollQr() }.getOrNull()
        if (qr == null) {
            addView(ui.notice(if (!kidguard.core.UpdateManifest.validRepo(updateRepo()))
                "이 앱은 릴리스 주소가 없는 빌드(직접 빌드한 앱)라 QR을 만들 수 없습니다. 릴리스의 kidguard-provisioning-qr.png를 쓰거나 PC(adb)로 등록하세요."
                else "이 앱의 서명 정보를 읽지 못해 QR을 만들 수 없습니다. '릴리스 정보 다시 확인'을 누르거나, 릴리스의 kidguard-provisioning-qr.png를 쓰세요.", Tone.WARNING, "⚠️"))
        } else addView(ui.card {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(android.widget.ImageView(this@MainActivity).apply { setImageBitmap(qrBitmap(qr.json, 720)); adjustViewBounds = true },
                LinearLayout.LayoutParams(ui.dp(280), ui.dp(280)))
            addView(ui.caption(listOfNotNull(
                qr.version?.let { "KidGuard $it" } ?: "최신 릴리스",
                if (wifi.ssid.isNotEmpty()) "Wi-Fi '${wifi.ssid}' 포함" else "Wi-Fi 없음 (자녀 폰에서 직접 연결)",
                if (qr.checksumFromRelease) "서명: 릴리스 정보" else "서명: 이 앱과 같은 키",
            ).joinToString(" · ")).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(8), 0, 0) })
        })

        if (store.updateManifest?.temporaryKey == true) addView(ui.notice("이 릴리스는 임시 서명 키로 만들어졌습니다. 다음 릴리스로 업데이트할 수 없고, 릴리스마다 이 QR도 바뀝니다. 시험용으로만 쓰고, 실제로 쓸 폰은 고정 키(README '자동 릴리스')로 만든 릴리스로 등록하세요.", Tone.WARNING, "🔏"))
        if (qr != null) addApkCheck(this, qr.url)
        addView(ui.notice("자녀 폰의 카메라 앱으로 찍으면 설치되지 않습니다. 카메라 앱은 QR의 글만 보여 줍니다. " +
            "공장 초기화 직후 첫 '시작' 화면을 6번 눌러 열리는 'QR 리더'로 찍어야 합니다. 기본 설정을 이미 끝냈다면 다시 초기화하세요.", Tone.WARNING, "⚠️"))
        addView(ui.card {
            addView(ui.heading("사용 순서"))
            addView(ui.body("1. 자녀 폰을 공장 초기화합니다 (설정 → 일반 → 초기화 → 기기 전체 초기화).\n" +
                "2. 초기화 후 첫 '시작' 화면의 빈 곳을 6번 빠르게 누릅니다. QR 리더가 열립니다 (처음이면 리더를 내려받느라 Wi-Fi 연결을 먼저 묻기도 합니다).\n" +
                "3. 이 화면의 QR을 찍습니다.\n" +
                "4. 자녀 폰의 안내에 따라 진행합니다. KidGuard를 내려받아 관리 권한을 등록합니다.\n" +
                "5. 기본 설정이 끝나면 자녀 폰에 KidGuard가 열리고 처음 설정 4단계가 이어집니다. 2단계에서 이 앱으로 연결 QR을 찍습니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
        })

        addView(ui.sectionLabel("Wi-Fi (선택)"))
        addView(ui.card {
            addView(ui.body("넣으면 자녀 폰이 이 Wi-Fi에 자동으로 연결해 KidGuard를 내려받습니다. 비우면 자녀 폰 화면에서 직접 연결합니다."))
            val ssid = ui.field("Wi-Fi 이름", "우리집 Wi-Fi", wifi.ssid)
            val pass = ui.field("Wi-Fi 비밀번호", "", wifi.password,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, "저장하지 않습니다. 이 화면을 닫으면 다시 넣어야 합니다.")
            addView(ssid.view); addView(pass.view)
            var shown = false
            addView(ui.chips(listOf(ui.chip("👁 비밀번호 보기", false) {
                shown = !shown
                pass.edit.inputType = InputType.TYPE_CLASS_TEXT or (if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD)
                pass.edit.setSelection(pass.edit.text.length)
            })))
            addView(ui.caption("• 이름·비밀번호는 대소문자·띄어쓰기까지 똑같이 넣으세요.\n• 2.4GHz Wi-Fi가 잘 됩니다. 이름 끝이 _5G인 Wi-Fi 대신 같은 공유기의 2.4GHz 이름을 쓰세요.\n• 숨긴 Wi-Fi(이름 숨김)는 연결되지 않을 수 있습니다. 숨김을 잠시 풀거나 비워 두고 자녀 폰에서 직접 연결하세요.\n• 로그인 페이지가 뜨는 공용 Wi-Fi는 안 됩니다.").apply { setPadding(ui.dp(2), ui.dp(8), 0, 0) })
            var security = wifi.security
            lateinit var chips: android.view.ViewGroup
            fun drawChips() {
                chips.removeAllViews()
                ProvisioningQr.Security.values().forEach { s -> chips.addView(ui.chip(s.label, s == security) { security = s; drawChips() }) }
            }
            chips = ui.chips(emptyList()); drawChips()
            addView(ui.caption("보안 방식").apply { setPadding(ui.dp(2), ui.dp(12), 0, 0) })
            addView(chips)
            addView(ui.notice("Wi-Fi 비밀번호가 QR 안에 그대로 들어갑니다. QR을 찍는 동안 다른 사람이 보지 않게 하고, 등록이 끝나면 이 화면을 닫으세요. 캡처한 화면에도 비밀번호가 담기니 지워 두세요.", Tone.WARNING, "🔑"))
            addView(ui.buttons(
                ui.button("QR에 넣기") { wifi = ProvisioningQr.Wifi(ssid.value, pass.edit.text.toString(), security); nav.replace(enrollQrScreen()) },
                ui.button("빼기", ButtonStyle.SECONDARY) { wifi = ProvisioningQr.Wifi("", "", ProvisioningQr.Security.WPA); nav.replace(enrollQrScreen()) },
            ))
        })

        addView(ui.card {
            addView(ui.heading("안 될 때"))
            addView(ui.body("• QR 리더가 안 열림: 첫 화면(언어 선택)에서만 됩니다. 한 곳을 빠르게 6번 누르세요. 다음 화면으로 넘어갔다면 다시 초기화하세요.\n" +
                "• 체크섬(서명) 오류: QR이 가리키는 앱과 서명이 다릅니다. '릴리스 정보 다시 확인' 후 새 QR을 찍으세요. 고정 서명 키 없이 만든 릴리스는 릴리스마다 QR이 바뀝니다.\n" +
                "• 다운로드 실패: 자녀 폰이 인터넷에 연결됐는지, 릴리스 저장소가 공개인지 확인하세요.\n" +
                "• 그래도 안 되면 PC(adb)로 등록합니다 (VERIFY.md 1단계).").apply { setPadding(0, ui.dp(6), 0, 0) })
        })
        addView(ui.button("릴리스 정보 다시 확인", ButtonStyle.SECONDARY) { if (!updateBusy) checkUpdate(quiet = true) })
    }

    /** 등록 QR 이 가리키는 APK 주소 확인 결과 (주소별로 한 번만 확인한다). */
    private val apkChecks = mutableMapOf<String, Pair<Boolean, String>>()
    internal var apkCheckOverride: Pair<Boolean, String>? = null

    /** 자녀 폰이 받을 APK 를 미리 HEAD 로 확인한다: 404, 비공개 저장소, 웹 페이지가 내려오는 실수를 찍기 전에 알려 준다. */
    private fun addApkCheck(target: LinearLayout, url: String) {
        fun view(r: Pair<Boolean, String>?) = if (r == null) ui.notice("자녀 폰 앱 주소를 확인하는 중…", Tone.NEUTRAL, "⏳")
            else ui.notice(r.second, if (r.first) Tone.SUCCESS else Tone.DANGER, if (r.first) "✅" else "❌")
        val known = apkCheckOverride ?: apkChecks[url]
        val shown = view(known)
        target.addView(shown)
        if (known != null) return
        Thread {
            val result = runCatching {
                var u = url
                var hops = 0
                var conn: java.net.HttpURLConnection
                while (true) { // 릴리스 주소는 저장 위치로 넘어간다
                    conn = (java.net.URL(u).openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "HEAD"; instanceFollowRedirects = false; connectTimeout = 10_000; readTimeout = 10_000
                    }
                    val loc = conn.getHeaderField("Location")
                    if (conn.responseCode in 300..399 && loc != null && hops++ < 5) { u = java.net.URL(java.net.URL(u), loc).toString(); conn.disconnect(); continue }
                    break
                }
                kidguard.core.SetupChecks.apkCheck(conn.responseCode, conn.contentType, conn.contentLengthLong.takeIf { it >= 0 }).also { conn.disconnect() }
            }.getOrElse { kidguard.core.SetupChecks.apkCheck(null, null, null) }
            runOnUiThread {
                if (result.first) apkChecks[url] = result // 실패는 다음에 화면을 열 때 다시 확인
                val at = target.indexOfChild(shown)
                if (at >= 0) { target.removeViewAt(at); target.addView(view(result), at) }
            }
        }.start()
    }

    private fun qrBitmap(text: String, size: Int): android.graphics.Bitmap {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size,
            mapOf(com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8", com.google.zxing.EncodeHintType.MARGIN to 2))
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
        return android.graphics.Bitmap.createBitmap(px, size, size, android.graphics.Bitmap.Config.ARGB_8888)
    }

    private data class Quad(val first: String, val second: String, val third: Tone, val fourth: String)

    /** 자녀가 둘 이상이면 맨 위에 자녀 고르기 (이름과 한눈 요약). */
    private fun addKidSwitcher(target: LinearLayout) {
        val kids = Kids.all(this)
        if (kids.size < 2) return
        val cur = Kids.current(this)
        target.addView(ui.chips(kids.map { k ->
            ui.chip("${kidSummaryEmoji(k)} ${k.kidName}", k.kidId == cur) {
                Kids.select(this, k.kidId); Kids.dropEmpty(this); nav.setRoot(homeScreen())
            }
        } + ui.chip("＋ 자녀 폰 추가", false) { withScreenLock { addKid() } }).apply { setPadding(0, 0, 0, ui.dp(6)) })
    }

    /** 자녀 고르기 칩의 한눈 요약. */
    private fun kidSummaryEmoji(k: ParentStore): String {
        val s = k.lastStatus
        return when {
            !k.isConfigured -> "⚪"
            k.released != null -> "🔓"
            k.awaiting != null -> "⏳"
            s == null -> "📱"
            System.currentTimeMillis() - k.lastStatusAt > 26 * 3_600_000L -> "❗"
            s.deviceOwner == false -> "⚠️"
            s.suspended != null || (k.protectionAt > k.lastStatusAt && k.protectionUntil != 0L && (k.protectionUntil < 0 || k.protectionUntil > System.currentTimeMillis())) -> "⏸️"
            else -> "🛡️"
        }
    }

    // ================= 자녀 관리 =================

    /** 등록한 자녀 폰 모두: 고르기, 이름·번호 바꾸기, 지우기(마지막 한 명도), 추가. */
    internal fun kidsScreen(): Screen = Screen("자녀 관리", "이 앱에 등록한 자녀 폰") {
        val kids = Kids.all(this@MainActivity)
        val cur = Kids.current(this@MainActivity)
        addView(ui.notice("자녀 폰을 지우면 이 앱에서 그 자녀의 연결 키, 번호, 기록이 지워집니다. 자녀 폰의 보호는 그대로이고, 다시 추가하려면 자녀 폰의 QR을 다시 찍어야 합니다.", Tone.NEUTRAL, "ℹ️"))
        addView(ui.listCard(kids.map { k ->
            val status = when {
                !k.isConfigured -> "연결 안 됨"
                k.released != null -> "완전 해제됨"
                else -> kidguard.core.PhoneNumbers.format(k.kidNumber)
            }
            ui.row("${kidSummaryEmoji(k)} ${k.kidName}" + if (k.kidId == cur) " (지금 보는 자녀)" else "", status, "관리", null, Tone.INFO, Palette.PRIMARY) {
                android.app.AlertDialog.Builder(this@MainActivity).setTitle(k.kidName)
                    .setItems(arrayOf("이 자녀 보기", "이름 바꾸기", "번호 바꾸기", "🗑️ 이 자녀 폰 지우기")) { _, i ->
                        when (i) {
                            0 -> { Kids.select(this@MainActivity, k.kidId); nav.setRoot(homeScreen()) }
                            1 -> Dialogs.input(this@MainActivity, "자녀 이름", null, "예: 첫째", k.kidName, InputType.TYPE_CLASS_TEXT, "저장") { v ->
                                if (v.isNotBlank()) { k.kidName = v; nav.refresh(force = true) }
                            }
                            2 -> Dialogs.input(this@MainActivity, "자녀 폰 번호", null, "010-1234-5678", k.kidNumber, InputType.TYPE_CLASS_PHONE, "저장") { v ->
                                if (v.count { it.isDigit() } < 10) Dialogs.toast(this@MainActivity, "번호를 확인해 주세요") else { k.kidNumber = v; nav.refresh(force = true) }
                            }
                            else -> confirmRemoveKid(k)
                        }
                    }.setNegativeButton("닫기", null).show()
            }
        } + ui.row("자녀 폰 추가", "다른 자녀 폰도 이 앱으로 관리", null, "➕") { withScreenLock { addKid() } }))
    }

    /** 자녀 폰을 이 앱에서 지운다 (확인 창). 마지막 한 명이면 연결만 지우고 처음 연결 화면으로. */
    internal fun confirmRemoveKid(k: ParentStore = store) {
        val last = Kids.ids(this).size <= 1
        Dialogs.confirm(this, "${k.kidName} 지우기",
            "이 앱에서 ${k.kidName}의 연결 키, 번호, 기록을 지웁니다." + (if (last) " 등록된 자녀 폰이 없어지므로 처음 연결 화면으로 돌아갑니다." else "") +
                "\n자녀 폰 쪽은 바뀌지 않습니다 (보호 중이면 그대로 보호됩니다).", "지우기") {
            Kids.remove(this, k.kidId)
            nav.setRoot(homeScreen())
            Dialogs.toast(this, "${k.kidName}을(를) 지웠습니다")
        }
    }

    /** 자녀 폰 하나를 더 등록한다: 새 자녀를 만들고 지금의 연결 순서를 그대로 밟는다. */
    internal fun addKid() {
        Kids.dropEmpty(this)
        Kids.add(this)
        nav.setRoot(homeScreen())
        startLink()
    }

    /** 첫 화면: 지금 제어하는 자녀 폰의 이름과 번호. 누르면 전화 걸기·번호 바꾸기. */
    private fun kidNumberRow() = ui.listCard(listOf(
        ui.row(store.kidName, kidguard.core.PhoneNumbers.format(store.kidNumber), "전화 · 바꾸기", "📱", Tone.INFO, Palette.PRIMARY) {
            android.app.AlertDialog.Builder(this).setTitle("${store.kidName} ${kidguard.core.PhoneNumbers.format(store.kidNumber)}")
                .setItems(arrayOf("📞 전화 걸기", "✏️ 번호 바꾸기")) { _, i ->
                    if (i == 0) dial(store.kidNumber) else editKidNumber()
                }.setNegativeButton("닫기", null).show()
        },
    )).apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(10) }

    private fun dial(number: String) {
        authedAt = System.currentTimeMillis() // 전화 앱에서 돌아올 때 다시 묻지 않게
        runCatching { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + kidguard.core.PhoneNumbers.normalize(number)))) }
            .onFailure { Dialogs.toast(this, "전화 앱을 열 수 없습니다") }
    }

    private fun editKidNumber() {
        Dialogs.input(this@MainActivity, "자녀 폰 번호", null, "010-1234-5678", store.kidNumber, InputType.TYPE_CLASS_PHONE, "저장") { v ->
            if (v.count { it.isDigit() } < 10) Dialogs.toast(this@MainActivity, "번호를 확인해 주세요")
            else { store.kidNumber = v; nav.refresh(force = true) }
        }
    }

    private fun childHero(): Quad {
        store.released?.let { r -> return Quad("보호가 완전 해제되었습니다", "${r.whenText} (${r.how})", Tone.DANGER, "🔓") }
        val s = store.lastStatus ?: return Quad("아직 상태를 모릅니다", "'지금 상태 확인'을 눌러 주세요", Tone.NEUTRAL, "📱")
        val ago = agoText(store.lastStatusAt)
        val drift = s.phoneClock?.let { clock ->
            val c = Calendar.getInstance().apply { timeInMillis = store.lastStatusAt }
            KidStatus.clockDriftMinutes(clock, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
        }
        val clockWarn = if (drift != null && kotlin.math.abs(drift) >= 3) " · ⚠️ 시계 ${drift}분 차이" else ""
        return when {
            System.currentTimeMillis() - store.lastStatusAt > 26 * 3_600_000L ->
                Quad("하루 넘게 소식이 없습니다", "$ago 확인 · 전원, 신호, 초기화 여부를 확인하세요", Tone.DANGER, "❗")
            // 가벼운 모드는 관리 권한 없이 동작한다: 대신 빠진 권한(우회 감지)을 본다
            s.deviceOwner == false && !s.isLight && store.lastAlertAt == 0L -> Quad("보호가 꺼져 있습니다", "자녀 폰의 관리 권한이 없습니다 · $ago 확인", Tone.DANGER, "⚠️")
            store.mode == kidguard.core.ProtectionMode.LIGHT && store.bypass.any { it.critical || it.required } && protection()?.suspended != true ->
                Quad("우회 감지: " + store.bypass.joinToString(", ") { it.label.substringBefore(" (") } + " 꺼짐",
                    "가벼운 모드 · ${agoText(maxOf(store.lastStatusAt, store.lastAlertAt))} 확인", Tone.DANGER, "🚨")
            protection()?.suspended == true -> protection()!!.let { p -> Quad("보호 일시 해제 중", "${p.text} · ${agoText(p.at)} 확인$clockWarn", Tone.WARNING, "⏸️") }
            // 잠시 끄기 중의 상태 문자(필터 꺼짐)보다 '다시 켜기' 답장이 새로우면 경고하지 않는다
            s.vpnOn == false && store.protectionAt <= store.lastStatusAt -> Quad("사이트 필터가 꺼져 있습니다", "${s.now ?: ""} · $ago 확인$clockWarn", Tone.WARNING, "⚠️")
            else -> Quad("보호 중", "${s.now ?: "제한 없음"}${s.usage?.let { " · 오늘 $it" } ?: ""}\n$ago 확인$clockWarn", Tone.SUCCESS, "🛡️")
        }
    }

    /**
     * 상태 카드 아래: 지금 모드. 가벼운 모드면 우회 감지(빠진 권한)를 눈에 띄게, 못 쓰는 버튼은 Family Link 안내.
     */
    private fun addModeCard(target: LinearLayout) {
        val mode = store.mode ?: return
        val light = mode == kidguard.core.ProtectionMode.LIGHT
        val bypass = if (light) store.bypass else emptyList()
        target.addView(ui.card(12) {
            addView(ui.fact("모드", "${mode.label} (${mode.detail})"))
            if (light) {
                addView(ui.fact("우회 감지", if (bypass.isEmpty()) "없음 ✓" else bypass.joinToString(", ") { it.label.substringBefore(" (") } + " 꺼짐",
                    if (bypass.isEmpty()) Tone.SUCCESS.fg else Tone.DANGER.fg))
                bypass.forEach { k -> addView(ui.caption("• ${k.label}: ${k.breaks}", if (k.required) Tone.DANGER.fg else Palette.SUBTEXT).apply { setPadding(0, ui.dp(2), 0, 0) }) }
                if (store.lastAlertAt > 0) addView(ui.caption("마지막 알림 ${agoText(store.lastAlertAt)} · " + ReplyParser.describeReply(store.lastAlertText).removePrefix("⚠️ 우회 감지: ").take(90)).apply { setPadding(0, ui.dp(6), 0, 0) })
                if (bypass.isNotEmpty()) addView(ui.caption("자녀 폰의 KidGuard → 권한 받기에서 다시 켜야 합니다 (보호자 설정 코드 없이 열림).", Palette.TEXT).apply { setPadding(0, ui.dp(6), 0, 0) })
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    addView(ui.button("우회 감지 알림 받기 (알림 권한)", ButtonStyle.TEXT) { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY) })
                addView(ui.caption("폰 관리·앱 설치 승인·앱 사용 시간·위치는 Family Link에서 합니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
            }
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(8) })
    }

    /** 응답 대기 중 표시. [showLast] 면 대기 중이 아닐 때 마지막 답장 한 줄 (첫 화면용). */
    private fun pendingOrLastReply(target: LinearLayout, showLast: Boolean = false) {
        val waiting = store.awaiting
        if (waiting != null) {
            val what = ReplyParser.describeCommand(waiting)
            val sec = (System.currentTimeMillis() - store.awaitingSince) / 1000
            if (sec < 180) target.addView(ui.notice("자녀 폰 응답을 기다리는 중… ($what · ${sec}초)", Tone.INFO, "⏳"))
            else target.addView(ui.notice("3분 넘게 응답이 없습니다 ($what). 자녀 폰의 전원과 신호를 확인하세요.", Tone.WARNING, "⚠️"))
            return
        }
        if (!showLast) return
        store.log().lastOrNull { !it.outgoing }?.let { e ->
            target.addView(ui.notice("${hm(e.atMs)} 답장${if (e.net) "(인터넷)" else "(문자)"} · ${ReplyParser.describeReply(e.text).lineSequence().first().take(80)}", Tone.NEUTRAL, if (e.net) "🌐" else "💬"))
        }
    }

    // ================= 연결 (처음 한 번) =================

    private val steps = listOf("QR 찍기", "자녀 폰 번호", "Google OTP", "6자리 확인")

    /** 시험에서 화면 잠금 검사를 건너뛴다. */
    internal var assumeScreenLock = false

    /**
     * 연결은 화면 잠금이 있을 때만: 이 앱이 자녀 폰의 열쇠라 잠금이 없으면 누구나 폰을 집어 자녀 폰을 풀 수 있다.
     * 잠금이 없으면 설정을 여는 안내만 보여 준다.
     */
    private fun withScreenLock(go: () -> Unit) {
        if (assumeScreenLock || getSystemService(KeyguardManager::class.java).isDeviceSecure) { go(); return }
        Dialogs.confirm(this, "화면 잠금을 먼저 켜 주세요", "이 휴대폰에 화면 잠금(PIN·패턴·지문)이 없습니다. 이 앱이 자녀 폰의 열쇠가 되므로, 잠금이 없으면 누구나 이 폰으로 자녀 폰을 풀 수 있습니다.\n\n설정에서 화면 잠금을 켠 뒤 다시 눌러 주세요.", "설정 열기") {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
        }
    }

    /** 새 자녀 연결 시작 (이 자녀 저장소에서). */
    internal fun startLink() {
        store.linkStep = "QR"; store.linkIsNew = true
        nav.push(onboardKey())
    }

    /** 기존 자녀의 연결 다시 하기: 새 키는 연결 시험 전까지 따로 두고, 기존 키로 계속 동작한다. */
    internal fun startRelink() {
        store.linkStep = "QR"; store.linkIsNew = false; store.pendingSecret = null
        nav.push(onboardKey())
    }

    /** 멈춘 단계부터 이어서. */
    internal fun resumeLink() {
        when (store.linkStep) {
            "NUMBER" -> nav.push(onboardNumber())
            "OTP" -> nav.push(onboardOtp())
            "CODE" -> nav.push(onboardConfirm())
            "TEST" -> startConnectionTest()
            else -> nav.push(onboardKey())
        }
    }

    /** 연결 중인 것을 취소: 새 자녀면 지우고, 연결 다시 하기면 새 키만 버린다 (기존 키 그대로). */
    internal fun cancelLink() {
        if (store.linkIsNew) {
            val id = store.kidId
            Kids.remove(this, id)
        } else { store.pendingSecret = null; store.linkStep = null; store.linkUri = null }
        nav.setRoot(homeScreen())
    }

    /** 연결 QR 의 키: 연결 다시 하기 중이면 새 키, 아니면 지금 키. */
    private val linkSecret: ByteArray? get() = store.pendingSecret ?: store.secret

    /** 1. 자녀 폰의 연결 QR 찍기 (QR에 자녀 이름과 번호도 들어 있다). */
    internal fun onboardKey(): Screen = Screen("자녀 폰과 연결", autoRefresh = false) {
        addView(ui.steps(0, steps))
        addView(ui.notice("자녀 폰 KidGuard의 '보호자 휴대폰 연결' 화면(처음 설정 2단계, 또는 보호자 설정 → 보호자 연락처와 연결)에 QR을 띄우고 찍으세요.", Tone.INFO, "📱"))
        addView(ui.button("📷  QR 찍기") { scanQr() })
        addView(ui.card {
            addView(ui.heading("QR이 안 될 때: 키 직접 입력"))
            val key = ui.field("자녀 폰 QR 아래의 키", "ABCD EFGH …", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, "띄어쓰기는 상관없습니다.")
            addView(key.view)
            addView(ui.button("키 저장", ButtonStyle.SECONDARY) {
                val k = Base32.decode(key.value)
                if (k == null || k.size < 10) Dialogs.info(this@MainActivity, "키를 확인해 주세요", "자녀 폰에 보이는 영문·숫자 키를 그대로 넣어 주세요.")
                else acceptKey(k, Totp.uri(k, store.kidName), null)
            })
        })
        addView(ui.button("연결 취소", ButtonStyle.TEXT) { cancelLink() })
    }

    /** 찍은(또는 입력한) 키를 받아 다음 단계로. 연결 다시 하기면 새 키는 따로 둔다. */
    private fun acceptKey(secret: ByteArray, uri: String, number: String?, guardians: List<String> = emptyList()) {
        store.linkGuardians = guardians
        if (store.linkIsNew || store.secret == null) { store.secret = secret; store.link = ParentLink.State() } else store.pendingSecret = secret
        store.linkUri = uri
        kidguard.core.KidDirectory.nameFromOtpUri(uri)?.let { if (store.kidName == kidguard.core.KidDirectory.DEFAULT_NAME) store.kidName = it }
        if (number != null && store.kidNumber.isBlank()) store.kidNumber = number
        store.linkStep = "NUMBER"
        nav.push(onboardNumber())
    }

    /** 2. 자녀 폰 번호 (QR에 있으면 확인만). */
    internal fun onboardNumber(): Screen = Screen("자녀 폰과 연결", autoRefresh = false) {
        addView(ui.steps(1, steps))
        val fromQr = store.kidNumber.isNotBlank()
        addView(ui.notice(if (fromQr) "QR에서 자녀 폰 번호를 받았습니다. 맞는지 확인하세요 (다르면 고치세요)." else
            "자녀 폰의 전화번호를 넣어 주세요. 이 번호로 명령 문자를 보내고, 이 번호에서 온 답장만 읽습니다.", Tone.INFO, "📞"))
        val f = ui.field("자녀 폰 번호", "010-1234-5678", kidguard.core.PhoneNumbers.format(store.kidNumber), InputType.TYPE_CLASS_PHONE)
        addView(f.view)
        val name = ui.field("자녀 이름", "예: 첫째", if (store.kidName == kidguard.core.KidDirectory.DEFAULT_NAME) "" else store.kidName, InputType.TYPE_CLASS_TEXT,
            "자녀 폰이 여러 대일 때 구분합니다.")
        addView(name.view)
        addView(ui.button("다음") {
            val check = kidguard.core.SetupChecks.childNumber(f.value, store.linkGuardians)
            if (!check.ok) { Dialogs.info(this@MainActivity, "번호를 확인해 주세요", check.errors.joinToString("\n")); return@button }
            Kids.all(this@MainActivity).firstOrNull { it.kidId != store.kidId && kidguard.core.PhoneNumbers.same(it.kidNumber, f.value) }?.let {
                Dialogs.info(this@MainActivity, "이미 등록된 번호입니다", "'${it.kidName}'이(가) 이 번호를 쓰고 있습니다. 다른 자녀 폰의 번호를 넣어 주세요."); return@button
            }
            val save = {
                if (name.value.isNotBlank()) store.kidName = name.value
                store.kidNumber = f.value
                store.linkStep = "OTP"
                nav.push(onboardOtp())
            }
            if (check.warnings.isEmpty()) save()
            else Dialogs.confirm(this@MainActivity, "이 번호가 맞나요?", kidguard.core.PhoneNumbers.format(f.value) + "\n\n⚠️ " + check.warnings.joinToString("\n⚠️ "), "맞습니다") { save() }
        })
        addView(ui.button("연결 취소", ButtonStyle.TEXT) { cancelLink() })
    }

    /** 3. 같은 QR을 Google OTP 에 (예비 열쇠). 건너뛰면 확인 창, 그리고 첫 화면에 안내가 남는다. */
    internal fun onboardOtp(): Screen = Screen("자녀 폰과 연결", autoRefresh = false) {
        addView(ui.steps(2, steps))
        addView(ui.notice("같은 연결 키를 Google OTP에도 넣어 두면, 이 휴대폰을 잃어도 Google OTP의 6자리로 자녀 폰을 다시 열 수 있습니다 (Google 계정에 백업).", Tone.INFO, "🔑"))
        addView(ui.button("Google OTP에 등록 (권장)") { addToGoogleOtp() })
        addView(ui.caption("Google OTP의 계정 추가 화면이 열리면 '계정 추가'를 누르고 이 앱으로 돌아오세요. 안 열리면 Google OTP에서 + → QR 코드 스캔으로 자녀 폰의 QR을 찍습니다.").apply { setPadding(ui.dp(4), ui.dp(6), 0, ui.dp(6)) })
        addView(ui.notice("Google OTP에 예전 'KidGuard' 항목이 남아 있으면 헷갈립니다. 새로 생긴 항목(자녀 이름이 붙은 것)의 6자리가 이 앱과 같은지 보고, 옛 항목은 길게 눌러 지우세요.", Tone.NEUTRAL, "🧹"))
        addView(ui.button("등록했어요 · 다음", ButtonStyle.SECONDARY) { store.otpBackup = true; store.linkStep = "CODE"; nav.push(onboardConfirm()) })
        addView(ui.button("나중에", ButtonStyle.TEXT) {
            Dialogs.confirm(this@MainActivity, "나중에 할까요?", "Google OTP에 등록하지 않으면 이 휴대폰을 잃었을 때 비상 코드 없이는 자녀 폰을 다시 열 수 없습니다. 등록할 때까지 첫 화면에 안내가 남습니다.", "나중에") {
                store.otpBackup = false; store.linkStep = "CODE"; nav.push(onboardConfirm())
            }
        })
    }

    /** 찍은 연결 QR 주소를 Google OTP(Google Authenticator)로 바로 넘긴다. 못 받으면 설치·직접 찍기 안내. */
    internal fun addToGoogleOtp() {
        val uri = (store.linkUri ?: linkSecret?.let { Totp.uri(it, store.kidName) })?.let { kidguard.core.OtpLink.forAuthenticator(it) }
        val intent = uri?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(GOOGLE_OTP) }
        if (intent != null && intent.resolveActivity(packageManager) != null) {
            authedAt = System.currentTimeMillis()
            runCatching { startActivity(intent) }.onFailure { openGoogleOtp() }
        } else openGoogleOtp()
    }

    /** 4. 6자리 확인 → 연결 시험. 연결 다시 하기의 새 키는 여기서 바뀐다. */
    internal fun onboardConfirm(): Screen = Screen("자녀 폰과 연결", autoRefresh = false) {
        addView(ui.steps(3, steps))
        addView(ui.notice("자녀 폰의 '보호자 앱에 보이는 6자리 코드' 칸에 아래 숫자를 넣고 '연결 확인'을 누르세요.", Tone.INFO, "🔢"))
        codeUsesLinkKey = true
        addCodeCard(this)
        addView(ui.notice("Google OTP의 \"KidGuard\" 6자리가 위 숫자와 같은지 확인하세요 (30초마다 함께 바뀜). 다르면 두 앱이 다른 QR을 찍은 것입니다. KidGuard 항목이 여러 개면 가장 새 것을 보고, 옛 것은 지우세요.", Tone.NEUTRAL, "🔑"))
        addView(ui.caption("자녀 폰에서 '연결 확인'을 누른 뒤 아래 버튼을 누르면, 명령과 답장이 실제로 오가는지 시험합니다.").apply { setPadding(ui.dp(4), ui.dp(12), 0, 0) })
        addView(ui.button("연결 시험하기") {
            store.pendingSecret?.let { store.secret = it; store.link = ParentLink.State(); store.pendingSecret = null } // 자녀 폰이 새 키로 바뀌었으므로
            store.linkStep = "TEST"
            nav.setRoot(homeScreen()); startConnectionTest()
        })
        addView(ui.button("연결 취소", ButtonStyle.TEXT) { cancelLink() })
    }

    /** 카메라로 QR을 찍어 otpauth:// 주소로 열렸을 때. */
    private fun handleOtpLink(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.scheme != "otpauth") return
        setIntent(Intent(this, MainActivity::class.java)) // 다시 열려도 반복하지 않게
        saveScannedKey(uri.toString(), ask = true)
    }

    /** 앱 안 QR 스캐너 (Google 코드 스캐너). 없으면 키 직접 입력 안내. */
    private fun scanQr() = scanner { saveScannedKey(it, ask = false) }

    private fun scanner(onText: (String) -> Unit) {
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code -> onText(code.rawValue.orEmpty()) }
            .addOnFailureListener { e ->
                Dialogs.info(this, "QR 스캐너를 열 수 없습니다",
                    "Google Play 서비스가 없거나 스캐너를 처음 내려받는 중일 수 있습니다 (인터넷 필요). 잠시 뒤 다시 하거나, 휴대폰 기본 카메라로 찍거나, 아래 '키 직접 입력'을 쓰세요.\n\n(${e.message ?: e.javaClass.simpleName})")
            }
    }

    /** QR 내용(otpauth://…)에서 연결 키를 꺼내 저장하고 다음 단계로. */
    internal fun saveScannedKey(text: String, ask: Boolean) {
        // 연결 화면에서 비상 코드 QR을 찍은 경우
        if (kidguard.core.MasterTransfer.isQr(text)) {
            val codes = store.secret?.let { kidguard.core.MasterTransfer.openQr(it, text) }
                ?: return Dialogs.info(this, "비상 코드 QR입니다", "먼저 '보호자 휴대폰 연결' 화면의 QR로 연결한 뒤, 비상 마스터키 화면에서 찍어 주세요.")
            store.receivedCodes = codes; nav.push(receivedCodesScreen()); return
        }
        val parsed = kidguard.core.OtpLink.parse(text)
            ?: return Dialogs.info(this, "KidGuard QR이 아닙니다", "자녀 폰 KidGuard의 '보호자 휴대폰 연결' 화면에 나온 QR을 찍어 주세요.")
        Kids.all(this).firstOrNull { it.kidId != store.kidId && it.secret?.contentEquals(parsed.secret) == true }?.let {
            return Dialogs.info(this, "이미 등록된 자녀 폰입니다", "이 QR은 '${it.kidName}'의 연결 키입니다. 새 자녀 폰을 추가하려면 그 자녀 폰의 QR을 찍어 주세요.")
        }
        // 연결 화면 밖(카메라로 찍어 열림)에서 왔으면 연결 다시 하기로 본다
        if (store.linkStep == null) { store.linkIsNew = store.secret == null; store.linkStep = "QR" }
        val go = { nav.setRoot(homeScreen()); acceptKey(parsed.secret, text, parsed.number, parsed.guardians); Dialogs.toast(this, "연결 키를 받았습니다") }
        if (ask) Dialogs.confirm(this, "자녀 폰과 연결", "자녀 폰의 연결 키를 받을까요?" + if (store.secret != null && !store.linkIsNew) "\n지금 연결은 연결 시험 전까지 그대로 동작합니다." else "", "받기") { go() }
        else go()
    }

    // ================= 연결 시험 =================

    internal var testStartedAt = 0L
    /** 이번 시험을 문자로만 (인터넷으로 성공한 뒤 '문자로도 시험'). */
    internal var testSms = false
    /** LINK OK 를 보낸 시험 (시험마다 한 번). */
    private var linkOkSentFor = 0L

    /** 상태 확인 문자를 보내고 연결 시험 화면을 연다. */
    private fun startConnectionTest(sms: Boolean = false) {
        testStartedAt = System.currentTimeMillis(); testSms = sms
        if (sms) {
            if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) { askSmsPermission(); return }
            Link.send(this, "STATUS", forceSms = true)
        } else send("STATUS")
        nav.push(connectionTestScreen())
    }

    /**
     * 연결 시험 성공: 자녀 폰에 "답장을 받았다"고 알린다 (LINK OK). 자녀 폰은 명령과 답장이 모두 확인된 뒤에
     * 처음 설정의 '보호 시작'을 권한다. 답장이 온 길(문자·인터넷)을 함께 알린다.
     */
    private fun confirmLinkToChild(replyNet: Boolean) {
        if (linkOkSentFor == testStartedAt) return
        linkOkSentFor = testStartedAt
        Link.send(this, "LINK OK " + if (replyNet) "NET" else "SMS", forceSms = testSms)
    }

    internal fun connectionTestScreen(): Screen = Screen(TEST_TITLE) {
        val now = System.currentTimeMillis()
        val elapsed = (now - testStartedAt) / 1000
        val replies = store.log().filter { !it.outgoing && it.atMs >= testStartedAt }
        val mismatches = replies.count { it.text.contains("코드가 맞지 않습니다") }
        when {
            testStartedAt > 0 && store.lastStatusAt >= testStartedAt -> {
                val net = (replies.lastOrNull { it.text.contains("STATUS") } ?: replies.lastOrNull())?.net == true
                confirmLinkToChild(net)
                addView(ui.hero("연결 성공", if (net) "자녀 폰과 인터넷으로 오갑니다" else "자녀 폰과 문자로 오갑니다", Tone.SUCCESS, "✅"))
                addView(ui.notice(ReplyParser.describeReply(store.lastStatusText), Tone.NEUTRAL, "📱"))
                addView(ui.notice("자녀 폰에 '제어 확인됨'을 알렸습니다. 처음 설정 중이면 자녀 폰 4단계의 '보호자 폰 제어'가 ✓로 바뀌고 '보호 시작'을 누를 수 있습니다.", Tone.INFO, "📡"))
                if (net) {
                    addView(ui.notice("인터넷이 없을 때를 위해 문자로도 확인해 두세요. 문자 요금이 들 수 있습니다.", Tone.NEUTRAL, "✉️"))
                    addView(ui.button("문자로도 시험", ButtonStyle.SECONDARY) { nav.back(); startConnectionTest(sms = true) })
                }
                addView(ui.button("첫 화면으로") { nav.home() })
            }
            replies.any { it.text.contains("여러 번 틀려") } -> {
                addView(ui.hero("잠시 후 다시 시험하세요", "코드를 여러 번 틀려 자녀 폰이 30분 동안 코드를 받지 않습니다", Tone.WARNING, "⏳"))
                addView(ui.notice("연결 키가 다를 수 있습니다. 30분 뒤 다시 시험하고, 그래도 안 되면 다시 연결하세요.", Tone.NEUTRAL, "ℹ️"))
                addView(ui.button("연결 다시 하기", ButtonStyle.SECONDARY) { withScreenLock { startRelink() } })
            }
            mismatches >= 2 || (mismatches == 1 && elapsed > 90) -> {
                addView(ui.hero("연결 키가 맞지 않습니다", "자녀 폰은 문자를 받았지만 코드가 다릅니다", Tone.DANGER, "🔑"))
                addView(ui.card {
                    addView(ui.heading("이렇게 해 보세요"))
                    addView(ui.body("1. 자녀 폰: 보호자 설정 → 보호자 연락처와 연결 → '보호자 휴대폰 추가'(QR 보기). 처음 설정 중이라면 2단계의 QR\n" +
                        "2. 이 앱: 연결 다시 하기 → QR 찍기\n3. 다시 시험").apply { setPadding(0, ui.dp(6), 0, 0) })
                })
                addView(ui.button("연결 다시 하기") { withScreenLock { startRelink() } })
            }
            elapsed >= 150 -> {
                addView(ui.hero("자녀 폰이 답하지 않습니다", "2분 넘게 답장이 없습니다", Tone.WARNING, "📭"))
                addView(ui.card {
                    addView(ui.heading("차례로 확인해 주세요"))
                    addView(ui.body(
                        "1. 자녀 폰 메시지 앱에 'KG …' 문자가 왔나요? 안 왔다면 이 앱의 자녀 폰 번호(${store.kidNumber})와 이 휴대폰의 문자 권한을 확인하세요.\n" +
                        "2. 자녀 폰 KidGuard 첫 화면에 '문자 권한이 필요합니다'나 '관리 권한이 없습니다' 카드가 있나요? 자녀 폰에 문자 권한이 없으면 답장을 보내지 못합니다. 안내대로 해 주세요.\n" +
                        "3. 자녀 폰에서 '연결 확인'까지 마쳤나요?\n" +
                        "4. 자녀 폰에 넣은 보호자 번호가 이 휴대폰 번호인가요? (자녀 폰 보호자 설정 → 보호자 연락처와 연결)\n" +
                        "5. 자녀 폰의 보호자 설정 → '받은 명령 기록'에서 문자가 어떻게 처리됐는지 볼 수 있습니다.\n" +
                        "6. 자녀 폰이나 이 휴대폰의 번호(유심)가 바뀌지 않았나요? 연결 설정의 자녀 폰 번호, '이 폰 번호가 바뀌었어요'를 확인하세요.",
                    ).apply { setPadding(0, ui.dp(6), 0, 0) })
                })
                addView(ui.buttons(
                    ui.button("다시 시험") { nav.back(); startConnectionTest() },
                    ui.button("연결 설정", ButtonStyle.SECONDARY) { nav.push(connectionScreen()) },
                ))
            }
            else -> {
                addView(ui.hero("연결 시험 중…", "자녀 폰의 답장을 기다리고 있습니다 (${elapsed}초)", Tone.INFO, "📡"))
                addView(ui.listCard(listOf(
                    ui.row("상태 확인 보냄", if (ParentRemote.enabled(this@MainActivity)) "인터넷으로 (답이 없으면 25초 뒤 문자로)" else store.kidNumber, "✓", "📤", Tone.SUCCESS, Tone.SUCCESS.fg),
                    ui.row("자녀 폰 답장", if (replies.isEmpty()) "보통 10초~1분 걸립니다" else ReplyParser.describeReply(replies.last().text),
                        if (replies.isEmpty()) "기다리는 중" else "받음", "📥", Tone.INFO),
                )))
                addView(ui.caption("2분 안에 답이 없으면 확인할 점을 알려 드립니다.").apply { setPadding(ui.dp(4), ui.dp(12), 0, 0) })
            }
        }
    }


    // ================= 사용 시간 규칙 =================

    internal fun rulesScreen(): Screen = Screen("사용 시간 규칙", "잠금 시간, 인터넷 차단, 앱 사용 시간") {
        val saved = store.reply("RULES")
        if (saved == null) {
            addView(ui.notice("규칙은 자녀 폰에 저장됩니다. 먼저 자녀 폰에서 목록을 받아 오세요.", Tone.INFO, "ℹ️"))
        } else {
            addView(ui.caption("${agoText(saved.atMs)} 받은 목록 · 규칙을 누르면 지울 수 있습니다").apply { setPadding(ui.dp(4), ui.dp(12), 0, 0) })
            addView(ui.ruleList(store.rules, store::appLabel) { n, desc ->
                if (System.currentTimeMillis() - saved.atMs > 5 * 60_000L) {
                    Dialogs.info(this@MainActivity, "목록을 먼저 새로 받아 주세요", "받은 지 5분이 지나 번호가 달라졌을 수 있습니다. '목록 새로 받기'를 누른 뒤 다시 지워 주세요.")
                } else Dialogs.confirm(this@MainActivity, "규칙 지우기", "'$desc' 규칙을 지울까요?", "지우기") { send("RULE DEL $n") }
            })
        }
        pendingOrLastReply(this)
        addView(ui.button("규칙 추가") { nav.push(ruleEditorScreen()) })
        addView(ui.button("목록 새로 받기", ButtonStyle.SECONDARY) { send("RULES") })
    }

    internal fun ruleEditorScreen(): Screen = Screen("규칙 추가", autoRefresh = false) {
        if (store.apps.isEmpty()) addView(ui.notice("앱 규칙을 만들려면 자녀 폰의 앱 목록이 필요합니다. 앱 고르기를 누르면 받아 옵니다.", Tone.NEUTRAL, "📱"))
        RuleEditor(ui, apps = { store.apps.sortedBy { it.first } }, onLoadApps = { send("APPLIST") }) { line, desc ->
            send("RULE ADD $line")
            nav.back()
            Dialogs.info(this@MainActivity, "규칙을 보냈습니다", "$desc\n\n자녀 폰이 답장하면 목록이 바뀝니다.")
        }.attach(this)
    }

    // ================= 허용 사이트 =================

    internal fun sitesScreen(): Screen = Screen("허용 사이트", "보호 중에도 열리는 사이트") {
        addView(ui.notice("보호 중에는 허용한 사이트만 열립니다. www., m. 같은 하위 주소도 함께 열립니다.", Tone.NEUTRAL, "ℹ️"))
        val saved = store.reply("SITES")
        if (saved == null) addView(ui.notice("아직 목록을 받지 않았습니다. '목록 새로 받기'를 눌러 주세요.", Tone.INFO))
        else {
            addView(ui.sectionLabel("허용한 사이트 ${store.sites.size}개 · ${agoText(saved.atMs)} 받음"))
            if (store.sites.isNotEmpty()) addView(ui.listCard(store.sites.map { site ->
                ui.row(site, null, "빼기", "🌐", Tone.INFO, Tone.DANGER.fg) {
                    Dialogs.confirm(this@MainActivity, "허용 취소", "$site 를 허용 목록에서 뺄까요?", "빼기") { send("DENY $site") }
                }
            }))
        }
        pendingOrLastReply(this)
        addView(ui.button("사이트 추가") { askAllow("") })
        addView(ui.button("목록 새로 받기", ButtonStyle.SECONDARY) { send("SITES") })

        // 앱별 허용: 그 앱에서만 열리는 사이트
        val apps = store.appSites
        addView(ui.sectionLabel("앱별 허용 (그 앱에서만 열림)"))
        addView(ui.listCard(apps.perApp.keys.sortedBy { store.appLabel(it) }.map { pkg ->
            ui.row(store.appLabel(pkg), apps.forApp(pkg).all.joinToString(", ").take(60) + if (pkg in apps.ownOnly) " · 자기 목록만" else "",
                "${apps.forApp(pkg).all.size}개", "📱") { nav.push(appSitesScreen(pkg)) }
        } + ui.row("앱 추가", if (store.apps.isEmpty()) "먼저 금융·결제 앱 화면에서 앱 목록을 받아 주세요" else "앱을 골라 그 앱에만 허용할 사이트를 넣습니다", null, "➕") {
            if (store.apps.isEmpty()) { send("APPLIST"); return@row }
            android.app.AlertDialog.Builder(this@MainActivity).setTitle("어느 앱에 허용할까요?")
                .setItems(store.apps.map { it.first }.toTypedArray()) { _, i -> nav.push(appSitesScreen(store.apps[i].second)) }
                .setNegativeButton("취소", null).show()
        }))
        addView(ui.button("앱별 목록 새로 받기", ButtonStyle.SECONDARY) { send("SITES APPS") })

        addView(ui.sectionLabel("최근 막힌 사이트"))
        val blocked = store.reply("BLOCKED")?.let { ReplyParser.blockedByApp(it.body) }
        if (blocked.isNullOrEmpty()) addView(ui.caption("앱이 안 될 때, 어떤 주소가 막혔는지 받아 볼 수 있습니다.").apply { setPadding(ui.dp(4), 0, 0, 0) })
        else addView(ui.listCard(blocked.take(12).map { b ->
            ui.row(b.host, (b.pkg?.let { store.appLabel(it) } ?: "앱 미상") + " · ${b.count}번 막힘", "허용", "⛔", Tone.NEUTRAL, Palette.PRIMARY) {
                val pkg = b.pkg
                if (pkg == null) askAllow(b.host)
                else android.app.AlertDialog.Builder(this@MainActivity).setTitle("${b.host} 허용")
                    .setItems(arrayOf("${store.appLabel(pkg)}에만 허용", "모든 앱에 허용")) { _, i -> if (i == 0) send("ALLOW ${b.host} $pkg") else askAllow(b.host) }
                    .setNegativeButton("취소", null).show()
            }
        }))
        addView(ui.button("막힌 사이트 받아 오기", ButtonStyle.SECONDARY) { send("BLOCKED") })
    }

    /** 한 앱의 앱별 허용 사이트 (자녀 폰에 ALLOW·DENY 주소 패키지를 보낸다). */
    internal fun appSitesScreen(pkg: String): Screen = Screen(store.appLabel(pkg), "이 앱에서만 열리는 사이트") {
        val apps = store.appSites
        val list = apps.forApp(pkg).all.toList()
        addView(ui.notice("여기 넣은 사이트는 이 앱에서만 열립니다. 예: 카카오톡에 카카오 주소만 넣으면 채팅방의 유튜브 링크는 열리지 않습니다.", Tone.NEUTRAL, "ℹ️"))
        pendingOrLastReply(this)
        addView(ui.listCard(listOf(
            ui.row("자기 목록만", "켜면 모든 앱 공통 사이트도 이 앱에서는 막힙니다", if (pkg in apps.ownOnly) "켜짐" else "꺼짐", "🔒", Tone.INFO, Palette.PRIMARY) {
                send("SITES $pkg ${if (pkg in apps.ownOnly) "ALL" else "ONLY"}")
            },
        )))
        addView(ui.sectionLabel("허용한 사이트 ${list.size}개"))
        if (list.isEmpty()) addView(ui.notice("아직 없습니다. 허용 사이트 화면의 '최근 막힌 사이트'에서 이 앱의 주소를 고르거나 직접 넣으세요.", Tone.NEUTRAL))
        else addView(ui.listCard(list.map { d ->
            ui.row(d, null, "빼기", "🌐", Tone.INFO, Tone.DANGER.fg) { send("DENY $d $pkg") }
        }))
        addView(ui.button("사이트 추가") {
            Dialogs.input(this@MainActivity, "이 앱에만 허용", "주소만 넣으세요 (예: kakao.com)", "kakao.com", "", InputType.TYPE_TEXT_VARIATION_URI, "허용") { v ->
                val d = Domains.normalize(v.removePrefix("https://").removePrefix("http://").substringBefore('/'))
                if (d == null) Dialogs.info(this@MainActivity, "주소를 확인해 주세요", "kakao.com 처럼 사이트 주소만 넣어 주세요.") else send("ALLOW $d $pkg")
            }
        })
        addView(ui.button("이 앱 목록 새로 받기", ButtonStyle.SECONDARY) { send("SITES $pkg") })
    }

    private fun askAllow(initial: String) {
        Dialogs.input(this, "사이트 허용", "주소만 넣으세요 (예: ebs.co.kr)", "ebs.co.kr", initial, InputType.TYPE_TEXT_VARIATION_URI, "허용") { v ->
            val d = Domains.normalize(v.removePrefix("https://").removePrefix("http://").substringBefore('/'))
            if (d == null) Dialogs.info(this, "주소를 확인해 주세요", "ebs.co.kr 처럼 사이트 주소만 넣어 주세요.") else send("ALLOW $d")
        }
    }

    // ================= 금융·결제 앱 =================

    internal fun appsScreen(): Screen = Screen("금융·결제 앱", "은행 앱, 삼성페이가 동작하게 하기") {
        addView(ui.notice("은행·결제 앱은 사이트 필터 때문에 연결이 안 될 수 있습니다. 고른 앱은 필터 없이 인터넷을 씁니다. 사용 시간 규칙은 그대로 적용됩니다.", Tone.NEUTRAL, "ℹ️"))
        val saved = store.reply("EXEMPTS")
        if (saved == null) addView(ui.notice("아직 목록을 받지 않았습니다. '목록 새로 받기'를 눌러 주세요.", Tone.INFO))
        else {
            addView(ui.sectionLabel("필터 없이 쓰는 앱 ${store.exempts.size}개 · ${agoText(saved.atMs)} 받음"))
            if (store.exempts.isNotEmpty()) addView(ui.listCard(store.exempts.map { (label, pkg) ->
                ui.row(label, pkg, "빼기", "💳", Tone.INFO, Tone.DANGER.fg) {
                    Dialogs.confirm(this@MainActivity, "다시 필터 적용", "$label 에 사이트 필터를 다시 적용할까요?", "적용") { send("EXEMPT DEL $pkg") }
                }
            }))
        }
        pendingOrLastReply(this)
        addView(ui.button("앱 고르기") {
            val apps = store.apps.sortedBy { it.first }
            if (apps.isEmpty()) {
                Dialogs.confirm(this@MainActivity, "앱 목록이 없습니다", "자녀 폰에서 설치된 앱 목록을 받아 올까요? 답장이 오면 다시 눌러 주세요.", "받아 오기") { send("APPLIST") }
                return@button
            }
            val current = store.exempts.map { it.second }.toSet()
            Dialogs.multiPick(this@MainActivity, "필터 없이 쓸 앱", apps, current) { chosen ->
                (chosen - current).forEach { send("EXEMPT ADD $it") }
                (current - chosen).forEach { send("EXEMPT DEL $it") }
                if (chosen != current) send("EXEMPTS")
            }
        })
        addView(ui.buttons(
            ui.button("목록 새로 받기", ButtonStyle.SECONDARY) { send("EXEMPTS") },
            ui.button("앱 목록 받기", ButtonStyle.SECONDARY) { send("APPLIST") },
        ))
        addView(ui.sectionLabel("삼성페이"))
        if (store.mode == kidguard.core.ProtectionMode.LIGHT) addView(ui.notice("가벼운 모드에서는 계정 추가 허용이 필요 없습니다 (계정은 Family Link에서 관리합니다). 삼성 월렛이 연결되지 않으면 위 '앱 고르기'에서 필터에서 빼세요.", Tone.NEUTRAL, "🍃"))
        else addView(ui.card {
            addView(ui.body("삼성페이 처음 준비(관련 앱 추가, 삼성 계정 로그인)는 자녀 폰의 보호자 설정 → 금융·결제 앱에서 합니다. 멀리서 삼성 계정 로그인만 허용하려면 아래를 누르세요."))
            addView(ui.button("계정 추가 10분 허용", ButtonStyle.SECONDARY) { send("ACCOUNTS 10") })
        })
    }

    // ================= 보호 잠시 끄기 =================

    internal fun suspendScreen(): Screen = Screen(SUSPEND_TITLE) {
        val p = protection()
        when {
            p == null -> addView(ui.hero("아직 상태를 모릅니다", "'지금 상태 확인'을 눌러 주세요", Tone.NEUTRAL, "📱"))
            p.suspended -> addView(ui.hero("보호 일시 해제 중", "${p.text} · ${agoText(p.at)} 확인", Tone.WARNING, "⏸️"))
            else -> addView(ui.hero("보호 중", (p.note?.let { "$it · " } ?: "") + "${agoText(p.at)} 확인", Tone.SUCCESS, "🛡️"))
        }
        pendingOrLastReply(this)
        // 방금 받은 잠시 끄기·다시 켜기 결과 (실패했으면 그 이유)
        if (store.awaiting == null) store.log().lastOrNull { !it.outgoing }?.takeIf {
            ReplyParser.parse(it.text).verb in setOf("SUSPEND", "RESUME") && System.currentTimeMillis() - it.atMs < 30 * 60_000L
        }?.let { e ->
            val ok = ReplyParser.protectionUntil(e.text, e.atMs) != null
            addView(ui.notice("${hm(e.atMs)} 자녀 폰 답장 · ${ReplyParser.describeReply(e.text)}", if (ok) Tone.SUCCESS else Tone.DANGER, if (ok) "✅" else "⚠️"))
        }
        addView(ui.notice(if (store.mode == kidguard.core.ProtectionMode.LIGHT) "잠시 끄면 자녀 폰의 사이트 필터와 사용 시간 규칙이 꺼집니다 (가벼운 모드). 문자 명령과 우회 감지는 그대로라 언제든 다시 켤 수 있습니다."
            else "잠시 끄면 자녀 폰의 사이트 필터, 사용 시간 규칙, 설정 제한이 꺼집니다. 관리 권한과 앱 삭제·초기화 차단, 문자 명령은 그대로 유지되어 언제든 다시 켤 수 있습니다.", Tone.NEUTRAL, "ℹ️"))
        addView(ui.button("잠시 끄기", if (p?.suspended == true) ButtonStyle.SECONDARY else ButtonStyle.PRIMARY) {
            Dialogs.duration(this@MainActivity, "얼마 동안 끌까요?", listOf(30, 60, 120, 240), 1440, "다시 켤 때까지") { m ->
                if (m == null) Dialogs.confirm(this@MainActivity, "다시 켤 때까지 끕니다", "'다시 켜기'를 누를 때까지 자녀 폰의 보호 기능이 꺼집니다.", "끄기") { send("SUSPEND ALL") }
                else send("SUSPEND $m")
            }
        })
        addView(ui.button("다시 켜기", if (p?.suspended == true) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY) { send("RESUME") })
        addView(ui.button("지금 상태 확인", ButtonStyle.TEXT) { send("STATUS") })
    }

    /** 자녀 폰 보호 상태: suspended, 설명("14:30까지"), 확인 시각, 덧붙일 말. */
    internal data class Protection(val suspended: Boolean, val text: String, val at: Long, val note: String? = null)

    /** 상태 문자와 잠시 끄기·다시 켜기 답장 중 새로운 쪽으로 본 보호 상태. 모르면 null. */
    internal fun protection(now: Long = System.currentTimeMillis()): Protection? {
        if (store.protectionAt > store.lastStatusAt) {
            val u = store.protectionUntil
            return when {
                u == ReplyParser.SUSPENDED_FOREVER -> Protection(true, "다시 켤 때까지", store.protectionAt)
                u > now -> Protection(true, "${hm(u)}까지 · 그때 자동으로 켜집니다", store.protectionAt)
                u == 0L -> Protection(false, "", store.protectionAt, "다시 켰습니다")
                else -> Protection(false, "", store.protectionAt, "${hm(u)}에 자동으로 다시 켜졌습니다")
            }
        }
        val st = store.lastStatus ?: return null
        return Protection(st.suspended != null, st.suspended.orEmpty(), store.lastStatusAt)
    }

    internal fun reportScreen(): Screen = Screen("매일 상태 보고") {
        addView(ui.notice("자녀 폰이 정한 시각에 이 휴대폰으로 상태 문자를 보냅니다. 보고가 오지 않으면 전원이 꺼졌거나 초기화됐을 수 있습니다.", Tone.NEUTRAL, "ℹ️"))
        pendingOrLastReply(this)
        addView(ui.listCard(listOf(
            ui.row("보낼 시각 정하기", "매일 이 시각에 상태 문자를 받습니다", "선택", "🕘", Tone.INFO, Palette.PRIMARY) {
                Dialogs.time(this@MainActivity, 21 * 60) { m -> send("REPORT ${RuleText.clock(m)}") }
            },
            ui.row("매일 보고 끄기", null, null, "🔕", Tone.NEUTRAL) { send("REPORT OFF") },
            ui.row("지금 상태 받기", null, null, "📨") { send("STATUS") },
        )))
    }

    // ================= 알람 울리기 =================

    internal var ringSeconds = 30
    internal var ringMode = kidguard.core.RingMode.SOUND

    internal fun ringScreen(): Screen = Screen("알람 울리기", "자녀 폰을 찾거나 부를 때") {
        addView(ui.notice("자녀 폰에서 정한 시간 동안 알람이 울립니다. 소리는 알람 음량(최대)으로 울려서 무음·진동 모드여도 들립니다.", Tone.NEUTRAL, "🔔"))
        addView(ui.sectionLabel("얼마 동안"))
        addView(ui.chips(listOf(10, 30, 60, 120).map { sec ->
            ui.chip(if (sec < 60) "${sec}초" else "${sec / 60}분", sec == ringSeconds) { ringSeconds = sec; nav.refresh(force = true) }
        } + ui.chip(if (ringSeconds !in listOf(10, 30, 60, 120)) "${ringSeconds}초" else "직접 입력…", ringSeconds !in listOf(10, 30, 60, 120)) {
            Dialogs.input(this@MainActivity, "몇 초 동안 울릴까요?", "${kidguard.core.Command.MIN_RING_SECONDS}~${kidguard.core.Command.MAX_RING_SECONDS}초", "초", "", InputType.TYPE_CLASS_NUMBER) { v ->
                v.toIntOrNull()?.takeIf { it in kidguard.core.Command.MIN_RING_SECONDS..kidguard.core.Command.MAX_RING_SECONDS }
                    ?.let { ringSeconds = it; nav.refresh(force = true) }
                    ?: Dialogs.toast(this@MainActivity, "${kidguard.core.Command.MIN_RING_SECONDS}~${kidguard.core.Command.MAX_RING_SECONDS}초로 넣어 주세요")
            }
        }))
        addView(ui.sectionLabel("어떻게"))
        addView(ui.chips(kidguard.core.RingMode.entries.map { m ->
            ui.chip(m.label, m == ringMode) { ringMode = m; nav.refresh(force = true) }
        }))
        pendingOrLastReply(this)
        addView(ui.button("🔔  ${ringSeconds}초 동안 ${ringMode.label}으로 울리기") { send("RING $ringSeconds ${ringMode.word}") })
        addView(ui.button("🔕  알람 멈추기", ButtonStyle.SECONDARY) { send("RING STOP") })
    }

    // ================= 받은 비상 코드 =================

    /** 자녀 폰 화면의 비상 코드 QR을 찍는다. */
    private fun scanCodesQr() {
        val secret = store.secret ?: return Dialogs.info(this, "먼저 연결해 주세요", "자녀 폰과 연결한 뒤에 비상 코드를 받을 수 있습니다.")
        scanner { text ->
            val codes = kidguard.core.MasterTransfer.openQr(secret, text)
            when {
                codes != null -> { store.receivedCodes = codes; nav.push(receivedCodesScreen()) }
                kidguard.core.MasterTransfer.isQr(text) -> Dialogs.info(this, "열 수 없습니다", "이 앱과 연결된 자녀 폰의 QR이 아닙니다. 연결 키가 다르면 '연결 설정 → 연결 다시 하기'를 먼저 하세요.")
                else -> Dialogs.info(this, "비상 코드 QR이 아닙니다", "자녀 폰의 비상 코드 화면에서 '보호자 앱으로 받기 (QR)'를 누르면 나오는 QR을 찍어 주세요.")
            }
        }
    }

    internal fun receivedCodesScreen(): Screen = Screen("받은 비상 코드", autoRefresh = false) {
        val codes = store.receivedCodes
        if (codes.isEmpty()) { addView(ui.notice("보관할 비상 코드가 없습니다.", Tone.NEUTRAL)); return@Screen }
        addView(ui.notice("보호자 휴대폰을 쓸 수 없을 때 필요한 코드입니다. 이 휴대폰이 없을 때도 볼 수 있도록 보호자의 메일이나 메모 앱(클라우드 백업), 또는 종이에 보관하세요. 자녀에게 보이지 않게 하세요.", Tone.WARNING, "🗝️"))
        addView(ui.card {
            codes.chunked(2).forEachIndexed { r, pair ->
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    pair.forEachIndexed { c, code ->
                        addView(ui.text("${r * 2 + c + 1}. $code", 17f, Palette.TEXT, bold = true).apply {
                            typeface = android.graphics.Typeface.MONOSPACE; setPadding(0, ui.dp(6), 0, ui.dp(6)); setTextIsSelectable(true)
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                })
            }
        })
        addView(ui.button("✉️  메일·메모로 보관하기") {
            val whenText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(Date(store.receivedCodesAt))
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "KidGuard 비상 마스터키 ($whenText)")
                .putExtra(Intent.EXTRA_TEXT, kidguard.core.MasterTransfer.shareText(codes, whenText))
            authedAt = System.currentTimeMillis() // 공유 앱에서 돌아올 때 다시 묻지 않게
            startActivity(Intent.createChooser(send, "비상 코드 보관하기 (Gmail, 메모 등)"))
        })
        addView(ui.button("다 보관했습니다 (이 앱에서 지우기)", ButtonStyle.SECONDARY) {
            Dialogs.confirm(this@MainActivity, "이 앱에서 지우기", "메일·메모·종이에 보관했나요? 지우면 이 앱에서는 다시 볼 수 없습니다.", "지우기") {
                store.receivedCodes = emptyList(); nav.back(); nav.refresh(force = true)
            }
        })
    }

    // ================= 비상 마스터키 =================

    internal fun masterScreen(): Screen = Screen("비상 마스터키", "이 휴대폰을 쓸 수 없을 때 쓰는 1회용 코드") {
        addView(ui.card {
            addView(ui.heading("쓰는 법"))
            addView(ui.body("• 빌린 휴대폰에서 자녀 폰으로 'KG 비상코드' 문자 → 15분 동안 문자로 관리\n• 자녀에게 코드 하나를 불러 주고 자녀 폰 화면(잠금 화면 포함)에 넣게 하기 → 정한 시간 동안만 해제\n각 코드는 한 번만 쓸 수 있고, 쓰면 이 휴대폰으로 알림이 옵니다.").apply { setPadding(0, ui.dp(6), 0, 0) })
        })
        store.lastStatus?.masterLeft?.let { addView(ui.notice("남은 코드 ${it}개 (마지막 상태 기준)", if (it <= 2) Tone.WARNING else Tone.NEUTRAL, "🗝️")) }
        if (store.receivedCodes.isNotEmpty()) addView(ui.button("받은 비상 코드 보기 (${store.receivedCodes.size}개)") { nav.push(receivedCodesScreen()) })
        addView(ui.sectionLabel("새 코드 받기"))
        addView(ui.button("📷 자녀 폰의 비상 코드 QR 찍기") { scanCodesQr() })
        addView(ui.caption("처음 설정 때나 자녀 폰에서 새 코드를 만들 때 '보호자 앱으로 받기 (QR)'를 누르면 QR이 나옵니다. 인터넷과 메일 계정이 없어도 됩니다.").apply { setPadding(ui.dp(4), ui.dp(4), 0, ui.dp(8)) })
        pendingOrLastReply(this)
        if (ParentRemote.enabled(this@MainActivity)) addView(ui.button("새 코드를 이 앱으로 받기 (인터넷)", ButtonStyle.SECONDARY) {
            Dialogs.confirm(this@MainActivity, "새 비상 코드", "자녀 폰이 새 코드 8개를 만들어 인터넷 제어로 이 앱에 보냅니다 (암호화). 받으면 이전 코드는 모두 무효가 됩니다.\n(자녀 폰에 Wi-Fi나 데이터 연결이 필요하고, 문자로는 보내지 않습니다)", "받기") { send("MASTER NEW APP") }
        })
        addView(ui.button("새 코드를 이메일로 받기", ButtonStyle.SECONDARY) {
            Dialogs.confirm(this@MainActivity, "새 비상 코드", "새 코드 8개를 만들어 자녀 폰에 설정된 이메일로 받습니다. 메일이 성공하면 이전 코드는 모두 무효가 됩니다.\n(자녀 폰에 Wi-Fi나 데이터 연결이 필요합니다)", "받기") { send("MASTER NEW") }
        })
        addView(ui.button("남은 코드 모두 없애기", ButtonStyle.DANGER) {
            Dialogs.confirm(this@MainActivity, "모두 없애기", "적어 둔 코드를 잃어버렸을 때 씁니다. 새 코드는 위의 방법이나 자녀 폰에서 만들 수 있습니다.", "없애기") { send("MASTER OFF") }
        })
    }

    // ================= 자녀 폰 화면용 코드 =================

    private fun addCodeCard(target: LinearLayout) {
        target.addView(ui.card {
            gravity = Gravity.CENTER_HORIZONTAL
            val code = ui.bigCode("------")
            val left = ui.caption("").apply { gravity = Gravity.CENTER }
            addView(code); addView(left)
            codeView = code; codeLeftView = left
        })
        tickOnce()
    }

    private fun tickOnce() { handler.removeCallbacksAndMessages(null); tick() }

    internal fun codeScreen(): Screen = Screen("자녀 폰 화면용 코드", autoRefresh = false) {
        codeUsesLinkKey = false
        addView(ui.notice("자녀 폰에서 '보호자 설정'을 열 때 이 숫자를 넣습니다. 30초마다 바뀌고, 한 번 쓴 숫자는 다시 쓸 수 없습니다.", Tone.NEUTRAL, "ℹ️"))
        addCodeCard(this)
        addView(ui.caption("자녀가 보는 앞에서 넣어도 괜찮습니다. 곧 쓸 수 없는 숫자가 됩니다.").apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(12), 0, 0) })
        addView(ui.button("Google OTP 열기 (같은 숫자인지 확인)", ButtonStyle.SECONDARY) { openGoogleOtp() })
    }

    /** Google OTP(Google Authenticator)를 연다. 없으면 Play 스토어의 설치 화면으로. */
    private fun openGoogleOtp() {
        packageManager.getLaunchIntentForPackage(GOOGLE_OTP)?.let { startActivity(it); return }
        Dialogs.confirm(this, "Google OTP가 없습니다", "Play 스토어에서 Google OTP를 설치할까요? 설치한 뒤 Google 계정으로 로그인하면 코드가 백업됩니다.", "설치하러 가기") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GOOGLE_OTP"))) }
                .onFailure { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$GOOGLE_OTP"))) }
        }
    }

    // ================= 주고받은 문자 =================

    internal fun historyScreen(): Screen = Screen("주고받은 기록") {
        val log = store.log().reversed()
        if (log.isEmpty()) { addView(ui.notice("아직 없습니다.", Tone.NEUTRAL)); return@Screen }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.KOREA)
        log.take(50).forEach { e ->
            addView(ui.card(12) {
                addView(ui.caption((if (e.outgoing) "↗ 보냄 · " else "↙ 자녀 폰 답장 · ") + (if (e.net) "🌐 인터넷 · " else "✉️ 문자 · ") + fmt.format(Date(e.atMs)),
                    if (e.outgoing) Palette.PRIMARY else Tone.SUCCESS.fg))
                val friendly = if (e.outgoing) ReplyParser.describeCommand(e.text.removeSuffix("  (자동 재전송)")) +
                    (if (e.text.endsWith("(자동 재전송)")) " (자동 재전송)" else "") else ReplyParser.describeReply(e.text)
                addView(ui.text(friendly, 15f).apply { setTextIsSelectable(true); setPadding(0, ui.dp(4), 0, 0) })
            })
        }
        addView(ui.button("기록 지우기", ButtonStyle.TEXT) {
            Dialogs.confirm(this@MainActivity, "기록 지우기", "이 휴대폰의 기록만 지웁니다. 문자 앱의 문자는 그대로입니다.", "지우기") { store.clearLog(); nav.refresh() }
        })
    }

    // ================= 연결 설정 =================

    internal fun connectionScreen(): Screen = Screen("연결 설정") {
        addView(ui.listCard(listOf(
            ui.row("자녀 이름", "자녀 폰이 여러 대일 때 구분", store.kidName, "🧒", Tone.INFO, Palette.PRIMARY) {
                Dialogs.input(this@MainActivity, "자녀 이름", null, "예: 첫째", store.kidName, InputType.TYPE_CLASS_TEXT, "저장") { v ->
                    if (v.isNotBlank()) { store.kidName = v; nav.refresh(force = true) }
                }
            },
            ui.row("자녀 폰 번호", kidguard.core.PhoneNumbers.format(store.kidNumber), "바꾸기", "📞", Tone.INFO, Palette.PRIMARY) { editKidNumber() },
            ui.row("인터넷 제어", if (ParentRemote.configured) "인터넷으로 먼저 보내고, 답이 없으면 문자로" else "이 빌드에는 인터넷 제어 주소가 없습니다",
                ParentRemote.stateText(this@MainActivity), "🌐", if (ParentRemote.enabled(this@MainActivity)) Tone.INFO else Tone.NEUTRAL) {
                if (!ParentRemote.configured) Dialogs.info(this@MainActivity, "인터넷 제어", "릴리스를 만들 때 Firebase 주소(KIDGUARD_FIREBASE_URL)를 넣은 앱에서만 쓸 수 있습니다. 지금은 문자로만 제어합니다.")
                else Dialogs.confirm(this@MainActivity, "인터넷 제어", if (store.netEnabled) "인터넷 제어를 끄고 문자로만 보낼까요?" else "인터넷으로 먼저 보내고, 답이 없으면 문자로 보낼까요?",
                    if (store.netEnabled) "끄기" else "켜기") {
                    store.netEnabled = !store.netEnabled
                    if (store.netEnabled) ParentRemote.startListening(this@MainActivity) else ParentRemote.stopListening()
                    nav.refresh(force = true)
                }
            },
            ui.row("연결 시험", "명령과 답장이 실제로 오가는지 확인", null, "📡") { startConnectionTest() },
            ui.row("이 폰 번호가 바뀌었어요", "자녀 폰에 새 보호자 번호 알리기", null, "🔄") { nav.push(parentNumberScreen()) },
            ui.row("Google OTP 열기", "예비 열쇠 확인 · 자녀 폰 QR 등록", null, "🔑") { openGoogleOtp() },
            ui.row("연결 다시 하기", "자녀 폰의 새 QR로 다시 연결 (앱 재설치, 새 키)", null, "🔁") {
                Dialogs.confirm(this@MainActivity, "연결 다시 하기", "자녀 폰의 새 QR로 다시 연결합니다. 연결 시험 전까지는 지금 연결이 그대로 동작하고, 중간에 취소할 수 있습니다.", "다시 연결") { withScreenLock { startRelink() } }
            },
        )))
        addView(ui.sectionLabel("자녀 폰"))
        addView(ui.listCard(listOf(
            ui.row("자녀 관리", "자녀 폰 ${Kids.ids(this@MainActivity).size}대 · 고르기, 이름·번호 바꾸기, 지우기, 추가", null, "🧒") { nav.push(kidsScreen()) },
            ui.row("이 자녀 폰 지우기", "${store.kidName}의 연결과 기록을 이 앱에서 지웁니다", null, "🗑️", Tone.DANGER) { confirmRemoveKid() },
        )))
        addView(ui.notice("이 앱은 자녀 폰의 열쇠입니다. 이 휴대폰의 화면 잠금을 꼭 켜 두세요. 휴대폰을 잃어버리면 새 폰의 Google OTP(같은 Google 계정)로 자녀 폰의 보호자 설정을 열어 '보호자 앱 다시 연결 (새 키)'을 하세요.", Tone.NEUTRAL, "🔐"))
    }

    // ================= 보호자 번호 바뀜 =================

    /** 이 폰(보호자)의 번호가 바뀌었을 때: 자녀 폰의 보호자 번호에 새 번호를 넣는다. */
    internal fun parentNumberScreen(): Screen = Screen("이 폰 번호가 바뀌었어요", autoRefresh = false) {
        addView(ui.notice("자녀 폰은 등록된 보호자 번호에서 온 문자만 받고, 그 번호로 답장합니다. 번호가 바뀌었으면 새 번호를 자녀 폰에 알려 주세요.", Tone.INFO, "📱"))
        pendingOrLastReply(this)
        store.reply("PARENTS")?.let { addView(ui.notice("자녀 폰에 등록된 ${it.body}", Tone.NEUTRAL, "📋")) }
        val newNo = ui.field("새 번호 (이 폰)", "010-1234-5678", "", InputType.TYPE_CLASS_PHONE)
        val oldNo = ui.field("옛 번호 (지울 번호, 선택)", "010-0000-0000", "", InputType.TYPE_CLASS_PHONE, "다른 사람이 그 번호를 쓰게 되면 명령을 보낼 수 있으니 지우는 것이 좋습니다.")
        addView(newNo.view); addView(oldNo.view)
        val net = ParentRemote.enabled(this@MainActivity)
        addView(ui.button("1. 새 번호 추가 (인터넷)") {
            if (newNo.value.count { it.isDigit() } < 10) { Dialogs.toast(this@MainActivity, "새 번호를 확인해 주세요"); return@button }
            if (!net) { Dialogs.info(this@MainActivity, "인터넷 제어가 꺼져 있습니다", "아래 안내의 방법으로 바꿔 주세요."); return@button }
            send("PARENT ADD ${kidguard.core.PhoneNumbers.normalize(newNo.value)}")
        })
        addView(ui.button("2. 옛 번호 지우기", ButtonStyle.SECONDARY) {
            if (oldNo.value.count { it.isDigit() } < 9) { Dialogs.toast(this@MainActivity, "옛 번호를 넣어 주세요"); return@button }
            send("PARENT DEL ${kidguard.core.PhoneNumbers.normalize(oldNo.value)}")
        })
        addView(ui.button("자녀 폰의 보호자 번호 목록 받기", ButtonStyle.TEXT) { send("PARENTS") })
        addView(ui.card {
            addView(ui.heading("인터넷 제어가 안 될 때"))
            addView(ui.body("새 번호는 아직 등록되지 않아 OTP 문자를 보낼 수 없습니다. 아래 중 하나로 하세요.\n" +
                "• 새 번호의 이 폰에서 비상 코드로 문자: KG <비상코드> PARENT ADD <새 번호>\n" +
                "• 자녀 폰 보호자 설정 → 보호자 연락처와 연결에서 번호 고치기").apply { setPadding(0, ui.dp(6), 0, 0) })
        })
    }

    // ================= 직접 명령 =================

    /** 직접 명령 입력칸의 글 (설명 페이지에서 예시를 누르면 채워진다). */
    internal var commandDraft = ""
    /** 설명 페이지에서 펼친 묶음. */
    internal val openGroups = mutableSetOf("인터넷")

    internal fun advancedScreen(): Screen = Screen("직접 명령 (고급)", autoRefresh = false) {
        addView(ui.notice("문자 명령을 직접 보냅니다. 'KG'와 코드는 앱이 붙입니다. 예: OPEN 10, RULES, HELP", Tone.NEUTRAL, "⌨️"))
        val f = ui.field("명령", "HELP", commandDraft)
        addView(f.view)
        addView(ui.button("보내기") {
            val c = f.value.removePrefix("KG ").removePrefix("kg ").trim()
            if (c.isEmpty()) return@button
            commandDraft = c
            val entry = kidguard.core.CommandGuide.entries.firstOrNull { it.examples.any { ex -> ex.equals(c, true) } && it.dangerous }
            if (kidguard.core.CommandGuide.isDangerous(c)) {
                Dialogs.confirm(this@MainActivity, "이 명령을 보낼까요?", "$c\n\n" + (entry?.note ?: kidguard.core.CommandGuide.entries.firstOrNull { it.format.startsWith(c.substringBefore(' ').uppercase()) }?.note ?: ""), "보내기") { send(c) }
            } else send(c)
        })
        addView(ui.button("📖 명령 설명 보기", ButtonStyle.SECONDARY) { commandDraft = f.value; nav.push(commandGuideScreen()) })
        addView(ui.button("명령 목록 받기 (HELP)", ButtonStyle.TEXT) { send("HELP") })
        addView(ui.button("자녀 폰 화면 끄기 (LOCK)", ButtonStyle.TEXT) { send("LOCK") })
    }

    /** 명령 설명: 묶음별 명령 형식, 뜻, 예시(누르면 입력칸에 채움), 주의점. */
    internal fun commandGuideScreen(): Screen = Screen("명령 설명", "예시를 누르면 입력칸에 채워집니다", autoRefresh = false) {
        if (!store.isConfigured) addView(ui.notice("자녀 폰과 연결하기 전에는 읽기만 할 수 있습니다. 연결한 뒤 '직접 명령 (고급)'에서 보냅니다.", Tone.NEUTRAL, "📖"))
        addView(ui.notice("이 앱에서는 명령만 넣으면 됩니다. 'KG'와 OTP·비상 코드는 앱이 붙입니다. 예시를 누르면 직접 명령 입력칸에 채워지고, 바로 보내지는 않습니다.", Tone.INFO, "ℹ️"))
        val lightKid = store.mode == kidguard.core.ProtectionMode.LIGHT
        addView(ui.notice(if (lightKid) "${store.kidName}은(는) 가벼운 모드입니다. ⚠️ 는 권한에 따라 일부만, ❌ 는 '가벼운 모드에서는 할 수 없습니다'를 답합니다 (Family Link에서 하세요)."
            else "🍃 표시는 가벼운 모드(관리 권한 없이, Family Link와 함께)에서의 차이입니다. 강한 모드에서는 모두 됩니다.", Tone.NEUTRAL, "🧭"))
        kidguard.core.CommandGuide.GROUPS.forEach { g ->
            val open = g.title in openGroups
            addView(ui.listCard(listOf(ui.row((if (open) "▾ " else "▸ ") + g.title, g.entries.joinToString(" · ") { e -> e.format.split(' ').takeWhile { w -> w.isNotEmpty() && w.all { it.isUpperCase() } }.take(2).joinToString(" ") }.take(70), "${g.entries.size}", null, Tone.INFO) {
                if (open) openGroups -= g.title else openGroups += g.title; nav.refresh(force = true)
            })).apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(8) })
            if (open) g.entries.forEach { e ->
                addView(ui.card(12) {
                    addView(ui.text(e.format + if (e.dangerous) "  ⚠️" else "", 15f, if (e.dangerous) Tone.DANGER.fg else Palette.TEXT, bold = true).apply { typeface = android.graphics.Typeface.MONOSPACE })
                    addView(ui.body(e.meaning).apply { setPadding(0, ui.dp(4), 0, 0) })
                    e.note?.let { addView(ui.caption(it).apply { setPadding(0, ui.dp(4), 0, 0) }) }
                    kidguard.core.CommandGuide.lightSupport(e).takeIf { it.level != kidguard.core.Level.FULL }?.let { l ->
                        addView(ui.caption("🍃 가벼운 모드: ${l.level.mark} ${l.short}", if (l.level == kidguard.core.Level.NONE) Tone.DANGER.fg else Tone.WARNING.fg).apply { setPadding(0, ui.dp(4), 0, 0) })
                    }
                    addView(ui.chips(e.examples.map { ex -> ui.chip(ex, false) {
                        if (!store.isConfigured) { Dialogs.toast(this@MainActivity, "자녀 폰과 연결한 뒤 보낼 수 있습니다"); return@chip }
                        commandDraft = ex; nav.back(); nav.replace(advancedScreen()); Dialogs.toast(this@MainActivity, "입력칸에 넣었습니다: $ex")
                    } }).apply { setPadding(0, ui.dp(6), 0, 0) })
                })
            }
        }
        addView(ui.caption("보호자 앱 없이 다른 폰에서 보낼 때: 'KG 123456 명령' (OTP 6자리), 또는 'KG 482913 명령' (비상 코드 6자리, 빌린 폰에서도). 자세한 것은 저장소의 docs/COMMANDS.md.").apply { setPadding(ui.dp(4), ui.dp(16), 0, 0) })
    }

    // ================= 보내기 =================

    private fun send(command: String) {
        if (!store.isConfigured) { Dialogs.info(this, "먼저 연결해 주세요", "첫 화면의 '연결 시작'으로 자녀 폰과 연결해 주세요."); return }
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            askSmsPermission(); Dialogs.info(this, "문자 권한이 필요합니다", "문자 권한을 허용한 뒤 다시 눌러 주세요."); return
        }
        val result = Link.send(this, command)
        Dialogs.toast(this, if (result.startsWith("보냄")) "자녀 폰으로 보냈습니다. 답장을 기다립니다." else result)
        nav.refresh()
    }

    private fun askSmsPermission() {
        val need = listOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_SMS)
    }

    private fun agoText(ms: Long): String {
        val m = (System.currentTimeMillis() - ms) / 60_000
        return when {
            m < 1 -> "방금"
            m < 60 -> "${m}분 전"
            m < 24 * 60 -> "${m / 60}시간 전"
            else -> "${m / (24 * 60)}일 전"
        }
    }

    private fun hm(ms: Long) = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(ms))

    companion object {
        private const val REQ_AUTH = 1
        private const val REQ_SMS = 2
        private const val REQ_NOTIFY = 4
        private const val TEST_TITLE = "연결 시험"
        private const val SUSPEND_TITLE = "보호 잠시 끄기"
        /** Google OTP (영어 이름 Google Authenticator) */
        private const val GOOGLE_OTP = "com.google.android.apps.authenticator2"
    }
}
