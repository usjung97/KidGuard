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

/**
 * 사이트 허용 규칙: 모든 앱 공통 목록 + 앱별 추가 목록.
 *  - 앱을 알면: 공통 목록이나 그 앱의 목록에 있으면 통과. "자기 목록만"인 앱은 공통 목록을 쓰지 않는다.
 *  - 어느 앱의 질의인지 모르면(시스템이 대신 보낸 DNS 등): 공통 목록이나 **어느 앱이든** 앱별 목록에 있으면 통과.
 *    앱별 허용이 동작하지 않는 것보다, 앱을 모를 때 조금 넓게 여는 쪽을 고른다 (README 한계 참고).
 * 같은 UID를 나눠 쓰는 앱들(shared UID)은 그중 하나라도 허용하면 통과.
 */
class SiteRules(
    val common: DomainAllowlist = DomainAllowlist(),
    val perApp: Map<String, DomainAllowlist> = emptyMap(),
    val ownOnly: Set<String> = emptySet(),
) {
    enum class Via { COMMON, APP, UNKNOWN_APP, NONE }

    /** 통과 여부와 어느 목록 덕분인지. [packages] 가 null 이면 앱을 모름. */
    fun decide(host: String, packages: Set<String>?): Via {
        if (packages == null) return when {
            common.isAllowed(host) -> Via.COMMON
            perApp.values.any { it.isAllowed(host) } -> Via.UNKNOWN_APP
            else -> Via.NONE
        }
        if (packages.any { perApp[it]?.isAllowed(host) == true }) return Via.APP
        val usesCommon = packages.isEmpty() || packages.any { it !in ownOnly }
        return if (usesCommon && common.isAllowed(host)) Via.COMMON else Via.NONE
    }

    fun isAllowed(host: String, packages: Set<String>?) = decide(host, packages) != Via.NONE

    fun forApp(pkg: String): DomainAllowlist = perApp[pkg] ?: DomainAllowlist()

    fun withApp(pkg: String, list: DomainAllowlist): SiteRules =
        SiteRules(common, if (list.all.isEmpty()) perApp - pkg else perApp + (pkg to list), if (list.all.isEmpty()) ownOnly - pkg else ownOnly)

    fun withOwnOnly(pkg: String, on: Boolean) = SiteRules(common, perApp, if (on) ownOnly + pkg else ownOnly - pkg)

    /** 앱별 목록을 저장·답장용 글로: "패키지=도메인,도메인" 줄, 자기 목록만이면 "패키지!=…". */
    fun appsText(): String = perApp.toSortedMap().entries.joinToString("\n") { (pkg, l) ->
        pkg + (if (pkg in ownOnly) "!=" else "=") + l.all.joinToString(",")
    }

    companion object {
        fun parseApps(common: DomainAllowlist, text: String): SiteRules {
            val per = mutableMapOf<String, DomainAllowlist>()
            val only = mutableSetOf<String>()
            text.lines().forEach { line ->
                val i = line.indexOf('=')
                if (i <= 0) return@forEach
                val own = line[i - 1] == '!'
                val pkg = line.substring(0, if (own) i - 1 else i).trim()
                if (!Packages.isValid(pkg)) return@forEach
                val list = DomainAllowlist(line.substring(i + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() })
                if (list.all.isNotEmpty()) { per[pkg] = list; if (own) only += pkg }
            }
            return SiteRules(common, per, only)
        }
    }
}
