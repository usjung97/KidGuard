package com.kidguard.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.UserManager
import android.util.Log
import com.kidguard.ui.AppUpdater
import kidguard.core.UpdateManifest

/**
 * 자녀 폰 앱 업데이트. 관리 권한(Device Owner)이 있으므로 자녀의 확인 없이 조용히 설치된다.
 * KidGuard 자신은 사이트 필터에서 빠져 있어 인터넷 제한 중에도 받을 수 있다 (Wi-Fi·데이터 연결은 필요).
 * 설치가 끝나면 앱이 다시 시작되고 [onReplaced] 가 보호자에게 완료 문자를 보낸다.
 */
// commit(): 설치 직후 앱이 종료되므로 기록을 바로 디스크에 쓴다
@android.annotation.SuppressLint("ApplySharedPref")
object Updates {
    private const val TAG = "KidGuard"
    private const val PREFS = "kidguard_update"
    private const val K_FROM = "from_version"
    private const val K_TO = "to_version"
    private const val K_NOTIFY = "notify_number"
    private const val K_RELAXED = "relaxed_unknown_sources"

    val repo: String get() = BuildConfig.UPDATE_REPO

    private fun prefs(context: Context) =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile var busy = false
        private set

    /**
     * 확인하고 새 버전이면 내려받아 설치한다. 백그라운드 스레드에서 돌고, 진행 상황을 [report] 로 알린다.
     * @param notify 완료 문자를 받을 번호 (문자로 요청했을 때). null 이면 모든 보호자에게.
     * @param onlyCheck true 면 확인만 한다.
     */
    fun start(context: Context, notify: String?, onlyCheck: Boolean = false, report: (done: Boolean, ok: Boolean, text: String, manifest: UpdateManifest?) -> Unit) {
        if (busy) { report(true, false, "이미 업데이트를 진행하고 있습니다", null); return }
        busy = true
        val app = context.applicationContext
        Thread {
            var manifest: UpdateManifest? = null
            try {
                val m = AppUpdater.check(repo).also { manifest = it }
                val current = AppUpdater.installedVersionName(app)
                if (!m.isNewerThan(AppUpdater.installedVersionCode(app))) {
                    busy = false; report(true, true, "이미 최신 버전입니다 ($current)", m); return@Thread
                }
                if (onlyCheck) { busy = false; report(true, true, "새 버전 ${m.versionName}이 있습니다 (지금 $current)", m); return@Thread }
                report(false, true, "$current → ${m.versionName} 내려받는 중", m)
                val file = AppUpdater.download(app, repo, m, UpdateManifest.App.CHILD)
                prefs(app).edit().putString(K_FROM, current).putString(K_TO, m.versionName).putString(K_NOTIFY, notify).commit()
                report(false, true, "$current → ${m.versionName} 설치 중 (앱이 잠시 닫혔다가 다시 열립니다)", m)
                install(app, file, retried = false, m = m, report = report)
            } catch (e: Exception) {
                busy = false
                Log.w(TAG, "update failed: $e")
                report(true, false, e.message ?: e.javaClass.simpleName, manifest)
            }
        }.start()
    }

    private fun install(context: Context, file: java.io.File, retried: Boolean, m: UpdateManifest,
                        report: (Boolean, Boolean, String, UpdateManifest?) -> Unit) {
        AppUpdater.install(context, file) { ok, text ->
            if (ok) return@install // 보통은 여기 오기 전에 앱이 다시 시작된다
            // 일부 기기는 "출처 모를 앱 설치" 제한이 관리 권한의 설치까지 막는다 → 잠깐 풀고 한 번 더
            if (!retried && PolicyManager(context).isDeviceOwner && relaxUnknownSources(context)) {
                install(context, file, retried = true, m = m, report = report); return@install
            }
            restoreUnknownSources(context)
            prefs(context).edit().clear().apply()
            busy = false
            report(true, false, text, m)
        }
    }

    private val unknownSources = listOf(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)

    private fun relaxUnknownSources(context: Context): Boolean = runCatching {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val admin = KidGuardAdminReceiver.component(context)
        unknownSources.forEach { dpm.clearUserRestriction(admin, it) }
        prefs(context).edit().putBoolean(K_RELAXED, true).commit()
    }.isSuccess

    /** [relaxUnknownSources] 로 잠깐 푼 제한을 되돌린다. 재부팅·업데이트 뒤에도 불린다. */
    fun restoreUnknownSources(context: Context) {
        if (!prefs(context).getBoolean(K_RELAXED, false)) return
        runCatching {
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
            val admin = KidGuardAdminReceiver.component(context)
            dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
        }
        prefs(context).edit().remove(K_RELAXED).apply()
    }

    /** 업데이트 설치 뒤 (MY_PACKAGE_REPLACED). 보호자에게 완료를 알린다. */
    fun onReplaced(context: Context) {
        restoreUnknownSources(context)
        val p = prefs(context)
        val from = p.getString(K_FROM, null)
        val now = AppUpdater.installedVersionName(context)
        val text = "[KidGuard] UPDATE: 완료 ${from ?: "?"} → $now"
        val to = p.getString(K_NOTIFY, null)
        val store = Store.get(context)
        when (to) {
            Remote.FROM -> Remote.sendToParent(context, text) // 인터넷으로 요청했으면 인터넷으로 (안 되면 문자)
            null -> store.parentNumbers.forEach { StatusReport.send(context, it, text) }
            else -> StatusReport.send(context, to, text)
        }
        store.addCommandLog(Store.CommandEntry(System.currentTimeMillis(), "이 폰", "앱 업데이트", "완료: ${from ?: "?"} → $now", true))
        p.edit().clear().apply()
    }
}
