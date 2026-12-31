package com.kidguard.ui

import android.widget.LinearLayout
import kidguard.core.RuleText
import kidguard.core.RuleText.Kind
import kidguard.core.TimeRuleParser
import java.time.DayOfWeek

/**
 * 사용 시간 규칙 만들기 (두 앱 공통). 규칙 문법을 몰라도 되도록
 * ① 종류 고르기 → ② 요일 칩 → ③ 시간 고르기 / 앱 고르기 / 하루 시간 → ④ 미리 보기 → 저장.
 */
class RuleEditor(
    private val ui: Ui,
    /** 고를 수 있는 앱 (이름, 패키지). 비어 있으면 [onLoadApps] 안내를 보여 준다. */
    private val apps: () -> List<Pair<String, String>>,
    /** 앱 목록이 없을 때 누르는 버튼 (보호자 앱: 자녀 폰에서 불러오기). null 이면 숨김. */
    private val onLoadApps: (() -> Unit)? = null,
    private val onSave: (line: String, description: String) -> Unit,
) {
    var kind = Kind.DEVICE
    var days: Set<DayOfWeek> = WEEKDAYS
    var start = 22 * 60
    var end = 7 * 60
    var packages: Set<String> = emptySet()
    var minutes = 60

    private var container: LinearLayout? = null

    /** [target] 안에 편집기를 그린다. 값이 바뀔 때마다 그 안만 다시 그린다. */
    fun attach(target: LinearLayout) {
        val box = ui.column()
        target.addView(box)
        container = box
        draw()
    }

    private fun label(pkg: String) = apps().firstOrNull { it.second == pkg }?.first ?: pkg.substringAfterLast('.')

    private fun draw() {
        val c = container ?: return
        val ctx = ui.context
        c.removeAllViews()

        c.addView(ui.sectionLabel("1. 어떤 규칙인가요?"))
        Kind.entries.forEach { k ->
            c.addView(ui.option(k.title, k.help, EMOJI.getValue(k), k == kind) {
                kind = k
                if (k == Kind.APPS && start == 22 * 60 && end == 7 * 60) { start = 8 * 60; end = 16 * 60 }
                draw()
            })
        }

        if (kind != Kind.LIMIT) {
            c.addView(ui.sectionLabel("2. 어느 요일에?"))
            c.addView(ui.chips(DayOfWeek.entries.map { d ->
                ui.chip("월화수목금토일"[d.value - 1].toString(), d in days) {
                    days = if (d in days) days - d else days + d
                    draw()
                }
            }))
            c.addView(ui.chips(listOf(
                ui.chip("매일", days.size == 7) { days = DayOfWeek.entries.toSet(); draw() },
                ui.chip("평일", days == WEEKDAYS) { days = WEEKDAYS; draw() },
                ui.chip("주말", days == WEEKEND) { days = WEEKEND; draw() },
            )))

            c.addView(ui.sectionLabel("3. 몇 시부터 몇 시까지?"))
            val allDay = start == end
            c.addView(ui.listCard(listOf(
                ui.row("시작", null, if (allDay) "하루 종일" else RuleText.clock(start), "🕘", Tone.INFO, Palette.PRIMARY) {
                    Dialogs.time(ctx, start) { start = it; if (start == end) end = (start + 60) % 1440; draw() }
                },
                ui.row("끝", if (!allDay && end < start) "다음날까지 이어집니다" else null,
                    if (allDay) "하루 종일" else RuleText.clock(end), "🕔", Tone.INFO, Palette.PRIMARY) {
                    Dialogs.time(ctx, end) { end = it; if (start == end) start = (end + 1380) % 1440; draw() }
                },
            )))
            c.addView(ui.chips(listOf(
                ui.chip("하루 종일", allDay) { if (allDay) { start = 22 * 60; end = 7 * 60 } else { start = 0; end = 0 }; draw() },
            )))
        }

        if (kind == Kind.APPS || kind == Kind.LIMIT) {
            c.addView(ui.sectionLabel(if (kind == Kind.LIMIT) "2. 어떤 앱을?" else "4. 어떤 앱을?"))
            val chosen = if (packages.isEmpty()) "고르지 않음" else RuleText.apps(packages, ::label)
            c.addView(ui.listCard(listOf(
                ui.row("앱 고르기", chosen, if (packages.isEmpty()) null else "${packages.size}개", "📱", Tone.INFO, Palette.PRIMARY) {
                    val list = apps()
                    if (list.isEmpty() && onLoadApps != null) {
                        Dialogs.confirm(ctx, "앱 목록이 없습니다", "자녀 폰에서 설치된 앱 목록을 불러올까요? 답장이 오면 다시 눌러 주세요.", "불러오기") { onLoadApps.invoke() }
                    } else {
                        Dialogs.multiPick(ctx, "앱 고르기", list, packages) { packages = it; draw() }
                    }
                },
            )))
            if (kind == Kind.LIMIT) {
                c.addView(ui.sectionLabel("3. 하루에 얼마나?"))
                c.addView(ui.chips(listOf(30, 60, 90, 120, 180).map { m ->
                    ui.chip(RuleText.duration(m), minutes == m) { minutes = m; draw() }
                } + ui.chip(if (minutes in listOf(30, 60, 90, 120, 180)) "직접 입력" else RuleText.duration(minutes), minutes !in listOf(30, 60, 90, 120, 180)) {
                    Dialogs.input(ctx, "하루 사용 시간", "분 단위 (0 = 하루 종일 금지)", "분", minutes.toString(), android.text.InputType.TYPE_CLASS_NUMBER) { v ->
                        v.toIntOrNull()?.takeIf { it in 0..1440 }?.let { minutes = it; draw() } ?: Dialogs.toast(ctx, "0~1440분으로 넣어 주세요")
                    }
                }))
            }
        }

        // 미리 보기와 저장
        val built = runCatching { RuleText.build(kind, days, start, end, packages, minutes) }
        val preview = built.getOrNull()?.let { line ->
            RuleText.describe(TimeRuleParser.parse(line).single(), ::label)
        }
        c.addView(ui.sectionLabel("미리 보기"))
        c.addView(ui.notice(preview ?: (built.exceptionOrNull()?.message ?: "입력을 확인해 주세요"),
            if (preview != null) Tone.INFO else Tone.WARNING, if (preview != null) "📝" else "⚠️"))
        c.addView(ui.button("이 규칙 저장") {
            val line = built.getOrNull()
            if (line == null) Dialogs.info(ctx, "저장할 수 없습니다", built.exceptionOrNull()?.message ?: "입력을 확인해 주세요")
            else onSave(line, preview ?: line)
        })
    }

    companion object {
        val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        val EMOJI = mapOf(Kind.DEVICE to "🔒", Kind.INTERNET to "🌐", Kind.APPS to "🚫", Kind.LIMIT to "⏳")
    }
}

/** 규칙 목록 (두 앱 공통). 각 규칙을 문장으로, 아래에 원문을 작게, 오른쪽에 지우기. */
fun Ui.ruleList(lines: List<String>, label: (String) -> String, onDelete: (number: Int, description: String) -> Unit): LinearLayout {
    if (lines.isEmpty()) return column().apply { addView(notice("아직 규칙이 없습니다. 아래 '규칙 추가'로 만들어 보세요.", Tone.NEUTRAL, "ℹ️")) }
    return listCard(lines.mapIndexed { i, line ->
        val rule = runCatching { TimeRuleParser.parse(line).singleOrNull() }.getOrNull()
        val kind = rule?.let { RuleText.kindOf(it) }
        val desc = rule?.let { RuleText.describe(it, label) } ?: line
        // 제목: 규칙 종류, 설명: 요일·시간·앱 (한눈에 종류부터 보이도록)
        row(kind?.title ?: "해석할 수 없는 규칙", rule?.let { RuleText.detail(it, label) } ?: line, "지우기",
            kind?.let { RuleEditor.EMOJI.getValue(it) } ?: "❓", Tone.INFO, Tone.DANGER.fg) { onDelete(i + 1, desc) }
    })
}
