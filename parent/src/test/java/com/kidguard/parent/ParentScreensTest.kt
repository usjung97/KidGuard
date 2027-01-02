package com.kidguard.parent

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import kidguard.core.Totp
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 보호자 폰 화면 미리보기 이미지를 docs/screenshots 에 만든다. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ko-rKR-w411dp-h891dp-xxhdpi")
class ParentScreensTest {
    private val SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val store get() = ParentStore.get(app)

    @Before fun permissions() {
        shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
    }

    private fun configure() {
        val now = System.currentTimeMillis()
        store.kidNumber = "010-9876-5432"
        store.secret = Totp.newSecret()
        store.lastStatusText = "[KidGuard] STATUS: [KidGuard] 폰시각 ${java.text.SimpleDateFormat("HH:mm").format(java.util.Date(now - 5 * 60_000))} | " +
            "DO=예 | VPN=켜짐 | 마스터키 7개 | 지금: 제한 없음 | 사용량: youtube+talk 35/90분"
        store.lastStatusAt = now - 5 * 60_000
        store.saveReply("RULES", "1) DEVICE 일-목 23:00-07:00\n2) DEVICE 금,토 23:30-08:00\n3) INTERNET 매일 00:00-06:00\n" +
            "4) APPS com.google.android.youtube 월-금 08:00-16:00\n5) LIMIT com.google.android.youtube,com.kakao.talk 90", now - 60_000)
        store.saveReply("SITES", "ebs.co.kr, ebsi.co.kr, mathpid.com", now - 60_000)
        store.saveReply("EXEMPTS", "KB스타뱅킹=com.kbstar.kbbank", now - 60_000)
        store.saveReply("APPLIST", "YouTube=com.google.android.youtube\n카카오톡=com.kakao.talk\nKB스타뱅킹=com.kbstar.kbbank\n삼성 월렛=com.samsung.android.spay", now - 60_000)
        store.saveReply("BLOCKED", "youtube.com (12)\ni.ytimg.com (4)\ngoogleads.g.doubleclick.net (2)", now - 60_000)
        store.addLog(ParentStore.Entry(now - 70_000, true, "KG 123456 STATUS"))
        store.addLog(ParentStore.Entry(now - 60_000, false, store.lastStatusText))
        store.addLog(ParentStore.Entry(now - 30_000, true, "KG OPEN 30"))
        store.addLog(ParentStore.Entry(now - 20_000, false, "[KidGuard] OPEN: OK 30분"))
    }

    private fun launch() = Robolectric.buildActivity(MainActivity::class.java).setup().get()

    @Test fun firstRun() {
        val a = launch()
        Shot.screen(a, "parent-01-home-first-run")
        a.startLink(); Shot.screen(a, "parent-02-connect-1-qr")
        store.kidNumber = "010-9876-5432"
        store.pendingSecret = Totp.newSecret()
        a.nav.push(a.onboardConfirm()); Shot.screen(a, "parent-02-connect-4-code")
    }

    @Test fun screens() {
        configure()
        val a = launch()
        Shot.screen(a, "parent-10-home")
        listOf(
            "parent-11-rules" to { a.rulesScreen() },
            "parent-12-rule-editor" to { a.ruleEditorScreen() },
            "parent-13-sites" to { a.sitesScreen() },
            "parent-14-apps" to { a.appsScreen() },
            "parent-15-suspend" to { a.suspendScreen() },
            "parent-16-report" to { a.reportScreen() },
            "parent-17-master" to { a.masterScreen() },
            "parent-18-code" to { a.codeScreen() },
            "parent-19-history" to { a.historyScreen() },
            "parent-20-connection" to { a.connectionScreen() },
            "parent-21-advanced" to { a.advancedScreen() },
            "parent-28-ring" to { a.ringScreen() },
        ).forEach { (name, screen) -> a.nav.push(screen()); Shot.screen(a, name); a.nav.back() }
    }

