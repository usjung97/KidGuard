package kidguard.core

/**
 * 관리 권한(Device Owner) 등록 전 점검의 결론. 앱이 볼 수 없는 것(Google·삼성 계정)이 있으므로
 * "확실히 막힘 / 직접 확인 필요 / 등록할 수 있음" 셋으로 나눈다. 초록색은 문제없음이 확실할 때만.
 */
object OwnerVerdict {
    enum class Level { BLOCKED, CHECK, OK }

    data class Verdict(val level: Level, val reasons: List<String>, val toCheck: List<String>)

    /**
     * @param visibleAccounts 앱에 보이는 계정 (있으면 확실히 막힘)
     * @param accountApps 설치된, 계정을 만드는 앱 (로그인했으면 계정이 남음: 막힘으로 본다)
     * @param profiles 사용자·프로필 수 (2 이상이면 막힘)
     * @param googleChecked / samsungChecked 보호자가 계정 관리에서 직접 확인하고 "없음(지웠습니다)"을 눌렀는지
     */
    fun of(visibleAccounts: List<String>, accountApps: List<String>, profiles: Int, googleChecked: Boolean, samsungChecked: Boolean): Verdict {
        val reasons = buildList {
            if (visibleAccounts.isNotEmpty()) add("계정 ${visibleAccounts.size}개 (${visibleAccounts.joinToString(", ") { it.substringAfter(": ") }})")
            if (profiles > 1) add("추가 프로필 ${profiles - 1}개 (보안 폴더·듀얼 메신저·업무 프로필)")
            if (accountApps.isNotEmpty()) add("계정을 만드는 앱 (${accountApps.joinToString(", ")})")
        }
        val toCheck = buildList {
            if (!googleChecked) add("Google 계정")
            if (!samsungChecked) add("삼성 계정")
        }
        val level = when {
            reasons.isNotEmpty() -> Level.BLOCKED
            toCheck.isNotEmpty() -> Level.CHECK
            else -> Level.OK
        }
        return Verdict(level, reasons, toCheck)
    }

    fun headline(v: Verdict): String = when (v.level) {
        Level.BLOCKED -> "지금은 보호 기능을 켤 수 없습니다: " + v.reasons.joinToString(", ") + " 때문입니다. 아래 안내대로 지우세요." +
            (if (v.toCheck.isNotEmpty()) " ${v.toCheck.joinToString("·")}도 직접 확인하세요." else "")
        Level.CHECK -> "앱이 확인한 항목은 괜찮습니다. 하지만 ${v.toCheck.joinToString("·")}은 앱이 볼 수 없으니 '계정 관리 열기'에서 직접 확인하고, 없으면 '없음'을 눌러 주세요."
        Level.OK -> "등록할 수 있습니다. 확인한 항목에 막는 것이 없습니다 (마지막 확인은 PC의 dumpsys 명령)."
    }
}
