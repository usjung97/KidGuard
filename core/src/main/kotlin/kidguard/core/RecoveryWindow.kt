package kidguard.core

/**
 * 비상 코드로 여는 "보호자 연결 복구" 창: 지금부터 [WINDOW_MS](2시간) 동안 보호자 코드 없이 새 보호자 앱을 연결할 수 있다.
 *
 * 예전에는 24시간을 기다리게 했지만, 사용자(보호자)가 정한 방침에 따라 기다리지 않는다:
 * 가정용 도구이고, 자녀가 비상 코드를 알게 되는 경우는 상정하지 않으며, 알게 되면 비상 코드를 새로 만든다.
 */
object RecoveryWindow {
    const val DELAY_MS = 0L
    const val WINDOW_MS = 2 * 3_600_000L

    enum class Kind(val word: String, val label: String) {
        /** 보호자 코드 없이 새 보호자 앱 연결. */
        LINK("LINK", "보호자 연결 복구"),
        /** 예전 버전의 "24시간 뒤 완전 해제" 요청 (이제는 비상 코드로 바로 하므로 읽어서 지우기만 한다). */
        RELEASE("RELEASE", "완전 해제");

        companion object {
            /** 저장된 값. 예전 버전(종류 없음)은 연결 복구. */
            fun of(word: String?) = entries.firstOrNull { it.word == word } ?: LINK
        }
    }

    enum class Phase { NONE, WAITING, READY }

    data class Request(val kind: Kind, val readyAt: Long, val until: Long)

    fun phase(readyAt: Long, until: Long, now: Long): Phase = when {
        readyAt <= 0 || now >= until -> Phase.NONE
        now < readyAt -> Phase.WAITING
        else -> Phase.READY
    }

    fun plan(kind: Kind, now: Long) = Request(kind, now + DELAY_MS, now + DELAY_MS + WINDOW_MS)
}
