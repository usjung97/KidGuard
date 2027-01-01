package com.kidguard.app

import android.accounts.AccountManager
import android.content.Context
import android.os.UserManager

/**
 * 관리 권한(Device Owner) 등록 전 점검. `dpm set-device-owner` 는 계정이 하나라도 있거나
 * 사용자·프로필(보안 폴더, 듀얼 메신저 등)이 둘 이상이면 실패한다.
 *
 * Android 8부터 앱은 다른 앱이 만든 계정을 볼 수 없으므로 여기서 찾는 것은 **단서**다.
 * 마지막 확인은 PC의 `dumpsys account` 명령으로 한다.
 */
object OwnerPrecheck {
    data class Result(
        /** 이 앱에 보이는 계정 ("종류: 이름"). 보통은 비어 있다. */
        val visibleAccounts: List<String>,
        /** 설치된 앱 중 계정을 만들 수 있는 앱의 이름. */
        val accountApps: List<String>,
        /** 이 휴대폰의 프로필 수 (1이어야 함). */
        val profiles: Int,
    ) {
        val clean get() = visibleAccounts.isEmpty() && accountApps.isEmpty() && profiles <= 1
    }

    /** 로그인하면 계정을 만드는 흔한 앱. 기본 앱(Google, 삼성 계정)은 지울 수 없어 따로 안내한다. */
    val ACCOUNT_APPS = linkedMapOf(
        "com.kakao.talk" to "카카오톡",
        "com.nhn.android.search" to "네이버",
        "com.nhn.android.mail" to "네이버 메일",
        "net.daum.android.mail" to "다음 메일",
        "jp.naver.line.android" to "라인",
        "com.whatsapp" to "왓츠앱",
        "org.telegram.messenger" to "텔레그램",
        "com.facebook.katana" to "페이스북",
        "com.facebook.orca" to "메신저(페이스북)",
        "com.microsoft.office.outlook" to "Outlook",
        "com.microsoft.teams" to "Teams",
        "com.microsoft.skydrive" to "OneDrive",
        "com.skype.raider" to "Skype",
        "com.dropbox.android" to "Dropbox",
        "com.samsung.android.email.provider" to "삼성 이메일",
    )

    fun run(context: Context): Result {
        val accounts = runCatching { AccountManager.get(context).accounts.map { "${it.type}: ${it.name}" } }.getOrDefault(emptyList())
        val pm = context.packageManager
        val apps = ACCOUNT_APPS.filterKeys { pkg -> runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess }.values.toList()
        val profiles = runCatching { context.getSystemService(UserManager::class.java).userProfiles.size }.getOrDefault(1)
        return Result(accounts, apps, profiles)
    }
}
