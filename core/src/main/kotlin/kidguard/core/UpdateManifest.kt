package kidguard.core

import java.io.StringReader
import java.util.Properties

/**
 * 앱 업데이트 정보. 릴리스마다 `kidguard-version.properties` 로 함께 올라간다.
 *
 * ```
 * tag=v0.4-poc
 * versionName=0.4-poc
 * versionCode=7
 * child.file=kidguard-child-v0.4-poc.apk
 * child.sha256=<64자리>
 * parent.file=kidguard-parent-v0.4-poc.apk
 * parent.sha256=<64자리>
 * child.signature=<43자리>   (선택, v0.7-poc 다음 릴리스부터) 자녀 폰 앱 서명 인증서의 SHA-256, QR 등록용 (ProvisioningQr)
 * ```
 *
 * 내려받은 파일은 [sha256] 으로 확인하고, 설치할 때 Android 가 같은 서명 키인지 다시 확인한다.
 */
data class UpdateManifest(
    val tag: String,
    val versionName: String,
    val versionCode: Int,
    val child: Asset,
    val parent: Asset,
    /** 자녀 폰 앱 서명 체크섬 ([ProvisioningQr.signatureChecksum] 형식). 예전 릴리스에는 없다. */
    val childSignature: String? = null,
    /** 릴리스 서명 키: "fixed"(고정 키) 또는 "temporary"(임시 디버그 키, 릴리스마다 바뀜). 예전 릴리스에는 없다. */
    val signing: String? = null,
) {
    val temporaryKey get() = signing == "temporary"

    data class Asset(val file: String, val sha256: String)

    enum class App(val key: String) { CHILD("child"), PARENT("parent") }

    fun asset(app: App) = if (app == App.CHILD) child else parent

    fun isNewerThan(installedVersionCode: Long) = versionCode > installedVersionCode

    /** APK 내려받을 주소. */
    fun downloadUrl(repo: String, app: App) = "https://github.com/$repo/releases/download/$tag/${asset(app).file}"

    /** 다시 저장할 때 쓰는 원래 형식 (보호자 앱이 마지막으로 확인한 정보를 보관). */
    fun toText(): String = listOfNotNull(
        "tag=$tag", "versionName=$versionName", "versionCode=$versionCode",
        "child.file=${child.file}", "child.sha256=${child.sha256}", "parent.file=${parent.file}", "parent.sha256=${parent.sha256}",
        childSignature?.let { "child.signature=$it" },
        signing?.let { "signing=$it" },
    ).joinToString("\n")

    companion object {
        const val FILE_NAME = "kidguard-version.properties"
        private val TAG = Regex("^v[0-9A-Za-z._-]{1,40}$")
        private val FILE = Regex("^[0-9A-Za-z._-]{1,80}\\.apk$")
        private val SHA = Regex("^[0-9a-f]{64}$")
        private val REPO = Regex("^[0-9A-Za-z-]{1,39}/[0-9A-Za-z._-]{1,100}$")

        /** 최신 릴리스의 업데이트 정보 주소. 시험판(prerelease)이 아닌 가장 최근 릴리스를 가리킨다. */
        fun latestUrl(repo: String) = "https://github.com/$repo/releases/latest/download/$FILE_NAME"

        fun validRepo(repo: String) = REPO.matches(repo)

        /** 형식이 하나라도 이상하면 null (주소에 들어가는 값은 엄격히 확인한다). */
        fun parse(text: String): UpdateManifest? {
            val p = Properties().apply { runCatching { load(StringReader(text)) }.onFailure { return null } }
            fun get(key: String) = p.getProperty(key)?.trim()
            fun asset(app: String): Asset? {
                val file = get("$app.file")?.takeIf { FILE.matches(it) } ?: return null
                val sha = get("$app.sha256")?.lowercase()?.takeIf { SHA.matches(it) } ?: return null
                return Asset(file, sha)
            }
            val tag = get("tag")?.takeIf { TAG.matches(it) } ?: return null
            val name = get("versionName")?.takeIf { it.isNotEmpty() && it.length <= 40 } ?: return null
            val code = get("versionCode")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
            // 선택 항목: 형식이 틀리면 없는 것으로 본다 (업데이트는 그대로 동작)
            val signature = get("child.signature")?.takeIf { ProvisioningQr.validChecksum(it) }
            val signing = get("signing")?.takeIf { it == "fixed" || it == "temporary" }
            return UpdateManifest(tag, name, code, asset("child") ?: return null, asset("parent") ?: return null, signature, signing)
        }

        fun sha256Hex(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
