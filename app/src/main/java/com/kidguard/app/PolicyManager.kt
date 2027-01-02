package com.kidguard.app

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.telecom.TelecomManager
import android.util.Log

/**
 * Android Enterprise(Device Owner) 표준 API로 거는 정책.
 * Knox 전용 정책은 KnoxPolicy.kt 참고 (Knox SDK와 라이선스가 필요해 이 검증에는 넣지 않았다).
 */
class PolicyManager(private val context: Context) {
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = KidGuardAdminReceiver.component(context)
    private val pkg = context.packageName

    val isDeviceOwner: Boolean get() = dpm.isDeviceOwnerApp(pkg)

    /** 일시 해제 중에도 유지하는 제한: 이 앱 자체를 지키는 것들. */
    private val KEEP_WHILE_SUSPENDED = setOf(
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_APPS_CONTROL,
    )

    /** 우회 경로를 막는 사용자 제한. 이름 → 설명. */
    private val restrictions: Map<String, String> = buildMap {
        put(UserManager.DISALLOW_FACTORY_RESET, "설정에서 초기화")
        put(UserManager.DISALLOW_SAFE_BOOT, "안전 모드")
        put(UserManager.DISALLOW_ADD_USER, "사용자 추가")
        put(UserManager.DISALLOW_ADD_MANAGED_PROFILE, "업무 프로필(Secure Folder 등)")
        put(UserManager.DISALLOW_DEBUGGING_FEATURES, "개발자 옵션/USB 디버깅")
        put(UserManager.DISALLOW_CONFIG_VPN, "다른 VPN 설정")
        put(UserManager.DISALLOW_CONFIG_PRIVATE_DNS, "프라이빗 DNS")
        put(UserManager.DISALLOW_CONFIG_TETHERING, "핫스팟/테더링")
        put(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, "출처 모를 앱 설치")
        put(UserManager.DISALLOW_MODIFY_ACCOUNTS, "계정 추가/삭제")
        put(UserManager.DISALLOW_CONFIG_DATE_TIME, "날짜/시간 변경")
        put(UserManager.DISALLOW_USB_FILE_TRANSFER, "USB 파일 전송")
        put(UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA, "SD카드/USB 저장장치")
        put(UserManager.DISALLOW_APPS_CONTROL, "앱 강제중지/데이터 삭제")
        if (Build.VERSION.SDK_INT >= 34) put("no_add_clone_profile", "앱 복제(듀얼 메신저)")
        if (Build.VERSION.SDK_INT >= 35) put("no_add_private_profile", "비밀 공간(Private space)")
    }

    /**
     * 예전 버전에서 걸었지만 이제는 풀어 두는 제한. 이미 걸린 폰에서도 "정책 적용" 때 풀린다.
     *  - 비행기 모드: 자녀가 조작할 수 있게 함 (켜 두면 그동안 부모 문자는 받지 못함)
     */
    private val retiredRestrictions: Map<String, String> = mapOf(
        UserManager.DISALLOW_AIRPLANE_MODE to "비행기 모드 (자녀가 조작 가능)",
    )

    /** 정책을 하나씩 적용하고 결과를 사람이 읽을 수 있게 돌려준다. */
    /**
     * 문자·전화 상태·알림 권한을 묻지 않고 준다 (Device Owner). 관리 권한이 생기는 즉시 부른다:
     * 관리자 등록, QR 등록 완료, 앱 시작, 처음 설정 1단계. 처음 설정 2단계의 연결 시험이 문자로도 되게 하려면
     * 4단계 '보호 시작'보다 먼저 있어야 한다. 여러 번 불러도 된다. 결과 줄(✓/✗)을 돌려준다.
     */
    private fun forceAutoTime() {
        if (Build.VERSION.SDK_INT >= 30) {
            dpm.setAutoTimeEnabled(admin, true)
            dpm.setAutoTimeZoneEnabled(admin, true)
        } else {
            @Suppress("DEPRECATION") dpm.setAutoTimeRequired(admin, true)
        }
    }

    /** 처음 설정 2단계: 6자리 코드는 시각으로 만들므로 연결 전에 자동 시간을 켠다. 실패해도 조용히 넘어간다. */
    fun ensureAutoTime() { runCatching { forceAutoTime() } }

    fun grantRuntimePermissions(): List<String> {
        if (!isDeviceOwner) return emptyList()
        val perms = buildList {
            add(Manifest.permission.RECEIVE_SMS)
            add(Manifest.permission.SEND_SMS)
            // 유심·번호가 바뀐 것을 알아채고 상태에 자기 번호를 싣는다 (SimWatch)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.READ_PHONE_NUMBERS)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return perms.map { p ->
            val label = "권한 자동 허용: ${p.substringAfterLast('.')}"
            runCatching { dpm.setPermissionGrantState(admin, pkg, p, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) }
                .fold({ if (it) "✓ $label" else "✗ $label: 거부됨" }, { "✗ $label: ${it.javaClass.simpleName} ${it.message}" })
        }
    }

