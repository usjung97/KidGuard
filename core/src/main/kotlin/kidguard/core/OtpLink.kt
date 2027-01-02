package kidguard.core

import java.net.URLDecoder

/**
 * 자녀 폰 연결 QR (otpauth://totp/KidGuard:<이름>?secret=…&issuer=KidGuard…&kgnum=<자녀 폰 번호>).
 * 보호자 앱은 이름과 번호를 QR에서 받아 따로 넣지 않게 한다. Google OTP 에 넘길 때는 kgnum 을 뺀다.
 */
object OtpLink {
    private const val NUM = "kgnum"

    data class Parsed(val secret: ByteArray, val name: String?, val number: String?)

    fun build(secret: ByteArray, name: String, number: String?): String {
        val base = Totp.uri(secret, name.ifBlank { KidDirectory.DEFAULT_NAME })
        val digits = number?.let { PhoneNumbers.normalize(it) }?.takeIf { it.length >= 9 }
        return if (digits == null) base else "$base&$NUM=$digits"
    }

    fun parse(uri: String): Parsed? {
        if (!uri.startsWith("otpauth://")) return null
        val query = uri.substringAfter('?', "")
        val params = query.split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to runCatching { URLDecoder.decode(it[1], "UTF-8") }.getOrDefault(it[1]) } }.toMap()
        val secret = params["secret"]?.let { Base32.decode(it) }?.takeIf { it.size >= 10 } ?: return null
        val number = params[NUM]?.takeIf { PhoneNumbers.normalize(it).length >= 9 }
        return Parsed(secret, KidDirectory.nameFromOtpUri(uri), number)
    }

    /** Google OTP(Google Authenticator)에 넘길 주소: 모르는 항목(kgnum)을 뺀다. */
    fun forAuthenticator(uri: String): String = uri.replace(Regex("&$NUM=[^&]*"), "")
}
