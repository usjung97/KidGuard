package kidguard.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 마스터키 = 1회용 비상 코드 묶음 (2단계 로그인의 "백업 코드"와 같은 방식).
 *
 * - 부모 폰을 쓸 수 없을 때를 위해 처음 설정 때 8개를 만들어 종이에 적어 둔다.
 * - 각 코드는 한 번 쓰면 사라진다. 아이에게 하나를 불러 줘도 그 코드는 다시 쓸 수 없다.
 * - 폰에는 코드 자체가 아니라 해시만 저장한다.
 * - 코드는 숫자 6자리(보호자가 정한 방식: 불러 주고 적기 쉽게). 8개 중 하나를 맞힐 확률은 한 번에 12만5천분의 1이고,
 *   틀리면 10번마다 1시간씩 받지 않으므로([SmsGate.MASTER_MAX_FAILURES]) 찍어서 맞히기는 어렵다.
 * - OTP 코드와 모양이 같아서, 문자에서는 보호자 번호면 OTP 를 먼저 보고 아니면 비상 코드로 본다 ([SmsGate]).
 * - 예전 버전의 10자리 영문·숫자 코드(ABCDE-FGHJK)도 그대로 받는다 (적어 둔 종이가 무효가 되지 않게).
 */
object MasterCodes {
    /** 예전 10자리 코드의 글자 (헷갈리는 0/O/1/I/L 없음). */
    private const val LEGACY_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    private const val LEGACY_LENGTH = 10
    const val LENGTH = 6
    const val COUNT = 8
    private const val ITERATIONS = 10_000

    data class Book(val salt: ByteArray, val hashes: List<String>) {
        val remaining get() = hashes.size
        fun without(index: Int) = copy(hashes = hashes.filterIndexed { i, _ -> i != index })

        override fun equals(other: Any?) = other is Book && salt.contentEquals(other.salt) && hashes == other.hashes
        override fun hashCode() = hashes.hashCode()
    }

    /** 새 코드 묶음. 사람이 볼 코드 목록과 폰에 저장할 [Book] 을 돌려준다. */
    fun generate(count: Int = COUNT, random: SecureRandom = SecureRandom()): Pair<List<String>, Book> {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        // 서로 다르고, 000000·123456 처럼 너무 쉬운 코드는 쓰지 않는다.
        val codes = LinkedHashSet<String>()
        while (codes.size < count) {
            val c = random.nextInt(1_000_000).toString().padStart(LENGTH, '0')
            if (!weak(c)) codes += c
        }
        return codes.toList() to Book(salt, codes.map { hash(it, salt) })
    }

    /** 같은 숫자 반복, 연속 숫자 (000000, 123456, 987654). */
    internal fun weak(c: String) = c.toSet().size == 1 || c.zipWithNext().all { (a, b) -> b - a == 1 } || c.zipWithNext().all { (a, b) -> a - b == 1 }

    /** 보여 줄 모양: 6자리는 그대로 ("482913"), 예전 코드는 "ABCDE-FGHJK". */
    fun format(code: String) = normalize(code)?.let { if (it.length == LEGACY_LENGTH) it.substring(0, 5) + "-" + it.substring(5) else it } ?: code

    /** 대소문자, 하이픈, 공백을 무시한다. 비상 코드 형식(6자리 숫자 또는 예전 10자리)이 아니면 null. */
    fun normalize(input: String): String? {
        val c = input.uppercase().filter { it != '-' && !it.isWhitespace() }
        return c.takeIf { isNew(it) || isLegacy(it) }
    }

    private fun isNew(c: String) = c.length == LENGTH && c.all(Char::isDigit)
    private fun isLegacy(c: String) = c.length == LEGACY_LENGTH && c.all { ch -> ch in LEGACY_ALPHABET } && c.any { ch -> ch.isLetter() }

    fun looksLike(input: String) = normalize(input) != null

