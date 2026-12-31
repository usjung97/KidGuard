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
 * - 코드는 31종 문자 10자리(약 50비트)라 맞혀서 찾을 수 없다. 헷갈리는 0/O/1/I/L은 쓰지 않는다.
 */
object MasterCodes {
    private const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    const val LENGTH = 10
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
        // 숫자만으로 된 코드는 OTP 코드와 헷갈리지 않도록 쓰지 않는다 (확률 약 100만분의 1).
        fun one(): String = generateSequence { String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] }) }
            .first { it.any(Char::isLetter) }
        val codes = List(count) { one() }
        return codes.map { format(it) } to Book(salt, codes.map { hash(it, salt) })
    }

    /** "ABCDE-FGHJK" 처럼 보기 좋게. */
    fun format(code: String) = normalize(code)?.let { it.substring(0, 5) + "-" + it.substring(5) } ?: code

    /** 대소문자, 하이픈, 공백을 무시한다. 마스터키 형식이 아니면 null. */
    fun normalize(input: String): String? {
        val c = input.uppercase().filter { it != '-' && !it.isWhitespace() }
        return c.takeIf { it.length == LENGTH && it.all { ch -> ch in ALPHABET } && it.any { ch -> ch.isLetter() } }
    }

    fun looksLike(input: String) = normalize(input) != null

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
