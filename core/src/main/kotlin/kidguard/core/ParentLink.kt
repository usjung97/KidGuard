package kidguard.core

/**
 * 부모 앱 쪽 문자 전송 계획. 아들 폰의 [SmsGate] 규칙에 맞춰 OTP 코드를 언제 붙일지 정한다.
 *
 *  - 관리 모드가 열려 있다고 보이면 코드 없이 "KG <명령>"
 *  - 아니면 "KG <코드> <명령>" (코드와 명령을 한 번에 보내 관리 모드도 연다)
 *  - 같은 30초 안에 코드가 또 필요하면 다음 단계 코드를 쓴다 (아들 폰은 2단계 앞까지 받음)
 *  - 아들 폰이 "관리 모드가 아닙니다" / "코드가 맞지 않습니다" 라고 답하면 한 번 자동으로 다시 보낸다
 */
object ParentLink {
    /** 아들 폰의 관리 모드(15분)보다 조금 짧게 잡아, 끝나기 직전에는 코드를 다시 붙인다. */
    const val SESSION_MS = SmsGate.SESSION_MS - 2 * 60_000L

    data class State(
        val lastUsedStep: Long = -1,
        val sessionUntilMs: Long = 0,
        /** 마지막으로 보낸 명령 (자동 재전송용). */
        val lastCommand: String? = null,
        val lastSentAtMs: Long = 0,
        /** 이미 한 번 자동 재전송했는지. */
        val retried: Boolean = false,
    ) {
        fun sessionOpen(nowMs: Long) = nowMs < sessionUntilMs
    }

    data class Plan(val message: String, val state: State)

    /**
     * @param command "OPEN 30" 처럼 KG 뒤에 올 부분. 빈 문자열이면 관리 모드만 연다.
     * @param forceCode 관리 모드가 열려 있어도 코드를 붙인다 (재전송 때).
     * @return 보낼 문자. 지금 쓸 수 있는 코드가 없으면 null (몇 초 뒤 다시).
     */
    fun plan(secret: ByteArray, nowMs: Long, state: State, command: String, forceCode: Boolean = false): Plan? {
        val cmd = command.trim()
        if (!forceCode && cmd.isNotEmpty() && state.sessionOpen(nowMs)) {
            return Plan("KG $cmd", state.copy(sessionUntilMs = nowMs + SESSION_MS, lastCommand = cmd, lastSentAtMs = nowMs, retried = false))
        }
        val now = Totp.step(nowMs)
        // 현재 단계 또는 바로 다음 단계까지만 (부모 폰 시계가 조금 빨라도 아들 폰이 받도록 여유를 둔다)
        val step = maxOf(now, state.lastUsedStep + 1).takeIf { it <= now + 1 } ?: return null
        val code = Totp.code(secret, step)
        val message = if (cmd.isEmpty()) "KG $code" else "KG $code $cmd"
        return Plan(message, State(step, nowMs + SESSION_MS, cmd.ifEmpty { null }, nowMs, retried = false))
    }

    data class ReplyEffect(val state: State, val resend: Plan? = null, val note: String? = null)

    /** 아들 폰의 답장을 보고 상태를 고치고, 필요하면 한 번 다시 보낸다. */
    fun onReply(secret: ByteArray, nowMs: Long, state: State, text: String): ReplyEffect {
        val recent = nowMs - state.lastSentAtMs < 10 * 60_000L
        return when {
            text.contains("관리 모드를 닫았습니다") -> ReplyEffect(state.copy(sessionUntilMs = 0))
            text.contains("관리 모드 열림") -> ReplyEffect(state.copy(sessionUntilMs = maxOf(state.sessionUntilMs, nowMs + SESSION_MS)))
            text.contains("관리 모드가 아닙니다") || text.contains("코드가 맞지 않습니다") -> {
                val closed = state.copy(sessionUntilMs = 0)
                val cmd = state.lastCommand
                if (recent && !state.retried && cmd != null) {
                    val again = plan(secret, nowMs, closed, cmd, forceCode = true)
                        ?: plan(secret, nowMs + Totp.STEP_SECONDS * 1000, closed, cmd, forceCode = true)
                    if (again != null) {
                        return ReplyEffect(again.state.copy(retried = true), again.copy(state = again.state.copy(retried = true)),
                            "자녀 폰이 코드를 받지 않아 새 코드로 다시 보냈습니다")
                    }
                }
                ReplyEffect(closed, note = if (text.contains("코드가 맞지 않습니다"))
                    "코드가 계속 맞지 않으면 두 폰의 시계를 확인하세요 (상태의 '시계 차이')" else null)
            }
            text.contains("여러 번 틀려") -> ReplyEffect(state.copy(sessionUntilMs = 0), note = "코드를 여러 번 틀려 자녀 폰이 잠시 코드를 받지 않습니다")
            else -> ReplyEffect(state)
        }
    }
}

