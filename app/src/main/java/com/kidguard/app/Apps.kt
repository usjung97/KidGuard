package com.kidguard.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo

/** 설치된 앱 목록과 필터 제외 앱 관리. */
object Apps {
    /**
     * 삼성페이(삼성 월렛)가 쓰는 것으로 알려진 앱 후보. 패키지 이름은 기종·버전마다 다를 수 있어
     * **설치된 것만** 추가하고, 실제로 무엇이 추가됐는지 결과로 알려 준다 (검증 G-2에서 확인).
     */
    val SAMSUNG_PAY_CANDIDATES = listOf(
        "com.samsung.android.spay" to "삼성 월렛(삼성페이)",
        "com.samsung.android.spayfw" to "삼성페이 프레임워크",
        "com.osp.app.signin" to "삼성 계정",
        "com.samsung.android.samsungpass" to "삼성 패스",
        "com.samsung.android.authfw" to "삼성 인증 프레임워크",
    )

    /** 홈 화면에 아이콘이 있는 앱 (시스템 앱 포함). "이름=패키지" 목록. */
    fun launchable(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName }
            .map { it.loadLabel(pm).toString() to it.packageName }
            .sortedBy { it.first }
    }

    fun listText(context: Context): String =
        launchable(context).joinToString("\n") { (label, pkg) -> "$label=$pkg" }.ifEmpty { "없음" }

    fun isSystem(context: Context, pkg: String) = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    }.getOrDefault(false)

    fun label(context: Context, pkg: String): String = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0).loadLabel(context.packageManager).toString()
    }.getOrDefault("설치 안 됨")

    /** 필터 제외 목록을 바꾸고 VPN에 바로 반영한다. */
    fun setExempt(context: Context, apps: Set<String>) {
        Store.get(context).exemptApps = apps
        InternetGate.apply(context)              // 락다운 허용 목록 갱신
        FilterVpnService.running?.rebuild()      // 터널을 다시 만들어 제외 목록 반영
    }

    fun exemptText(context: Context): String =
        Store.get(context).exemptApps.joinToString("\n") { "${label(context, it)}=$it" }.ifEmpty { "없음" }

    /** 삼성페이 후보 중 설치된 것을 필터 제외에 넣는다. */
    fun exemptSamsungPay(context: Context): String {
        val policy = Protection.of(context)
        val found = SAMSUNG_PAY_CANDIDATES.filter { policy.isInstalled(it.first) }
        if (found.isEmpty()) return "✗ 삼성페이 관련 앱을 찾지 못했습니다. KG APPLIST 로 이름을 확인해 주세요"
        setExempt(context, Store.get(context).exemptApps + found.map { it.first })
        return "✓ 필터 제외에 추가: " + found.joinToString(", ") { it.second }
    }
}

/** 계정 추가 허용 시간이 끝나면 다시 막는다. */
object AccountTimer {
    fun schedule(context: Context, at: Long) {
        val pi = PendingIntent.getBroadcast(
            context, 3, Intent(context, Receiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Protection.of(context).closeAccountsIfExpired()
    }
}

/** 보호 기능 일시 해제 시간이 끝나면 다시 켠다. */
object SuspendTimer {
    fun schedule(context: Context, at: Long) {
        val pi = PendingIntent.getBroadcast(
            context, 4, Intent(context, Receiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Protection.of(context).resumeIfExpired()
    }
}
