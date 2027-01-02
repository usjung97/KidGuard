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

    /** 화면의 QR 이미지를 읽는다. */
    private fun readQr(v: android.view.View): String? {
        if (v is android.widget.ImageView) {
            val b = (v.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return null
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            val bin = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(b.width, b.height, px)))
            return runCatching { com.google.zxing.qrcode.QRCodeReader().decode(bin, mapOf(com.google.zxing.DecodeHintType.CHARACTER_SET to "UTF-8")).text }.getOrNull()
        }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) readQr(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test fun registrationGuards() {
        configure()
        // 보호 시작 전: 빨간 카드와 상태, 비상 코드 확인 안내
        store.setupStep = 3
        store.masterUnverified = true
        val a = launch()
        org.junit.Assert.assertEquals("보호 시작 전", a.state().short)
        Shot.screen(a, "child-43-home-before-start")
        // 비상 코드 확인: 코드는 쓰이지 않는다
        val (codes, book) = MasterCodes.generate(); store.master = book
        org.junit.Assert.assertNotNull(MasterCodes.match(codes[2], store.master!!))
        org.junit.Assert.assertEquals(8, store.master!!.remaining)
        // 연결 QR에 보호자 번호가 실린다
        store.pendingSecret = Totp.newSecret()
        a.nav.push(a.setupLink(first = true))
        val qr = readQr(a.window.decorView)!!
        org.junit.Assert.assertEquals(listOf("01012345678"), kidguard.core.OtpLink.parse(qr)!!.guardians)
    }

    @Test fun protectionWaitsForParentControl() {
        configure()
        store.setupStep = 3
        val a = launch()
        store.resetLinkCheck()
        a.nav.push(a.setupStart()); Shot.screen(a, "child-44-setup-4-waiting-for-parent")
        org.junit.Assert.assertFalse(store.linkCheck.verified)
        // 보호자 앱의 연결 시험: 인터넷으로 STATUS → 인터넷으로 답장 받음 → LINK OK NET
        Commands.execute(context, kidguard.core.Command.Status, Remote.FROM) {}
        Commands.execute(context, kidguard.core.Command.LinkOk(true), Remote.FROM) {}
        store.linkCheck.let { org.junit.Assert.assertTrue(it.verified && it.netVerified && !it.smsVerified) }
        a.nav.replace(a.setupStart()); Shot.screen(a, "child-45-setup-4-net-only")
        // 문자로도 시험
        Commands.execute(context, kidguard.core.Command.Status, "010-1234-5678") {}
        Commands.execute(context, kidguard.core.Command.LinkOk(false), "010-1234-5678") {}
        org.junit.Assert.assertTrue(store.linkCheck.smsVerified)
        a.nav.replace(a.setupStart()); Shot.screen(a, "child-46-setup-4-control-ok")
        // 새 키로 다시 연결하면 처음부터 다시 확인
        store.pendingSecret = Totp.newSecret()
        store.confirmPending(Totp.code(store.pendingSecret!!, System.currentTimeMillis() / 1000 / Totp.STEP_SECONDS))
        org.junit.Assert.assertFalse(store.linkCheck.verified)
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
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        // 문자 RECOVER: 지금부터 2시간 동안 첫 화면에 새 보호자 앱 연결
        org.junit.Assert.assertTrue(Recovery.request(ctx, "문자").startsWith("연결 복구를 열었습니다"))
        org.junit.Assert.assertEquals(Recovery.Phase.READY, Recovery.phase(ctx))
        val a = launch()
        Shot.screen(a, "child-28-home-recovery-ready")
        org.junit.Assert.assertEquals("연결 복구를 닫았습니다", Recovery.cancel(ctx, "문자"))
        org.junit.Assert.assertEquals(Recovery.Phase.NONE, Recovery.phase(ctx))
    }

    @Test fun perAppSites() {
        configure()
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        SiteEdits.allowForApp(ctx, "kakao.com", "com.kakao.talk")
        SiteEdits.allowForApp(ctx, "kakaocdn.net", "com.kakao.talk")
        SiteEdits.allowForApp(ctx, "youtube.com", "com.google.android.youtube")
        val rules = store.siteRules()
        org.junit.Assert.assertTrue(rules.isAllowed("talk.kakao.com", setOf("com.kakao.talk")))
        org.junit.Assert.assertFalse(rules.isAllowed("www.youtube.com", setOf("com.kakao.talk")))
        // 예전 공통 목록은 그대로
        org.junit.Assert.assertEquals(store.allowlist().all, rules.common.all)
        // 문자 명령
        val r = Commands.execute(ctx, kidguard.core.Command.AppSites(null), "010") {}
        org.junit.Assert.assertTrue(r.contains("com.kakao.talk=kakao.com,kakaocdn.net"))
        Commands.execute(ctx, kidguard.core.Command.AppSites("com.kakao.talk", true), "010") {}
        org.junit.Assert.assertTrue("com.kakao.talk" in store.siteRules().ownOnly)
        val a = launch()
        a.nav.push(a.sitesScreen()); Shot.screen(a, "child-38-sites-per-app")
        a.nav.push(a.appSitesScreen("com.kakao.talk")); Shot.screen(a, "child-37-app-sites")
    }

    @Test fun precheckVerdicts() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        runCatching { shadowOf(ctx.packageManager).removePackage("com.kakao.talk") }
        org.junit.Assert.assertTrue(OwnerPrecheck.run(ctx).accountApps.isEmpty())
        var a = launch()
        a.nav.push(a.ownerGuideScreen()); Shot.screen(a, "child-39-precheck-check")       // 🟡 직접 확인 필요
        a.precheckGoogle = true; a.precheckSamsung = true
        a.nav.refresh(force = true); Shot.screen(a, "child-40-precheck-ok")              // 🟢
        org.robolectric.Shadows.shadowOf(android.accounts.AccountManager.get(ctx)).addAccount(android.accounts.Account("kid@gmail.com", "com.google"))
        a = launch()
        a.nav.push(a.ownerGuideScreen()); Shot.screen(a, "child-41-precheck-blocked")    // 🔴
    }

    @Test fun afterQrRegistration() {
        // QR 등록 직후: 관리 권한 있음, 연결 키·보호자 번호 없음, 보호 시작 전, 사용 시간 권한 없음
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val dpm = ctx.getSystemService(android.app.admin.DevicePolicyManager::class.java)
        shadowOf(dpm).setDeviceOwner(KidGuardAdminReceiver.component(ctx))
        QrSetup.onProvisioned(ctx)
        org.junit.Assert.assertTrue(store.continueSetup)
        // 문자 권한은 관리 권한이 생기자마자 (여러 번 불러도 안전)
        repeat(2) { org.junit.Assert.assertTrue(PolicyManager(ctx).grantRuntimePermissions().none { it.startsWith("✗") }) }
        // 기본 설정이 아직이면 지켜보고, 끝나면 연다
        android.provider.Settings.Secure.putInt(ctx.contentResolver, "user_setup_complete", 0)
        QrSetup.continueToKidGuard(ctx)
        android.provider.Settings.Secure.putInt(ctx.contentResolver, "user_setup_complete", 1)
        SetupWatcher.Receiver().onReceive(ctx, android.content.Intent())
        val started = shadowOf(ctx).nextStartedActivity
        org.junit.Assert.assertEquals(MainActivity::class.java.name, started?.component?.className)
        // 아이콘으로 열어도 (continueSetup 과 상관없이) 처음 설정 1단계로
        store.continueSetup = false
        val a = launch()
        org.junit.Assert.assertEquals("처음 설정", a.nav.current?.title)
        Shot.screen(a, "child-42-after-qr-registration")
    }

    @Test fun oldWaitingRequestsAreMigrated() {
        configure()
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        // 예전 버전: 24시간 뒤 연결 복구 → 지금 바로 열림
        store.recoveryReadyAt = now + 20 * 3_600_000L; store.recoveryUntil = store.recoveryReadyAt + 48 * 3_600_000L; store.recoveryKind = null
        Recovery.migrate(ctx, now)
        org.junit.Assert.assertEquals(Recovery.Phase.READY, Recovery.phase(ctx))
        // 예전 버전: 24시간 뒤 완전 해제 요청 → 지움 (이제 비상 코드로 바로 함)
        store.recoveryReadyAt = now + 20 * 3_600_000L; store.recoveryUntil = store.recoveryReadyAt + 48 * 3_600_000L; store.recoveryKind = "RELEASE"
        Recovery.migrate(ctx, now)
        org.junit.Assert.assertEquals(Recovery.Phase.NONE, Recovery.phase(ctx))
    }

    @Test fun emergencyChoices() {
        configure()
        val a = launch()
        MainActivity.EmergencyAction.entries.forEachIndexed { i, act ->
            a.emergencyAction = act
            a.nav.push(a.emergencyScreen()); Shot.screen(a, "child-23-emergency" + if (i == 0) "" else "-${act.name.lowercase()}"); a.nav.back()
        }
        a.nav.push(a.emergencyNumbersScreen()); Shot.screen(a, "child-36-emergency-new-parent")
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

    @Test fun qrProvisioning() {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        // 1. Android 가 관리 방식을 물으면 Device Owner(기기 전체 관리)로 답한다
        val mode = Robolectric.buildActivity(ProvisioningActivity::class.java,
            android.content.Intent(DevicePolicyManager.ACTION_GET_PROVISIONING_MODE)
                .putIntegerArrayListExtra(DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES,
                    arrayListOf(DevicePolicyManager.PROVISIONING_MODE_MANAGED_PROFILE, DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE)))
            .setup().get()
        val result = shadowOf(mode)
        org.junit.Assert.assertEquals(android.app.Activity.RESULT_OK, result.resultCode)
        org.junit.Assert.assertEquals(DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE,
            result.resultIntent.getIntExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, -1))
        org.junit.Assert.assertTrue(result.resultIntent.getBooleanExtra(DevicePolicyManager.EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED, false))
        org.junit.Assert.assertTrue(mode.isFinishing)

        // 2. 등록 완료 안내 화면 ('계속'을 누르면 기본 설정으로 돌아간다)
        shadowOf(dpm).setDeviceOwner(KidGuardAdminReceiver.component(context))
        val compliance = Robolectric.buildActivity(ProvisioningActivity::class.java,
            android.content.Intent(DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE)).setup().get()
        Shot.screen(compliance, "child-35-qr-provisioned")
        org.junit.Assert.assertTrue(store.continueSetup)
        @Suppress("DEPRECATION") compliance.onBackPressed()
        org.junit.Assert.assertEquals(android.app.Activity.RESULT_OK, shadowOf(compliance).resultCode)

        // 3. 기본 설정이 끝난 뒤 KidGuard 를 열면 처음 설정 1단계가 바로 나온다 (한 번만)
        KidGuardAdminReceiver().onProfileProvisioningComplete(context, android.content.Intent(android.app.admin.DeviceAdminReceiver.ACTION_PROFILE_PROVISIONING_COMPLETE))
        val a = launch()
        org.junit.Assert.assertEquals("처음 설정", a.nav.current?.title)
        org.junit.Assert.assertFalse(store.continueSetup)
        // 다시 열어도 처음 설정이 끝나기 전에는 처음 설정으로 (아이콘으로 열었을 때 바탕화면만 보이지 않게)
        org.junit.Assert.assertEquals("처음 설정", launch().nav.current?.title)
    }

    @Test fun adbRegistrationAlsoJumpsIntoSetup() {
        // adb 로 등록하면 onProfileProvisioningComplete 가 오지 않지만, 관리 권한이 있고 설정 전이면 바로 처음 설정으로
        shadowOf(context.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(KidGuardAdminReceiver.component(context))
        val a = launch()
        org.junit.Assert.assertEquals("처음 설정", a.nav.current?.title)
        a.nav.back()
        org.junit.Assert.assertEquals("KidGuard", a.nav.current?.title) // 뒤로 가면 첫 화면
    }
}
