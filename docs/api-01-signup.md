# API-01 회원가입

- 요구사항: API-01 / FN-01
- 기준 명세: [Notion API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 공통 규칙과 API-01, 사용자 확정 비밀번호 정책
- 연결 이슈: [#61](https://github.com/SSAFY-POPEYE/popeye-backend/issues/61), 제공 테스트 [#57](https://github.com/SSAFY-POPEYE/popeye-backend/issues/57)
- 경로: `POST /api/auth/signup`
- 권한: 인증 없이 요청 가능
- 요청: `Content-Type: application/json`

## 요청 계약

| 필드 | 필수 | 규칙 |
| --- | --- | --- |
| `email` | 예 | 앞뒤 공백 제거 및 `Locale.ROOT` 소문자 정규화 후 이메일 형식 검사·저장, 최대 254자. 대소문자 무관 중복 불가. 기존 `@Email` 기준대로 `a@b`처럼 점 없는 도메인도 허용 |
| `password` | 예 | 최소 8자, UTF-8 최대 72바이트. 한글(완성형·자모 포함), 공백 문자(탭·줄바꿈·NBSP·전각 공백 포함), 제어 문자(Cc), 서식 문자(Cf) 불가. 단일 이모지는 허용하지만 ZWJ(U+200D)를 포함한 조합 이모지는 거절. 문자 종류 조합 의무가 없으며 원문을 잘라내거나 변형하지 않음 |
| `name` | 예 | 앞뒤 공백 제거 후 비어 있지 않은 최대 100자 |
| `birthDate` | 예 | `YYYY-MM-DD` 형식의 실제 날짜. `Asia/Seoul` 기준 오늘보다 이전 |
| `gender` | 예 | `FEMALE`, `MALE`, `UNDISCLOSED` 중 하나 |
| `phone` | 예 | 하이픈 없는 ASCII 숫자 10~11자리. 전화번호 중복 제한 없음 |

이메일은 소문자로 저장하며 DB의 `utf8mb4_0900_as_ci` UNIQUE 제약으로 동시 중복도 방지한다. 기존 이메일을 일괄 갱신하는 마이그레이션은 추가하지 않는다. 전화번호·이메일의 소유 확인 절차는 이 API 범위에 포함되지 않는다.

모든 요청 필드는 JSON 문자열이어야 한다. 숫자·boolean·배열·객체를 문자열로 자동 변환하지 않는다. 비밀번호 검증 실패는 해시 계산·DB 작업 전에 400으로 반환한다. 노션의 8~128자 제안 대신 bcrypt와 호환되는 사용자 확정 정책을 사용한다.

```json
{
  "email": "member@example.test",
  "password": "Example!123",
  "name": "가입회원",
  "birthDate": "2000-01-01",
  "gender": "UNDISCLOSED",
  "phone": "01012345678"
}
```

## 응답

성공 시 계정을 저장한 뒤 `201 Created`를 반환한다. 성공·400·409 응답에 `Cache-Control: no-store`를 명시한다. 토큰이나 쿠키를 발급하지 않으며 프론트는 로그인 화면으로 이동한다.

```json
{
  "code": "SIGNUP_COMPLETED",
  "data": { "memberId": "1" }
}
```

| 상태 | code | 동작 |
| --- | --- | --- |
| 400 | `VALIDATION_FAILED` | 입력 오류를 모두 `fieldErrors`에 반환. 계정 생성 없음 |
| 400 | `VALIDATION_FAILED` | 필드의 JSON 타입 오류는 식별 가능한 필드명을 `fieldErrors`에 반환. JSON 파싱 실패·본문 누락·객체가 아닌 본문처럼 필드를 식별할 수 없으면 빈 배열 |
| 409 | `EMAIL_DUPLICATED` | 이미 가입된 이메일. `fieldErrors`는 빈 배열 |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | 지원하지 않는 요청 Content-Type. 계정 생성 없음 |
| 500 | `INTERNAL_ERROR` | 예상하지 못한 서버 오류. 사용자 안내 메시지와 빈 `fieldErrors` |

```json
{
  "code": "VALIDATION_FAILED",
  "message": "회원가입 입력값이 올바르지 않습니다.",
  "fieldErrors": [
    { "field": "birthDate", "reason": "생년월일은 오늘보다 이전이어야 합니다." }
  ]
}
```

반복 요청, 이메일 대소문자 변형, 동시 요청에서도 DB UNIQUE 제약을 통해 계정은 하나만 생성한다. 이미 저장된 계정이 있으면 `409`를 반환한다. 응답이 유실된 후 같은 이메일로 다시 가입하면 중복 오류가 발생할 수 있으므로 로그인으로 안내한다.

JSON 역직렬화는 첫 타입 오류에서 중단되므로 이후 필드 오류는 추가로 확인할 수 없다. 정상적으로 읽은 요청의 값 검증은 오류를 모두 모아 반환한다.

## 비밀번호 저장

Spring Security의 `BCryptPasswordEncoder`를 `$2B`, cost `10`으로 사용한다. 계정마다 무작위 salt를 생성하며 평문은 저장·응답하지 않는다. 길이는 글자 수와 UTF-8 바이트 수를 함께 검사하며, 기존 ASCII·16자 상한은 제거한다. 예를 들어 ASCII 72자와 이모지 18개는 72바이트 경계 입력이다.

`users.password_hash`에는 다음 형식의 raw bcrypt 해시 60자를 저장한다. `{bcrypt}` 접두사는 붙이지 않는다. 로그인(API-02)은 동일한 형식과 cost를 검증한다.

```text
$2b$10$<salt와 해시 53자>
```

기존 계정이 없다는 이슈 #41의 전제로 PBKDF2 호환 검증·이관·로그인 시 재해시는 제공하지 않는다. 기존 스키마의 길이 안에 저장되므로 DB 마이그레이션과 신규 환경변수는 없다. 기존 개발 데이터는 자동으로 삭제하지 않는다. 배포·복구의 해시 호환 제약은 [bcrypt 전환](bcrypt-password-hash.md)을 참고한다.

## 클라이언트 전환과 적용

- 프론트는 기존 숫자 `memberId` 대신 `data.memberId` 문자열을 읽고, 성공 분기에 `code=SIGNUP_COMPLETED`를 사용한다. JavaScript 안전 정수 범위를 넘는 ID도 문자열로 보존한다.
- 외부 경로는 공통 접두사가 반영된 `/api/auth/signup`이다. 컨트롤러 내부 매핑 `/auth/signup`과 공통 `@ApiController` 설정은 그대로 사용한다. 접두사·보안 경로·Swagger 그룹을 별도로 중복 설정하지 않는다.
- 새 회원은 기존 DB 기본값인 `USER` 역할을 사용한다. 요청의 role로 관리자 권한을 부여하지 않는다. 성공 응답에는 회원 ID만 넣는다.
- DB 스키마·환경변수·해시 형식은 바뀌지 않는다. 다만 이전 앱으로 복구하면 새 비밀번호의 일부 문자를 가입 시 거절할 수 있고 응답 구조도 이전 계약으로 돌아가므로 프론트도 함께 맞춰야 한다.
- 로그인(API-02)의 응답 계약·JWT 정책·운영 설정은 이번 변경 범위에 포함하지 않는다. 검증 기록은 구현 PR의 테스트 항목에서 관리한다.
