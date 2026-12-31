package com.kidguard.parent

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kidguard.core.Base32
import kidguard.core.Domains
import kidguard.core.KidStatus
import kidguard.core.Packages
import kidguard.core.TimeRuleParser
import kidguard.core.Totp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 부모 폰 화면: 아들 폰 상태 보기와 제어.
 * 버튼을 누르면 OTP 코드를 붙인 명령 문자를 아들 폰으로 보내고, 답장을 받아 상태를 갱신한다.
 */
class MainActivity : Activity() {
    private lateinit var store: ParentStore
    private lateinit var notice: TextView
    private lateinit var setup: LinearLayout
    private lateinit var statusBox: TextView
    private lateinit var lastReply: TextView
    private lateinit var logBox: TextView
    private lateinit var codeBox: TextView
    private lateinit var minutes: EditText
    private val handler = Handler(Looper.getMainLooper())
    private var authedAt = 0L
    /** 화면 잠금 확인 창이 떠 있는 중 (돌아올 때 onStart 가 먼저 불려 다시 띄우지 않도록). */
    private var authPending = false
    private var showSetup = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ParentStore.get(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 48) }

        root.addView(TextView(this).apply { text = "KidGuard 부모"; textSize = 22f; setTypeface(null, Typeface.BOLD) })
        notice = TextView(this).apply {
            textSize = 14f; setPadding(24, 16, 24, 16); setBackgroundColor(Color.rgb(255, 243, 205)); visibility = View.GONE
        }
        root.addView(notice)

        setup = buildSetup(); root.addView(setup)
        root.addView(buildStatus())
        root.addView(buildQuick())
        root.addView(section("규칙 (시간제한)", buildRules()))
        root.addView(section("허용 사이트", buildSites()))
        root.addView(section("금융 앱 · 삼성페이", buildApps()))
        root.addView(section("기타", buildOther()))
        root.addView(section("아들 폰 화면에 넣을 코드", buildCode()))
        root.addView(section("설정", column().apply {
            addView(button("아들 폰 번호 · OTP 키 바꾸기") { showSetup = true; refresh() })
            addView(button("주고받은 문자 기록 지우기") { store.clearLog(); refresh() })
        }))

        root.addView(title("주고받은 문자"))
        logBox = TextView(this).apply { textSize = 12f; setTextIsSelectable(true) }
        root.addView(logBox)

        setContentView(ScrollView(this).apply { addView(root) })
        askSmsPermission()
        handleOtpLink(intent)
    }

    // ---------------- 잠금: 이 폰이 열쇠이므로 열 때마다 화면 잠금 확인 ----------------

    override fun onStart() {
        super.onStart()
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isDeviceSecure) {
            notice("⚠️ 이 폰에 화면 잠금(PIN·지문)이 없습니다. 이 앱이 아들 폰의 열쇠이므로 꼭 설정하세요.")
        } else if (!authPending && System.currentTimeMillis() - authedAt > 60_000) {
            @Suppress("DEPRECATION")
            km.createConfirmDeviceCredentialIntent("KidGuard 부모", "아들 폰 제어를 열려면 화면 잠금을 확인하세요")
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
        Link.listener = { runOnUiThread { refresh() } }
        refresh()
        tick()
    }

    override fun onPause() {
        super.onPause()
        Link.listener = null
        handler.removeCallbacksAndMessages(null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOtpLink(intent)
    }

    // ---------------- 처음 설정 ----------------

    private fun buildSetup() = card().apply {
        addView(title("처음 설정"))
        addView(small("1) 아들 폰 번호를 넣으세요.\n2) 아들 폰 KidGuard의 '1. OTP 키 만들기' QR을 이 폰 카메라로 찍고 'KidGuard 부모'로 여세요. " +
            "(또는 QR 아래 키를 아래 칸에 직접 입력)\n3) 아래 '아들 폰 화면에 넣을 코드'의 6자리를 아들 폰 '2.' 칸에 넣어 확인하세요.\n" +
            "Google Authenticator로도 같은 QR을 찍어 두면 이 폰을 못 쓸 때 대신 쓸 수 있습니다."))
        val number = input("아들 폰 번호").apply { inputType = InputType.TYPE_CLASS_PHONE; setText(store.kidNumber) }
        val key = input("OTP 키 (QR 아래 영문·숫자, 띄어쓰기 상관없음)")
        addView(number); addView(key)
        addView(button("저장") {
            val n = number.text.toString().trim()
            val k = key.text.toString().trim()
            when {
                n.filter { it.isDigit() }.length < 10 -> notice("아들 폰 번호를 확인하세요")
                k.isEmpty() && store.secret == null -> notice("OTP 키를 넣거나 QR을 찍어 주세요")
                k.isNotEmpty() && (Base32.decode(k)?.size ?: 0) < 10 -> notice("OTP 키 형식이 맞지 않습니다")
                else -> {
                    store.kidNumber = n
                    if (k.isNotEmpty()) { store.secret = Base32.decode(k); store.link = kidguard.core.ParentLink.State() }
                    key.text.clear()
                    showSetup = false
                    notice("저장했습니다. 아래 '아들 폰 화면에 넣을 코드'로 아들 폰에서 확인하세요.")
                }
            }
            refresh()
        })
    }

    /** 카메라로 QR을 찍어 otpauth:// 주소로 열렸을 때. */
    private fun handleOtpLink(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.scheme != "otpauth") return
        val secret = uri.getQueryParameter("secret")?.let { Base32.decode(it) }?.takeIf { it.size >= 10 } ?: run {
            notice("QR에서 OTP 키를 읽지 못했습니다"); return
        }
        AlertDialog.Builder(this)
            .setTitle("OTP 키 저장")
            .setMessage("아들 폰의 OTP 키를 이 앱에 저장할까요?" +
                if (store.secret != null) "\n(지금 저장된 키를 바꿉니다)" else "")
            .setPositiveButton("저장") { _, _ ->
                store.secret = secret
                store.link = kidguard.core.ParentLink.State()
                notice("OTP 키를 저장했습니다." + if (store.kidNumber.isBlank()) " 아들 폰 번호도 넣어 주세요." else "")
                showSetup = store.kidNumber.isBlank()
                refresh()
            }
            .setNegativeButton("취소", null)
            .show()
        setIntent(Intent(this, MainActivity::class.java)) // 다시 열려도 반복하지 않게
    }

    // ---------------- 상태 ----------------

    private fun buildStatus() = card().apply {
        addView(title("아들 폰 상태"))
        statusBox = TextView(this@MainActivity).apply { textSize = 15f; setLineSpacing(6f, 1f) }
        addView(statusBox)
        addView(button("상태 새로고침") { send("STATUS") })
        lastReply = TextView(this@MainActivity).apply { textSize = 13f; setPadding(0, 16, 0, 0); setTextIsSelectable(true) }
        addView(lastReply)
    }

    private fun statusText(): String {
        val s = store.lastStatus ?: return "아직 받은 상태가 없습니다. '상태 새로고침'을 누르세요."
        val ago = (System.currentTimeMillis() - store.lastStatusAt) / 60_000
        val at = SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(Date(store.lastStatusAt))
        val drift = s.phoneClock?.let { clock ->
            val c = Calendar.getInstance().apply { timeInMillis = store.lastStatusAt }
            KidStatus.clockDriftMinutes(clock, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
        }
        return buildString {
            appendLine("받은 시각: $at (${if (ago < 1) "방금" else "${ago}분 전"})")
            s.suspended?.let { appendLine("⚠️ 보호 기능 일시 해제 중 ($it)") }
            appendLine("지금 제한: ${s.now ?: "-"}")
            if (s.openMinutes > 0) appendLine("인터넷 전체 허용: ${s.openMinutes}분 남음")
            s.usage?.let { appendLine("오늘 사용량: $it") }
            appendLine("VPN 필터: ${when (s.vpnOn) { true -> "켜짐"; false -> "⚠️ 꺼짐"; null -> "-" }}" +
                "   관리 권한: ${when (s.deviceOwner) { true -> "정상"; false -> "⚠️ 없음"; null -> "-" }}")
            appendLine("남은 마스터키: ${s.masterLeft ?: "-"}개")
            append("시계 차이: ${drift?.let { if (kotlin.math.abs(it) >= 3) "⚠️ ${it}분 (코드가 안 맞을 수 있음)" else "${it}분" } ?: "-"}")
            if (ago > 26 * 60) append("\n⚠️ 하루 넘게 상태를 받지 못했습니다 (초기화·전원 꺼짐·번호 차단 확인)")
        }
    }

    // ---------------- 빠른 제어 ----------------

    private fun buildQuick() = card().apply {
        addView(title("빠른 제어"))
        minutes = input("시간(분)").apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("30") }
        addView(row(TextView(this@MainActivity).apply { text = "시간(분):  "; textSize = 15f }, minutes))
        addView(row(
            button("인터넷 열기") { mins(240)?.let { send("OPEN $it") } },
            button("인터넷 닫기") { send("CLOSE") },
        ))
        addView(row(
            button("시간 더 주기") { mins(240)?.let { send("BONUS $it") } },
            button("추가 시간 취소") { send("BONUS 0") },
        ))
        addView(row(
            button("지금 잠그기") { mins(720)?.let { send("PAUSE $it") } },
            button("잠금 풀기") { send("PAUSE 0") },
        ))
        addView(row(
            button("알람 울리기") { send("RING") },
            button("관리 모드 닫기") { send("END") },
        ))
        addView(small("'시간 더 주기'는 시간 규칙으로 잠긴 것도 풀어 줍니다. '잠금 풀기'는 '지금 잠그기'만 취소합니다."))

        addView(title("보호 기능 일시 해제"))
        addView(small("VPN 필터, 시간제한, 설정 제한을 잠시 모두 끕니다. 관리 권한은 남아 있어 '다시 켜기'로 언제든 되돌립니다."))
        addView(row(
            button("시간만큼 일시 해제") {
                minutes.text.toString().toIntOrNull()?.takeIf { it in 1..1440 }?.let { send("SUSPEND $it") }
                    ?: notice("시간은 1~1440분으로 넣어 주세요")
            },
            button("다시 켜기") { send("RESUME") },
        ))
        addView(button("다시 켤 때까지 일시 해제") {
            confirm("다시 켤 때까지 아들 폰의 보호 기능을 모두 끕니다. '다시 켜기'를 눌러야 다시 켜집니다. 보낼까요?") { send("SUSPEND ALL") }
        })
    }

    private fun mins(max: Int): Int? = minutes.text.toString().toIntOrNull()?.takeIf { it in 1..max }
        ?: run { notice("시간은 1~${max}분으로 넣어 주세요"); null }

    // ---------------- 섹션들 ----------------

    private fun buildRules() = column().apply {
        addView(button("규칙 목록 보기") { send("RULES") })
        val rule = input("규칙 한 줄 (아래 예시를 누르면 채워짐)")
        addView(rule)
        listOf(
            "평일 밤 잠금" to "DEVICE 월-금 22:00-07:00",
            "주말 밤 잠금" to "DEVICE 토,일 23:30-08:00",
            "새벽 인터넷 차단" to "INTERNET 매일 00:00-06:00",
            "앱 시간대 정지" to "APPS com.google.android.youtube 월-금 08:00-16:00",
            "앱 하루 사용량" to "LIMIT com.google.android.youtube 60",
        ).chunked(2).forEach { pair ->
            addView(row(*pair.map { (label, text) -> smallButton(label) { rule.setText(text) } }.toTypedArray()))
        }
        addView(button("규칙 추가") {
            val line = rule.text.toString().trim()
            val ok = runCatching { TimeRuleParser.parse(line).size == 1 }
            ok.exceptionOrNull()?.let { notice("규칙 형식 오류: ${it.message}"); return@button }
            if (ok.getOrNull() != true) { notice("규칙을 한 줄 넣어 주세요"); return@button }
            send("RULE ADD $line")
        })
        val num = input("지울 규칙 번호 (목록 보기의 번호)").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        addView(num)
        addView(button("규칙 지우기") {
            num.text.toString().toIntOrNull()?.takeIf { it >= 1 }?.let { send("RULE DEL $it") } ?: notice("번호를 넣어 주세요")
        })
        addView(small("요일: 월~일, 매일, 월-금, 토,일 · 시간: 22:00-07:00 (자정을 넘으면 시작한 날 기준)"))
    }

    private fun buildSites() = column().apply {
        val domain = input("사이트 주소 (예: ebs.co.kr)").apply { inputType = InputType.TYPE_TEXT_VARIATION_URI }
        addView(domain)
        fun d(): String? = Domains.normalize(domain.text.toString().removePrefix("https://").removePrefix("http://").substringBefore('/'))
            ?: run { notice("사이트 주소 형식을 확인하세요"); null }
        addView(row(
            button("허용") { d()?.let { send("ALLOW $it") } },
            button("허용 취소") { d()?.let { send("DENY $it") } },
        ))
        addView(row(
            button("허용 목록") { send("SITES") },
            button("최근 차단된 사이트") { send("BLOCKED") },
        ))
        addView(small("허용한 사이트는 그 하위 주소(www., m. 등)도 함께 열립니다."))
    }

    private fun buildApps() = column().apply {
        addView(small("필터에서 뺀 앱은 사이트 필터 없이 인터넷을 씁니다. 시간제한은 그대로 적용됩니다."))
        addView(row(
            button("설치된 앱 목록") { send("APPLIST") },
            button("필터 제외 목록") { send("EXEMPTS") },
        ))
        val pkg = input("앱 패키지 이름 (설치된 앱 목록의 '=' 뒤)")
        addView(pkg)
        fun p(): String? = pkg.text.toString().trim().takeIf { Packages.isValid(it) } ?: run { notice("패키지 이름 형식이 아닙니다"); null }
        addView(row(
            button("필터에서 빼기") { p()?.let { send("EXEMPT ADD $it") } },
            button("다시 필터") { p()?.let { send("EXEMPT DEL $it") } },
        ))
        addView(button("계정 추가 10분 허용 (삼성 계정 등록)") { send("ACCOUNTS 10") })
        addView(small("삼성페이 처음 설정('삼성페이 준비' 버튼)은 아들 폰의 부모 설정 화면에서 합니다."))
    }

    private fun buildOther() = column().apply {
        val report = input("매일 보고 시각 (예: 21:00)").apply { inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME }
        addView(report)
        addView(row(
            button("보고 시각 저장") {
                val t = report.text.toString().trim()
                if (Regex("^\\d{1,2}:\\d{2}$").matches(t)) send("REPORT $t") else notice("HH:MM 형식으로 넣어 주세요")
            },
            button("보고 끄기") { send("REPORT OFF") },
        ))
        addView(button("새 마스터키를 이메일로 받기") {
            confirm("새 마스터키를 만들어 이메일로 받을까요?\n메일이 성공하면 이전 마스터키는 모두 무효가 됩니다.\n(아들 폰에 Wi-Fi나 데이터 연결이 필요)") {
                send("MASTER NEW")
            }
        })
        addView(button("남은 마스터키 모두 없애기") {
            confirm("남은 마스터키를 모두 없앨까요? 새로 만들려면 아들 폰 앞에서 하거나 '새 마스터키를 이메일로 받기'를 쓰세요.") { send("MASTER OFF") }
        })
        addView(button("화면 잠금 (아들 폰 화면 끄기)") { send("LOCK") })
        addView(button("명령 도움말") { send("HELP") })
        val raw = input("직접 명령 (KG 뒤 부분, 예: OPEN 10)")
        addView(raw)
        addView(button("직접 보내기") {
            val c = raw.text.toString().trim().removePrefix("KG ").removePrefix("kg ")
            if (c.isEmpty()) return@button
            if (c.uppercase().startsWith("RELEASE")) {
                confirm("RELEASE 는 아들 폰의 모든 제한과 관리 권한을 해제합니다 (검증용). 보낼까요?") { send(c) }
            } else send(c)
        })
    }

    private fun buildCode() = column().apply {
        addView(small("아들 폰 화면에서 부모 설정을 열거나 처음 설정을 확인할 때 넣는 6자리입니다. 30초마다 바뀌고, 한 번 쓰면 다시 쓸 수 없습니다."))
        codeBox = TextView(this@MainActivity).apply {
            textSize = 34f; setTypeface(Typeface.MONOSPACE, Typeface.BOLD); gravity = Gravity.CENTER; setPadding(0, 16, 0, 16)
        }
        addView(codeBox)
    }

    // ---------------- 보내기와 화면 갱신 ----------------

    private fun send(command: String) {
        if (!store.isConfigured) { notice("먼저 처음 설정을 마쳐 주세요"); showSetup = true; refresh(); return }
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            askSmsPermission(); notice("문자 권한을 허용한 뒤 다시 눌러 주세요"); return
        }
        notice(Link.send(this, command))
        refresh()
    }

    private fun refresh() {
        Link.notice?.let { notice(it); Link.notice = null }
        setup.visibility = if (!store.isConfigured || showSetup) View.VISIBLE else View.GONE
        statusBox.text = statusText()
        val session = store.link.sessionOpen(System.currentTimeMillis())
        val replies = store.log().filter { !it.outgoing }
        lastReply.text = buildString {
            append("관리 모드: ${if (session) "열림 (명령은 코드 없이 바로 전송)" else "닫힘 (다음 명령에 코드를 붙여 전송)"}")
            replies.lastOrNull()?.let { append("\n\n마지막 답장 (${hm(it.atMs)}):\n${clean(it.text)}") }
        }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.KOREA)
        logBox.text = store.log().takeLast(30).reversed().joinToString("\n\n") { e ->
            (if (e.outgoing) "→ " else "← ") + fmt.format(Date(e.atMs)) + "\n" + clean(e.text)
        }.ifEmpty { "아직 없음" }
    }

    /** 30초 OTP 코드와 남은 시간 표시. */
    private fun tick() {
        val secret = store.secret
        if (::codeBox.isInitialized) {
            codeBox.text = if (secret == null) "------" else {
                val now = System.currentTimeMillis()
                val left = Totp.STEP_SECONDS - (now / 1000) % Totp.STEP_SECONDS
                val code = Totp.code(secret, Totp.step(now))
                "${code.substring(0, 3)} ${code.substring(3)}  (${left}초)"
            }
        }
        handler.postDelayed({ tick() }, 1000)
    }

    private fun clean(t: String) = t.replace("[KidGuard] ", "").replace("[KidGuard]", "")
    private fun hm(ms: Long) = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(ms))

    private fun askSmsPermission() {
        val need = listOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_SMS)
    }

    private fun confirm(message: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("보내기") { _, _ -> onYes() }
            .setNegativeButton("취소", null).show()
    }

    private fun notice(text: String) { notice.text = text; notice.visibility = View.VISIBLE }

    // ---------------- 작은 화면 도우미 ----------------

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(32, 24, 32, 24)
        background = GradientDrawable().apply { cornerRadius = 24f; setColor(Color.rgb(243, 246, 250)) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 28 }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    /** 제목을 누르면 펼치고 접히는 섹션. */
    private fun section(name: String, content: View) = card().apply {
        content.visibility = View.GONE
        val header = TextView(this@MainActivity).apply {
            text = "▸ $name"; textSize = 17f; setTypeface(null, Typeface.BOLD); setPadding(0, 8, 0, 8)
        }
        header.setOnClickListener {
            val open = content.visibility != View.VISIBLE
            content.visibility = if (open) View.VISIBLE else View.GONE
            header.text = (if (open) "▾ " else "▸ ") + name
        }
        addView(header); addView(content)
    }

    private fun title(t: String) = TextView(this).apply { text = t; textSize = 17f; setTypeface(null, Typeface.BOLD); setPadding(0, 8, 0, 8) }
    private fun small(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(Color.DKGRAY); setPadding(0, 8, 0, 8) }
    private fun input(hint: String) = EditText(this).apply { this.hint = hint; textSize = 15f }
    private fun button(label: String, onClick: () -> Unit) = Button(this).apply { text = label; isAllCaps = false; setOnClickListener { onClick() } }
    private fun smallButton(label: String, onClick: () -> Unit) = button(label, onClick).apply { textSize = 12f }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { v -> addView(v, LinearLayout.LayoutParams(0, -2, 1f)) }
    }

    companion object {
        private const val REQ_AUTH = 1
        private const val REQ_SMS = 2
    }
}
