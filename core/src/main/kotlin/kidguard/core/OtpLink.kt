package kidguard.core

import java.net.URLDecoder

/**
 * 자녀 폰 연결 QR (otpauth://totp/KidGuard:<이름>?secret=…&issuer=KidGuard…&kgnum=<자녀 폰 번호>).
 * 보호자 앱은 이름과 번호를 QR에서 받아 따로 넣지 않게 한다. Google OTP 에 넘길 때는 kgnum 을 뺀다.
 */
object OtpLink {
    private const val NUM = "kgnum"
    /** 자녀 폰에 넣은 보호자 번호 (보호자 앱이 자녀 폰 번호 칸에 보호자 번호를 넣는 실수를 막는다). */
    private const val PAR = "kgpar"

    data class Parsed(val secret: ByteArray, val name: String?, val number: String?, val guardians: List<String> = emptyList())

    fun build(secret: ByteArray, name: String, number: String?, guardians: List<String> = emptyList()): String {
        val base = Totp.uri(secret, name.ifBlank { KidDirectory.DEFAULT_NAME })
        val digits = number?.let { PhoneNumbers.normalize(it) }?.takeIf { it.length >= 9 }
        val par = guardians.map { PhoneNumbers.normalize(it) }.filter { it.length >= 9 }.take(3)
        return base + (digits?.let { "&$NUM=$it" } ?: "") + (if (par.isEmpty()) "" else "&$PAR=" + par.joinToString("."))
    }

    fun parse(uri: String): Parsed? {
        if (!uri.startsWith("otpauth://")) return null
        val query = uri.substringAfter('?', "")
        val params = query.split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to runCatching { URLDecoder.decode(it[1], "UTF-8") }.getOrDefault(it[1]) } }.toMap()
        val secret = params["secret"]?.let { Base32.decode(it) }?.takeIf { it.size >= 10 } ?: return null
        val number = params[NUM]?.takeIf { PhoneNumbers.normalize(it).length >= 9 }
        val guardians = params[PAR]?.split('.')?.filter { PhoneNumbers.normalize(it).length >= 9 }.orEmpty()
        return Parsed(secret, KidDirectory.nameFromOtpUri(uri), number, guardians)
    }

    /** Google OTP(Google Authenticator)에 넘길 주소: 모르는 항목(kgnum, kgpar)을 뺀다. */
    fun forAuthenticator(uri: String): String = uri.replace(Regex("&(?:$NUM|$PAR)=[^&]*"), "")
}
