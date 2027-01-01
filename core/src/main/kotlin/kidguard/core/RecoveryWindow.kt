package kidguard.core

/**
 * 비상 코드로 요청하는 "기다렸다가 하는" 일 (연결 복구, 완전 해제).
 *
 * 요청하면 [DELAY_MS](24시간) 뒤부터 [WINDOW_MS](48시간) 동안만 할 수 있다. 자녀가 비상 코드를 알게 되어도
 * 보호자가 알림을 받고 그 사이에 취소할 수 있도록 기다리게 한다. 한 번에 하나만 요청할 수 있다.
 */
object RecoveryWindow {
    const val DELAY_MS = 24 * 3_600_000L
    const val WINDOW_MS = 48 * 3_600_000L

    enum class Kind(val word: String, val label: String) {
        /** 보호자 코드 없이 새 보호자 앱 연결. */
        LINK("LINK", "보호자 연결 복구"),
        /** 새 보호자 앱 없이 완전 해제 (관리 권한 삭제, 앱을 지울 수 있게 됨). */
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
