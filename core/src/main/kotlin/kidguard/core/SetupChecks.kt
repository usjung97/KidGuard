package kidguard.core

/**
 * 등록·연결 중 흔한 실수를 막는 검사 (자녀 폰 처음 설정, 보호자 앱 연결).
 * [errors] 가 있으면 다음으로 넘어가지 않고, [warnings] 는 "맞나요?" 확인 창에 보여 준다.
 */
object SetupChecks {
    data class Result(val errors: List<String>, val warnings: List<String>) {
        val ok get() = errors.isEmpty()
    }

    /** 휴대폰 번호(010·011·016·017·018·019, 10~11자리). */
    fun isMobile(number: String): Boolean {
        val d = PhoneNumbers.normalize(number)
        return d.length in 10..11 && Regex("^01[016789]").containsMatchIn(d)
    }

    /** 자녀 폰에 넣는 보호자 번호: 형식, 중복, 이 폰 자신의 번호. */
    fun guardianNumbers(numbers: List<String>, ownNumber: String?): Result {
        val errors = mutableListOf<String>(); val warnings = mutableListOf<String>()
        if (numbers.isEmpty()) errors += "보호자 휴대폰 번호를 넣어 주세요."
        numbers.forEach { n ->
            val d = PhoneNumbers.normalize(n)
            when {
                d.length < 10 -> errors += "'${n.trim()}': 번호가 짧습니다 (10자리 이상)."
                ownNumber != null && PhoneNumbers.same(n, ownNumber) -> errors += "'${PhoneNumbers.format(n)}'은(는) 이 폰(자녀 폰) 자신의 번호입니다. 보호자 휴대폰 번호를 넣어 주세요."
                !isMobile(n) -> warnings += "'${PhoneNumbers.format(n)}'은(는) 휴대폰 번호(010…)가 아닌 것 같습니다. 문자를 받을 수 있는 번호인지 확인하세요."
            }
        }
        val dup = numbers.groupBy { PhoneNumbers.normalize(it) }.filter { it.key.isNotEmpty() && it.value.size > 1 }.keys
        dup.forEach { errors += "'${PhoneNumbers.format(it)}'을(를) 두 번 넣었습니다." }
        return Result(errors, warnings)
    }

    /** 보호자 앱에 넣는 자녀 폰 번호: 형식, 보호자 번호(QR에 실려 온 값)와 같은지. */
    fun childNumber(number: String, guardianNumbers: List<String>): Result {
        val errors = mutableListOf<String>(); val warnings = mutableListOf<String>()
        when {
            PhoneNumbers.normalize(number).length < 10 -> errors += "휴대폰 번호를 10자리 이상 넣어 주세요."
            guardianNumbers.any { PhoneNumbers.same(it, number) } -> errors += "'${PhoneNumbers.format(number)}'은(는) 보호자 휴대폰 번호입니다 (자녀 폰에 보호자 번호로 넣은 값). 자녀 폰의 번호를 넣어 주세요."
            !isMobile(number) -> warnings += "휴대폰 번호(010…)가 아닌 것 같습니다. 자녀 폰의 문자 번호인지 확인하세요."
        }
        return Result(errors, warnings)
    }

    /** 6자리가 틀렸을 때: 이 폰 시각이 자동 시간과 얼마나 어긋났는지 (분). 모르면 null. */
    fun clockSkewMinutes(phoneMs: Long, networkMs: Long?): Long? = networkMs?.let { kotlin.math.abs(phoneMs - it) / 60_000 }

    /** 등록 QR 이 가리키는 APK 주소를 HEAD 로 확인한 결과. */
    fun apkCheck(httpCode: Int?, contentType: String?, length: Long?): Pair<Boolean, String> = when {
        httpCode == null -> false to "주소에 연결하지 못했습니다. 이 폰의 인터넷 연결을 확인하세요 (자녀 폰은 따로 확인)."
        httpCode == 404 -> false to "릴리스에 kidguard-child.apk가 없습니다 (404). 최신 릴리스를 다시 만들거나 파일을 확인하세요."
        httpCode in 401..403 -> false to "내려받기가 거절됐습니다 ($httpCode). 저장소가 비공개면 자녀 폰이 받을 수 없습니다. 공개 저장소에서 릴리스하세요."
        httpCode !in 200..299 -> false to "내려받을 수 없습니다 (HTTP $httpCode)."
        contentType != null && contentType.startsWith("text/html") -> false to "APK가 아니라 웹 페이지가 내려옵니다. 주소를 확인하세요."
        length != null && length in 0 until 500_000 -> false to "파일이 너무 작습니다 (${length / 1024} KB). 릴리스 파일을 확인하세요."
        else -> true to ("자녀 폰 앱을 내려받을 수 있습니다" + (length?.takeIf { it > 0 }?.let { " (${"%.1f".format(it / 1_048_576.0)} MB)" } ?: ""))
    }
}
