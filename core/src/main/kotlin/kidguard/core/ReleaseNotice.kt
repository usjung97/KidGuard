package kidguard.core

/**
 * 완전 해제(RELEASE) 알림: 자녀 폰이 관리 권한을 지우기 직전에 모든 보호자에게 보내는 마지막 소식.
 * "[KidGuard] RELEASE: 완전 해제됨 (자녀 폰 보호자 설정에서) 1월 2일 18:30. 이제 앱을 지울 수 있습니다. 다시 쓰려면 초기화 후 재등록"
 * RELEASE 명령의 답장도 같은 형식이라 보호자 앱이 한 가지로 알아본다.
 */
object ReleaseNotice {
    private const val HEAD = "완전 해제됨"
    private val PATTERN = Regex("RELEASE:\\s*$HEAD \\((.*?)\\) ([^.]+)\\.")

    data class Released(val how: String, val whenText: String)

    /** [how]: 어디서 했는지, [whenText]: "1월 2일 18:30". */
    fun body(how: String, whenText: String) = "$HEAD ($how) $whenText. 이제 앱을 지울 수 있습니다. 다시 쓰려면 초기화 후 재등록"

    fun parse(text: String): Released? = PATTERN.find(text)?.let { Released(it.groupValues[1], it.groupValues[2].trim()) }
}
