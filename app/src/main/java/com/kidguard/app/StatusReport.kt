package com.kidguard.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import kidguard.core.TimeRule
import kidguard.core.TimeRuleParser
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 상태 요약 (STATUS 답장, 매일 보고 문자에 공통).
 * 매일 보고가 오지 않으면 폰이 초기화됐거나 꺼져 있거나 부모 번호가 차단됐다는 신호다.
 */
object StatusReport {
    fun text(context: Context): String {
        val store = Store.get(context)
        val now = System.currentTimeMillis()
        val open = ((store.openUntil - now) / 60_000).coerceAtLeast(0)
        val clock = LocalDateTime.now()
        val parts = mutableListOf(
            // 폰 시계가 틀리면 OTP 코드가 맞지 않으므로 함께 알려 준다
            "폰시각 %02d:%02d".format(clock.hour, clock.minute),
            "DO=${if (PolicyManager(context).isDeviceOwner) "예" else "아니오"}",
            "VPN=${if (FilterVpnService.running != null) "켜짐" else "꺼짐"}",
            "버전 ${runCatching { com.kidguard.ui.AppUpdater.installedVersionName(context) }.getOrDefault("?")}",
        )
        // 가벼운 모드: 모드와 빠진 권한 (보호자 앱의 우회 감지 표시). 강한 모드 상태 문자는 그대로
        if (Protection.isLight(context)) {
            parts += "모드=${kidguard.core.ProtectionMode.LIGHT.word}"
            parts += kidguard.core.LightPermissions.statusPart(LightState.granted(context))
        }
        SimWatch.ownNumber(context)?.let { parts += "번호 ${kidguard.core.PhoneNumbers.format(it)}" }
        if (store.isSuspended(now)) {
            parts += "일시해제 " + if (store.suspendUntil == Store.SUSPEND_FOREVER) "다시 켤 때까지"
            else java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).format(java.util.Date(store.suspendUntil)) + "까지"
        }
        if (open > 0) parts += "인터넷전체허용 ${open}분"
        parts += "마스터키 ${store.masterRemaining}개"
        parts += "지금: ${store.lastDecisionText.ifEmpty { "-" }}"

        val limits = runCatching { TimeRuleParser.parse(store.rulesText) }.getOrDefault(emptyList())
            .filterIsInstance<TimeRule.Limit>()
        if (limits.isNotEmpty()) {
            val usage = UsageReader.todayMinutes(context)
            parts += if (usage == null) "사용량: 권한없음" else "사용량: " + limits.joinToString(" ") { l ->
                "${l.packages.joinToString("+") { p -> Apps.label(context, p).takeIf { it != "설치 안 됨" } ?: p.substringAfterLast('.') }} ${l.packages.sumOf { usage[it] ?: 0 }}/${l.minutesPerDay}분"
            }
        }
        return "[KidGuard] " + parts.joinToString(" | ")
    }

    /**
     * 문자 보내기. 끝에 연결 키로 만든 확인 꼬리표(" ~AB12CD")를 붙여, 자녀 폰 번호가 바뀌어도 보호자 앱이 알아보게 한다.
     * 꼬리표 때문에 문자가 한 건 더 나뉘면 붙이지 않는다 ([forceTag] 면 늘 붙임: 번호 변경 알림).
     */
    fun send(context: Context, to: String, text: String, forceTag: Boolean = false) {
        runCatching {
            val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            val tagged = Store.get(context).secret?.let { kidguard.core.SmsTag.append(it, text) }
            val body = if (tagged != null && (forceTag || sms.divideMessage(tagged).size == sms.divideMessage(text).size)) tagged else text
            if (context.checkSelfPermission(android.Manifest.permission.SEND_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                throw SecurityException("문자 권한 없음")
            sms.sendMultipartTextMessage(to, null, sms.divideMessage(body), null, null)
        }.onFailure {
            Log.w("KidGuard", "sms send failed: $it")
            // 조용히 실패하지 않게 받은 명령 기록에 남긴다 (보호자 설정 → 받은 명령 기록)
            runCatching { Store.get(context).addCommandLog(Store.CommandEntry(System.currentTimeMillis(), to, "(답장)", "답장 문자 보내기 실패: " + (it.message ?: it.javaClass.simpleName), false)) }
        }
    }

    /** 다음 보고 시각에 알람을 건다. */
    fun scheduleDaily(context: Context) {
        val minute = Store.get(context).reportMinute
        val pi = PendingIntent.getBroadcast(
            context, 2, Intent(context, DailyReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val am = context.getSystemService(AlarmManager::class.java)
        if (minute < 0) { am.cancel(pi); return }
        val now = LocalDateTime.now()
        var at = now.toLocalDate().atStartOfDay().plusMinutes(minute.toLong())
        if (!at.isAfter(now)) at = at.plusDays(1)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pi)
    }

    class DailyReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            TimeLimits.enforce(context)
            SimWatch.check(context)
            Watchdog.check(context)
            val text = text(context)
            Store.get(context).parentNumbers.forEach { send(context, it, text) }
            scheduleDaily(context)
        }
    }
}
