package com.kidguard.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kidguard.core.UpdateManifest
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 앱 안에서 업데이트하기 (두 앱 공통).
 *
 * 1. [check]: 최신 릴리스의 `kidguard-version.properties` 를 읽는다.
 * 2. [download]: APK 를 내려받아 SHA-256, 패키지 이름, 버전, **서명 키**가 지금 앱과 같은지 확인한다.
 * 3. [install]: PackageInstaller 로 설치한다. 관리 권한(Device Owner)이 있는 자녀 폰은 확인 없이 조용히,
 *    보호자 폰은 Android 의 "업데이트할까요?" 확인을 한 번 거친다.
 *
 * 네트워크를 쓰므로 [check], [download] 는 백그라운드 스레드에서 부른다.
 */
object AppUpdater {
    private const val TAG = "KidGuard"
    private const val MAX_APK = 60L * 1024 * 1024
    private const val ACTION_STATUS = "com.kidguard.ui.UPDATE_STATUS"

    class UpdateException(message: String) : IOException(message)

    fun installedVersionCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    fun installedVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"

    /** 최신 릴리스 정보. 인터넷이 없거나 릴리스가 없으면 [UpdateException]. */
    fun check(repo: String): UpdateManifest {
        if (!UpdateManifest.validRepo(repo)) throw UpdateException("업데이트 주소가 설정되지 않은 빌드입니다 (직접 빌드한 앱)")
        val bytes = try { get(UpdateManifest.latestUrl(repo), 64 * 1024) } catch (e: UpdateException) { throw e } catch (e: IOException) {
            throw UpdateException("인터넷에 연결할 수 없습니다 (Wi-Fi나 데이터를 켜 주세요)")
        }
        return UpdateManifest.parse(String(bytes, Charsets.UTF_8))
            ?: throw UpdateException("업데이트 정보를 읽을 수 없습니다")
    }

    /**
     * APK 를 내려받아 확인한 뒤 파일을 돌려준다.
     * @param progress 0~100
     */
    fun download(context: Context, repo: String, m: UpdateManifest, app: UpdateManifest.App, progress: (Int) -> Unit = {}): File {
        val asset = m.asset(app)
        val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, asset.file)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            open(m.downloadUrl(repo, app)).let { c ->
                val total = c.contentLengthLong
                if (total > MAX_APK) throw UpdateException("파일이 너무 큽니다")
                c.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var last = -1
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            done += n
                            if (done > MAX_APK) throw UpdateException("파일이 너무 큽니다")
                            digest.update(buf, 0, n); out.write(buf, 0, n)
                            if (total > 0) ((done * 100) / total).toInt().let { if (it != last) { last = it; progress(it) } }
                        }
                    }
                }
            }
        } catch (e: UpdateException) { file.delete(); throw e } catch (e: IOException) {
            file.delete(); throw UpdateException("내려받는 중 연결이 끊겼습니다. 다시 시도해 주세요")
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (sha != asset.sha256) { file.delete(); throw UpdateException("내려받은 파일이 손상되었습니다 (SHA-256 불일치)") }
        verifyApk(context, file, m)
        return file
    }

    /** 같은 앱, 더 높은 버전, 같은 서명 키인지 확인한다. */
    private fun verifyApk(context: Context, file: File, m: UpdateManifest) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val apk = pm.getPackageArchiveInfo(file.path, flags)
            ?: run { file.delete(); throw UpdateException("APK 파일을 읽을 수 없습니다") }
        fun fail(msg: String): Nothing { file.delete(); throw UpdateException(msg) }
        if (apk.packageName != context.packageName) fail("다른 앱의 파일입니다 (${apk.packageName})")
        if (apk.longVersionCode <= installedVersionCode(context)) fail("이미 같거나 더 새 버전이 설치되어 있습니다")
        if (apk.longVersionCode != m.versionCode.toLong()) fail("업데이트 정보와 파일의 버전이 다릅니다")
        val mine = pm.getPackageInfo(context.packageName, flags).signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        val theirs = apk.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        if (mine.isNullOrEmpty() || mine != theirs) fail("서명 키가 지금 앱과 다릅니다. 같은 키로 만든 릴리스만 설치할 수 있습니다")
    }

    /**
     * 설치를 시작한다. 결과는 [onResult] 로 (메인 스레드에서) 알려 준다.
     * 자기 자신을 업데이트하면 성공 직후 앱이 종료되므로 성공 결과는 오지 않을 수 있다.
     */
    fun install(context: Context, file: File, onResult: (ok: Boolean, message: String) -> Unit) {
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        listeners[id] = onResult
        try {
            installer.openSession(id).use { s ->
                file.inputStream().use { input -> s.openWrite("base.apk", 0, file.length()).use { out -> input.copyTo(out); s.fsync(out) } }
                val pi = PendingIntent.getBroadcast(
                    app, id, Intent(app, StatusReceiver::class.java).setAction(ACTION_STATUS).setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                s.commit(pi.intentSender)
            }
        } catch (e: Exception) {
            listeners.remove(id)
            runCatching { installer.abandonSession(id) }
            onResult(false, "설치를 시작할 수 없습니다: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private val listeners = java.util.concurrent.ConcurrentHashMap<Int, (Boolean, String) -> Unit>()

    /** PackageInstaller 결과. 확인이 필요하면 Android 의 설치 확인 화면을 띄운다. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            Log.i(TAG, "update session $id status=$status $msg")
            val cb = listeners[id]
            fun done(ok: Boolean, text: String) {
                listeners.remove(id)
                Handler(Looper.getMainLooper()).post { cb?.invoke(ok, text) }
            }
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    else done(false, "설치 확인 화면을 열 수 없습니다")
                }
                PackageInstaller.STATUS_SUCCESS -> done(true, "설치했습니다")
                PackageInstaller.STATUS_FAILURE_ABORTED -> done(false, "설치를 취소했습니다")
                PackageInstaller.STATUS_FAILURE_BLOCKED -> done(false, "설치가 막혔습니다 ($msg)")
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                    done(false, "지금 앱과 맞지 않아 설치할 수 없습니다 ($msg)")
                PackageInstaller.STATUS_FAILURE_STORAGE -> done(false, "저장 공간이 부족합니다")
                else -> done(false, "설치하지 못했습니다 ($msg)")
            }
        }
    }

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(5) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", "KidGuard-updater")
            }
            when (c.responseCode) {
                in 200..299 -> return c
                301, 302, 303, 307, 308 -> {
                    val next = URL(u, c.getHeaderField("Location") ?: throw UpdateException("잘못된 응답"))
                    c.disconnect()
                    if (next.protocol != "https") throw UpdateException("안전하지 않은 주소로 이동하려 합니다")
                    u = next
                }
                404 -> { c.disconnect(); throw UpdateException("릴리스를 찾을 수 없습니다 (아직 릴리스가 없거나, 저장소가 비공개입니다)") }
                else -> { val code = c.responseCode; c.disconnect(); throw UpdateException("서버 응답 오류 ($code)") }
            }
        }
        throw UpdateException("주소 이동이 너무 많습니다")
    }

    private fun get(url: String, limit: Int): ByteArray = open(url).let { c ->
        c.inputStream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf); if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > limit) throw UpdateException("업데이트 정보가 너무 큽니다")
            }
            out.toByteArray()
        }
    }
}
