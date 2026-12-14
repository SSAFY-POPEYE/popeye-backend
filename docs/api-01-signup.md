# API-01 회원가입

- 요구사항: API-01 / FN-01
- 연결 이슈: [#9](https://github.com/SSAFY-POPEYE/popeye-backend/issues/9)
- 경로: `POST /auth/signup` (`/api` 접두사 없음)
- 권한: 인증 없이 요청 가능
- 요청: `Content-Type: application/json`

## 요청 계약

| 필드 | 필수 | 규칙 |
| --- | --- | --- |
| `email` | 예 | 앞뒤 공백 제거 후 이메일 형식, 최대 254자. 대소문자 무관 중복 불가. 기존 `@Email` 기준대로 `a@b`처럼 점 없는 도메인도 허용 |
| `password` | 예 | 8~16자. ASCII 영문 대소문자·숫자·특수문자(`!`~`~`) 허용. 공백·한글·제어 문자 불가. 문자 종류 조합 의무 없음. 공백을 제거하거나 입력값을 변환하지 않음 |
| `name` | 예 | 앞뒤 공백 제거 후 비어 있지 않은 최대 100자 |
| `birthDate` | 예 | `YYYY-MM-DD` 형식의 실제 날짜. `Asia/Seoul` 기준 오늘보다 이전 |
| `gender` | 예 | `FEMALE`, `MALE`, `UNDISCLOSED` 중 하나 |
| `phone` | 예 | 하이픈 없는 ASCII 숫자 10~11자리. 전화번호 중복 제한 없음 |

이메일의 대소문자 표기는 유지하고 DB의 `utf8mb4_0900_as_ci` UNIQUE 제약으로 중복을 판단한다. 전화번호·이메일의 소유 확인 절차는 이 API 범위에 포함되지 않는다.

비밀번호 입력 규칙은 [네이버 고객센터 안내](https://help.naver.com/service/5640/contents/1036?lang=ko)의 공개된 길이·허용 문자 기준을 적용한다. 네이버의 내부 안전도 진단기를 복제하지 않는다.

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

성공 시 계정을 저장한 뒤 `201 Created`를 반환한다. 토큰을 발급하지 않으며 프론트는 로그인 화면으로 이동한다.

```json
{ "memberId": 1 }
```

| 상태 | code | 동작 |
| --- | --- | --- |
| 400 | `VALIDATION_FAILED` | 입력 오류를 모두 `fieldErrors`에 반환. 계정 생성 없음 |
| 400 | `VALIDATION_FAILED` | 필드의 JSON 타입 오류는 식별 가능한 필드명을 `fieldErrors`에 반환. JSON 파싱 실패·본문 누락·객체가 아닌 본문처럼 필드를 식별할 수 없으면 빈 배열 |
| 409 | `EMAIL_DUPLICATED` | 이미 가입된 이메일. `fieldErrors`는 빈 배열 |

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

Spring Security의 `BCryptPasswordEncoder`를 `$2B`, cost `10`으로 사용한다. 계정마다 무작위 salt를 생성하며 평문은 저장·응답하지 않는다. 회원가입의 ASCII 8~16자 정책은 유지한다.

`users.password_hash`에는 다음 형식의 raw bcrypt 해시 60자를 저장한다. `{bcrypt}` 접두사는 붙이지 않는다. 로그인(API-02)은 동일한 형식과 cost를 검증한다.

```text
$2b$10$<salt와 해시 53자>
```

기존 계정이 없다는 이슈 #41의 전제로 PBKDF2 호환 검증·이관·로그인 시 재해시는 제공하지 않는다. 기존 스키마의 길이 안에 저장되므로 DB 마이그레이션과 신규 환경변수는 없다. 기존 개발 데이터는 자동으로 삭제하지 않는다. 배포·복구의 해시 호환 제약은 [bcrypt 전환](bcrypt-password-hash.md)을 참고한다.

검증 실행 기록과 테스트 파일 해시는 [PR #10](https://github.com/SSAFY-POPEYE/popeye-backend/pull/10)의 테스트 항목에서 관리한다.
