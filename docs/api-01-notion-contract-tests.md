# API-01: 노션 명세 전환 테스트

- 기준: [노션 API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 공통 규칙과 API-01.
- 앞으로 API 계약은 위 페이지를 우선한다. 기존 첨부 파일과 로컬 plan/docs는 이전 계약이다.
- 이슈: [#57](https://github.com/SSAFY-POPEYE/popeye-backend/issues/57)
- 브랜치: `test/57-signup-notion-contract`
- 기준 main: `542854d55a7f9c0ac61ed12a4f03a74ff69c18c7`
- 실행일: 2026-12-15 (한국 시간)
- 이번 범위: 기존 테스트 수정·추가 및 Red 실행. 기능 구현·설정·운영 스키마·커밋·push·PR 변경 없음.

## 계약 변경

| 항목 | 이전 구현 | 새 테스트 계약 |
| --- | --- | --- |
| 경로 | POST /auth/signup | 공통 /api 접두사를 적용한 POST /api/auth/signup |
| 성공 | 201, 최상위 숫자 memberId | 201, code=SIGNUP_COMPLETED, data.memberId 문자열 |
| 이메일 | trim, DB 대소문자 무관 UNIQUE | trim 및 locale에 독립적인 소문자 정규화 후 저장·중복 확인 |
| 비밀번호 | ASCII 8~16자 | 최소 8자 및 UTF-8 최대 72바이트. 한글·공백 불가, 원문 유지 |
| 캐시 | 회원가입 컨트롤러의 명시적 no-store 없음 | 성공·400·409에 Cache-Control: no-store |
| 필드 타입 | 기존 타입 오류 테스트는 객체 입력만 확인 | 모든 필수 문자열 필드에 숫자·boolean·배열·객체 거절 검증 |

비밀번호는 노션의 8~128자 **제안**과 현재 bcrypt의 72바이트 한도가 충돌하여 사용자에게 확인했다. 사용자는 **bcrypt를 유지하고 명세를 수정**하기로 결정했다. 따라서 bcrypt cost 10을 유지하며 72바이트를 넘는 입력은 해시 계산·DB 작업 전에 password 필드 오류로 거절한다. 비밀번호를 잘라서 저장하거나 사전 해시로 변환하는 계약은 추가하지 않았다. 테스트 작성 당시에는 노션 페이지를 수정하지 않았으며, 이후 PR #65 리뷰 반영 시 사용자 승인으로 노션 API-01의 password 행을 확정 정책과 동기화했다. 제어·서식 문자 및 ZWJ 조합 이모지 거절 정책의 검증은 해당 PR의 리뷰 반영 기록을 참고한다.

이메일 254자·이름 100자 등 충돌하지 않는 기존 DB 경계, 전화번호 숫자 10~11자리와 앞자리 0 보존, 성별 FEMALE/MALE/UNDISCLOSED, 서울 기준 오늘 이전 생일 규칙을 유지한다. 비밀번호 문자 종류 조합 의무는 추가하지 않는다. 사용자의 후속 확정에 따라 한글(완성형·자모)과 공백(앞뒤·내부 공백, 탭·줄바꿈·유니코드 공백)은 거절한다. 단일 이모지는 금지 대상에 포함하지 않고 UTF-8 72바이트 경계를 검증한다. 허용 입력은 원문 그대로 해시하며, 공백을 잘라서 가입시키지 않는다. 공통 /api 접두사를 적용하므로 최종 경로는 POST /api/auth/signup이다.

```json
{
  "code": "SIGNUP_COMPLETED",
  "data": { "memberId": "101" }
}
```

성공 응답은 위 구조만 포함하며 비밀번호·생년월일·전화번호·액세스 토큰·쿠키를 반환하지 않는다. 문자열 ID는 JavaScript 안전 정수 범위를 넘는 값으로도 검증한다.

오류는 application/json의 code/message/fieldErrors 배열을 유지한다. 필수값 누락·명시적 null·형식·범위 오류는 400 VALIDATION_FAILED이며 확인 가능한 여러 필드 오류를 함께 반환한다. 반복·대소문자 변형·동시 가입은 이메일 UNIQUE 제약으로 한 계정만 생성하고 나머지는 409 EMAIL_DUPLICATED다. Idempotency-Key는 필요하지 않다.

이번 단계에서 API-02 등의 외부 계약은 변경하지 않는다. 회원가입을 호출하는 연계 테스트의 **회원가입 경로와 가입 응답 참조만** 갱신했다. 이전 경로의 별도 호환 alias 지원 여부는 요구하지 않는다.

## 변경한 테스트

| 파일 | 내용 |
| --- | --- |
| SignupApiTests | 새 경로와 성공 래퍼·문자열 ID, 이메일 정규화 저장, no-store, 비밀번호 정책 교체 및 원문 해시 대조, 명시적 null·전화번호 보존 추가. 기존 중복·동시성·다중 오류·bcrypt salt 검증 유지 |
| SignupBodyErrorTests | 새 경로, 문자열 필드의 숫자/boolean/배열/객체 타입 오류, 공통 오류 캐시 금지 |
| SignupNotionResponseTests (신규) | 라우팅과 독립적으로 성공 응답 구조·큰 문자열 ID·캐시 헤더 검사 |
| SignupPasswordContractTests (신규) | ASCII 71/72/73바이트 및 이모지·혼합 경계, 8자 최소 길이, 한글·공백 거절, 원문 보존, 잘못된 입력의 해시·DB 미호출, locale 독립 이메일 정규화 |
| LoginApiTests / PopupTimeSlotApiTests / ReservationApiTests | 가입 fixture의 새 경로와 data.memberId 참조 |
| JwtHttpAuthenticationTests | 공개 자격증명 제출 테스트에서 회원가입 경로 변경 |
| PopupOpenApiTests | Swagger의 회원가입 경로 기대값 변경 |

SignupConnectionTests와 SignupEmailBoundaryTests는 충돌하는 계약이 없어 그대로 유지하고 실행했다. 운영 DTO·컨트롤러·서비스·보안 경로 목록·해시 구현은 변경하지 않았다.

기능을 가짜로 구현하거나 보안 필터를 테스트에서 비활성화하지 않았다. 신규 URL의 인증 허용 목록 누락도 실제 필터를 통해 검증한다. 순수 응답·입력 단위 테스트를 함께 두어, HTTP 라우팅 실패에 가려진 응답·검증 계약 차이도 확인한다.

## 실행 환경 및 명령

최초 테스트 작성은 별도 체크아웃에서 진행했다. 후속 비밀번호 정책 수정 및 아래 재검증은 `test/57-signup-notion-contract` 브랜치에서 진행했다. 개인 PC 경로·캐시·javaagent 설정과 실제 실행 명령은 [PR #65](https://github.com/SSAFY-POPEYE/popeye-backend/pull/65)의 테스트 항목에서 관리한다.

- Java 21.0.4, Gradle 9.9.3, MySQL 8.0.36.
- loopback 전용 임시 MySQL 인스턴스 127.0.0.1:33157, 전용 스키마 popeye_signup_test.
- 해당 스키마에만 권한이 있는 테스트 계정, 임시 JWT RSA 키, 테스트 TTL·로그인 상한을 실행 프로세스 환경변수로 설정했다. .env 및 운영 설정 변경 없음.
- 기존 캐시와 Mockito javaagent init script를 사용했다.

다른 환경에서 같은 테스트 대상을 실행할 때는 저장소 루트의 Gradle Wrapper를 사용한다.

```powershell
.\gradlew.bat `
  :core-app:test `
  --tests 'com.popeye.backend.member.Signup*Tests' `
  --tests com.popeye.backend.member.PasswordHashTests `
  --tests com.popeye.backend.member.JwtHttpAuthenticationTests `
  --tests com.popeye.backend.member.LoginApiTests `
  --tests com.popeye.backend.popup.PopupOpenApiTests
```

## 테스트 작성 시점의 Red 결과

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| SignupApiTests | 65 | 0 | 65 |
| SignupBodyErrorTests | 28 | 0 | 28 |
| SignupConnectionTests | 1 | 1 | 0 |
| SignupEmailBoundaryTests | 1 | 1 | 0 |
| SignupNotionResponseTests | 2 | 0 | 2 |
| SignupPasswordContractTests | 29 | 23 | 6 |
| PasswordHashTests | 13 | 13 | 0 |
| JwtHttpAuthenticationTests | 37 | 36 | 1 |
| LoginApiTests | 21 | 20 | 1 |
| PopupOpenApiTests | 3 | 2 | 1 |
| 합계 | 200 | 96 | 104 |

테스트 컴파일, Spring 초기화, Flyway 및 실제 DB 연결은 성공했다. 실패 원인은 다음과 같다.

- 전체 앱에서는 새 /api/auth/signup이 공개 경로에 없어 현재 401이다. 기존 가입 동시성 테스트도 생성 성공 0건으로 실패한다.
- MVC 슬라이스에서는 새 컨트롤러 경로가 없어 현재 404다.
- 컨트롤러 직접 호출은 이전 응답 형태 및 no-store 헤더 부재로 실패한다.
- 순수 검증 테스트 29건 중 한글·공백 및 길이 초과 거절을 포함한 23건은 통과한다. 17·71·72자 및 이모지 경계 허용 5건은 기존 16자·ASCII 제한으로 실패하고, 이메일 소문자 정규화 1건도 실패한다.
- JWT·로그인 연계 각 1건과 Swagger 1건은 새 회원가입 URL 전환에 따른 기대된 실패다.

따라서 현재는 TDD Red이며 구현 완료를 뜻하지 않는다. 환경 오류·컴파일 오류를 Red로 계산하지 않았다. 테스트에서 실패 무시·건너뛰기 옵션은 사용하지 않았다.

PopupTimeSlotApiTests와 ReservationApiTests는 가입 fixture 참조를 수정하고 테스트 소스 컴파일에 포함했으나 이번 명령으로 실행하지 않았다. 전체 build 및 원격 CI도 미실행이다. 다른 API 계약 전환은 후속 작업이다.

- HTML: core-app/build/reports/tests/test/index.html
- XML: core-app/build/test-results/test/
- 실행 로그 위치와 테스트 작성 세션의 실행 환경 세부사항은 PR #65의 테스트 항목을 참고한다.
- git diff --check 통과. 운영 소스·설정·마이그레이션 변경 없음.
- 검증 후 회원가입·로그인 fixture 회원이 0명임을 확인하고 전용 스키마를 삭제했다. 임시 MySQL을 정상 종료하고 생성한 로컬 JWT 키를 정리했다.
