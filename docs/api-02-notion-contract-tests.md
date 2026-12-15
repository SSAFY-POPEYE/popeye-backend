# API-02 로그인 명세 전환 테스트

- 기준: [노션 API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 공통 규칙 및 API-02.
- 이슈: [#66](https://github.com/SSAFY-POPEYE/popeye-backend/issues/66)
- 브랜치: `refactor/66-login-notion-contract` (사용자 지정 유형).
- 기준 main: `543646cc7d81d2187826cf717f4ad643fc39651f` (PR #65 회원가입 전환 병합 포함).
- 범위: 테스트 수정·추가 및 실행. 기능 구현은 후속 단계에서 같은 브랜치로 진행한다.

## 확정 계약

`POST /api/auth/login`은 공개 API다. 요청은 JSON 문자열 email/password이며 이메일의 앞뒤 공백 제거·대소문자 무관 조회를 유지한다.

성공 응답은 HTTP 200과 다음 구조다. 예시의 120은 테스트 설정이며 운영 유효기간을 결정하지 않는다.

```json
{
  "code": "LOGIN_COMPLETED",
  "data": {
    "accessToken": "<RS256 JWT>",
    "tokenType": "Bearer",
    "expiresInSeconds": 120,
    "member": { "memberId": "101", "name": "Member", "role": "USER" }
  }
}
```

- 최상위 code/data, data의 네 필드, member의 세 필드만 반환한다. memberId는 문자열이며 JavaScript 안전 정수 범위를 넘는 값도 보존한다.
- tokenType은 Bearer, expiresInSeconds는 초 단위 정수로 실제 설정 및 JWT exp-iat와 일치한다. 노션 mock 값 3600을 고정하지 않는다.
- RS256 서명은 테스트 공개 키로 독립 검증한다. 발급 토큰으로 다른 보호 API를 호출하고 세션·쿠키 및 인증 시 DB·Redis 조회가 없는 기존 검증을 유지한다.
- 성공·400·401은 application/json 및 Cache-Control: no-store다. 오류는 code/message/fieldErrors 구조로 유지하며 성공 data를 노출하지 않는다.
- 미가입 이메일과 비밀번호 불일치는 같은 401 LOGIN_FAILED 및 빈 fieldErrors다. 400은 입력 필드와 비어 있지 않은 이유를 포함하며 여러 값 오류를 함께 반환한다.
- 로그인 비밀번호 정책은 기존 합의를 유지한다. 공백뿐인 값·UTF-8 72바이트 초과를 400으로 거절하고 나머지는 원문으로 bcrypt 대조한다. 회원가입의 최소 8자·한글·공백 금지 규칙은 로그인에 재적용하지 않는다.
- 반복 로그인은 회원·예약을 추가하거나 기존 회원 값을 바꾸지 않는다. 토큰별 jti가 달라지는 기존 동작과 테스트를 유지한다.
- 기존 인스턴스별 동시 로그인 상한, 대기 없는 초과 거절, 슬롯 반환 검증을 유지한다. 초과 응답은 기존 합의대로 빈 본문 503이며 Retry-After를 생략한다. 일반 JSON 오류 계약의 적용 대상과 구분한다.

토큰 보관·갱신·로그아웃, 운영 TTL·처리 상한 수치는 이번에 확정하거나 구현하지 않는다. 노션 페이지 자체도 수정하지 않았다.

## 테스트 변경

| 파일 | 변경 |
| --- | --- |
| LoginApiTests | 새 성공 래퍼·문자열 회원 ID·tokenType·설정 기반 만료 시간, 성공·실패 캐시 금지. 가입 연계·역할·중복 로그인·이메일 및 원문 비밀번호 대조 유지 |
| LoginNotionContractTests (추가) | 실제 컨트롤러·서비스·JWT 발급기를 통한 정확한 응답 필드, 큰 문자열 ID, USER/ADMIN, TTL과 RS256 서명 검증. 응답 구조와 캐시 검증 분리 |
| LoginRequestValidationTests | 400 응답의 no-store·JSON·data 부재 추가. 기존 누락/null/형식/타입/다중 오류 및 DB 미호출 유지 |
| LoginPasswordByteLimitTests | 400/401 캐시 금지 및 오류 data 부재 추가. 원문 전달·71/72/73바이트 경계 유지 |
| JwtHttpAuthenticationTests | 로그인 응답의 data.accessToken을 다른 보호 API에 전달. 제어된 회원 fixture에 USER 역할 명시 |
| PopupTimeSlotApiTests / ReservationApiTests | 가입·로그인 fixture의 토큰 참조를 data.accessToken으로 변경 |

LoginConnectionTests, LoginDatabaseConnectionTests, LoginPasswordHashWorkflowTests, LoginOverloadTests, LoginKeyConfigurationTests, AccessTokenIssuerTests, AccessTokenVerifierTests, PasswordHashTests 및 회원가입 테스트는 기존 검증을 유지한다. 내부 서비스 반환 객체의 구조 변경은 요구하지 않으며 외부 HTTP 계약을 검증한다.

## 작업 위치와 실행 환경

테스트 작성은 이슈와 main 기준 브랜치를 생성한 뒤 별도 체크아웃에서 진행했다. 당시 기능 구현과 테스트 변경의 커밋·push는 수행하지 않았다. 개인 체크아웃·캐시·javaagent 경로와 실제 실행 세부 기록은 구현 PR의 테스트 항목에서 관리한다.

- Java 21, Gradle 9.9.3, MySQL 8.0.36, 기존 Gradle 캐시와 Mockito javaagent 사용.
- loopback 전용 임시 MySQL `127.0.0.1:33157`, 전용 스키마 `popeye_signup_test`를 사용한다. 운영 DB는 사용하지 않는다.
- 테스트 전용 RSA 키, TTL 120초·동시 로그인 상한 1을 실행 프로세스의 환경변수로만 공급한다. 일부 테스트는 자체 임시 키·고정 시계·상한을 사용한다.

같은 테스트 대상을 재현할 때는 저장소 루트의 Gradle Wrapper를 사용한다.

```powershell
.\gradlew.bat `
  :core-app:test `
  --tests 'com.popeye.backend.member.Login*Tests' `
  --tests 'com.popeye.backend.member.AccessToken*Tests' `
  --tests com.popeye.backend.member.JwtHttpAuthenticationTests `
  --tests com.popeye.backend.member.PasswordHashTests `
  --tests 'com.popeye.backend.member.Signup*Tests' `
  --tests com.popeye.backend.popup.PopupOpenApiTests `
  --tests com.popeye.backend.popup.PopupTimeSlotApiTests `
  --tests com.popeye.backend.reservation.ReservationApiTests
```

## 테스트 작성 시점의 Red 결과

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| AccessTokenIssuerTests | 2 | 2 | 0 |
| AccessTokenVerifierTests | 41 | 41 | 0 |
| JwtHttpAuthenticationTests | 40 | 39 | 1 |
| LoginApiTests | 25 | 3 | 22 |
| LoginConnectionTests | 1 | 1 | 0 |
| LoginDatabaseConnectionTests | 1 | 1 | 0 |
| LoginKeyConfigurationTests | 16 | 16 | 0 |
| LoginNotionContractTests | 4 | 0 | 4 |
| LoginOverloadTests | 3 | 3 | 0 |
| LoginPasswordByteLimitTests | 16 | 0 | 16 |
| LoginPasswordHashWorkflowTests | 3 | 3 | 0 |
| LoginRequestValidationTests | 33 | 0 | 33 |
| PasswordHashTests | 13 | 13 | 0 |
| SignupApiTests | 66 | 66 | 0 |
| SignupBodyErrorTests | 28 | 28 | 0 |
| SignupConnectionTests | 1 | 1 | 0 |
| SignupEmailBoundaryTests | 1 | 1 | 0 |
| SignupNotionResponseTests | 2 | 2 | 0 |
| SignupPasswordContractTests | 29 | 29 | 0 |
| PopupOpenApiTests | 3 | 3 | 0 |
| PopupTimeSlotApiTests | 11 | 1 | 10 |
| ReservationApiTests | 8 | 1 | 7 |
| 합계 | 347 | 254 | 93 |

테스트 소스 컴파일, Spring 초기화, Flyway 및 실제 MySQL 연결은 성공했다. 최종 실행은 다음 기능 차이로 실패했다.

- 성공 응답은 아직 최상위 accessToken/member 구조다. 새 code/data, tokenType, expiresInSeconds 및 문자열 ID 계약이 미구현이다.
- 로그인 캐시 헤더는 현재 Spring Security 기본값 `no-cache, no-store, max-age=0, must-revalidate`다. 명세와 기존 회원가입의 명시적인 `no-store` 값과 달라 성공·400·401 검증이 실패한다. 기존 값에도 캐시 저장 금지 지시자는 포함되어 있으며, 이 결과가 기존 응답의 캐시 저장 가능성을 뜻하지는 않는다.
- 다른 API의 로그인 연계 테스트는 새 data.accessToken에서 아직 토큰을 얻지 못해 보호 API 호출이 401로 실패한다. JWT 인증 기능 자체의 회귀로 해석하지 않는다.
- 회원가입 127건, 토큰 발급·검증 43건, bcrypt 13건, 로그인 처리 상한·슬롯 반환과 DB 연결 반환 검증은 통과했다.

현재는 TDD Red이며 기능 구현 완료가 아니다. 캐시 헤더에서 먼저 실패하는 기존 테스트의 뒤쪽 검증은 후속 구현 후 다시 확인해야 한다. 신규 테스트에서는 응답 구조와 캐시 검증을 분리했다. 최종 실행의 신규 테스트 네 건은 응답 계약 차이로 실패하며 Mockito 설정 오류가 아니다.

테스트 작성 중 괄호 컴파일 오류와 신규 fixture의 중첩 Mockito 설정 오류를 수정하고 전체 선택 테스트를 다시 실행했다. 위 표는 수정 후 최종 실행 결과다. 환경·컴파일·mock 설정 오류를 Red로 집계하지 않았다.

- 테스트 작성 세션의 최종 로그 위치는 구현 PR의 테스트 항목을 참고한다.
- HTML: `core-app/build/reports/tests/test/index.html`
- XML: `core-app/build/test-results/test/`
- `git diff --check` 통과. 운영 소스·설정·마이그레이션 변경 없음.
- 전체 build 및 원격 CI는 실행하지 않았다. 테스트를 비활성화하거나 실패를 무시하는 옵션을 사용하지 않았다.

검증 후 전용 스키마의 회원·예약이 모두 0건임을 확인하고 스키마를 삭제했다. 임시 MySQL을 정상 종료하고 실행용 RSA 키를 정리했다.