    /** 예전 10자리 코드 모양 (6자리 숫자는 OTP 와 같은 모양이라 여기에 들지 않는다). */
    fun looksLikeLegacy(input: String) = normalize(input)?.length == LEGACY_LENGTH

    /** 맞는 코드의 위치. 없으면 null. 쓴 코드는 호출자가 [Book.without] 으로 지워야 한다. */
    fun match(input: String, book: Book): Int? {
        val c = normalize(input) ?: return null
        val h = hash(c, book.salt).toByteArray()
        var found: Int? = null
        book.hashes.forEachIndexed { i, stored -> if (MessageDigest.isEqual(h, stored.toByteArray())) found = i }
        return found
    }

    private fun hash(code: String, salt: ByteArray): String {
        val spec = PBEKeySpec(code.toCharArray(), salt, ITERATIONS, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return key.joinToString("") { "%02x".format(it) }
    }
}

/**
 * 새 비상 코드를 보호자 앱으로 옮기기 (자녀 폰에 메일 계정이 없어도 되게).
 *
 * - 처음 설정·자녀 폰에서 만들 때: 자녀 폰 화면의 QR([qr]) → 보호자 앱으로 찍기. 인터넷이 없어도 된다.
 * - 멀리서 `MASTER NEW APP`: 인터넷 제어 답장으로 ([message]).
 *
 * 둘 다 연결 키로 암호화하므로, 다른 QR 앱이 찍거나 데이터베이스를 봐도 코드를 알 수 없다.
 * 보호자 앱은 받은 코드를 보여 주고, 보호자 폰의 메일·메모 앱으로 보관하게 한다.
 */
object MasterTransfer {
    const val QR_PREFIX = "kidguard-codes:"
    /** 인터넷 답장 중 비상 코드를 담은 것 (기록에 남기지 않고 따로 처리). */
    const val MESSAGE_PREFIX = "[KidGuard-CODES] "

    fun qr(secret: ByteArray, codes: List<String>, nowMs: Long): String =
        QR_PREFIX + RemoteCrypto.seal(secret, RemoteCrypto.Direction.TO_PARENT, MESSAGE_PREFIX + codes.joinToString(" "), nowMs)

    fun message(codes: List<String>): String = MESSAGE_PREFIX + codes.joinToString(" ")

    fun isQr(text: String) = text.startsWith(QR_PREFIX)

    /** QR 내용을 연다. 키가 다르거나 형식이 틀리면 null. */
    fun openQr(secret: ByteArray, text: String): List<String>? {
        if (!isQr(text)) return null
        val m = RemoteCrypto.open(secret, RemoteCrypto.Direction.TO_PARENT, text.removePrefix(QR_PREFIX)) ?: return null
        return parse(m.body)
    }

    /** "[KidGuard-CODES] 482913 ..." → 코드 목록. 아니면 null. */
    fun parse(body: String): List<String>? {
        if (!body.startsWith(MESSAGE_PREFIX)) return null
        val codes = body.removePrefix(MESSAGE_PREFIX).trim().split(Regex("\\s+"))
        return codes.takeIf { c -> c.isNotEmpty() && c.all { MasterCodes.looksLike(it) } }?.map { MasterCodes.format(it) }
    }

    /** 보호자 폰의 메일·메모 앱에 넣을 글. */
    fun shareText(codes: List<String>, whenText: String): String = buildString {
        appendLine("KidGuard 비상 마스터키 ($whenText 만듦)")
        appendLine()
        codes.forEachIndexed { i, c -> appendLine("${i + 1}. $c") }
        appendLine()
        appendLine("각 코드는 한 번만 쓸 수 있습니다. 보호자 휴대폰을 쓸 수 없을 때:")
        appendLine("- 빌린 휴대폰에서 자녀 폰으로 'KG 코드' 문자 → 15분 동안 문자로 관리")
        appendLine("- 자녀에게 코드 하나를 불러 주고 자녀 폰 화면에 넣게 하기 → 정한 시간 동안만 해제")
        append("새 코드를 만들면 이 코드들은 모두 무효가 됩니다.")
    }
}
