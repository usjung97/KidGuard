package com.kidguard.app

import android.Manifest
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import kidguard.core.LightPermissions
import kidguard.core.ProtectionMode

/**
 * 모드별 정책. 화면과 명령 처리(Commands)는 이것만 부르고, 지금 모드에서 되는 일만 한다.
 *  - [OwnerProtection]: 강한 모드. 관리 권한(Device Owner)으로 거는 지금까지의 정책 ([PolicyManager]) 그대로.
 *  - [LightProtection]: 가벼운 모드. 관리 권한 없이 일반 권한으로 (Family Link와 함께).
 * 관리 권한이 없고 가벼운 모드를 고르지 않았으면 [OwnerProtection] 이지만 [isActive] 가 false 다 (등록 전, 완전 해제 뒤).
 */
interface Protection {
    /** 지금 모드. 보호할 수 없으면(등록 전, 완전 해제 뒤) null. */
    val mode: ProtectionMode?
    val isActive: Boolean get() = mode != null
    val isDeviceOwner: Boolean

    fun applyBaseline(): List<String>
    fun suspend(minutes: Int?): List<String>
    fun resume(): List<String> = applyBaseline()
    fun resumeIfExpired()
    /** 앱 사용 금지: [desired] 로 맞추고 실제로 막은 앱을 돌려준다. */
    fun setSuspended(desired: Set<String>, previous: Set<String>): Set<String>
    /** 화면 끄기. 답장 글. */
    fun lockNow(): String
    /** 잠금(잠금 시간·지금 잠그기)이 막 시작됐을 때 한 번. */
    fun onLockStarted() {}
    fun openAccounts(minutes: Int): String
    fun closeAccountsIfExpired()
    fun release(): List<String>
    fun grantRuntimePermissions(): List<String>
    fun ensureAutoTime()
    fun isInstalled(name: String): Boolean

    companion object {
        fun of(context: Context): Protection {
            val owner = PolicyManager(context)
            return if (!owner.isDeviceOwner && Store.get(context).mode == Store.MODE_LIGHT) LightProtection(context) else OwnerProtection(owner)
        }

        fun isLight(context: Context) = of(context).mode == ProtectionMode.LIGHT
    }
}

/** 강한 모드: [PolicyManager] 에 그대로 맡긴다 (동작이 바뀌지 않게). */
class OwnerProtection(private val policy: PolicyManager) : Protection {
    override val isDeviceOwner get() = policy.isDeviceOwner
    override val mode get() = if (policy.isDeviceOwner) ProtectionMode.STRONG else null
    override fun applyBaseline() = policy.applyBaseline()
    override fun suspend(minutes: Int?) = policy.suspend(minutes)
    override fun resume() = policy.resume()
    override fun resumeIfExpired() = policy.resumeIfExpired()
    override fun setSuspended(desired: Set<String>, previous: Set<String>) = policy.setSuspended(desired, previous)
    override fun lockNow(): String { policy.lockNow(); return "화면 잠금" }
    override fun openAccounts(minutes: Int) = policy.openAccounts(minutes)
    override fun closeAccountsIfExpired() = policy.closeAccountsIfExpired()
    override fun release() = policy.release()
    override fun grantRuntimePermissions() = policy.grantRuntimePermissions()
    override fun ensureAutoTime() = policy.ensureAutoTime()
    override fun isInstalled(name: String) = policy.isInstalled(name)
}

/**
 * 가벼운 모드: 관리 권한이 없으므로 설정 우회(초기화, 안전 모드, 다른 VPN 등)는 막지 못한다.
 * 대신 권한이 꺼지거나 VPN이 끊기면 [Watchdog] 이 보호자에게 바로 알린다.
 *  - 사이트 필터: VPN 연결 허용 (자녀가 끌 수 있음 → 알림)
 *  - 앱 사용 금지: 접근성 서비스가 막힌 앱을 닫는다 ([KidGuardAccessibilityService])
 *  - 잠그기: 기기 관리자 lockNow + 덮개 화면 (전화는 가능)
 *  - 삭제 막기: 기기 관리자가 켜져 있으면 바로 지울 수 없다. 끄려 하면 마지막 알림
 */
class LightProtection(private val context: Context) : Protection {
    private val store = Store.get(context)
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = KidGuardAdminReceiver.component(context)
    private val pkg = context.packageName

    override val isDeviceOwner = false
    override val mode = ProtectionMode.LIGHT

    override fun applyBaseline(): List<String> {
        val log = mutableListOf<String>()
        if (store.isSuspended()) log += "- 일시 해제를 끝내고 보호 기능을 다시 켭니다"
        store.suspendUntil = 0
        log += "✓ 가벼운 모드 (관리 권한 없이, Family Link와 함께)"
        if (VpnService.prepare(context) != null) log += "✗ VPN 연결 허용: 아직 없음 → 사이트 필터가 꺼져 있습니다 (권한 받기 화면에서 허용)"
        runCatching { InternetGate.apply(context) }.onFailure { log += "✗ VPN 적용: ${it.message}" }
        log += "시간제한 적용: ${TimeLimits.describe(TimeLimits.enforce(context))}"
        val granted = LightState.granted(context)
        LightPermissions.Key.entries.forEach { k ->
            log += if (k in granted || k == LightPermissions.Key.VPN) "✓ ${k.label}" // VPN은 위에서 따로 (켜지는 데 잠시 걸림)
            else (if (k.required) "✗ " else "- ") + "${k.label} 없음: ${k.breaks}"
        }
        StatusReport.scheduleDaily(context)
        Watchdog.start(context)
        log += "- 설정 우회(초기화, 안전 모드, 다른 VPN)는 막지 못합니다. 바뀌면 보호자에게 알립니다"
        return log
    }