/** 아들 폰의 상태 문자(STATUS 답장, 매일 보고)를 읽는다. */
data class KidStatus(
    val phoneClock: String? = null,
    val deviceOwner: Boolean? = null,
    val vpnOn: Boolean? = null,
    val openMinutes: Int = 0,
    val masterLeft: Int? = null,
    val now: String? = null,
    val usage: String? = null,
    /** 일시 해제 중이면 그 설명 (예: "14:30까지", "다시 켤 때까지"). */
    val suspended: String? = null,
    /** 자녀 폰 KidGuard 버전 (예: "0.4-poc"). 0.4 이전 버전은 보내지 않는다. */
    val version: String? = null,
    /** 자녀 폰이 읽은 자기 번호 (번호가 바뀌었는지 보호자 앱이 확인). */
    val phone: String? = null,
    /** 보호 모드 ("모드=가벼운"). 예전 버전과 강한 모드는 보내지 않으므로 null 이면 강한 모드로 본다. */
    val mode: ProtectionMode? = null,
    /** 가벼운 모드에서 빠진 권한 ("빠짐=VPN,접근성"). 강한 모드는 null. */
    val missing: List<LightPermissions.Key>? = null,
) {
    /** 가벼운 모드인지 (보호자 앱: 관리 권한 없음을 "보호 꺼짐"으로 보지 않는다). */
    val isLight: Boolean get() = mode == ProtectionMode.LIGHT

    companion object {
        fun parse(text: String): KidStatus? {
            if (!text.contains("폰시각")) return null
            val parts = text.substring(text.indexOf("폰시각")).split(" | ").map { it.trim() }
            var s = KidStatus()
            for (p in parts) s = when {
                p.startsWith("폰시각") -> s.copy(phoneClock = Regex("\\d{1,2}:\\d{2}").find(p)?.value)
                p.startsWith("DO=") -> s.copy(deviceOwner = p.removePrefix("DO=") == "예")
                p.startsWith("VPN=") -> s.copy(vpnOn = p.removePrefix("VPN=") == "켜짐")
                p.startsWith("인터넷전체허용") -> s.copy(openMinutes = Regex("\\d+").find(p)?.value?.toInt() ?: 0)
                p.startsWith("마스터키") -> s.copy(masterLeft = Regex("\\d+").find(p)?.value?.toInt())
                p.startsWith("지금:") -> s.copy(now = p.removePrefix("지금:").trim())
                p.startsWith("사용량:") -> s.copy(usage = p.removePrefix("사용량:").trim())
                p.startsWith("일시해제") -> s.copy(suspended = p.removePrefix("일시해제").trim())
                p.startsWith("버전 ") -> s.copy(version = p.removePrefix("버전 ").trim())
                p.startsWith("번호 ") -> s.copy(phone = p.removePrefix("번호 ").trim())
                p.startsWith("모드=") -> s.copy(mode = ProtectionMode.fromWord(p.removePrefix("모드=")))
                p.startsWith("빠짐=") -> s.copy(missing = LightPermissions.parseMissing(p))
                else -> s
            }
            return s
        }

        /** 아들 폰 시계와 부모 폰 시계의 차이(분). 자정 근처도 처리한다. */
        fun clockDriftMinutes(phoneClock: String, parentHour: Int, parentMinute: Int): Int? {
            val (h, m) = phoneClock.split(':').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
            var d = (h * 60 + m) - (parentHour * 60 + parentMinute)
            if (d > 720) d -= 1440
            if (d < -720) d += 1440
            return d
        }
    }
}
