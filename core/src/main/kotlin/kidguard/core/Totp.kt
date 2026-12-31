package kidguard.core

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 표준 TOTP (RFC 6238: HMAC-SHA1, 30초, 6자리). Google Authenticator 등 일반 OTP 앱과 호환된다.
 *
 * 비밀키는 사람이 정하는 PIN이 아니라 160비트 무작위 값이다. 그래서 아들이 명령 문자(코드)와
 * 받은 시각을 알아도 비밀키를 거꾸로 알아낼 수 없다.
 */
object Totp {
    const val STEP_SECONDS = 30L
    const val DIGITS = 6
    private val CODE = Regex("^\\d{6}$")

    fun newSecret(): ByteArray = ByteArray(20).also { SecureRandom().nextBytes(it) }

    fun step(timeMs: Long): Long = Math.floorDiv(timeMs / 1000, STEP_SECONDS)

    fun code(secret: ByteArray, step: Long, digits: Int = DIGITS): String {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret, "HmacSHA1")) }
        val h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array())
        val off = h[h.size - 1].toInt() and 0x0F
        val bin = ((h[off].toInt() and 0x7F) shl 24) or ((h[off + 1].toInt() and 0xFF) shl 16) or
            ((h[off + 2].toInt() and 0xFF) shl 8) or (h[off + 3].toInt() and 0xFF)
        var mod = 1; repeat(digits) { mod *= 10 }
        return (bin % mod).toString().padStart(digits, '0')
    }

    /**
     * 코드가 맞으면 그 코드의 시간 단계(step)를, 아니면 null.
     *
     * @param lastUsedStep 이미 쓴 단계. 이보다 큰 단계만 받아 같은 코드를 두 번 쓰지 못하게 한다.
     * @param pastSteps 과거로 허용할 단계 수 (문자 지연, 폰 시계 오차). 10 → 5분.
     * @param futureSteps 미래로 허용할 단계 수 (폰 시계가 느린 경우).
     */
    fun verify(
        secret: ByteArray,
        code: String,
        nowMs: Long,
        lastUsedStep: Long,
        pastSteps: Int,
        futureSteps: Int,
    ): Long? {
        if (!CODE.matches(code)) return null
        val now = step(nowMs)
        var match: Long? = null
        // 시간이 일정하도록 모든 후보를 다 비교한다.
        for (s in (now - pastSteps)..(now + futureSteps)) {
            if (s > lastUsedStep && MessageDigest.isEqual(code(secret, s).toByteArray(), code.toByteArray())) match = s
        }
        return match
    }

    /** OTP 앱 등록용 주소 (QR 코드로 보여 준다). */
    fun uri(secret: ByteArray, account: String, issuer: String = "KidGuard"): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return "otpauth://totp/${enc(issuer)}:${enc(account)}?secret=${Base32.encode(secret)}" +
            "&issuer=${enc(issuer)}&algorithm=SHA1&digits=$DIGITS&period=$STEP_SECONDS"
    }
}

/** RFC 4648 Base32 (OTP 앱에 비밀키를 손으로 입력할 때 쓰는 형식). */
object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun encode(data: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0; var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF); bits += 8
            while (bits >= 5) { sb.append(ALPHABET[(buffer shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun decode(text: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0; var bits = 0
        for (c in text.uppercase().filter { it != '=' && !it.isWhitespace() && it != '-' }) {
            val v = ALPHABET.indexOf(c).takeIf { it >= 0 } ?: return null
            buffer = (buffer shl 5) or v; bits += 5
            if (bits >= 8) { out.write((buffer shr (bits - 8)) and 0xFF); bits -= 8 }
        }
        return out.toByteArray()
    }
}
