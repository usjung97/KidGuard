package kidguard.core

import java.net.URLDecoder

/**
 * 보호자 앱의 자녀 폰 목록에서 "이 문자·답장은 어느 자녀 것인가"를 찾는다.
 * 문자는 보낸 번호로, 인터넷 답장은 우편함(연결 키에서 만든 채널)으로 찾는다.
 */
object KidDirectory {
    data class Kid(val id: String, val number: String, val secret: ByteArray?) {
        override fun equals(other: Any?) = other is Kid && id == other.id
        override fun hashCode() = id.hashCode()
    }

    /** 보낸 번호가 같은 첫 자녀. 없으면 null. */
    fun bySender(kids: List<Kid>, sender: String): Kid? = kids.firstOrNull { it.number.isNotBlank() && PhoneNumbers.same(it.number, sender) }

    /** 우편함 이름이 같은 자녀. */
    fun byChannel(kids: List<Kid>, channel: String): Kid? = kids.firstOrNull { k -> k.secret?.let { RemoteCrypto.channelId(it) } == channel }

    /** 같은 연결 키가 이미 등록된 자녀 (같은 자녀 폰을 두 번 추가하지 않게). */
    fun bySecret(kids: List<Kid>, secret: ByteArray): Kid? = kids.firstOrNull { it.secret?.contentEquals(secret) == true }

    /** 새 자녀 id: 지금 것보다 큰 숫자. */
    fun nextId(ids: List<String>): String = ((ids.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()

    /** 자녀 폰 QR(otpauth://totp/KidGuard:첫째?...)의 계정 이름. 예전 QR의 기본값("자녀 폰")이나 없으면 null. */
    fun nameFromOtpUri(uri: String): String? {
        if (!uri.startsWith("otpauth://")) return null
        val path = uri.substringAfter("otpauth://totp/", "").substringBefore('?')
        val label = runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        val account = label.substringAfter(':', label).trim()
        return account.takeIf { it.isNotEmpty() && it != DEFAULT_NAME }
    }

    const val DEFAULT_NAME = "자녀 폰"
}