    @Test fun suspendResult() {
        configure()
        val a = launch()
        // 잠시 끄기 답장이 오면 '지금 상태 확인' 없이도 그 화면에 바로 보인다
        a.nav.push(a.suspendScreen())
        Link.onReply(app, "[KidGuard] SUSPEND: ✓ 보호 기능을 30분 동안 껐습니다")
        org.junit.Assert.assertEquals(true, a.protection()?.suspended)
        a.nav.refresh(force = true); Shot.screen(a, "parent-32-suspend-off")
        Link.onReply(app, "[KidGuard] RESUME: 보호 기능을 다시 켰습니다")
        org.junit.Assert.assertEquals(false, a.protection()?.suspended)
        a.nav.refresh(force = true); Shot.screen(a, "parent-33-suspend-on")
    }

    @Test fun twoKids() {
        configure() // 예전 버전(한 명)과 같은 저장소 = 첫 자녀
        val first = Kids.current(app)
        org.junit.Assert.assertEquals(Kids.FIRST, first)
        store.kidName = "첫째"
        val second = Kids.add(app)
        val s2 = ParentStore.forKid(app, second)
        s2.kidName = "둘째"; s2.kidNumber = "010-5555-6666"; s2.secret = Totp.newSecret()
        s2.lastStatusText = "[KidGuard] 폰시각 ${java.text.SimpleDateFormat("HH:mm").format(java.util.Date())} | DO=예 | VPN=꺼짐 | 일시해제 다시 켤 때까지"; s2.lastStatusAt = System.currentTimeMillis()
        // 각자 따로 저장: 첫째의 기록·번호는 그대로
        org.junit.Assert.assertEquals("010-9876-5432", ParentStore.forKid(app, first).kidNumber)
        org.junit.Assert.assertTrue(s2.log().isEmpty())
        // 문자·인터넷 답장은 그 자녀에게 들어간다
        Link.onReply(app, "[KidGuard] OPEN: OK 15분", kidId = first)
        org.junit.Assert.assertTrue(ParentStore.forKid(app, first).log().last().text.contains("OK 15분"))
        org.junit.Assert.assertTrue(s2.log().isEmpty())
        org.junit.Assert.assertEquals(second, kidguard.core.KidDirectory.bySender(Kids.directory(app), "01055556666")?.id)
        val a = launch()
        Shot.screen(a, "parent-34-home-two-kids")
        Kids.select(app, first)
        a.nav.setRoot(a.homeScreen()); Shot.screen(a, "parent-35-home-two-kids-first")
        a.nav.push(a.connectionScreen()); Shot.screen(a, "parent-36-connection-kids")
        // 자녀 지우기: 남은 자녀로 돌아간다
        Kids.remove(app, second)
        org.junit.Assert.assertEquals(listOf(Kids.FIRST), Kids.ids(app))
        org.junit.Assert.assertEquals("첫째", store.kidName)
    }

    @Test fun changedKidNumber() {
        configure()
        // 새 번호에서 온, 연결 키 꼬리표가 붙은 문자 → 그 자녀의 답장으로 받고 바꾸기를 권한다
        val body = kidguard.core.SmsTag.append(store.secret!!, "[KidGuard] 알림: 자녀 폰 유심/번호가 바뀌었습니다 (새 번호: 010-2222-3333)")
        Link.onSms(app, "+821022223333", body)
        org.junit.Assert.assertEquals("+821022223333", store.suggestedNumber)
        org.junit.Assert.assertFalse(store.log().last().text.contains("~"))
        // 꼬리표가 없거나 틀린 문자는 무시
        val before = store.log().size
        Link.onSms(app, "01077778888", "[KidGuard] STATUS: 가짜")
        org.junit.Assert.assertEquals(before, store.log().size)
        val a = launch()
        Shot.screen(a, "parent-08-home-number-changed")
        a.nav.push(a.parentNumberScreen()); Shot.screen(a, "parent-37-parent-number")
    }

