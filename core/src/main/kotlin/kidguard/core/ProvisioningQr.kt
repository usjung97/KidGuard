package kidguard.core

import java.security.MessageDigest
import java.util.Base64

/**
 * 자녀 폰을 PC 없이 등록하는 Android 표준 QR 프로비저닝 (Android 7+).
 *
 * 공장 초기화한 폰의 첫 화면을 6번 누르면 QR 리더가 열린다. QR 안의 JSON 에 적힌 주소에서 자녀 폰 앱을 내려받고,
 * 서명 인증서가 [signatureChecksum] 과 같으면 그 앱을 Device Owner 로 설정한다.
 *
 * ```
 * {"android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME":"com.kidguard.app/.KidGuardAdminReceiver",
 *  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION":"https://github.com/.../kidguard-child.apk",
 *  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM":"<URL-safe Base64, 패딩 없음>",
 *  "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED":true,
 *  "android.app.extra.PROVISIONING_SKIP_ENCRYPTION":false, ...}
 * ```
 */
object ProvisioningQr {
    const val ADMIN_COMPONENT = "com.kidguard.app/.KidGuardAdminReceiver"
    /** 릴리스마다 함께 올리는 "버전이 없는" 자녀 폰 앱 이름. 최신 릴리스 고정 주소에 쓴다. */
    const val CHILD_STABLE_FILE = "kidguard-child.apk"

    private const val P = "android.app.extra."
    const val K_COMPONENT = "${P}PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME"
    const val K_DOWNLOAD = "${P}PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION"
    const val K_CHECKSUM = "${P}PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM"
    const val K_LEAVE_SYSTEM_APPS = "${P}PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED"
    const val K_SKIP_ENCRYPTION = "${P}PROVISIONING_SKIP_ENCRYPTION"
    const val K_WIFI_SSID = "${P}PROVISIONING_WIFI_SSID"
    const val K_WIFI_PASSWORD = "${P}PROVISIONING_WIFI_PASSWORD"
    const val K_WIFI_SECURITY = "${P}PROVISIONING_WIFI_SECURITY_TYPE"

    /** Wi-Fi 보안 방식. QR 에는 [value] 가 들어간다. */
    enum class Security(val value: String, val label: String) { WPA("WPA", "WPA/WPA2/WPA3"), WEP("WEP", "WEP"), NONE("NONE", "없음 (열린 Wi-Fi)") }

    data class Wifi(val ssid: String, val password: String, val security: Security)

    private val CHECKSUM = Regex("^[A-Za-z0-9_-]{43}$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    /** 서명 인증서(DER)의 SHA-256 을 URL-safe Base64(패딩 없음)로. Android 가 QR 의 값과 비교한다. */
    fun signatureChecksum(certDer: ByteArray): String = encode(MessageDigest.getInstance("SHA-256").digest(certDer))

    /**
     * `apksigner verify --print-certs` 나 `keytool -list` 가 보여 주는 16진수 SHA-256 (콜론·공백 있어도 됨)을
     * QR 에 넣는 형식으로 바꾼다. 형식이 틀리면 null.
     */
    fun checksumFromHex(hex: String): String? {
        val clean = hex.lowercase().filter { it !in ": \n\t" }
        if (!HEX64.matches(clean)) return null
        return encode(ByteArray(32) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() })
    }

    fun validChecksum(value: String) = CHECKSUM.matches(value)

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** 최신 릴리스의 자녀 폰 앱 고정 주소 (릴리스가 바뀌어도 같은 주소). */
    fun latestChildUrl(repo: String) = "https://github.com/$repo/releases/latest/download/$CHILD_STABLE_FILE"

    /**
     * QR 에 넣을 JSON. 주소는 https 만, 체크섬은 43자리 URL-safe Base64 만 받는다.
     * Wi-Fi 는 이름이 비어 있으면 넣지 않는다 (자녀 폰 화면에서 직접 연결).
     */
    fun json(downloadUrl: String, checksum: String, wifi: Wifi? = null): String {
        require(downloadUrl.startsWith("https://") && downloadUrl.none { it.isWhitespace() }) { "https 주소가 아닙니다: $downloadUrl" }
        require(validChecksum(checksum)) { "서명 체크섬 형식이 아닙니다: $checksum" }
        val fields = mutableListOf<Pair<String, Any>>(
            K_COMPONENT to ADMIN_COMPONENT,
            K_DOWNLOAD to downloadUrl,
            K_CHECKSUM to checksum,
            // 전화·메시지 같은 시스템 앱이 꺼지지 않게 한다 (기본은 꼭 필요한 앱만 남기고 끔)
            K_LEAVE_SYSTEM_APPS to true,
            K_SKIP_ENCRYPTION to false,
        )
        if (wifi != null && wifi.ssid.isNotEmpty()) {
            fields += K_WIFI_SSID to wifi.ssid
            fields += K_WIFI_SECURITY to wifi.security.value
            if (wifi.security != Security.NONE && wifi.password.isNotEmpty()) fields += K_WIFI_PASSWORD to wifi.password
        }
        return fields.joinToString(",", "{", "}") { (k, v) -> "${quote(k)}:${if (v is Boolean) v.toString() else quote(v.toString())}" }
    }

    /** JSON 문자열 따옴표 (Wi-Fi 이름·비밀번호에 따옴표나 역슬래시가 있어도 깨지지 않게). */
    fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