    fun applyBaseline(): List<String> {
        if (!isDeviceOwner) return listOf(
            "✗ 관리 권한(Device Owner)이 없어 보호를 시작할 수 없습니다",
            "첫 화면의 '관리 권한 등록 방법'을 따라 PC에서 등록한 뒤 다시 눌러 주세요.",
            "가장 흔한 원인: 휴대폰에 Google·삼성 계정이나 앱 계정(카카오톡 등)이 남아 있어 등록 명령이 실패한 것입니다",
            "→ '관리 권한 등록 방법'의 등록 전 점검을 보세요 (초록색이어도 Google·삼성 계정은 직접 확인)",
        )
        val log = mutableListOf<String>()
        // 정책 적용은 곧 "다시 켜기"이기도 하다: 일시 해제 중이면 끝낸다.
        if (Store.get(context).isSuspended()) log += "- 일시 해제를 끝내고 보호 기능을 다시 켭니다"
        Store.get(context).suspendUntil = 0
        fun step(label: String, block: () -> Unit) {
            log += try { block(); "✓ $label" } catch (e: Exception) { "✗ $label: ${e.javaClass.simpleName} ${e.message}" }
        }

        val accountsOpen = Store.get(context).accountsUntil > System.currentTimeMillis()
        restrictions.forEach { (key, label) ->
            if (key == UserManager.DISALLOW_MODIFY_ACCOUNTS && accountsOpen) log += "- 계정 추가: 허용 시간 중이라 나중에 막음"
            else step("제한: $label") { dpm.addUserRestriction(admin, key) }
        }
        retiredRestrictions.forEach { (key, label) -> step("제한 풀기: $label") { dpm.clearUserRestriction(admin, key) } }
        step("이 앱 삭제 차단") { dpm.setUninstallBlocked(admin, pkg, true) }

        step("자동 시간/시간대 강제 (시계 조작 방지)") { forceAutoTime() }

        log += grantRuntimePermissions()
        // 보호를 잠시 끈 동안 도는 "보호자 연결" 서비스를 알림·작업 관리자에서 멈추지 못하게 한다 (Android 11+)
        if (Build.VERSION.SDK_INT >= 30) step("KidGuard 중지 막기") { dpm.setUserControlDisabledPackages(admin, listOf(pkg)) }

        val dialer = defaultDialer()
        step("잠금 화면에서 전화 허용 (${dialer ?: "전화 앱 못 찾음"})") {
            dpm.setLockTaskPackages(admin, listOfNotNull(pkg, dialer).toTypedArray())
            // 키오스크 중에도 전원 메뉴(끄기)와 기본 잠금화면은 유지
            dpm.setLockTaskFeatures(
                admin,
                DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS or DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD,
            )
        }
        step("사용 정보 접근 권한 (LIMIT 규칙용): ${if (UsageReader.hasAccess(context)) "있음" else "없음 → 설정 화면에서 켜 주세요"}") {}
        step("VPN 적용") { InternetGate.apply(context) }
        step("시간제한 적용: ${TimeLimits.describe(TimeLimits.enforce(context))}") {}
        StatusReport.scheduleDaily(context)
        return log
    }

    /**
     * 보호 기능 일시 해제. 관리 권한(Device Owner)과 앱 보호(삭제·강제중지·초기화·안전 모드 차단)는 그대로 두고,
     * 나머지 제한·VPN 필터·시간제한을 끈다. [resume] 이나 "정책 적용"으로 되돌린다.
     * @param minutes null 이면 다시 켤 때까지
     */
    fun suspend(minutes: Int?): List<String> {
        if (!isDeviceOwner) return listOf("✗ Device Owner가 아님")
        val store = Store.get(context)
        val until = if (minutes == null) Store.SUSPEND_FOREVER else System.currentTimeMillis() + minutes * 60_000L
        store.suspendUntil = until
        val log = mutableListOf<String>()
        restrictions.keys.filter { it !in KEEP_WHILE_SUSPENDED }.forEach { key ->
            runCatching { dpm.clearUserRestriction(admin, key) }.onFailure { log += "✗ 제한 풀기 실패: $key" }
        }
        runCatching { InternetGate.apply(context) }.onFailure { log += "✗ VPN 끄기 실패: ${it.message}" }
        TimeLimits.enforce(context)
        if (minutes != null) SuspendTimer.schedule(context, until)
        log.add(0, "✓ 보호 기능을 " + (if (minutes == null) "다시 켤 때까지" else "${minutes}분 동안") + " 껐습니다")
        log += "- 그대로 유지: 관리 권한, 앱 삭제·강제중지 차단, 초기화·안전 모드 차단, 문자 명령"
        log += "- 다시 켜기: 보호자 설정 → 보호 상태 → 다시 켜기, 또는 보호자 앱의 '다시 켜기'"
        return log
    }

