package com.kidguard.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log

/**
 * 인터넷 상태를 하나로 관리한다.
 *  - 닫힘(기본): 필터 VPN이 Always-on 으로 돌며 허용 도메인만 통과.
 *  - 열림(OPEN n분): Always-on VPN을 해제하고 VPN을 멈춘다. 시간이 끝나면 다시 닫는다.
 */
object InternetGate {
    private const val TAG = "KidGuard"

    fun apply(context: Context) {
        val store = Store.get(context)
        val policy = PolicyManager(context)
        // 인터넷 전체 허용(OPEN) 중이거나 보호 기능 일시 해제 중이면 VPN 필터를 끈다. 가벼운 모드를 완전 해제했어도 끈다.
        val open = store.isOpen() || store.isSuspended() || store.mode == Store.MODE_LIGHT_RELEASED && !policy.isDeviceOwner
        Log.i(TAG, "InternetGate.apply open=$open lockdown=${store.lockdown}")

        if (open) {
            if (policy.isDeviceOwner) policy.setAlwaysOnVpn(false, false)
            FilterVpnService.running?.shutdown()
            if (store.isOpen()) scheduleClose(context, store.openUntil)
        } else {
            if (policy.isDeviceOwner) policy.setAlwaysOnVpn(true, store.lockdown)
            // Always-on 지정만으로 시스템이 VPN을 시작하는지가 검증 항목이다.
            // 동의가 이미 있으면 직접도 시작해 본다 (백그라운드에서는 막힐 수 있어 실패는 기록만 한다).
            if (FilterVpnService.running == null && VpnService.prepare(context) == null) {
                runCatching { context.startService(Intent(context, FilterVpnService::class.java)) }
                    .onFailure { Log.w(TAG, "startService failed (always-on에 맡김): $it") }
            }
        }
        RemoteService.update(context)
    }

    fun open(context: Context, minutes: Int) {
        Store.get(context).openUntil = System.currentTimeMillis() + minutes * 60_000L
        apply(context)
    }

    fun close(context: Context) {
        Store.get(context).openUntil = 0
        apply(context)
    }

    private fun scheduleClose(context: Context, at: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, TimerReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // 정확한 알람은 별도 권한이 필요해서, 도즈 중에도 울리는 비정확 알람을 쓴다 (몇 분 늦을 수 있음).
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    class TimerReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!Store.get(context).isOpen()) close(context) else apply(context)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val replaced = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED || intent.action == Intent.ACTION_BOOT_COMPLETED || replaced) {
            InternetGate.apply(context)
            TimeLimits.enforce(context)
            StatusReport.scheduleDaily(context)
            Protection.of(context).closeAccountsIfExpired()
            Protection.of(context).resumeIfExpired()
            Watchdog.schedule(context) // 가벼운 모드: 우회 감지 주기 점검 (강한 모드는 아무것도 안 함)
            Recovery.migrate(context)
            Remote.start(context)
            SimWatch.check(context)
            // 앱 업데이트로 다시 시작됐으면 보호자에게 완료를 알린다. 아니면 혹시 풀어 둔 설치 제한만 되돌린다.
            if (replaced) Updates.onReplaced(context) else Updates.restoreUnknownSources(context)
        }
    }
}
