package com.kidguard.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 한 Activity 안에서 화면을 쌓아 이동한다. 맨 위에 제목과 뒤로 가기, 아래에 스크롤되는 내용.
 *
 * 각 화면은 "내용을 만드는 함수"로 저장해 두었다가 [refresh] 때 다시 만든다.
 * 입력 중인 화면이 답장 때문에 지워지지 않도록, [Screen.autoRefresh] 가 false 인 화면은 다시 만들지 않는다.
 */
class Navigator(private val activity: Activity, val ui: Ui) {
    data class Screen(
        val title: String,
        val subtitle: String? = null,
        val autoRefresh: Boolean = true,
        val build: LinearLayout.() -> Unit,
    )

    private val stack = ArrayDeque<Screen>()
    private val titleView = ui.text("", 20f, bold = true)
    private val subtitleView = ui.caption("")
    private val backView = ui.text("‹", 30f, Palette.TEXT).apply {
        gravity = Gravity.CENTER
        setPadding(ui.dp(4), 0, ui.dp(14), ui.dp(4))
        setOnClickListener { back() }
    }
    private val scroll = ScrollView(activity).apply { isFillViewport = true; clipToPadding = false }

    /** 화면이 바뀔 때 알림 (예: 보호자 설정 자동 잠금 시간 연장). */
    var onNavigate: (() -> Unit)? = null

    val root: View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Palette.BACKGROUND)
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(8))
            addView(backView)
            addView(ui.column().apply { addView(titleView); addView(subtitleView) }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        padForSystemBars()
    }

    val current: Screen? get() = stack.lastOrNull()
    val depth: Int get() = stack.size

    fun setRoot(screen: Screen) { stack.clear(); stack.addLast(screen); render(scrollTop = true) }
    fun push(screen: Screen) { stack.addLast(screen); render(scrollTop = true) }
    fun replace(screen: Screen) { stack.removeLastOrNull(); stack.addLast(screen); render(scrollTop = true) }

    /** 뒤로 가기. 첫 화면이면 false. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeLast()
        render(scrollTop = false)
        return true
    }

    /** 첫 화면으로. */
    fun home() { while (stack.size > 1) stack.removeLast(); render(scrollTop = true) }

    /** 지금 화면을 다시 만든다 (상태가 바뀌었을 때). [force] 가 아니면 입력 화면은 건너뛴다. */
    fun refresh(force: Boolean = false) {
        val s = current ?: return
        if (force || s.autoRefresh) render(scrollTop = false)
    }

    private fun render(scrollTop: Boolean) {
        val s = current ?: return
        val y = scroll.scrollY
        titleView.text = s.title
        subtitleView.text = s.subtitle ?: ""
        subtitleView.visibility = if (s.subtitle == null) View.GONE else View.VISIBLE
        backView.visibility = if (stack.size > 1) View.VISIBLE else View.GONE
        val content = ui.column().apply {
            setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(32))
            s.build(this)
        }
        scroll.removeAllViews()
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        scroll.post { scroll.scrollTo(0, if (scrollTop) 0 else y) }
        onNavigate?.invoke()
    }
}

/** 대화상자 모음. */
object Dialogs {
    /**
     * 실행 결과. ✗ 로 시작하는 줄이 있으면 "일부 실패"/"실패", ✓ 가 있으면 "완료".
     * 실패한 줄을 맨 위에 보여 준다.
     */
    fun result(context: Context, action: String, lines: List<String>) {
        if (lines.isEmpty()) return
        val failed = lines.count { it.startsWith("✗") }
        val ok = lines.count { it.startsWith("✓") }
        val heading = when {
            failed > 0 && ok > 0 -> "⚠️ $action: 일부만 적용됨"
            failed > 0 -> "✗ $action: 적용되지 않음"
            ok > 0 -> "✓ $action 완료"
            else -> action
        }
        val body = (lines.filter { it.startsWith("✗") } + lines.filterNot { it.startsWith("✗") }).joinToString("\n")
        AlertDialog.Builder(context).setTitle(heading).setMessage(body).setPositiveButton("확인", null).show()
    }

    fun info(context: Context, title: String, message: String) {
        AlertDialog.Builder(context).setTitle(title).setMessage(message).setPositiveButton("확인", null).show()
    }