    /** 일시 해제를 끝내고 모든 보호 기능을 다시 켠다. */
    fun resume(): List<String> = applyBaseline()

    /** 일시 해제 시간이 지났으면 다시 켠다 (알람, 부팅 때). */
    fun resumeIfExpired() {
        val until = Store.get(context).suspendUntil
        if (until in 1..System.currentTimeMillis()) runCatching { resume() }
    }

    /** Always-on VPN 지정. null 이면 해제. */
    fun setAlwaysOnVpn(enabled: Boolean, lockdown: Boolean) {
        // 락다운이어도 이 앱은 VPN 밖 통신을 허용 (VPN에서 빠진 앱은 락다운 허용 목록에 있어야 통신 가능)
        // 필터 제외 앱도 락다운 중 통신할 수 있어야 한다. 설치된 앱만 넘긴다.
        val allow = if (enabled) (setOf(pkg) + Store.get(context).exemptApps.filter { isInstalled(it) }) else emptySet()
        dpm.setAlwaysOnVpnPackage(admin, if (enabled) pkg else null, lockdown, allow)
    }

    /**
     * 앱 정지 상태를 [desired] 로 맞춘다. 이 앱과 전화 앱은 정지하지 않는다.
     * @return 실제로 정지된 앱 목록 (다음 호출의 [previous] 로 넘긴다)
     */
    fun setSuspended(desired: Set<String>, previous: Set<String>): Set<String> {
        if (!isDeviceOwner) return emptySet()
        val protected = setOfNotNull(pkg, defaultDialer())
        val want = desired - protected
        val toRelease = (previous - want).toTypedArray()
        if (toRelease.isNotEmpty()) runCatching { dpm.setPackagesSuspended(admin, toRelease, false) }
        val failed = runCatching { dpm.setPackagesSuspended(admin, want.toTypedArray(), true).toSet() }
            .getOrElse { Log.w("KidGuard", "suspend failed: $it"); want }
        if (failed.isNotEmpty()) Log.w("KidGuard", "could not suspend (설치 안 됨 또는 필수 앱): $failed")
        return want - failed
    }

    fun isInstalled(name: String) = runCatching { context.packageManager.getApplicationInfo(name, 0) }.isSuccess

    /**
     * n분 동안 계정 추가·삭제를 허용한다 (삼성페이용 삼성 계정 등록). 시간이 지나면 다시 막는다.
     * 0 이면 바로 막는다.
     */
    fun openAccounts(minutes: Int): String {
        if (!isDeviceOwner) return "✗ Device Owner가 아니라서 계정 제한이 없습니다"
        val store = Store.get(context)
        if (minutes <= 0) {
            store.accountsUntil = 0
            dpm.addUserRestriction(admin, UserManager.DISALLOW_MODIFY_ACCOUNTS)
            return "✓ 계정 추가를 다시 막았습니다"
        }
        store.accountsUntil = System.currentTimeMillis() + minutes * 60_000L
        dpm.clearUserRestriction(admin, UserManager.DISALLOW_MODIFY_ACCOUNTS)
        AccountTimer.schedule(context, store.accountsUntil)
        return "✓ ${minutes}분 동안 계정 추가를 허용합니다 (설정 → 계정 및 백업 → 계정 관리)"
    }

    /** 계정 허용 시간이 지났으면 다시 막는다 (알람, 부팅 때). */
    fun closeAccountsIfExpired() {
        val store = Store.get(context)
        if (store.accountsUntil in 1..System.currentTimeMillis()) runCatching { openAccounts(0) }
    }

    fun lockNow() = dpm.lockNow()

    private fun defaultDialer(): String? = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage

    /** 기술 검증 중 기기를 되돌리는 비상 탈출구: 모든 제한과 Device Owner를 해제한다. */
    fun release(): List<String> {
        val log = mutableListOf<String>()
        val store = Store.get(context)
        LockScreenActivity.dismiss()
        runCatching { setSuspended(emptySet(), store.suspendedByUs); store.suspendedByUs = emptySet() }
        runCatching { dpm.setLockTaskPackages(admin, emptyArray()) }
        runCatching { setAlwaysOnVpn(false, false) }.onFailure { log += "VPN 해제 실패: $it" }
        (restrictions.keys + retiredRestrictions.keys).forEach { key -> runCatching { dpm.clearUserRestriction(admin, key) } }
        runCatching { dpm.setUninstallBlocked(admin, pkg, false) }
        @Suppress("DEPRECATION")
        runCatching { dpm.clearDeviceOwnerApp(pkg) }.onFailure { log += "Device Owner 해제 실패: $it" }
        RemoteService.update(context) // 관리 권한이 없으면 멈춘다
        log += if (isDeviceOwner) "✗ 아직 Device Owner" else "✓ 해제됨. 이제 앱을 지울 수 있습니다"
        return log
    }
}
