package kidguard.core

object Domains {
    private val LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

    /** 소문자로 바꾸고 끝의 점을 떼어낸다. 올바른 호스트 이름이 아니면 null. */
    fun normalize(raw: String): String? {
        val d = raw.trim().lowercase().removeSuffix(".")
        if (d.isEmpty() || d.length > 253) return null
        val labels = d.split('.')
        if (labels.size < 2 || labels.any { !LABEL.matches(it) }) return null
        return d
    }
}

/**
 * 허용 도메인 목록. "ebs.co.kr" 을 허용하면 "ebs.co.kr" 과 "www.ebs.co.kr" 은 통과하고
 * "notebs.co.kr" 은 막는다.
 */
class DomainAllowlist(domains: Collection<String> = emptyList()) {
    private val entries = domains.mapNotNull { Domains.normalize(it) }.toMutableSet()

    val all: Set<String> get() = entries.toSortedSet()

    fun add(domain: String): Boolean = Domains.normalize(domain)?.let { entries.add(it) } ?: false
    fun remove(domain: String): Boolean = Domains.normalize(domain)?.let { entries.remove(it) } ?: false

    fun isAllowed(host: String): Boolean {
        val h = host.lowercase().removeSuffix(".")
        return entries.any { h == it || h.endsWith(".$it") }
    }
}
