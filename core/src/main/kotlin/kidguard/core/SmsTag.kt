package kidguard.core

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 자녀 폰이 보내는 문자 끝의 짧은 확인 꼬리표 (" ~AB12CD"). 연결 키로 만들므로 연결 키를 가진 보호자 앱만 확인할 수 있다.
 * 자녀 폰 번호가 바뀌었을 때(새 유심), 모르는 번호에서 온 문자라도 꼬리표가 맞으면 자녀 폰이 보낸 것으로 인정한다.
 */
object SmsTag {
    private const val MARK = " ~"
    private const val LENGTH = 6
    private val PATTERN = Regex(" ~[A-Z2-7]{$LENGTH}$")

    fun tag(secret: ByteArray, body: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }
        return Base32.encode(mac.doFinal(("kidguard-sms-v1\n" + body.trim()).toByteArray(Charsets.UTF_8))).take(LENGTH)
    }

    fun append(secret: ByteArray, body: String) = body.trimEnd() + MARK + tag(secret, body)

    /** 꼬리표가 맞으면 꼬리표를 뗀 본문. 없거나 틀리면 null. */
    fun verify(secret: ByteArray, text: String): String? {
        val t = text.trimEnd()
        if (!PATTERN.containsMatchIn(t)) return null
        val body = t.substring(0, t.length - MARK.length - LENGTH)
        return body.takeIf { tag(secret, it) == t.takeLast(LENGTH) }
    }

    /** 보여 줄 때는 꼬리표를 뗀다 (확인은 하지 않음). */
    fun strip(text: String): String = text.trimEnd().replace(PATTERN, "")
}