    @Test fun perAppSites() {
        configure()
        store.link = store.link.copy(lastCommand = "SITES APPS")
        Link.onReply(app, "[KidGuard] APP SITES: com.kakao.talk!=kakao.com,kakaocdn.net\ncom.google.android.youtube=youtube.com,googlevideo.com")
        org.junit.Assert.assertEquals(setOf("com.kakao.talk"), store.appSites.ownOnly)
        // 앱별 ALLOW 답장은 그 앱의 목록만 바꾼다
        store.link = store.link.copy(lastCommand = "ALLOW ytimg.com com.google.android.youtube")
        Link.onReply(app, "[KidGuard] ALLOW: OK\ncom.google.android.youtube=googlevideo.com,youtube.com,ytimg.com")
        org.junit.Assert.assertEquals(3, store.appSites.forApp("com.google.android.youtube").all.size)
        org.junit.Assert.assertEquals(2, store.appSites.forApp("com.kakao.talk").all.size)
        store.saveReply("BLOCKED", "i.ytimg.com @com.kakao.talk (4)\nkakaocdn.net @com.kakao.talk (12)\nnaver.com (2)", System.currentTimeMillis())
        val a = launch()
        a.nav.push(a.sitesScreen()); Shot.screen(a, "parent-39-sites-per-app")
        a.nav.push(a.appSitesScreen("com.kakao.talk")); Shot.screen(a, "parent-38-app-sites")
    }

    @Test fun fullRelease() {
        configure()
        // 어느 방법이든 자녀 폰이 보내는 같은 형식의 마지막 알림 → 완전 해제됨
        Link.onSms(app, "010-9876-5432", "[KidGuard] RELEASE: " + kidguard.core.ReleaseNotice.body("자녀 폰 보호자 설정에서", "1월 2일 18:30"))
        org.junit.Assert.assertEquals("자녀 폰 보호자 설정에서", store.released?.how)
        val a = launch()
        Shot.screen(a, "parent-09-home-released")
        // 다시 등록해 관리 권한이 있는 상태 문자가 오면 일반 상태로
        Link.onReply(app, "[KidGuard] STATUS: [KidGuard] 폰시각 10:00 | DO=예 | VPN=켜짐")
        org.junit.Assert.assertNull(store.released)
    }

    @Test fun kidsManagement() {
        configure()
        store.kidName = "첫째"
        val second = Kids.add(app)
        ParentStore.forKid(app, second).apply { kidName = "둘째"; kidNumber = "010-5555-6666"; secret = Totp.newSecret() }
        Kids.select(app, Kids.FIRST)
        val a = launch()
        a.nav.push(a.kidsScreen()); Shot.screen(a, "parent-40-kids")
        // 마지막 한 명까지 지울 수 있다
        Kids.remove(app, second); Kids.remove(app, Kids.FIRST)
        org.junit.Assert.assertFalse(store.isConfigured)
    }

    @Test fun commandGuide() {
        configure()
        val a = launch()
        a.openGroups += listOf("규칙", "위험")
        a.nav.push(a.advancedScreen())
        a.nav.push(a.commandGuideScreen()); Shot.screen(a, "parent-41-command-guide")
        a.commandDraft = "RULE ADD DEVICE 월-금 22:00-07:00"
        a.nav.back(); a.nav.replace(a.advancedScreen()); Shot.screen(a, "parent-21-advanced")
    }

    @Test fun basicFeaturesBeforeLinking() {
        // 자녀 폰을 연결하기 전에도 업데이트·명령 설명을 쓸 수 있다
        val a = launch()
        org.junit.Assert.assertFalse(store.isConfigured)
        Shot.screen(a, "parent-01-home-first-run")
        a.nav.push(a.updateScreen()); Shot.screen(a, "parent-44-update-before-linking")
        org.junit.Assert.assertEquals("앱 업데이트", a.nav.current?.title)
        a.nav.replace(a.commandGuideScreen())
        org.junit.Assert.assertEquals("명령 설명", a.nav.current?.title)
    }

