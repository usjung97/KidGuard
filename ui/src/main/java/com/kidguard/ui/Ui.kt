package com.kidguard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** 두 앱 공통 색. */
object Palette {
    const val PRIMARY = 0xFF2F5BEA.toInt()
    const val BACKGROUND = 0xFFF3F5F9.toInt()
    const val SURFACE = 0xFFFFFFFF.toInt()
    const val TEXT = 0xFF1B1F29.toInt()
    const val SUBTEXT = 0xFF5D6677.toInt()
    const val LINE = 0xFFE3E7EE.toInt()
    const val NIGHT = 0xFF141A2E.toInt()
}

/** 상태 색 (글자색, 배경색). */
enum class Tone(val fg: Int, val bg: Int) {
    SUCCESS(0xFF1E7F48.toInt(), 0xFFE5F4EB.toInt()),
    WARNING(0xFFB45F06.toInt(), 0xFFFFF1DE.toInt()),
    DANGER(0xFFC5281C.toInt(), 0xFFFDE8E6.toInt()),
    INFO(Palette.PRIMARY, 0xFFE8EEFD.toInt()),
    NEUTRAL(0xFF5D6677.toInt(), 0xFFEDEFF3.toInt()),
}

enum class ButtonStyle { PRIMARY, SECONDARY, DANGER, TEXT }

/**
 * 화면 부품 만들기. XML 레이아웃 없이 코드로 만들되, 모든 화면이 같은 모양이 되도록 여기서만 꾸민다.
 */
class Ui(val context: Context) {
    fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    private fun dpf(v: Int): Float = v * context.resources.displayMetrics.density

    // ---------------- 글자 ----------------

