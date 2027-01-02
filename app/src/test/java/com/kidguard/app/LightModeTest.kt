package com.kidguard.app

import android.app.admin.DevicePolicyManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import kidguard.core.Command
import kidguard.core.DomainAllowlist
import kidguard.core.KidStatus
import kidguard.core.LightPermissions
import kidguard.core.MasterCodes
import kidguard.core.Totp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSettings

/** 가벼운 모드 (관리 권한 없이, Family Link와 함께): 동작과 화면 미리보기. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ko-rKR-w411dp-h891dp-xxhdpi")
class LightModeTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val store get() = Store.get(context)
    private val dpm get() = context.getSystemService(DevicePolicyManager::class.java)

    private fun configureLight() {
        store.parentNumbers = listOf("010-1234-5678")
        store.secret = Totp.newSecret()
        store.rulesText = "DEVICE 일-목 23:00-07:00\nDEVICE 금,토 23:30-08:00"
        store.saveAllowlist(DomainAllowlist(listOf("ebs.co.kr", "ebsi.co.kr", "mathpid.com")))
        store.saveNewMaster(MasterCodes.generate().second)
        store.lastDecisionText = "제한 없음"
        store.mode = Store.MODE_LIGHT
        store.setupStep = 4
        shadowOf(context).grantPermissions(android.Manifest.permission.RECEIVE_SMS, android.Manifest.permission.SEND_SMS)
    }

    private fun grant(vararg keys: LightPermissions.Key) = keys.forEach { k ->
        when (k) {
            LightPermissions.Key.DEVICE_ADMIN -> shadowOf(dpm).setActiveAdmin(KidGuardAdminReceiver.component(context))
            LightPermissions.Key.OVERLAY -> ShadowSettings.setCanDrawOverlays(true)
            LightPermissions.Key.ACCESSIBILITY -> Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                KidGuardAccessibilityService.component(context).flattenToString())
            LightPermissions.Key.USAGE -> shadowOf(context.getSystemService(android.app.AppOpsManager::class.java))
                .setMode(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName, android.app.AppOpsManager.MODE_ALLOWED)
            LightPermissions.Key.BATTERY -> shadowOf(context.getSystemService(android.os.PowerManager::class.java)).setIgnoringBatteryOptimizations(context.packageName, true)
            LightPermissions.Key.VPN -> {
                org.robolectric.shadows.ShadowVpnService.setPrepareResult(null) // VPN 연결 허용함
                if (FilterVpnService.running == null) Robolectric.buildService(FilterVpnService::class.java).create()
            }
            else -> {}
        }
    }

    private fun grantAll() = grant(*LightPermissions.Key.entries.toTypedArray())

    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).setup().get()

    @Test fun modeChoiceAndSetup() {
        // 관리 권한이 없으면 처음 설정이 먼저 모드를 묻는다
        val a = launch()
        assertFalse(a.policy.isActive)
        a.resumeSetup()
        Shot.screen(a, "child-47-mode-choice")
        // 가벼운 모드를 고르면 처음 설정 1단계로
        store.mode = Store.MODE_LIGHT
        assertTrue(Protection.of(context) is LightProtection)
        // 4단계: 권한 받기 (문자·기기 관리자만 켠 상태: 빠진 것은 빨간색)
        store.parentNumbers = listOf("010-1234-5678"); store.secret = Totp.newSecret(); store.setupStep = 3
        shadowOf(context).grantPermissions(android.Manifest.permission.RECEIVE_SMS, android.Manifest.permission.SEND_SMS)
        grant(LightPermissions.Key.DEVICE_ADMIN)
        a.nav.home(); a.nav.push(a.setupStart())
        Shot.screen(a, "child-48-setup-4-light-permissions")
    }

    @Test fun homeAndPermissions() {
        configureLight()
        grant(LightPermissions.Key.OVERLAY, LightPermissions.Key.VPN, LightPermissions.Key.BATTERY)
        val a = launch()
        assertEquals("권한 빠짐", a.state().short) // 기기 관리자가 없다
        Shot.screen(a, "child-49-home-light-missing")
        a.nav.push(a.lightPermissionsScreen()); Shot.screen(a, "child-50-light-permissions")
        grantAll()
        a.nav.home(); a.nav.refresh(force = true)
        assertEquals("보호 중", a.state().short)
        Shot.screen(a, "child-51-home-light")
        a.nav.push(a.guardianMenu()); Shot.screen(a, "child-52-guardian-menu-light")
        a.nav.push(a.modeScreen()); Shot.screen(a, "child-53-mode-light"); a.nav.back()
        a.nav.push(a.protectionScreen()); Shot.screen(a, "child-54-protection-light"); a.nav.back()
        a.nav.push(a.appsScreen()); Shot.screen(a, "child-55-apps-light")
    }

    @Test fun commandsFollowTheMode() {
        configureLight()
        assertTrue(Protection.of(context) is LightProtection)
        // 관리 권한이 필요한 명령은 거절
        val accounts = Commands.execute(context, Command.Accounts(10), "010-1234-5678") {}
        assertTrue(accounts, accounts.startsWith("가벼운 모드에서는 할 수 없습니다"))
        // 기기 관리자가 없으면 화면 끄기를 못 한다고 답한다
        assertTrue(Commands.execute(context, Command.Lock, "010-1234-5678") {}.contains("기기 관리자가 꺼져"))
        // 원격 제어는 그대로
        assertEquals("OK 30분", Commands.execute(context, Command.OpenInternet(30), "010-1234-5678") {})
        // 접근성이 없으면 앱 시간 규칙이 동작하지 않는다고 덧붙인다
        val rule = Commands.execute(context, Command.RuleAdd("LIMIT com.google.android.youtube 60"), "010-1234-5678") {}
        assertTrue(rule, rule.contains("⚠️ 가벼운 모드") && rule.contains("접근성"))
        // 지금 잠그기: 잠금 상태가 되고, 앱 막기 목록은 접근성 서비스가 읽는다
        grantAll()
        Commands.execute(context, Command.Pause(30), "010-1234-5678") {}
        assertTrue(store.deviceLocked)
        Commands.execute(context, Command.Pause(0), "010-1234-5678") {}
        assertFalse(store.deviceLocked)
        // 상태 문자에 모드와 빠진 권한
        val status = StatusReport.text(context)
        val parsed = KidStatus.parse(status)!!
        assertTrue(status, parsed.isLight && parsed.missing == emptyList<LightPermissions.Key>())
        // 관리 권한이 있으면 가벼운 모드를 골랐어도 강한 모드 (지금까지와 같음)
        shadowOf(dpm).setDeviceOwner(KidGuardAdminReceiver.component(context))
        assertTrue(Protection.of(context) is OwnerProtection)
        assertFalse(Commands.execute(context, Command.Accounts(0), "010-1234-5678") {}.startsWith("가벼운 모드"))
        assertFalse(StatusReport.text(context).contains("모드="))
    }

    @Test fun watchdogAlertsOnce() {
        configureLight()
        grantAll()
        Watchdog.start(context)
        // 자녀가 설정에서 접근성을 끔 → 보호자에게 알림 (받은 명령 기록에도 남음)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        Watchdog.check(context)
        val alerts = { store.commandLog().filter { it.text == "우회 감지" } }
        assertEquals(1, alerts().size)
        assertTrue(alerts().last().result, alerts().last().result.contains("접근성"))
        Watchdog.check(context) // 같은 상태는 다시 알리지 않는다
        assertEquals(1, alerts().size)
        // VPN 끊김
        Watchdog.onVpnRevoked(context)
        assertEquals(2, alerts().size)
        assertTrue(alerts().last().result.contains("VPN 연결이 꺼졌습니다"))
        // 기기 관리자 해제 시도: 마지막 알림
        Watchdog.onAdminDisableRequested(context)
        assertTrue(alerts().map { it.result }.toString(), alerts().last().result.contains("삭제 직전"))
        // 처음 설정 중에는 알리지 않는다
        store.setupStep = 2
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, KidGuardAccessibilityService.component(context).flattenToString())
        Watchdog.check(context)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        Watchdog.check(context)
        assertEquals(3, alerts().size)
    }

    @Test fun releaseTurnsEverythingOff() {
        configureLight()
        grantAll()
        val log = Protection.of(context).release()
        assertTrue(log.last(), log.last().startsWith("✓ 해제됨"))
        assertEquals(Store.MODE_LIGHT_RELEASED, store.mode)
        assertFalse(Protection.of(context).isActive)
        assertFalse(store.deviceLocked)
        // 해제 뒤에는 기기 관리자를 끄는 것을 우회로 알리지 않는다
        val before = store.commandLog().size
        Watchdog.onAdminDisabled(context)
        assertEquals(before, store.commandLog().size)
    }
}
