# KidGuard 문자 명령

> 이 파일은 `core/src/main/kotlin/kidguard/core/CommandGuide.kt`에서 만듭니다 (`./gradlew :core:test`). 직접 고치지 마세요.

- **보호자 앱**의 `직접 명령 (고급)`에서는 명령만 넣으면 됩니다. `KG`와 코드는 앱이 붙입니다.
- **보호자 앱 없이 다른 폰에서** 보낼 때: `KG <OTP 6자리>`로 관리 모드(15분)를 열고 `KG 명령`, 또는 한 번에 `KG 123456 명령`. 비상 코드(숫자 6자리)로는 `KG 482913 명령` (빌린 폰에서도 됨) (`MASTER NEW`·`MASTER OFF` 제외).

## 인터넷

| 명령 | 뜻 | 예시 |
|---|---|---|
| `OPEN 분` | 정한 시간 동안 인터넷 전체 허용 (허용 사이트와 상관없이) (최대 240분) | `OPEN 30` `OPEN 120` |
| `CLOSE` | 인터넷 전체 허용을 끝내고 허용 사이트만 | `CLOSE` |

## 사용 시간

| 명령 | 뜻 | 예시 |
|---|---|---|
| `BONUS 분` | 사용 시간 규칙을 잠시 풀어 줌 (시간 더 주기) (0 이면 취소) | `BONUS 30` `BONUS 0` |
| `PAUSE 분` | 지금 바로 휴대폰 잠그기 (0 이면 잠금 풀기) | `PAUSE 60` `PAUSE 0` |
| `LOCK` | 화면만 끄기 (잠금 규칙과는 별개) | `LOCK` |

## 규칙

| 명령 | 뜻 | 예시 |
|---|---|---|
| `RULES` | 사용 시간 규칙 목록 (번호와 함께) | `RULES` |
| `RULE ADD 규칙` | 규칙 추가 | `RULE ADD DEVICE 월-금 22:00-07:00` `RULE ADD LIMIT com.google.android.youtube 60` |
| `RULE DEL 번호` | RULES 의 번호로 규칙 지우기 | `RULE DEL 2` |

규칙 문법:

- 종류: DEVICE(휴대폰 잠금) · INTERNET(인터넷 차단) · APPS 패키지,…(앱 사용 금지 시간) · LIMIT 패키지,… 분(앱 하루 사용 시간)
- 요일: 월~일, 매일, 월-금, 일-목, 토,일
- 시간: 22:00-07:00 처럼. 자정을 넘는 시간은 시작하는 날 기준입니다 (월 22:00-07:00 = 월요일 밤부터 화요일 아침).
- 보통은 보호자 앱의 '사용 시간 규칙 → 규칙 추가' 화면이 더 쉽습니다.

## 사이트

| 명령 | 뜻 | 예시 |
|---|---|---|
| `ALLOW 주소 [패키지]` | 사이트 허용. 패키지를 쓰면 그 앱에서만 (www., m. 같은 하위 주소도 함께 열립니다) | `ALLOW ebs.co.kr` `ALLOW kakao.com com.kakao.talk` |
| `DENY 주소 [패키지]` | 허용 취소 | `DENY ebs.co.kr` `DENY kakao.com com.kakao.talk` |
| `SITES` | 모든 앱 공통 허용 사이트 | `SITES` |
| `SITES 패키지 \| APPS` | 그 앱의 앱별 허용 / 모든 앱별 허용 | `SITES com.kakao.talk` `SITES APPS` |
| `SITES 패키지 ONLY\|ALL` | 그 앱이 공통 목록을 안 씀(자기 목록만) / 씀 | `SITES com.kakao.talk ONLY` `SITES com.kakao.talk ALL` |
| `BLOCKED` | 최근 막힌 사이트 (앱을 알면 @패키지) (앱이 안 될 때 어떤 주소를 허용해야 하는지 찾기) | `BLOCKED` |

## 앱