    fun text(s: CharSequence, size: Float = 15f, color: Int = Palette.TEXT, bold: Boolean = false) = TextView(context).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setLineSpacing(dpf(2), 1f)
    }

    fun title(s: CharSequence) = text(s, 24f, bold = true)
    fun heading(s: CharSequence) = text(s, 18f, bold = true)
    fun body(s: CharSequence) = text(s, 15f)
    fun caption(s: CharSequence, color: Int = Palette.SUBTEXT) = text(s, 13f, color)

    /** 카드 묶음 위의 작은 제목 ("사용 관리" 등). */
    fun sectionLabel(s: String) = text(s, 13f, Palette.SUBTEXT, bold = true).apply {
        setPadding(dp(4), dp(20), dp(4), dp(8))
    }

    // ---------------- 배치 ----------------

    fun column(gap: Int = 0) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (gap > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(1, dp(gap)); setColor(Color.TRANSPARENT) }
        }
    }

    fun spacer(h: Int) = View(context).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    fun rounded(color: Int, radius: Int = 16, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = dpf(radius)
        setColor(color)
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun ripple(content: GradientDrawable, radius: Int = 16) =
        RippleDrawable(ColorStateList.valueOf(0x22000000), content, rounded(Color.WHITE, radius))

    /** 흰 카드. 안쪽 여백이 있는 세로 묶음. */
    fun card(padding: Int = 16, block: LinearLayout.() -> Unit = {}) = column().apply {
        background = rounded(Palette.SURFACE)
        elevation = dpf(1)
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        block()
    }

    /** 목록 카드: 안쪽 여백 없이 줄들을 구분선으로 잇는다. */
    fun listCard(rows: List<View>) = column().apply {
        background = rounded(Palette.SURFACE)
        elevation = dpf(1)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        rows.forEachIndexed { i, r ->
            if (i > 0) addView(View(context).apply {
                setBackgroundColor(Palette.LINE)
                layoutParams = LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(64) }
            })
            addView(r)
        }
    }

    /** 동그란 아이콘 (이모지). */
    fun icon(emoji: String, tone: Tone = Tone.INFO, size: Int = 40, bg: Int = tone.bg) = TextView(context).apply {
        text = emoji
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size * 0.45f)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /**
     * 메뉴 한 줄: [아이콘] 제목 / 설명 ........ 현재 값 ›
     * 제목만 보고도 무엇을 하는 곳인지, 설명으로 무엇을 바꿀 수 있는지, 값으로 지금 상태를 알 수 있게.
     */
    fun row(
        title: String,
        subtitle: String? = null,
        value: String? = null,
        emoji: String? = null,
        tone: Tone = Tone.INFO,
        valueColor: Int = Palette.SUBTEXT,
        onClick: (() -> Unit)? = null,
    ) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        if (emoji != null) addView(icon(emoji, tone), LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) })
        addView(column().apply {
            addView(text(title, 16f, bold = true))
            subtitle?.let { addView(caption(it).apply { setPadding(0, dp(2), 0, 0) }) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        value?.let { addView(text(it, 14f, valueColor).apply { setPadding(dp(8), 0, 0, 0); gravity = Gravity.END }) }
        if (onClick != null) {
            addView(text("›", 22f, Palette.SUBTEXT).apply { setPadding(dp(8), 0, 0, dp(2)) })
            background = RippleDrawable(ColorStateList.valueOf(0x14000000), null, null)
            isClickable = true
            setOnClickListener { onClick() }
        }
    }

    /** 이름: 값 한 줄 (읽기 전용 정보). */
    fun fact(label: String, value: String, valueColor: Int = Palette.TEXT) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(6), 0, dp(6))
        addView(caption(label), LinearLayout.LayoutParams(dp(110), -2))
        addView(text(value, 15f, valueColor), LinearLayout.LayoutParams(0, -2, 1f))
    }

    // ---------------- 상태 ----------------

    /** 화면 맨 위 큰 상태 카드. */
    fun hero(title: String, subtitle: String?, tone: Tone, emoji: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(tone.bg, 20)
        setPadding(dp(18), dp(18), dp(18), dp(18))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        addView(icon(emoji, tone, 52, bg = Color.WHITE), LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(14) })
        addView(column().apply {
            addView(text(title, 21f, tone.fg, bold = true))
            subtitle?.let { addView(text(it, 14f, Palette.TEXT).apply { setPadding(0, dp(4), 0, 0) }) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    /** 안내 상자 (설명, 경고). */
    fun notice(text: String, tone: Tone = Tone.INFO, emoji: String? = null) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(tone.bg, 14)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        emoji?.let { addView(text(it, 16f).apply { setPadding(0, 0, dp(10), 0) }) }
        // 긴 안내문은 읽기 쉽게 어두운 글자로, 위험 안내만 빨간 글자로
        addView(text(text, 14f, if (tone == Tone.DANGER) tone.fg else Palette.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
    }

    /** 작은 상태 표시 ("켜짐", "3개"). */
    fun pill(s: String, tone: Tone) = text(s, 12f, tone.fg, bold = true).apply {
        background = rounded(tone.bg, 12)
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }

    // ---------------- 입력 ----------------

    fun button(label: String, style: ButtonStyle = ButtonStyle.PRIMARY, onClick: () -> Unit) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minHeight = dp(52)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        val (bg, fg, stroke) = when (style) {
            ButtonStyle.PRIMARY -> Triple(Palette.PRIMARY, Color.WHITE, null)
            ButtonStyle.SECONDARY -> Triple(Palette.SURFACE, Palette.PRIMARY, Palette.LINE)
            ButtonStyle.DANGER -> Triple(Tone.DANGER.bg, Tone.DANGER.fg, null)
            ButtonStyle.TEXT -> Triple(Color.TRANSPARENT, Palette.PRIMARY, null)
        }
        setTextColor(fg)
        background = ripple(rounded(bg, 14, stroke), 14)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** 버튼 여러 개를 한 줄에 같은 너비로. */
    fun buttons(vararg views: View) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply {
                topMargin = dp(10)
                if (i > 0) marginStart = dp(10)
            })
        }
    }

    data class Field(val view: View, val edit: EditText) {
        val value: String get() = edit.text.toString().trim()
    }

    /** 제목이 위에 붙은 입력칸. */
    fun field(
        label: String,
        hint: String = "",
        value: String = "",
        type: Int = InputType.TYPE_CLASS_TEXT,
        help: String? = null,
        multiline: Boolean = false,
    ): Field {
        val edit = EditText(context).apply {
            this.hint = hint
            setText(value)
            inputType = if (multiline) type or InputType.TYPE_TEXT_FLAG_MULTI_LINE else type
            if (multiline) { minLines = 3; gravity = Gravity.TOP or Gravity.START }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Palette.TEXT)
            setHintTextColor(0xFF9AA2B1.toInt())
            background = rounded(Palette.SURFACE, 12, Palette.LINE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val view = column().apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            addView(text(label, 14f, Palette.TEXT, bold = true).apply { setPadding(dp(2), 0, 0, dp(6)) })
            addView(edit, LinearLayout.LayoutParams(-1, -2))
            help?.let { addView(caption(it).apply { setPadding(dp(2), dp(6), 0, 0) }) }
        }
        return Field(view, edit)
    }

    /** 고르기 칩 (요일, 시간 등). */
    fun chip(label: String, selected: Boolean, onClick: () -> Unit) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        minWidth = dp(44)
        setPadding(dp(14), dp(9), dp(14), dp(9))
        setTextColor(if (selected) Color.WHITE else Palette.TEXT)
        typeface = Typeface.create(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
        background = ripple(rounded(if (selected) Palette.PRIMARY else Palette.SURFACE, 20, if (selected) null else Palette.LINE), 20)
        isClickable = true
        setOnClickListener { onClick() }
    }

    fun chips(views: List<View>) = FlowLayout(context, dp(8)).apply {
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        views.forEach { addView(it) }
    }

    /** 고르는 카드 (규칙 종류 등): 선택되면 테두리와 색이 바뀐다. */
    fun option(title: String, subtitle: String, emoji: String, selected: Boolean, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = ripple(rounded(if (selected) Tone.INFO.bg else Palette.SURFACE, 14, if (selected) Palette.PRIMARY else Palette.LINE), 14)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        addView(icon(emoji, if (selected) Tone.INFO else Tone.NEUTRAL, 36), LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
        addView(column().apply {
            addView(text(title, 16f, if (selected) Palette.PRIMARY else Palette.TEXT, bold = true))
            addView(caption(subtitle))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(text(if (selected) "●" else "○", 18f, if (selected) Palette.PRIMARY else Palette.LINE))
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** 바로 실행 타일 (2열 격자). */
    fun tile(emoji: String, label: String, tone: Tone, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(14), dp(8), dp(14))
        background = ripple(rounded(Palette.SURFACE, 16), 16)
        elevation = dpf(1)
        addView(icon(emoji, tone, 44), LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(text(label, 14f, Palette.TEXT, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        isClickable = true
        setOnClickListener { onClick() }
    }

    fun grid(views: List<View>, columns: Int = 3) = column().apply {
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        views.chunked(columns).forEach { chunk ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                (chunk + List(columns - chunk.size) { View(context) }).forEachIndexed { i, v ->
                    addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        topMargin = dp(10)
                        if (i > 0) marginStart = dp(10)
                    })
                }
            })
        }
    }

    /** 단계 표시: ●──●──○──○  (2/4 보호자 휴대폰 연결) */
    fun steps(current: Int, labels: List<String>) = column().apply {
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            labels.indices.forEach { i ->
                addView(View(context).apply {
                    background = rounded(if (i <= current) Palette.PRIMARY else Palette.LINE, 3)
                }, LinearLayout.LayoutParams(0, dp(6), 1f).apply { if (i > 0) marginStart = dp(6) })
            }
        })
        addView(caption("${current + 1}/${labels.size} 단계 · ${labels[current]}").apply { setPadding(dp(2), dp(8), 0, 0) })
    }
}

/** 자식들을 줄바꿈하며 늘어놓는 배치 (칩 묶음용). 코드에서만 만든다. */
@android.annotation.SuppressLint("ViewConstructor")
class FlowLayout(context: Context, private val gap: Int) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            measureChild(c, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            x += c.measuredWidth + gap
            rowH = maxOf(rowH, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowH + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gap
            rowH = maxOf(rowH, c.measuredHeight)
        }
    }
}

/** 겹쳐 놓기용 (잠금 화면 등). */
fun Ui.frame() = FrameLayout(context)
