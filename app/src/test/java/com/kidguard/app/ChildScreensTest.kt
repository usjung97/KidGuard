package com.kidguard.app

import android.app.admin.DevicePolicyManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import kidguard.core.DomainAllowlist
import kidguard.core.MasterCodes
import kidguard.core.Totp
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 자녀 폰 화면 미리보기 이미지를 docs/screenshots 에 만든다. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ko-rKR-w411dp-h891dp-xxhdpi")
class ChildScreensTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val store get() = Store.get(context)

    private fun install(pkg: String, label: String) {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = label }
        })
    }

    private fun configure() {
        store.parentNumbers = listOf("010-1234-5678")
        store.secret = Totp.newSecret()
        store.rulesText = "DEVICE 일-목 23:00-07:00\nDEVICE 금,토 23:30-08:00\nINTERNET 매일 00:00-06:00\n" +
            "APPS com.google.android.youtube 월-금 08:00-16:00\nLIMIT com.google.android.youtube,com.kakao.talk 90"
        store.saveAllowlist(DomainAllowlist(listOf("ebs.co.kr", "ebsi.co.kr", "mathpid.com")))
        store.exemptApps = setOf("com.kbstar.kbbank")
        store.master = MasterCodes.generate().second
        store.reportMinute = 21 * 60
        store.lastDecisionText = "제한 없음"
        shadowOf(context.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(KidGuardAdminReceiver.component(context))
    }

    @Before fun apps() {
        install("com.google.android.youtube", "YouTube")
        install("com.kakao.talk", "카카오톡")
        install("com.kbstar.kbbank", "KB스타뱅킹")
    }

    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).setup().get()

    @Test fun firstRunAndSetup() {
        val a = launch()
        Shot.screen(a, "child-01-home-first-run")
        a.nav.push(a.setupContacts()); Shot.screen(a, "child-02-setup-1-contacts")
        store.parentNumbers = listOf("010-1234-5678")
        store.pendingSecret = Totp.newSecret()
        a.nav.push(a.setupLink(first = true)); Shot.screen(a, "child-03-setup-2-link")
        a.shownCodes = MasterCodes.generate().first
        a.nav.push(a.setupMaster()); Shot.screen(a, "child-04-setup-3-master")
        a.nav.push(a.setupStart()); Shot.screen(a, "child-05-setup-4-start")
    }

    @Test fun configuredScreens() {
        configure()
        val a = launch()
        Shot.screen(a, "child-10-home")
        a.nav.push(a.guardianMenu()); Shot.screen(a, "child-11-guardian-menu")
        val screens = listOf(
            "child-12-protection" to { a.protectionScreen() },
            "child-13-rules" to { a.rulesScreen() },
            "child-14-rule-editor" to { a.ruleEditorScreen() },
            "child-15-sites" to { a.sitesScreen() },
            "child-16-apps" to { a.appsScreen() },
            "child-17-report" to { a.reportScreen() },
            "child-18-connection" to { a.connectionScreen() },
            "child-19-master" to { a.masterScreen() },
            "child-21-mail" to { a.mailScreen(sendShownAfterSave = false) },
            "child-22-advanced" to { a.advancedScreen() },
        )
        screens.forEach { (name, screen) -> a.nav.push(screen()); Shot.screen(a, name); a.nav.back() }
        a.shownCodes = MasterCodes.generate().first
        a.nav.push(a.codesScreen()); Shot.screen(a, "child-20-new-codes"); a.nav.back()
        a.nav.home()
        a.nav.push(a.emergencyScreen()); Shot.screen(a, "child-23-emergency")
    }

    @Test fun suspendedHome() {
        configure()
        store.suspendUntil = System.currentTimeMillis() + 90 * 60_000L
        val a = launch()
        Shot.screen(a, "child-24-home-suspended")
    }

    @Test fun lockScreen() {
        configure()
        store.deviceLocked = true
        store.lastDecisionText = "기기잠금 (1번째 규칙)"
        val a = Robolectric.buildActivity(LockScreenActivity::class.java).setup().get()
        Shot.screen(a, "child-30-lock-screen")
    }
}