    override fun suspend(minutes: Int?): List<String> {
        val until = if (minutes == null) Store.SUSPEND_FOREVER else System.currentTimeMillis() + minutes * 60_000L
        store.suspendUntil = until
        val log = mutableListOf<String>()
        runCatching { InternetGate.apply(context) }.onFailure { log += "✗ VPN 끄기 실패: ${it.message}" }
        TimeLimits.enforce(context)
        if (minutes != null) SuspendTimer.schedule(context, until)
        log.add(0, "✓ 보호 기능을 " + (if (minutes == null) "다시 켤 때까지" else "${minutes}분 동안") + " 껐습니다")
        log += "- 그대로 유지: 기기 관리자, 문자 명령, 우회 감지"
        log += "- 다시 켜기: 보호자 설정 → 보호 상태 → 다시 켜기, 또는 보호자 앱의 '다시 켜기'"
        return log
    }

    override fun resumeIfExpired() {
        val until = store.suspendUntil
        if (until in 1..System.currentTimeMillis()) runCatching { resume() }
    }

    /** 막을 앱 목록만 정한다. 실제로 닫는 것은 접근성 서비스 (없으면 막지 못함: 상태의 "빠짐=접근성"). */
    override fun setSuspended(desired: Set<String>, previous: Set<String>): Set<String> =
        desired - setOfNotNull(pkg, defaultDialer())

    override fun lockNow(): String {
        if (!dpm.isAdminActive(admin)) return "기기 관리자가 꺼져 있어 화면을 끌 수 없습니다 (자녀 폰의 권한 받기 화면에서 켜 주세요)"
        return runCatching { dpm.lockNow(); "화면 잠금" }.getOrElse { "화면을 끄지 못했습니다: ${it.message}" }
    }

    /** 잠금이 시작되면 화면을 한 번 끈다 (다시 켜면 덮개 화면이 보인다). */
    override fun onLockStarted() { if (dpm.isAdminActive(admin)) runCatching { dpm.lockNow() } }

    override fun openAccounts(minutes: Int) = "가벼운 모드에서는 계정을 막지 않으므로 필요 없습니다. 계정은 Family Link로 관리합니다"
    override fun closeAccountsIfExpired() {}

    /** 필터·규칙을 끄고 기기 관리자를 해제한다 → 앱을 지울 수 있다. */
    override fun release(): List<String> {
        val log = mutableListOf<String>()
        store.mode = Store.MODE_LIGHT_RELEASED // 먼저 바꿔 기기 관리자 해제를 우회 감지로 알리지 않게 한다
        LockScreenActivity.dismiss()
        store.suspendedByUs = emptySet()
        store.deviceLocked = false
        Watchdog.stop(context)
        runCatching { FilterVpnService.running?.shutdown() }.onFailure { log += "VPN 끄기 실패: $it" }
        runCatching { TimeLimits.enforce(context) }
        runCatching { if (dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin) }.onFailure { log += "기기 관리자 해제 실패: $it" }
        RemoteService.update(context)
        log += "✓ 해제됨 (필터·규칙 꺼짐, 기기 관리자 해제). 이제 설정 → 애플리케이션 → KidGuard 에서 지울 수 있습니다"
        return log
    }

    override fun grantRuntimePermissions(): List<String> = emptyList() // 관리 권한이 없어 자동으로 줄 수 없다
    override fun ensureAutoTime() {}
    override fun isInstalled(name: String) = runCatching { context.packageManager.getApplicationInfo(name, 0) }.isSuccess

    private fun defaultDialer(): String? = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
}

/** 가벼운 모드 권한 상태 (권한 받기 화면, 상태 문자, 우회 감지). */
object LightState {
    fun granted(context: Context): Set<LightPermissions.Key> {
        val store = Store.get(context)
        return LightPermissions.Key.entries.filter { k -> runCatching { has(context, store, k) }.getOrDefault(false) }.toSet()
    }

    fun has(context: Context, key: LightPermissions.Key): Boolean = runCatching { has(context, Store.get(context), key) }.getOrDefault(false)

    private fun has(context: Context, store: Store, key: LightPermissions.Key): Boolean = when (key) {
        LightPermissions.Key.SMS -> listOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
            .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        // 인터넷 전체 허용·일시 해제 중에는 꺼져 있는 것이 맞다
        LightPermissions.Key.VPN -> VpnService.prepare(context) == null &&
            (FilterVpnService.running != null || store.isOpen() || store.isSuspended())
        LightPermissions.Key.DEVICE_ADMIN -> context.getSystemService(DevicePolicyManager::class.java).isAdminActive(KidGuardAdminReceiver.component(context))
        LightPermissions.Key.OVERLAY -> Settings.canDrawOverlays(context)
        LightPermissions.Key.USAGE -> UsageReader.hasAccess(context)
        LightPermissions.Key.ACCESSIBILITY -> KidGuardAccessibilityService.isEnabled(context)
        LightPermissions.Key.NOTIFICATIONS -> context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        LightPermissions.Key.BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }
}
