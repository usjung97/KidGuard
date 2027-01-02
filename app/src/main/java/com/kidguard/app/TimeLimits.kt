package com.kidguard.app

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import kidguard.core.Decision
import kidguard.core.TimeLimitEngine
import kidguard.core.TimeRule
import kidguard.core.TimeRuleParser
import kidguard.core.UsageCalculator
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 시간제한을 판단하고 적용한다. 알람, 부팅, 문자 명령, 설정 저장 때마다 호출된다.
 *  - 기기 잠금  → LockScreenActivity (키오스크 모드, 전화만 가능)
 *  - 인터넷 차단 → Store.internetBlocked 를 FilterVpnService 가 읽어 모든 DNS를 막음
 *  - 앱 정지    → DevicePolicyManager.setPackagesSuspended
 * 가벼운 모드에서는 잠금이 기기 관리자 화면 끄기 + 덮개 화면, 앱 정지가 접근성 서비스로 바뀐다 ([LightProtection]).
 */
object TimeLimits {
    private const val TAG = "KidGuard"

    fun enforce(context: Context): Decision {
        val store = Store.get(context)
        val policy = Protection.of(context)
        val rules = runCatching { TimeRuleParser.parse(store.rulesText) }
            .onFailure { Log.w(TAG, "rules invalid, ignoring: $it") }
            .getOrDefault(emptyList())
        val now = LocalDateTime.now()
        val bonus = store.bonusUntil.toLocal()
        val pause = store.pauseUntil.toLocal()
        val hasLimits = rules.any { it is TimeRule.Limit }
        val usage = if (hasLimits) UsageReader.todayMinutes(context) else emptyMap()

        val d = TimeLimitEngine.evaluate(rules, now, bonus, pause, usage)
        Log.i(TAG, "enforce: $d")

        // 보호 중이 아니면(등록 전이거나 RELEASE 후) 아무것도 강제하지 않는다.
        if (!policy.isActive) {
            store.internetBlocked = false
            store.deviceLocked = false
            store.lastDecisionText = "Device Owner 아님: 시간제한 꺼짐"
            LockScreenActivity.dismiss()
            return d
        }
        // 보호 기능 일시 해제 중: 시간제한을 모두 풀어 둔다 (끝나면 SuspendTimer 가 다시 켬).
        if (store.isSuspended()) {
            store.internetBlocked = false
            store.deviceLocked = false
            store.suspendedByUs = policy.setSuspended(emptySet(), store.suspendedByUs)
            store.lastDecisionText = "일시 해제 중"
            LockScreenActivity.dismiss()
            return Decision(false, false, emptySet(), listOf("일시 해제 중"))
        }

        val wasLocked = store.deviceLocked
        store.internetBlocked = d.internetBlocked
        store.deviceLocked = d.deviceLocked
        if (d.deviceLocked && !wasLocked) policy.onLockStarted() // 가벼운 모드: 화면을 한 번 끈다
        store.suspendedByUs = policy.setSuspended(d.suspendedApps, store.suspendedByUs)
        store.lastDecisionText = describe(d)
        if (d.deviceLocked) LockScreenActivity.show(context) else LockScreenActivity.dismiss()

        // 다음 점검 시각: 규칙 경계, 자정(사용량 초기화), 사용량 규칙이 있으면 1분 뒤.
        val candidates = listOfNotNull(
            TimeLimitEngine.nextChange(rules, now, bonus, pause),
            if (hasLimits) TimeLimitEngine.nextMidnight(now) else null,
            if (hasLimits && !d.deviceLocked) now.plusMinutes(1) else null,
        )
        candidates.minOrNull()?.let { schedule(context, it) }
        return d
    }

    fun describe(d: Decision): String = buildList {
        if (d.deviceLocked) add("기기잠금")
        if (d.internetBlocked) add("인터넷차단")
        if (d.suspendedApps.isNotEmpty()) add("앱정지 ${d.suspendedApps.size}개")
        if (isEmpty()) add("제한 없음")
    }.joinToString(", ") + if (d.reasons.isNotEmpty()) " (${d.reasons.joinToString("; ")})" else ""

    private fun schedule(context: Context, at: LocalDateTime) {
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val pi = PendingIntent.getBroadcast(
            context, 1, Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // 정확한 알람: "지금 잠그기 1분"처럼 짧은 잠금도 제때 풀리게 한다. 비정확 알람은 Android 12 이후
        // 수 분~십여 분 늦을 수 있었다 (실기기에서 1분 잠금이 풀리지 않음). USE_EXACT_ALARM(13+)·
        // SCHEDULE_EXACT_ALARM(12)은 설치할 때 허용되지만, 없으면 비정확 알람으로 대신한다.
        val am = context.getSystemService(AlarmManager::class.java)
        val exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        runCatching {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        }.onFailure { Log.w(TAG, "exact alarm refused, using inexact: $it"); am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi) }
    }

    private fun Long.toLocal(): LocalDateTime? =
        if (this <= 0) null else LocalDateTime.ofInstant(Instant.ofEpochMilli(this), ZoneId.systemDefault())

    class AlarmReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { enforce(context) }
    }
}

/** 오늘 앱별 사용 시간. "사용 정보 접근" 권한이 필요하다 (README 참고). */
object UsageReader {
    fun hasAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    /** 권한이 없거나 읽을 수 없으면(재부팅 후 첫 잠금 해제 전 등) null. 이때 LIMIT 대상 앱은 정지된다. */
    fun todayMinutes(context: Context): Map<String, Int>? =
        runCatching { read(context) }.onFailure { Log.w("KidGuard", "usage read failed: $it") }.getOrNull()

    private fun read(context: Context): Map<String, Int>? {
        if (!hasAccess(context)) return null
        val zone = ZoneId.systemDefault()
        val dayStart = LocalDateTime.now().toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val it = usm.queryEvents(dayStart, now)
        val events = mutableListOf<UsageCalculator.Event>()
        val e = UsageEvents.Event()
        while (it.hasNextEvent()) {
            it.getNextEvent(e)
            val kind = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageCalculator.Kind.RESUMED
                UsageEvents.Event.ACTIVITY_PAUSED -> UsageCalculator.Kind.PAUSED
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageCalculator.Kind.SCREEN_OFF
                else -> null
            } ?: continue
            events += UsageCalculator.Event(e.packageName, kind, e.timeStamp)
        }
        return UsageCalculator.foregroundMs(events, dayStart, now).mapValues { (it.value / 60_000).toInt() }
    }
}