    @Test fun resumableLinking() {
        // 새 자녀: QR 에 이름·번호가 있으면 번호 입력 없이 확인만
        val a = launch()
        a.startLink()
        val kidSecret = Totp.newSecret()
        a.saveScannedKey(kidguard.core.OtpLink.build(kidSecret, "첫째", "010-2222-3333"), ask = false)
        org.junit.Assert.assertEquals("010-2222-3333".filter { it.isDigit() }, store.kidNumber)
        org.junit.Assert.assertEquals("첫째", store.kidName)
        org.junit.Assert.assertEquals("NUMBER", store.linkStep)
        Shot.screen(a, "parent-02-connect-2-number")
        a.nav.push(a.onboardOtp()); Shot.screen(a, "parent-02-connect-3-otp")
        // 앱을 닫았다 열면: 이어서 하기 / 취소
        store.linkStep = "OTP"
        val b = launch()
        Shot.screen(b, "parent-42-home-link-resume")
        // 자녀 폰의 첫 답장 = 연결됨
        store.linkStep = "TEST"
        Link.onReply(app, "[KidGuard] STATUS: [KidGuard] 폰시각 10:00 | DO=예")
        org.junit.Assert.assertNull(store.linkStep)

        // 연결 다시 하기: 새 키는 연결 시험 전까지 따로, 취소하면 기존 키 그대로
        b.startRelink()
        b.saveScannedKey(kidguard.core.OtpLink.build(Totp.newSecret(), "첫째", null), ask = false)
        org.junit.Assert.assertTrue(store.secret!!.contentEquals(kidSecret))
        org.junit.Assert.assertNotNull(store.pendingSecret)
        b.cancelLink()
        org.junit.Assert.assertNull(store.pendingSecret)
        org.junit.Assert.assertTrue(store.secret!!.contentEquals(kidSecret))
        org.junit.Assert.assertNull(store.linkStep)

        // 새 자녀 연결을 취소하면 그 자녀만 지워진다
        val second = Kids.add(app)
        b.startLink(); b.cancelLink()
        org.junit.Assert.assertFalse(second in Kids.ids(app))
        org.junit.Assert.assertTrue(ParentStore.forKid(app, Kids.FIRST).isConfigured)
    }

    @Test fun receivedCodes() {
        configure()
        val codes = kidguard.core.MasterCodes.generate().first
        // 자녀 폰 화면의 QR 내용을 연 것과 같다
        store.receivedCodes = kidguard.core.MasterTransfer.openQr(store.secret!!, kidguard.core.MasterTransfer.qr(store.secret!!, codes, 0L))!!
        val a = launch()
        Shot.screen(a, "parent-07-home-codes")
        a.nav.push(a.receivedCodesScreen()); Shot.screen(a, "parent-29-received-codes")
        org.junit.Assert.assertEquals(codes, store.receivedCodes)
    }

    @Test fun appUpdate() {
        configure()
        store.lastStatusText = store.lastStatusText.replace("DO=예", "DO=예 | 버전 0.4-poc")
        store.updateManifestText = "tag=v0.5-poc\nversionName=0.5-poc\nversionCode=99\nchild.file=kidguard-child-v0.5-poc.apk\nchild.sha256=$SHA\n" +
            "parent.file=kidguard-parent-v0.5-poc.apk\nparent.sha256=$SHA"
        store.updateCheckedAt = System.currentTimeMillis()
        val a = launch()
        Shot.screen(a, "parent-06-home-update")
        a.updateMessage = true to "내려받는 중… 40%"
        a.nav.push(a.updateScreen()); Shot.screen(a, "parent-27-update")
        // 자녀 폰 업데이트 완료 알림이 오면 상태 확인 없이도 새 버전이 보인다
        org.junit.Assert.assertEquals("0.4-poc", store.kidVersion)
        Link.onReply(app, "[KidGuard] UPDATE: 완료 0.4-poc → 0.5-poc")
        org.junit.Assert.assertEquals("0.5-poc", store.kidVersion)
    }

