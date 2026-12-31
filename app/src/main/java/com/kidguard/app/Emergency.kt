package com.kidguard.app

import android.content.Context
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 마스터키로 하는 긴급 해제 (아들 폰 화면에서).
 *
 * 부모가 전화로 1회용 마스터키 하나를 불러 주면, 아이가 입력해 정해진 시간 동안만 제한을 푼다.
 * 규칙·키 변경은 할 수 없어서 코드가 새어도 피해가 그 시간으로 한정된다. 쓸 때마다 부모에게 알림 문자가 간다.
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
        notifyParents(context, "폰 화면에서 마스터키로 긴급 해제: $what ${minutes}분")
        return "${minutes}분 동안 해제했습니다 ($what). 지금: ${TimeLimits.describe(d)}"
    }

    fun notifyParents(context: Context, what: String, except: String? = null) {
        val store = Store.get(context)
        val text = "[KidGuard] 알림: $what. 남은 마스터키 ${store.masterRemaining}개. " +
            "새로 만들려면 아들 폰의 부모 설정에서 '마스터키 새로 만들기'."
        store.parentNumbers.filter { except == null || !kidguard.core.PhoneNumbers.same(it, except) }
            .forEach { StatusReport.send(context, it, text) }
    }

    /**
     * 마스터키 입력 → 해제 시간·인터넷 선택 → 해제. 잠금 화면과 설정 화면이 함께 쓴다.
     * @param onDone 결과 문구를 받아 화면에 표시
     */
    fun panel(context: Context, onDone: (String) -> Unit): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 30, 0, 0)
        val code = EditText(context).apply {
            hint = "마스터키 (부모님이 알려 준 10자리)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val minutes = EditText(context).apply {
            hint = "해제할 시간(분, 최대 $MAX_MINUTES)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("60")
        }
        val internet = CheckBox(context).apply { text = "인터넷도 전체 열기" }
        val note = TextView(context).apply { textSize = 12f; text = "마스터키는 한 번만 쓸 수 있고, 쓰면 부모님께 문자가 갑니다." }
        addView(code); addView(minutes); addView(internet); addView(note)
        addView(Button(context).apply {
            text = "마스터키로 긴급 해제"
            setOnClickListener {
                val m = minutes.text.toString().toIntOrNull()?.takeIf { it in 1..MAX_MINUTES }
                if (m == null) { onDone("시간은 1~${MAX_MINUTES}분으로 넣어 주세요"); return@setOnClickListener }
                val result = when (Store.get(context).useMasterLocally(code.text.toString())) {
                    Store.CodeResult.OK -> release(context, m, internet.isChecked)
                    Store.CodeResult.WRONG -> "마스터키가 맞지 않습니다 (이미 쓴 코드일 수 있음)"
                    Store.CodeResult.LOCKED_OUT -> "여러 번 틀려 1시간 동안 입력할 수 없습니다"
                }
                code.text.clear()
                onDone(result)
            }
        })
    }
}
