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
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kidguard.core.Base32
import kidguard.core.RuleParseException
import kidguard.core.TimeRuleParser
import kidguard.core.Totp

/**
 * 설정 화면.
 *  - 처음: 부모 번호 입력 → OTP 키 생성(QR) → 부모 폰 OTP 앱에 등록 → 코드 하나로 확인
 *  - 이후: 누구나 상태만 볼 수 있고, 설정 변경은 OTP 코드를 넣어야 열린다 (10분 뒤 자동으로 닫힘).
 */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var policy: PolicyManager
    private lateinit var status: TextView
    private lateinit var badge: TextView
    private lateinit var log: TextView
    private lateinit var setup: LinearLayout
    private lateinit var unlock: LinearLayout
    private lateinit var parent: LinearLayout
    private lateinit var rulesInput: EditText
    private lateinit var reportInput: EditText
    private lateinit var lockdownBox: CheckBox
    private lateinit var qrImage: ImageView
    private lateinit var keyText: TextView
    private lateinit var codesView: TextView
    /** 화면에 보이는 동안만 메모리에 두는 마스터키 원문 (메일 다시 보내기용). */
    private var shownCodes: List<String> = emptyList()
    private lateinit var mailTo: EditText
    private lateinit var mailUser: EditText
    private lateinit var mailPass: EditText
    private lateinit var exemptInput: EditText
    private var parentUnlocked = false
    private val handler = Handler(Looper.getMainLooper())
    private val autoLock = Runnable { parentUnlocked = false; hideMasterCodes(); toast("부모 설정을 자동으로 닫았습니다"); refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        policy = PolicyManager(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 60, 40, 40) }
        badge = TextView(this).apply {
            textSize = 18f; setTypeface(null, android.graphics.Typeface.BOLD); setPadding(30, 24, 30, 24)
            setTextColor(Color.WHITE)
        }
        root.addView(badge)
        status = TextView(this).apply { textSize = 15f; setPadding(0, 20, 0, 0) }
        root.addView(status)

        setup = buildSetup(); root.addView(setup)
        unlock = buildUnlock(); root.addView(unlock)
        parent = buildParent(); root.addView(parent)

        log = TextView(this).apply { textSize = 13f; setPadding(0, 30, 0, 0) }
        root.addView(log)
        setContentView(ScrollView(this).apply { addView(root) })
        refresh()
    }

    /** 처음 한 번: 부모 번호 → OTP 키(QR) → OTP 앱 코드로 확인. 부모님이 직접 아들 폰에서 한다. */
    private fun buildSetup() = column().apply {
        addView(title("처음 설정"))
        val phones = input("부모 전화번호 (쉼표로 여러 개)").apply {
            inputType = InputType.TYPE_CLASS_PHONE
            setText(store.parentNumbers.joinToString(", "))
        }
        addView(phones)
        addView(button("1. OTP 키 만들기") {
            val numbers = phones.text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (numbers.isEmpty()) { show(listOf("부모 전화번호를 넣어 주세요")); return@button }
            store.parentNumbers = numbers
            newOtpKey()
        })
        qrImage = ImageView(this@MainActivity).apply { adjustViewBounds = true }
        keyText = TextView(this@MainActivity).apply { textSize = 14f; setTextIsSelectable(false) }
        addView(qrImage); addView(keyText)
        val confirm = input("2. 부모 폰 OTP 앱에 나온 6자리", number = true)
        addView(confirm)
        addView(button("3. 확인") {
            if (store.pendingSecret == null) { show(listOf("먼저 OTP 키를 만드세요")); return@button }
            when (store.confirmPending(confirm.text.toString())) {
                Store.CodeResult.OK -> {
                    qrImage.setImageDrawable(null); keyText.text = "" // 키는 다시 보여 주지 않는다
                    openParent()
                    if (store.master == null) newMasterCodes()
                    show(listOf("등록 완료. 마스터키를 적어 둔 뒤 아래에서 '정책 적용'을 누르세요."))
                }
                Store.CodeResult.WRONG -> show(listOf("코드가 맞지 않습니다. OTP 앱의 새 코드로 다시 해 보세요"))
                Store.CodeResult.LOCKED_OUT -> show(listOf("여러 번 틀려 30분 뒤에 다시 시도하세요"))
            }
            confirm.text.clear()
            refresh()
        })
    }

    /** 새 OTP 키를 만들고 QR과 입력용 키를 보여 준다. 확인 코드를 넣기 전까지는 이전 키가 그대로 유효하다. */
    private fun newOtpKey() {
        val secret = Totp.newSecret()
        store.pendingSecret = secret
        val uri = Totp.uri(secret, "아들 폰")
        qrImage.setImageBitmap(qr(uri, 600))
        keyText.text = "OTP 앱에서 QR을 찍거나, '설정 키 입력'에 아래 키를 넣으세요 (시간 기준):\n" +
            Base32.encode(secret).chunked(4).joinToString(" ")
        show(listOf("부모 폰의 KidGuard 부모 앱 또는 OTP 앱(Google Authenticator 등)으로 QR을 찍은 뒤 코드를 넣어 확인하세요."))
        refresh()
    }

    private fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun openParent() {
        parentUnlocked = true
        handler.removeCallbacks(autoLock)
        handler.postDelayed(autoLock, 10 * 60_000L)
    }

    private fun buildUnlock() = column().apply {
        val code = input("부모 폰 OTP 앱의 6자리 코드", number = true)
        addView(code)
        addView(button("부모 설정 열기") {
            when (store.checkLocalCode(code.text.toString())) {
                Store.CodeResult.OK -> { openParent(); toast("부모 설정을 열었습니다 (10분 뒤 자동으로 닫힘)") }
                Store.CodeResult.WRONG -> show(listOf("코드가 맞지 않습니다 (5번 틀리면 30분 잠김)"))
                Store.CodeResult.LOCKED_OUT -> show(listOf("여러 번 틀려 잠시 후 다시 시도하세요"))
            }
            code.text.clear()
            refresh()
        })
        addView(title("부모 폰을 쓸 수 없을 때"))
        addView(Emergency.panel(this@MainActivity) { msg -> show(listOf(msg)); refresh() })
    }

    /** 새 마스터키 8개를 만들어 한 번만 보여 주고, 이메일 설정이 있으면 부모 이메일로도 보낸다. 이전 마스터키는 모두 무효. */
    private fun newMasterCodes() {
        val (codes, book) = kidguard.core.MasterCodes.generate()
        store.master = book
        shownCodes = codes
        codesView.text = "마스터키 (1회용, 지금 한 번만 보입니다. 아이가 볼 수 없는 곳에 보관하세요):\n" +
            codes.mapIndexed { i, c -> "${i + 1}. $c" }.joinToString("\n") +
            "\n\n쓰는 법: 부모 폰이 없을 때 빌린 폰으로 'KG 마스터키' 문자를 보내거나, 아이에게 하나를 불러 주어 폰 화면에 넣게 합니다."
        codesView.visibility = View.VISIBLE
        if (MailSender.isConfigured(this)) emailShownCodes()
        else show(listOf("이메일 설정이 없어 메일은 보내지 않았습니다. 노란 칸을 종이에 적어 두세요."))
    }

    /** 화면에 보이는 마스터키를 부모 이메일로 보낸다 (네트워크는 백그라운드에서). */
    private fun emailShownCodes() {
        val codes = shownCodes
        if (codes.isEmpty()) { show(listOf("보낼 마스터키가 화면에 없습니다. 새로 만드세요.")); return }
        toast("이메일 보내는 중...")
        Thread {
            val r = MailSender.sendCodes(this, codes)
            runOnUiThread {
                show(listOf(r.fold(
                    { "✓ 마스터키를 ${MailSender.mask(store.mailTo)} 로 보냈습니다. 메일이 왔는지 확인한 뒤 가리기를 누르세요." },
                    { "✗ 메일 실패: ${it.message ?: it.javaClass.simpleName}\n노란 칸을 종이에 적어 두거나, 연결을 확인하고 '메일 다시 보내기'를 누르세요." },
                )))
            }
        }.start()
    }

    private fun hideMasterCodes() {
        shownCodes = emptyList()
        if (::codesView.isInitialized) { codesView.text = ""; codesView.visibility = View.GONE }
    }

    /** OTP 코드를 넣은 뒤에만 보이는 부모 설정. */
    private fun buildParent() = column().apply {
        codesView = TextView(this@MainActivity).apply {
            textSize = 16f; visibility = View.GONE; setPadding(20, 20, 20, 20)
            setBackgroundColor(Color.rgb(255, 248, 220)); setTextColor(Color.BLACK)
        }
        addView(codesView)
        addView(button("마스터키 메일 다시 보내기") { emailShownCodes() })
        addView(button("마스터키 확인했습니다 (가리기)") { hideMasterCodes() })

        addView(title("금융 앱 · 삼성페이 (VPN 필터 제외)"))
        addView(TextView(this@MainActivity).apply {
            textSize = 12f
            text = "여기 적은 앱은 사이트 필터 없이 인터넷을 씁니다 (한 줄에 패키지 이름 하나). 시간제한(잠금·앱 정지)은 그대로 적용됩니다."
        })
        exemptInput = EditText(this@MainActivity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = Gravity.TOP; minLines = 3; textSize = 13f
            hint = "예) com.kbstar.kbbank"
        }
        addView(exemptInput)
        addView(button("필터 제외 앱 저장") { saveExempt() })
        addView(button("설치된 앱 목록 보기 (패키지 이름 찾기)") { show(listOf(Apps.listText(this@MainActivity))) })
        addView(button("최근 차단된 사이트 보기") {
            show(listOf(FilterVpnService.recentBlocked().joinToString("\n") { (n, c) -> "$n ($c)" }.ifEmpty { "최근 차단 없음" }))
        })
        addView(button("삼성페이 준비: 관련 앱 필터 제외") {
            show(listOf(Apps.exemptSamsungPay(this@MainActivity))); exemptInput.setText(store.exemptApps.joinToString("\n")); refresh()
        })
        addView(button("계정 추가 10분 허용 (삼성 계정 등록용)") { show(listOf(policy.openAccounts(10))); refresh() })
        addView(button("계정 추가 다시 막기") { show(listOf(policy.openAccounts(0))); refresh() })

        addView(title("마스터키 받을 이메일"))
        mailTo = input("부모 이메일 (받는 주소)").apply { inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_CLASS_TEXT }
        mailUser = input("보내는 Gmail 주소 (이 용도 전용 계정 권장)").apply { inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_CLASS_TEXT }
        mailPass = input("보내는 계정의 앱 비밀번호 (16자리)", password = true)
        addView(mailTo); addView(mailUser); addView(mailPass)
        addView(button("이메일 설정 저장 후 시험 메일 보내기") { saveMailAndTest() })
        addView(title("시간제한 규칙"))
        addView(TextView(this@MainActivity).apply {
            textSize = 12f
            text = "예) DEVICE 월-금 22:00-07:00 / INTERNET 매일 00:00-06:00 /\n" +
                "APPS com.google.android.youtube 월-금 08:00-16:00 / LIMIT com.google.android.youtube 60"
        })
        rulesInput = EditText(this@MainActivity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = Gravity.TOP; minLines = 6; textSize = 13f
        }
        addView(rulesInput)
        reportInput = input("매일 보고 문자 시각 (예: 21:00, 끄려면 비움)")
        addView(reportInput)
        lockdownBox = CheckBox(this@MainActivity).apply { text = "Always-on 락다운 (검증 2-3)" }
        addView(lockdownBox)
        addView(button("규칙 저장") { saveRules() })
        addView(button("정책 적용 (보호 기능 켜기·다시 켜기)") { show(policy.applyBaseline(), "정책 적용"); refresh() })

        addView(title("보호 기능 일시 해제"))
        addView(TextView(this@MainActivity).apply {
            textSize = 12f
            text = "VPN 필터, 시간제한, 설정 제한을 잠시 끕니다. 관리 권한과 앱 보호는 그대로라 언제든 '다시 켜기'로 되돌릴 수 있습니다."
        })
        val suspendMinutes = input("해제할 시간(분, 최대 1440)", number = true).apply { setText("60") }
        addView(suspendMinutes)
        addView(button("정한 시간 동안 일시 해제") {
            val m = suspendMinutes.text.toString().toIntOrNull()?.takeIf { it in 1..1440 }
            if (m == null) { show(listOf("✗ 시간은 1~1440분으로 넣어 주세요"), "일시 해제"); return@button }
            show(policy.suspend(m), "일시 해제"); refresh()
        })
        addView(button("다시 켤 때까지 일시 해제") {
            confirm("다시 켤 때까지 보호 기능을 끕니다.\n'다시 켜기'를 누르거나 문자 KG RESUME 을 보내야 다시 켜집니다. 계속할까요?") {
                show(policy.suspend(null), "일시 해제"); refresh()
            }
        })
        addView(button("다시 켜기") { show(policy.resume(), "다시 켜기"); refresh() })
        addView(button("사용 정보 접근 권한 열기 (LIMIT 규칙용)") {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })
        addView(button("VPN 동의/시작 (Device Owner가 아닐 때)") {
            val consent = VpnService.prepare(this@MainActivity)
            if (consent != null) startActivityForResult(consent, REQ_VPN) else InternetGate.apply(this@MainActivity)
            refresh()
        })
        addView(button("지금 상태 문자 보내기") {
            val text = StatusReport.text(this@MainActivity)
            store.parentNumbers.forEach { StatusReport.send(this@MainActivity, it, text) }
            show(listOf("✓ 상태 문자를 보냈습니다", text))
        })
        if (BuildConfig.DEBUG) {
            addView(button("[검증용] 완전 해제 (관리 권한까지 삭제)") {
                confirm("관리 권한(Device Owner)까지 지웁니다. 이 앱에서는 다시 켤 수 없고, USB 디버깅으로 adb 등록을 다시 하거나 초기화해야 합니다.\n\n잠시 끄려면 '일시 해제'를 쓰세요. 그래도 완전히 해제할까요?") {
                    show(policy.release(), "완전 해제"); refresh()
                }
            })
        }
        addView(button("OTP 키 다시 만들기 (부모 폰 분실·노출 시)") { newOtpKey() })
        addView(button("마스터키 새로 만들기 (이전 마스터키는 모두 무효)") {
            newMasterCodes()
            show(listOf("✓ 새 마스터키를 만들었습니다. 노란 칸을 적어 두세요 (이전 마스터키는 무효)."))
        })
        addView(button("부모 설정 닫기") {
            parentUnlocked = false; handler.removeCallbacks(autoLock); hideMasterCodes(); show(emptyList()); refresh()
        })
    }

    private fun saveExempt() {
        val names = exemptInput.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val bad = names.filterNot { kidguard.core.Packages.isValid(it) }
        if (bad.isNotEmpty()) { show(listOf("✗ 패키지 이름 형식이 아닙니다: ${bad.joinToString()}")); return }
        val missing = names.filterNot { policy.isInstalled(it) }
        Apps.setExempt(this, names.toSet())
        show(listOfNotNull(
            "✓ 필터 제외 ${names.size}개 저장",
            if (missing.isNotEmpty()) "주의: 설치 안 된 앱 (설치하면 적용됨): ${missing.joinToString()}" else null,
        ))
        refresh()
    }

    private fun saveMailAndTest() {
        val to = mailTo.text.toString().trim()
        val user = mailUser.text.toString().trim()
        val pass = mailPass.text.toString().replace(" ", "")
        if (!kidguard.core.MasterMail.isEmail(to) || !kidguard.core.MasterMail.isEmail(user)) {
            show(listOf("✗ 이메일 주소 형식을 확인하세요")); return
        }
        if (pass.isEmpty() && store.smtpPassword.isEmpty()) { show(listOf("✗ 앱 비밀번호를 넣어 주세요")); return }
        store.mailTo = to
        store.smtpUser = user
        if (pass.isNotEmpty()) store.smtpPassword = pass
        mailPass.text.clear() // 비밀번호는 다시 보여 주지 않는다
        toast("시험 메일 보내는 중...")
        Thread {
            val r = MailSender.send(this, kidguard.core.SmtpClient.Mail(user, to, "KidGuard 시험 메일",
                "아들 폰의 KidGuard가 이 주소로 마스터키를 보낼 수 있습니다."))
            runOnUiThread {
                show(listOf(r.fold({ "✓ 시험 메일을 보냈습니다. 받은편지함(또는 스팸함)을 확인하세요." },
                    { "✗ 실패: ${it.message ?: it.javaClass.simpleName}" })))
            }
        }.start()
    }

    private fun saveRules() {
        val text = rulesInput.text.toString()
        val rules = try { TimeRuleParser.parse(text) } catch (e: RuleParseException) {
            show(listOf("✗ ${e.message}")); return
        }
        val report = reportInput.text.toString().trim()
        val reportMinute = if (report.isEmpty()) -1 else
            Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(report)?.destructured
                ?.let { (h, m) -> h.toInt() * 60 + m.toInt() }?.takeIf { it in 0 until 1440 }
                ?: run { show(listOf("✗ 보고 시각 형식: HH:MM")); return }

        store.rulesText = text
        store.reportMinute = reportMinute
        val lockdownChanged = store.lockdown != lockdownBox.isChecked
        store.lockdown = lockdownBox.isChecked
        if (lockdownChanged) InternetGate.apply(this)
        StatusReport.scheduleDaily(this)
        val d = TimeLimits.enforce(this)
        show(listOf("✓ 규칙 ${rules.size}개 저장", "지금: ${TimeLimits.describe(d)}"))
        refresh()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) InternetGate.apply(this)
        refresh()
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onPause() {
        super.onPause()
        parentUnlocked = false // 화면을 떠나면 다시 코드 필요
        hideMasterCodes()
        handler.removeCallbacks(autoLock)
    }

    private fun refresh() {
        val configured = store.isConfigured
        // 설정 영역: 처음 설정 전, 또는 부모 설정이 열린 상태에서 새 키를 등록하는 중일 때만 보인다.
        val rekeying = parentUnlocked && store.pendingSecret != null
        setup.visibility = if (!configured || rekeying) View.VISIBLE else View.GONE
        if (!configured && !rekeying && store.pendingSecret != null && qrImage.drawable == null) {
            // 처음 설정 도중 화면을 다시 연 경우: 새 키를 다시 만들어야 QR이 보인다
            keyText.text = "OTP 키를 다시 만들어 주세요"
        }
        unlock.visibility = if (configured && !parentUnlocked) View.VISIBLE else View.GONE
        val showParent = configured && parentUnlocked
        if (showParent && parent.visibility != View.VISIBLE) {
            rulesInput.setText(store.rulesText)
            reportInput.setText(store.reportMinute.takeIf { it >= 0 }?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "")
            lockdownBox.isChecked = store.lockdown
            exemptInput.setText(store.exemptApps.joinToString("\n"))
            mailTo.setText(store.mailTo)
            mailUser.setText(store.smtpUser)
            mailPass.hint = if (store.smtpPassword.isEmpty()) "보내는 계정의 앱 비밀번호 (16자리)" else "앱 비밀번호 (저장됨, 바꿀 때만 입력)"
        }
        parent.visibility = if (showParent) View.VISIBLE else View.GONE

        val now = System.currentTimeMillis()
        val (badgeText, badgeColor) = when {
            !policy.isDeviceOwner -> "관리 권한 없음 · 보호 꺼짐" to Color.rgb(120, 120, 120)
            store.isSuspended(now) -> ("일시 해제 중 · " + if (store.suspendUntil == Store.SUSPEND_FOREVER) "다시 켤 때까지"
                else java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).format(java.util.Date(store.suspendUntil)) + "까지") to Color.rgb(214, 120, 0)
            store.isOpen(now) -> "보호 켜짐 · 인터넷 전체 허용 중" to Color.rgb(30, 110, 200)
            else -> "보호 켜짐" to Color.rgb(30, 140, 70)
        }
        badge.text = badgeText
        badge.setBackgroundColor(badgeColor)

        val left = ((store.openUntil - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)
        status.text = buildString {
            appendLine("Device Owner: ${if (policy.isDeviceOwner) "예" else "아니오"}")
            appendLine("VPN 터널: ${if (FilterVpnService.running != null) "동작 중" else "꺼짐"}  락다운: ${store.lockdown}")
            appendLine("인터넷 전체 허용: ${if (store.isOpen()) "${left}분 남음" else "아니오"}")
            appendLine("시간제한: ${store.lastDecisionText.ifEmpty { "-" }}")
            appendLine("사용 정보 접근: ${if (UsageReader.hasAccess(this@MainActivity)) "있음" else "없음"}")
            val session = store.session
            appendLine("문자 관리 모드: ${if (session.untilMs > System.currentTimeMillis()) "열림" else "닫힘"}")
            appendLine("필터 제외 앱: ${store.exemptApps.size}개  계정 추가: ${if (store.accountsUntil > System.currentTimeMillis()) "허용 중" else "막힘"}")
            appendLine("남은 마스터키: ${store.masterRemaining}개  이메일: ${if (MailSender.isConfigured(this@MainActivity)) MailSender.mask(store.mailTo) else "설정 안 됨"}")
            append("허용 도메인: ${store.allowlist().all.joinToString()}")
        }
    }

    /**
     * 결과를 팝업으로 보여 준다. ✗ 가 하나라도 있으면 "일부 실패", ✓ 가 있으면 "적용했습니다".
     * 같은 내용은 화면 아래 기록에도 남긴다.
     */
    private fun show(lines: List<String>, action: String? = null) {
        log.text = lines.joinToString("\n")
        if (lines.isEmpty() || isFinishing) return
        val failed = lines.count { it.startsWith("✗") }
        val ok = lines.count { it.startsWith("✓") }
        val heading = when {
            failed > 0 && ok > 0 -> "⚠️ 일부만 적용됨 (실패 ${failed}개)"
            failed > 0 -> "✗ 적용되지 않았습니다"
            ok > 0 -> "✓ 적용했습니다"
            else -> "알림"
        }
        // 실패한 줄을 맨 위로
        val body = (lines.filter { it.startsWith("✗") } + lines.filterNot { it.startsWith("✗") }).joinToString("\n")
        android.app.AlertDialog.Builder(this)
            .setTitle(if (action != null) "$action: $heading" else heading)
            .setMessage(body)
            .setPositiveButton("확인", null)
            .show()
    }

    private fun toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun confirm(message: String, onYes: () -> Unit) {
        android.app.AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("계속") { _, _ -> onYes() }
            .setNegativeButton("취소", null).show()
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 20, 0, 0) }
    private fun title(t: String) = TextView(this).apply { text = t; textSize = 17f; setPadding(0, 20, 0, 10) }
    private fun input(hint: String, password: Boolean = false, number: Boolean = false) = EditText(this).apply {
        this.hint = hint
        inputType = when {
            number && password -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else -> InputType.TYPE_CLASS_TEXT
        }
    }
    private fun button(label: String, onClick: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { onClick() } }

    companion object { private const val REQ_VPN = 1 }
}
