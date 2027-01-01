package com.kidguard.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.View

/**
 * 문자 권한 안내 (두 앱 공통).
 *
 * Android 13부터 Play 스토어가 아닌 곳에서 설치한 앱은 문자 권한이 "제한된 설정"으로 막혀,
 * 권한 화면의 "허용"이 회색으로 보인다. 앱 정보 → ⋮ → "제한된 설정 허용"을 먼저 해야 한다.
 */
object PermissionHelp {
    val SMS = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)

    fun smsMissing(activity: Activity) = SMS.any { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    fun request(activity: Activity, requestCode: Int) = activity.requestPermissions(SMS, requestCode)

    /** 이 앱의 "앱 정보" 화면 (권한, ⋮ 메뉴가 있는 곳). */
    fun appInfoIntent(activity: Activity) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))

    const val STEPS = "1. '권한 요청'을 눌러 문자를 허용합니다.\n" +
        "2. 허용이 회색으로 눌리지 않으면: '앱 정보 열기' → 오른쪽 위 ⋮(점 세 개) → '제한된 설정 허용' → PIN·지문 확인\n" +
        "   (메뉴가 없으면 먼저 권한 → SMS → 허용을 한 번 눌러 안내 창을 본 뒤 다시 보세요)\n" +
        "3. 앱 정보 → 권한 → SMS → 허용"

    /**
     * 안내 카드. [why] 는 이 앱에 왜 필요한지 한 줄.
     * @param openAppInfo 앱 정보 화면을 여는 방법 (자녀 폰은 보호자 설정이 닫히지 않게 따로 연다)
     */
    fun card(ui: Ui, activity: Activity, why: String, requestCode: Int, openAppInfo: (Intent) -> Unit = { activity.startActivity(it) }): View =
        ui.card {
            background = ui.rounded(Tone.WARNING.bg, 16)
            addView(ui.text("📵  문자 권한이 필요합니다", 17f, Tone.WARNING.fg, bold = true))
            addView(ui.body(why).apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) })
            addView(ui.caption(STEPS, Palette.TEXT))
            addView(ui.buttons(
                ui.button("권한 요청") { request(activity, requestCode) },
                ui.button("앱 정보 열기", ButtonStyle.SECONDARY) { openAppInfo(appInfoIntent(activity)) },
            ))
        }
}