    fun confirm(context: Context, title: String, message: String, yes: String = "계속", onYes: () -> Unit) {
        AlertDialog.Builder(context).setTitle(title).setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton("취소", null).show()
    }

    fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    /** 한 줄 입력. */
    fun input(
        context: Context, title: String, message: String? = null, hint: String = "", initial: String = "",
        type: Int = InputType.TYPE_CLASS_TEXT, ok: String = "확인", onOk: (String) -> Unit,
    ) {
        val ui = Ui(context)
        val edit = EditText(context).apply {
            this.hint = hint; setText(initial); inputType = type; setSelection(initial.length)
        }
        val box = ui.column().apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(edit) }
        AlertDialog.Builder(context).setTitle(title).apply { message?.let { setMessage(it) } }.setView(box)
            .setPositiveButton(ok) { _, _ -> onOk(edit.text.toString().trim()) }
            .setNegativeButton("취소", null).show()
    }

    /**
     * 시간 고르기: "15분", "30분", "1시간", ... "직접 입력", (선택) "다시 켤 때까지".
     * onPick(null) 은 "다시 켤 때까지".
     */
    fun duration(
        context: Context, title: String, presets: List<Int> = listOf(15, 30, 60, 120),
        max: Int = 240, untilResumed: String? = null, onPick: (Int?) -> Unit,
    ) {
        val labels = presets.map { kidguard.core.RuleText.duration(it) } + "직접 입력…" + listOfNotNull(untilResumed)
        AlertDialog.Builder(context).setTitle(title)
            .setItems(labels.toTypedArray()) { _, i ->
                when {
                    i < presets.size -> onPick(presets[i])
                    i == presets.size -> input(context, title, "1~${max}분 사이로 넣어 주세요", "분", "", InputType.TYPE_CLASS_NUMBER) { v ->
                        v.toIntOrNull()?.takeIf { it in 1..max }?.let(onPick) ?: toast(context, "1~${max}분으로 넣어 주세요")
                    }
                    else -> onPick(null)
                }
            }
            .setNegativeButton("취소", null).show()
    }

    /** 24시간제 시각 고르기. */
    fun time(context: Context, minuteOfDay: Int, onPick: (Int) -> Unit) {
        TimePickerDialog(context, { _, h, m -> onPick(h * 60 + m) }, minuteOfDay / 60, minuteOfDay % 60, true).show()
    }

    /** 여러 개 고르기 (앱 고르기 등). items = (보이는 이름, 값). */
    fun multiPick(context: Context, title: String, items: List<Pair<String, String>>, selected: Set<String>, onOk: (Set<String>) -> Unit) {
        if (items.isEmpty()) { info(context, title, "고를 수 있는 항목이 없습니다."); return }
        val checked = BooleanArray(items.size) { items[it].second in selected }
        AlertDialog.Builder(context).setTitle(title)
            .setMultiChoiceItems(items.map { it.first }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("확인") { _, _ -> onOk(items.filterIndexed { i, _ -> checked[i] }.map { it.second }.toSet()) }
            .setNegativeButton("취소", null).show()
    }

    /** 6자리 코드 입력 (보호자 설정 열기 등). */
    fun code(context: Context, title: String, message: String, onOk: (String) -> Unit) =
        input(context, title, message, "6자리 숫자", "", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, "열기", onOk)
}

/**
 * Android 15(targetSdk 35)는 화면 끝까지 그리므로 상태 표시줄·내비게이션 바·키보드만큼 비운다.
 * Android 10(API 29)에는 새 방식이 없어서 예전 방식을 쓴다.
 */
fun View.padForSystemBars() {
    setOnApplyWindowInsetsListener { v, insets ->
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        } else {
            @Suppress("DEPRECATION")
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        insets
    }
}

/** 크게 보여 주는 숫자 (확인 코드). */
fun Ui.bigCode(code: String) = TextView(context).apply {
    text = code
    gravity = Gravity.CENTER
    textSize = 40f
    letterSpacing = 0.15f
    typeface = android.graphics.Typeface.MONOSPACE
    setTextColor(Palette.TEXT)
}
