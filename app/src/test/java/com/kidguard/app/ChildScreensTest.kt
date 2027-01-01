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
        shadowOf(context).grantPermissions(android.Manifest.permission.RECEIVE_SMS, android.Manifest.permission.SEND_SMS)
        Robolectric.buildService(FilterVpnService::class.java).create() // 사이트 필터가 동작 중인 상태로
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
            "child-19-master" to { a.masterScreen() },
            "child-21-mail" to { a.mailScreen(sendShownAfterSave = false) },
            "child-22-advanced" to { a.advancedScreen() },
        )
        screens.forEach { (name, screen) -> a.nav.push(screen()); Shot.screen(a, name); a.nav.back() }
        a.shownCodes = MasterCodes.generate().first
        a.nav.push(a.codesScreen()); Shot.screen(a, "child-20-new-codes")
        a.nav.push(a.codesQrScreen()); Shot.screen(a, "child-31-codes-qr"); a.nav.back(); a.nav.back()
        a.nav.home()
        a.nav.push(a.emergencyScreen()); Shot.screen(a, "child-23-emergency")
    }

    @Test fun needsOwnerAndSms() {
        // 연결은 했지만 관리 권한 등록 전, 문자 권한도 없는 상태 (실제로 겪은 상황)
        store.parentNumbers = listOf("010-1234-5678")
        store.secret = Totp.newSecret()
        store.addCommandLog(Store.CommandEntry(System.currentTimeMillis() - 3 * 60_000, "010-1234-5678", "KG ●●●●●● STATUS", "실행: 상태", true))
        // 카카오톡이 설치된 폰: 등록 전 점검에 경고가 나와야 한다
        shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.kakao.talk"; applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.kakao.talk" }
        })
        val a = launch()
        Shot.screen(a, "child-06-home-needs-setup")
        a.nav.push(a.ownerGuideScreen()); Shot.screen(a, "child-07-owner-guide")
    }

    @Test fun guardianExtras() {
        configure()
        val now = System.currentTimeMillis()
        listOf(
            Store.CommandEntry(now - 50 * 60_000, "01099998888", "KG ●●●●●● OPEN 30", "무시: 등록된 보호자 번호가 아님", false),
            Store.CommandEntry(now - 20 * 60_000, "010-1234-5678", "KG ●●●●●● STATUS", "코드가 맞지 않습니다 (이미 쓴 코드이거나 시간이 지남). 새 코드로 보내 주세요", false),
            Store.CommandEntry(now - 19 * 60_000, "010-1234-5678", "KG ●●●●●● STATUS", "실행: 상태를 답장했습니다", true),
            Store.CommandEntry(now - 5 * 60_000, "010-1234-5678", "KG OPEN 30", "실행: OK 30분", true),
        ).forEach { store.addCommandLog(it) }
        val a = launch()
        a.nav.push(a.connectionScreen()); Shot.screen(a, "child-18-connection")
        a.nav.push(a.shareKeyScreen()); Shot.screen(a, "child-25-share-key"); a.nav.back(); a.nav.back()
        a.nav.push(a.commandLogScreen()); Shot.screen(a, "child-26-command-log"); a.nav.back()
        a.updateLatest = kidguard.core.UpdateManifest.parse("tag=v0.5-poc\nversionName=0.5-poc\nversionCode=99\n" +
            "child.file=kidguard-child-v0.5-poc.apk\nchild.sha256=${"a".repeat(64)}\nparent.file=kidguard-parent-v0.5-poc.apk\nparent.sha256=${"a".repeat(64)}")
        a.nav.push(a.updateScreen()); Shot.screen(a, "child-29-update")
    }

    @Test fun recovery() {
        configure()
        val now = System.currentTimeMillis()
        store.recoveryReadyAt = now + 20 * 3_600_000L
        store.recoveryUntil = store.recoveryReadyAt + Recovery.WINDOW_MS
        var a = launch()
        Shot.screen(a, "child-27-home-recovery-waiting")
        store.recoveryReadyAt = now - 60_000
        a = launch()
        Shot.screen(a, "child-28-home-recovery-ready")
    }

    @Test fun masterRelease() {
        configure()
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val release = kidguard.core.RecoveryWindow.Kind.RELEASE
        org.junit.Assert.assertTrue(Recovery.request(ctx, "자녀 폰 화면", release).startsWith("완전 해제를 요청했습니다"))
        org.junit.Assert.assertEquals(Recovery.Phase.WAITING, Recovery.phase(ctx))
        org.junit.Assert.assertEquals(release, Recovery.kind(ctx))
        // 한 번에 하나만: 연결 복구는 거절, 기다리는 동안 해제도 안 됨
        org.junit.Assert.assertTrue(Recovery.request(ctx, "문자").contains("한 번에 하나만"))
        org.junit.Assert.assertTrue(Recovery.release(ctx).single().startsWith("✗"))
        var a = launch()
        Shot.screen(a, "child-33-home-release-waiting")
        // 24시간이 지나면 첫 화면에 완전 해제 카드
        store.recoveryReadyAt = System.currentTimeMillis() - 60_000
        a = launch()
        Shot.screen(a, "child-34-home-release-ready")
        org.junit.Assert.assertTrue(texts(a.window.decorView).contains("완전 해제"))
        // RECOVER CANCEL 과 같은 취소 경로로 함께 취소된다
        org.junit.Assert.assertEquals("완전 해제 요청을 취소했습니다", Recovery.cancel(ctx, "문자"))
        org.junit.Assert.assertEquals(Recovery.Phase.NONE, Recovery.phase(ctx))
        // 예전 버전에서 저장된 요청(종류 없음)은 연결 복구
        store.recoveryReadyAt = System.currentTimeMillis() - 60_000
        store.recoveryUntil = store.recoveryReadyAt + Recovery.WINDOW_MS
        org.junit.Assert.assertEquals(kidguard.core.RecoveryWindow.Kind.LINK, Recovery.kind(ctx))
        org.junit.Assert.assertTrue(Recovery.release(ctx).single().startsWith("✗"))
    }

    private fun texts(v: android.view.View): String = when (v) {
        is android.widget.TextView -> v.text.toString() + "\n"
        is android.view.ViewGroup -> (0 until v.childCount).joinToString("") { texts(v.getChildAt(it)) }
        else -> ""
    }

    @Test fun screenFollowsChangesWhileOpen() {
        configure()
        store.suspendUntil = System.currentTimeMillis() + 90 * 60_000L
        val a = launch()
        val root = a.window.decorView
        org.junit.Assert.assertTrue("일시 해제" in texts(root))
        // 보호자가 문자로 "다시 켜기"를 보낸 것처럼: 앱을 다시 열지 않아도 화면이 바뀌어야 한다
        store.suspendUntil = 0
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        org.junit.Assert.assertFalse(texts(root), "일시 해제" in texts(root))
        // 시간이 지나 끝나는 경우도 주기적으로 다시 그린다
        store.suspendUntil = System.currentTimeMillis() + 60_000L
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        org.junit.Assert.assertTrue("일시 해제" in texts(root))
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

    @Test fun lockScreenPaused() {
        configure()
        store.deviceLocked = true
        store.pauseUntil = System.currentTimeMillis() + 60_000L
        store.lastDecisionText = "기기잠금, 인터넷차단 (보호자가 잠금 (10:01까지))"
        val a = Robolectric.buildActivity(LockScreenActivity::class.java).setup().get()
        Shot.screen(a, "child-32-lock-screen-paused")
    }
}
