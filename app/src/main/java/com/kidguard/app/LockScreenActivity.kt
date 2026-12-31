package com.kidguard.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 사용 시간이 아닐 때 띄우는 화면. Device Owner가 이 앱과 전화 앱을 키오스크(Lock Task)
 * 허용 목록에 올려 두므로, 이 화면이 떠 있는 동안에는 홈·최근 앱·알림창으로 나갈 수 없고
 * 전화 앱만 열 수 있다.
 */
class LockScreenActivity : Activity() {
    private lateinit var detail: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(60, 60, 60, 60)
            setBackgroundColor(Color.rgb(20, 24, 40))
        }
        root.addView(TextView(this).apply {
            text = "지금은 사용 시간이 아닙니다"
            textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        })
        detail = TextView(this).apply {
            textSize = 15f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER; setPadding(0, 30, 0, 60)
        }
        root.addView(detail)
        root.addView(Button(this).apply {
            text = "전화 걸기"
            setOnClickListener { startActivity(Intent(Intent.ACTION_DIAL)) }
        })
        // 부모 폰을 쓸 수 없을 때: 부모님이 전화로 불러 준 1회용 마스터키로 긴급 해제
        val result = TextView(this).apply { setTextColor(Color.YELLOW); textSize = 14f }
        root.addView(Emergency.panel(this) { msg -> result.text = msg }.apply {
            for (i in 0 until childCount) (getChildAt(i) as? TextView)?.setTextColor(Color.WHITE)
        })
        root.addView(result)
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
    }

    override fun onResume() {
        super.onResume()
        running = this
        refresh()
    }

    private fun refresh() {
        val store = Store.get(this)
        if (!store.deviceLocked) { release(); return }
        detail.text = store.lastDecisionText
        // Device Owner가 허용 목록에 올려 두었으면 바로 키오스크 모드, 아니면 화면 고정 확인창이 뜬다.
        runCatching { startLockTask() }.onFailure { Log.w("KidGuard", "startLockTask failed: $it") }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { /* 뒤로 가기 무시 */ }

    fun release() {
        runCatching { stopLockTask() }
        finish()
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var running: LockScreenActivity? = null

        fun show(context: Context) {
            running?.let { it.runOnUiThread { it.refresh() }; return }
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
