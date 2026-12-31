package com.kidguard.app

/**
 * Samsung Knox 전용 정책 자리.
 *
 * Knox SDK(.aar)는 Samsung 개발자 사이트에서 로그인 후 내려받아야 하고, 실행 시 Knox 라이선스
 * 활성화가 필요하다. 그래서 이 기술 검증에는 포함하지 않았다. 표준 Device Owner API로 막을 수 없는
 * 아래 항목들이 Knox로 필요한 부분이다. API 이름은 Knox SDK 문서에서 확인한 뒤 구현할 것.
 *
 *  - 다운로드 모드(Odin) / 리커버리 모드에서의 초기화·펌웨어 설치 차단
 *  - 앱별·도메인별 방화벽 (VPN 없이 도메인 필터링이 가능한지 비교 대상)
 *  - 설정 앱의 특정 메뉴 숨기기, Samsung 전용 기능(Secure Folder, 듀얼 메신저 등) 차단
 *  - OTA 업데이트 시점 통제 (업데이트 후 정책 동작 확인용)
 */
interface KnoxPolicy {
    fun isAvailable(): Boolean
    fun applyBaseline(): List<String>
}

object NoKnox : KnoxPolicy {
    override fun isAvailable() = false
    override fun applyBaseline() = listOf("- Knox: SDK 미포함 (KnoxPolicy.kt 참고)")
}
