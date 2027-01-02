package com.kidguard.app

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout

/**
 * 비상 마스터키로 하는 긴급 해제 (자녀 폰 화면에서).
 *
 * 보호자가 전화로 1회용 비상 코드 하나를 불러 주면, 자녀가 입력해 정해진 시간 동안만 제한을 푼다.
 * 규칙·키 변경은 할 수 없어서 코드가 새어도 피해가 그 시간으로 한정된다. 쓸 때마다 보호자에게 알림 문자가 간다.
 */
object Emergency {
    const val MAX_MINUTES = 240

    fun release(context: Context, minutes: Int, openInternet: Boolean): String {
        val store = Store.get(context)
        store.bonusUntil = System.currentTimeMillis() + minutes * 60_000L
        store.pauseUntil = 0
        if (openInternet) InternetGate.open(context, minutes)
        val d = TimeLimits.enforce(context)
        val what = if (openInternet) "시간제한 + 인터넷 전체" else "시간제한"
        notifyParents(context, "자녀 폰 화면에서 비상 코드로 해제: $what ${kidguard.core.RuleText.duration(minutes)}")
        return "${kidguard.core.RuleText.duration(minutes)} 동안 풀었습니다 ($what). 보호자에게 알림을 보냈습니다."
    }

    fun notifyParents(context: Context, what: String, except: String? = null) {
        val store = Store.get(context)
        val text = "[KidGuard] 알림: $what. 남은 비상 마스터키 ${store.masterRemaining}개. " +
            "새로 만들려면 자녀 폰의 보호자 설정 → 비상 마스터키."
        store.parentNumbers.filter { except == null || !kidguard.core.PhoneNumbers.same(it, except) }
            .forEach { StatusReport.send(context, it, text) }
    }

    /** 비상 코드 입력칸: 6자리 숫자 자판. 업데이트 전에 만든 10자리 코드가 남아 있으면 영문 자판. */
    fun masterField(ui: com.kidguard.ui.Ui) = if (Store.get(ui.context).masterLegacy)
        ui.field("비상 코드", "ABCDE-FGHJK", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            "업데이트 전에 만든 10자리 코드입니다. 새 코드를 만들면 6자리 숫자가 됩니다.")
    else ui.field("비상 코드 (숫자 6자리)", "000000", "", InputType.TYPE_CLASS_NUMBER)

    /**
     * 비상 코드 화면 (자녀 폰 첫 화면과 잠금 화면이 함께 쓴다).
     * 비상 코드 입력 → 얼마 동안 → (선택) 인터넷도 → 풀기.
     * @param onDone 결과 줄 (✓ 성공 / ✗ 실패)
     */
    fun build(ui: com.kidguard.ui.Ui, target: LinearLayout, dark: Boolean = false, onDone: (List<String>) -> Unit) {
        val context = ui.context
        target.addView(ui.notice("보호자 휴대폰을 쓸 수 없을 때, 보호자에게 전화해 6자리 비상 코드를 받아 넣으세요. " +
            "코드는 한 번만 쓸 수 있고, 쓰면 보호자에게 알림 문자가 갑니다.", com.kidguard.ui.Tone.WARNING, "🆘"))
        val code = masterField(ui)
        target.addView(code.view)
        var minutes = 60
        var internet = false
        val box = ui.column()
        target.addView(box)
        fun draw() {
            box.removeAllViews()
            box.addView(ui.sectionLabel("얼마 동안 풀까요?").apply { if (dark) setTextColor(0xFFB8C2D9.toInt()) })
            box.addView(ui.chips(listOf(30, 60, 120, MAX_MINUTES).map { m ->
                ui.chip(kidguard.core.RuleText.duration(m), m == minutes) { minutes = m; draw() }
            }))
            box.addView(ui.chips(listOf(ui.chip(if (internet) "✓ 인터넷도 전체 열기" else "인터넷도 전체 열기", internet) { internet = !internet; draw() })))
        }
        draw()
        if (dark) code.view.let { v -> ((v as LinearLayout).getChildAt(0) as android.widget.TextView).setTextColor(android.graphics.Color.WHITE) }
        target.addView(ui.button("비상 코드로 풀기") {
            val result = when (Store.get(context).useMasterLocally(code.value)) {
                Store.CodeResult.OK -> listOf("✓ " + release(context, minutes, internet))
                Store.CodeResult.WRONG -> listOf("✗ 비상 코드가 맞지 않습니다 (이미 쓴 코드일 수 있습니다)")
                Store.CodeResult.LOCKED_OUT -> listOf("✗ 여러 번 틀려 1시간 동안 입력할 수 없습니다")
            }
            code.edit.text.clear()
            onDone(result)
        })
    }
}
