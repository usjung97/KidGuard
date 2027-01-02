package com.kidguard.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import com.kidguard.ui.ButtonStyle
import com.kidguard.ui.Dialogs
import com.kidguard.ui.Palette
import com.kidguard.ui.Tone
import com.kidguard.ui.Ui
import com.kidguard.ui.padForSystemBars

/**
 * 사용 시간이 아닐 때 띄우는 화면. Device Owner가 이 앱과 전화 앱을 키오스크(Lock Task)
 * 허용 목록에 올려 두므로, 이 화면이 떠 있는 동안에는 홈·최근 앱·알림창으로 나갈 수 없고
 * 전화 앱만 열 수 있다.
 */
class LockScreenActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var content: LinearLayout
    private var showEmergency = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    /**
     * 화면이 떠 있는 동안 스스로 다시 확인한다: 알람이 늦거나 오지 않아도
     * (배터리 절약, 잠금 해제 시각의 분 단위 올림) 시간이 지나면 바로 풀리게.
     */
    private val recheck = object : Runnable {
        override fun run() {
            val app = applicationContext
            Thread { runCatching { TimeLimits.enforce(app) } }.start()
            handler.postDelayed(this, nextCheckDelayMs())
        }
    }

    private fun nextCheckDelayMs(): Long {
        val left = Store.get(this).pauseUntil - System.currentTimeMillis()
        // 지금 잠그기가 곧 끝나면 그 시각 직후에, 아니면 15초마다
        return if (left in 1..15_000) left + 500 else 15_000
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        content = ui.column().apply { setPadding(ui.dp(24), ui.dp(48), ui.dp(24), ui.dp(32)) }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Palette.NIGHT)
            addView(content)
            padForSystemBars()
        }
        setContentView(scroll)
        // 가벼운 모드: 기기 관리자로 화면을 끈 뒤에도 잠금 화면 위에 보이게 (Lock Task가 없으므로)
        if (Protection.isLight(this)) setShowWhenLocked(true)
    }

    override fun onResume() {
        super.onResume()
        running = this
        visible = true
        refresh()
        handler.removeCallbacks(recheck)
        handler.post(recheck) // 화면이 다시 켜졌을 때 이미 끝난 잠금이면 바로 푼다
    }

    override fun onPause() {
        visible = false
        handler.removeCallbacks(recheck)
        super.onPause()
    }

    private fun refresh() {
        val store = Store.get(this)
        if (!store.deviceLocked) { release(); return }
        draw(store)
        // Device Owner가 허용 목록에 올려 두었으면 바로 키오스크 모드, 아니면 화면 고정 확인창이 뜬다.
        // 가벼운 모드는 키오스크를 쓸 수 없다 (확인창만 뜸): 덮개 화면과 접근성 서비스로 대신한다.
        if (!Protection.isLight(this)) runCatching { startLockTask() }.onFailure { Log.w("KidGuard", "startLockTask failed: $it") }
    }

    private fun draw(store: Store) {
        content.removeAllViews()
        content.gravity = Gravity.CENTER_HORIZONTAL
        content.addView(ui.icon("🌙", Tone.INFO, 88, bg = 0xFF26304F.toInt()), LinearLayout.LayoutParams(ui.dp(88), ui.dp(88)).apply { topMargin = ui.dp(24) })
        content.addView(ui.text("지금은 사용할 수 없는 시간입니다", 24f, 0xFFFFFFFF.toInt(), bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(24), 0, ui.dp(8))
        })
        content.addView(ui.text(reason(store), 16f, 0xFFB8C2D9.toInt()).apply { gravity = Gravity.CENTER })
        content.addView(ui.spacer(28))
        // 보호자에게 바로 전화 (번호가 채워진 전화 앱). 전화 앱은 키오스크 허용 목록에 있다.
        store.parentNumbers.forEachIndexed { i, n ->
            content.addView(ui.button("📞  보호자${if (store.parentNumbers.size > 1) " ${i + 1}" else ""}에게 전화 (${kidguard.core.PhoneNumbers.format(n)})") {
                startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + kidguard.core.PhoneNumbers.normalize(n))))
            }.apply { (layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = ui.dp(8) })
        }
        content.addView(ui.button(if (store.parentNumbers.isEmpty()) "📞  전화 걸기" else "📞  다른 번호로 전화 걸기",
            if (store.parentNumbers.isEmpty()) com.kidguard.ui.ButtonStyle.PRIMARY else com.kidguard.ui.ButtonStyle.SECONDARY) { startActivity(Intent(Intent.ACTION_DIAL)) })
        content.addView(ui.caption("긴급 전화(112, 119)와 보호자에게 거는 전화는 언제든 됩니다.", 0xFF8C96AD.toInt()).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(8), 0, 0)
        })
        if (!showEmergency) {
            content.addView(ui.button("보호자에게 받은 비상 코드로 풀기", ButtonStyle.TEXT) { showEmergency = true; draw(store) }.apply {
                setTextColor(0xFF8FA8FF.toInt())
            })
        } else {
            val box = ui.column().apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(20) } }
            content.addView(box)
            Emergency.build(ui, box, dark = true) { lines ->
                Dialogs.result(this, "비상 해제", lines)
                if (lines.any { it.startsWith("✓") }) showEmergency = false
            }
        }
    }

    /** "평일 22:00 ~ 다음날 07:00 휴대폰 잠금 규칙" 같은 이유. */
    private fun reason(store: Store): String {
        val text = store.lastDecisionText
        return when {
            store.pauseUntil > System.currentTimeMillis() ->
                "보호자가 잠갔습니다 · ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).format(java.util.Date(store.pauseUntil))}에 풀립니다"
            text.contains("부모가 잠금") || text.contains("보호자가 잠금") -> text.substringAfter("(").removeSuffix(")").let { "보호자가 잠갔습니다 · $it" }
            text.isNotBlank() -> "사용 시간 규칙에 따라 잠겼습니다.\n정해진 시간이 지나면 자동으로 풀립니다."
            else -> "정해진 시간이 지나면 자동으로 풀립니다."
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { /* 뒤로 가기 무시 */ }

    fun release() {
        if (!Protection.isLight(this)) runCatching { stopLockTask() }
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(recheck)
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var running: LockScreenActivity? = null
        /** 앞에 보이는지 (가벼운 모드: 뒤로 밀려 있으면 다시 앞으로 띄운다). */
        @Volatile private var visible = false

        fun show(context: Context) {
            // 강한 모드는 키오스크로 늘 앞에 있다. 가벼운 모드는 다른 앱 뒤로 밀렸을 수 있어 그때는 다시 띄운다
            running?.takeIf { visible || !Protection.isLight(context) }?.let { it.runOnUiThread { it.refresh() }; return }
            // 백그라운드에서 화면 띄우기: Device Owner 앱은 허용된다 (검증 항목 4-2).
            runCatching {
                context.startActivity(
                    Intent(context, LockScreenActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                )
            }.onFailure { Log.w("KidGuard", "lock screen start failed: $it") }
        }

        fun dismiss() { running?.let { it.runOnUiThread { it.release() } } }
    }
}