    @Test fun smsPermissionMissing() {
        configure()
        shadowOf(app).denyPermissions(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
        val a = launch()
        Shot.screen(a, "parent-05-home-no-sms")
    }

    @Test fun connectionTest() {
        configure()
        val a = launch()
        val now = System.currentTimeMillis()
        fun show(name: String, startedAgoSec: Long, setup: () -> Unit = {}) {
            a.testStartedAt = now - startedAgoSec * 1000
            setup()
            a.nav.setRoot(a.homeScreen()); a.nav.push(a.connectionTestScreen()); Shot.screen(a, name)
        }
        show("parent-23-test-waiting", 12)
        show("parent-24-test-no-reply", 200)
        show("parent-25-test-key-mismatch", 40) {
            store.addLog(ParentStore.Entry(now - 30_000, false, "[KidGuard] 코드가 맞지 않습니다 (이미 쓴 코드이거나 시간이 지남). 새 코드로 보내 주세요"))
            store.addLog(ParentStore.Entry(now - 10_000, false, "[KidGuard] 코드가 맞지 않습니다 (이미 쓴 코드이거나 시간이 지남). 새 코드로 보내 주세요"))
        }
        show("parent-26-test-success", 30) { store.lastStatusAt = now - 5_000 }
    }

    @Test fun waitingForReply() {
        configure()
        store.awaiting = "RULES"
        val a = launch()
        Shot.screen(a, "parent-22-home-waiting")
    }

    private val checksum = kidguard.core.ProvisioningQr.signatureChecksum("cert".toByteArray())

    /** 화면의 QR 이미지를 읽어 JSON 을 꺼낸다 (실제로 찍을 수 있는 QR 인지 확인). */
    private fun readQr(v: android.view.View): String? {
        if (v is android.widget.ImageView) {
            val b = (v.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return null
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            val bin = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(b.width, b.height, px)))
            return com.google.zxing.qrcode.QRCodeReader().decode(bin, mapOf(com.google.zxing.DecodeHintType.CHARACTER_SET to "UTF-8")).text
        }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) readQr(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test fun enrollQr() {
        val a = launch()
        a.repoOverride = "me/KidGuard"
        a.ownChecksumOverride = checksum
        // 릴리스 정보를 모르면: 최신 릴리스 고정 주소 + 이 앱의 서명
        var qr = a.enrollQr()!!
        org.junit.Assert.assertEquals(kidguard.core.ProvisioningQr.json(kidguard.core.ProvisioningQr.latestChildUrl("me/KidGuard"), checksum), qr.json)
        org.junit.Assert.assertFalse(qr.checksumFromRelease)
        // 릴리스 정보에 서명이 있으면: 그 버전의 파일 + 릴리스의 서명
        val releaseChecksum = kidguard.core.ProvisioningQr.signatureChecksum("release".toByteArray())
        store.updateManifestText = "tag=v0.8-poc\nversionName=0.8-poc\nversionCode=20\nchild.file=kidguard-child-v0.8-poc.apk\nchild.sha256=$SHA\n" +
            "parent.file=kidguard-parent-v0.8-poc.apk\nparent.sha256=$SHA\nchild.signature=$releaseChecksum"
        store.updateCheckedAt = System.currentTimeMillis()
        qr = a.enrollQr()!!
        org.junit.Assert.assertTrue(qr.json, qr.json.contains("https://github.com/me/KidGuard/releases/download/v0.8-poc/kidguard-child-v0.8-poc.apk"))
        org.junit.Assert.assertTrue(qr.json.contains(releaseChecksum))
        org.junit.Assert.assertTrue(qr.checksumFromRelease)

        a.apkCheckOverride = kidguard.core.SetupChecks.apkCheck(200, "application/vnd.android.package-archive", 9_400_000)
        a.nav.push(a.enrollQrScreen())
        Shot.screen(a, "parent-30-enroll-qr")
        org.junit.Assert.assertEquals(qr.json, readQr(a.window.decorView))

        // 임시 키 릴리스이고 주소가 404면: 찍기 전에 경고
        store.updateManifestText += "\nsigning=temporary"
        a.apkCheckOverride = kidguard.core.SetupChecks.apkCheck(404, null, null)
        a.nav.replace(a.enrollQrScreen())
        Shot.screen(a, "parent-43-enroll-qr-warnings")
    }

    @Test fun childNumberIsNotGuardianNumber() {
        val a = launch()
        a.startLink()
        a.saveScannedKey(kidguard.core.OtpLink.build(Totp.newSecret(), "첫째", null, listOf("010-1111-2222")), ask = false)
        org.junit.Assert.assertEquals(listOf("01011112222"), store.linkGuardians)
        org.junit.Assert.assertFalse(kidguard.core.SetupChecks.childNumber("010-1111-2222", store.linkGuardians).ok)
    }

    @Test fun enrollQrWithoutRepo() {
        // 직접 빌드한 앱(업데이트 주소 없음): QR 대신 안내
        val a = launch()
        org.junit.Assert.assertNull(a.enrollQr())
        a.nav.push(a.enrollQrScreen())
        Shot.screen(a, "parent-31-enroll-qr-no-repo")
    }

    /** 가벼운 모드 자녀 폰 (Family Link와 함께): 상태 카드의 모드, 우회 감지, 못 쓰는 버튼 안내. */
    @Test fun lightMode() {
        configure()
        val now = System.currentTimeMillis()
        val clock = java.text.SimpleDateFormat("HH:mm").format(java.util.Date(now - 3 * 60_000))
        store.lastStatusText = "[KidGuard] STATUS: [KidGuard] 폰시각 $clock | DO=아니오 | VPN=켜짐 | 버전 0.9-poc | 모드=가벼운 | 빠짐=없음 | 마스터키 8개 | 지금: 제한 없음"
        store.lastStatusAt = now - 3 * 60_000
        org.junit.Assert.assertEquals(kidguard.core.ProtectionMode.LIGHT, store.mode)
        val a = launch()
        // 관리 권한이 없어도 "보호가 꺼져 있습니다"가 아니다
        Shot.screen(a, "parent-45-home-light")
        // 자녀가 VPN을 끊음 → 자녀 폰의 우회 감지 알림 (문자)
        Link.onSms(app, "010-9876-5432", "[KidGuard] ALERT: 빠짐=VPN | VPN 연결이 꺼졌습니다 (자녀 폰 설정에서 끊었거나 다른 VPN 앱을 켬) → 사이트 필터가 동작하지 않아 모든 사이트가 열립니다")
        org.junit.Assert.assertEquals(listOf(kidguard.core.LightPermissions.Key.VPN), store.bypass)
        a.nav.refresh(force = true); Shot.screen(a, "parent-46-home-light-bypass")
        // 다시 켠 뒤의 상태 문자가 더 새로우면 우회 감지가 사라진다
        store.lastStatusText = store.lastStatusText.replace("VPN=켜짐", "VPN=켜짐")
        store.lastStatusAt = System.currentTimeMillis() + 1_000
        org.junit.Assert.assertEquals(emptyList<kidguard.core.LightPermissions.Key>(), store.bypass)
        // 계정 추가 허용은 Family Link 안내로 바뀐다
        a.nav.push(a.appsScreen()); Shot.screen(a, "parent-47-apps-light"); a.nav.back()
        a.openGroups += listOf("앱", "사용 시간")
        a.nav.push(a.commandGuideScreen()); Shot.screen(a, "parent-48-command-guide-light")
    }
}