| 명령 | 뜻 | 예시 |
|---|---|---|
| `APPLIST` | 설치된 앱 이름과 패키지 | `APPLIST` |
| `EXEMPT ADD 패키지` | 앱을 사이트 필터에서 빼기 (금융·결제 앱) (사용 시간 규칙은 그대로 적용) | `EXEMPT ADD com.kbstar.kbbank` |
| `EXEMPT DEL 패키지` | 다시 필터 적용 | `EXEMPT DEL com.kbstar.kbbank` |
| `EXEMPTS` | 필터에서 뺀 앱 목록 | `EXEMPTS` |
| `ACCOUNTS 분` | 계정 추가 허용 (Google·삼성 계정 로그인) (끝나면 0 으로 닫기. 최대 60분) | `ACCOUNTS 10` `ACCOUNTS 0` |

## 보호 켜고 끄기

| 명령 | 뜻 | 예시 |
|---|---|---|
| `SUSPEND 분 \| ALL` | 보호 잠시 끄기 (정한 시간 / 다시 켤 때까지) (관리 권한과 문자 명령은 그대로. ALL 은 RESUME 까지) ⚠️ | `SUSPEND 60` `SUSPEND ALL` |
| `RESUME` | 보호 다시 켜기 | `RESUME` |

## 보고·상태

| 명령 | 뜻 | 예시 |
|---|---|---|
| `STATUS` | 지금 상태 (시계, 필터, 사용량, 번호) | `STATUS` |
| `REPORT HH:MM \| OFF` | 매일 상태 보고 시각 / 끄기 | `REPORT 21:00` `REPORT OFF` |
| `RING [초] [SOUND\|VIBRATE\|BOTH]` | 알람 울리기 (폰 찾기) (5~300초, 기본 30초 소리) | `RING` `RING 60 VIBRATE` |
| `RING STOP` | 알람 멈추기 | `RING STOP` |

## 연결·번호

| 명령 | 뜻 | 예시 |
|---|---|---|
| `PARENT ADD 번호` | 보호자 번호 추가 (번호가 바뀌었을 때) | `PARENT ADD 010-1234-5678` |
| `PARENT DEL 번호` | 보호자 번호 지우기 (마지막 하나는 못 지움) | `PARENT DEL 010-1234-5678` |
| `PARENTS` | 보호자 번호 목록 | `PARENTS` |
| `LINK OK SMS \| NET` | 연결 시험 성공 알림 (보호자 앱이 답장을 문자 / 인터넷으로 받음) (보호자 앱이 연결 시험 뒤 자동으로 보냅니다. 자녀 폰은 이것을 받아야 처음 설정의 '보호 시작'을 권합니다) | `LINK OK SMS` `LINK OK NET` |
| `RECOVER \| RECOVER CANCEL` | 2시간 동안 자녀 폰 첫 화면에 '새 보호자 앱 연결' 열기 / 닫기 | `RECOVER` `RECOVER CANCEL` |

## 비상 코드

| 명령 | 뜻 | 예시 |
|---|---|---|
| `MASTER NEW` | 새 비상 코드 8개를 이메일로 (메일이 실패하면 이전 코드 유지) | `MASTER NEW` |
| `MASTER NEW APP` | 새 비상 코드를 보호자 앱으로 (인터넷 제어) | `MASTER NEW APP` |
| `MASTER OFF` | 남은 비상 코드 모두 없애기 (적어 둔 종이를 잃어버렸을 때) ⚠️ | `MASTER OFF` |

## 업데이트

| 명령 | 뜻 | 예시 |
|---|---|---|
| `UPDATE` | 자녀 폰 앱을 새 버전으로 (Wi-Fi·데이터 필요) | `UPDATE` |

## 관리 모드

| 명령 | 뜻 | 예시 |
|---|---|---|
| `HELP` | 짧은 명령 목록 (자녀 폰 답장) | `HELP` |
| `END` | 문자 관리 모드 닫기 (안 보내도 15분 뒤 닫힘) | `END` |

## 위험

| 명령 | 뜻 | 예시 |
|---|---|---|
| `RELEASE` | 완전 해제: 모든 제한과 관리 권한 삭제 (되돌릴 수 없습니다. 다시 쓰려면 초기화(또는 계정 삭제) 후 재등록) ⚠️ | `RELEASE` |

