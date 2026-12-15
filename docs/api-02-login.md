# API-02 로그인

- 관련 요구사항: API-02 / FN-02 / UC-02
- 기준 명세: [Notion API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 공통 규칙과 API-02
- 연결 이슈: [#66](https://github.com/SSAFY-POPEYE/popeye-backend/issues/66)
- 경로: `POST /api/auth/login`
- 권한: 인증 없이 요청 가능
- 요청: `Content-Type: application/json`

## 요청과 검증

```json
{ "email": "member@example.test", "password": "Example!123" }
```

| 필드 | 규칙 |
| --- | --- |
| email | 필수 문자열. 앞뒤 공백 제거, 회원가입과 같은 이메일 형식, 최대 254자, 대소문자 무관 조회. 점 없는 도메인도 허용 |
| password | 필수 문자열, 공백뿐인 값과 UTF-8 72바이트 초과 거절. 원문을 변경하지 않고 bcrypt 저장값과 대조. 회원가입의 길이·문자 규칙은 재적용하지 않음 |

숫자·불리언·객체·배열은 문자열로 자동 변환하지 않는다. 정상 역직렬화 후 발견한 값 오류는 모두 `fieldErrors`에 모은다. JSON 타입 오류는 식별 가능한 필드를 반환하되 역직렬화가 첫 오류에서 중단될 수 있다. 깨진 JSON·본문 누락·객체가 아닌 본문처럼 필드를 식별할 수 없으면 빈 `fieldErrors`를 반환한다.

## 응답

성공 시 `200`을 반환한다. 성공·400·401은 `application/json`과 명시적인 `Cache-Control: no-store`를 사용하며 세션·쿠키를 생성하지 않는다. 같은 회원이 같은 시각에 반복 로그인해도 새 UUID와 토큰을 발급한다. 로그인 전 화면 복귀는 프론트가 처리한다.

```json
{
  "code": "LOGIN_COMPLETED",
  "data": {
    "accessToken": "<JWT>",
    "tokenType": "Bearer",
    "expiresInSeconds": 120,
    "member": { "memberId": "1", "name": "가입회원", "role": "USER" }
  }
}
```

최상위는 code/data, data는 accessToken/tokenType/expiresInSeconds/member, member는 memberId/name/role만 포함한다. `data.member.memberId`는 JavaScript 안전 정수 범위를 넘는 값도 보존하도록 문자열로 반환한다. `data.member.role`은 DB에 저장된 회원 역할이다. 일반 회원은 `USER`, 서비스 관리자는 `ADMIN`이다. 기존 회원과 신규 가입자의 기본값은 `USER`이며, 관리자 역할은 지정된 계정에 DB에서 부여한다.

`tokenType`은 `Bearer`다. `expiresInSeconds`는 JWT 발급기가 시작 시 검증한 실제 설정값을 사용하며 발급 JWT의 `exp-iat`와 같다. 위 120과 노션의 3600은 예시이며 운영 유효기간을 확정하는 값이 아니다. 유효기간을 응답만을 위해 별도로 파싱하거나 토큰을 추가 발급하지 않는다.

| 상태 | 응답 |
| --- | --- |
| 400 | `VALIDATION_FAILED`, `message: 로그인 입력값을 확인해 주세요.`, `fieldErrors: [{field, reason}]` |
| 401 | 미등록 이메일·비밀번호 불일치 모두 `LOGIN_FAILED`, `message: 이메일 또는 비밀번호가 맞지 않아요`, `fieldErrors: []`. 토큰 미발급 |
| 503 | 처리 한도 초과. 빈 본문, `Retry-After` 생략. 프론트는 기존 공통 재시도 규칙 적용 |

비밀번호는 raw `$2b$10$` bcrypt 형식으로 검증한다. UTF-8 72바이트 초과는 서비스·DB 조회·해시 검증 전에 400 `VALIDATION_FAILED`와 `password` 필드 오류로 거절하며 비밀번호를 잘라서 검증하지 않는다. 72바이트 이하의 원문과 공백은 보존한다. 회원 조회가 끝난 후 DB 연결을 반환하고 bcrypt를 수행한다. 미등록 이메일도 서비스 시작 시 한 번 만든 cost 10 더미 해시를 재사용해 검증한다. 로그인은 회원·예약·해시를 생성하거나 변경하지 않는다. PBKDF2 호환 검증·이관은 제공하지 않는다.

## JWT 계약

- RS256, 최소 2048비트 RSA 키. 헤더 `alg=RS256`, `typ=JWT`.
- `sub`: 회원 ID 문자열. `iss`: `popeye-auth`. `aud`: `popeye-api`.
- `iat`: UTC epoch seconds. `exp`: `iat + 설정된 유효기간`. `jti`: 발급마다 새 UUID.
- 공용 `applicationClock`을 사용한다. 개인정보와 팝업 입장 권한은 클레임에 넣지 않는다.
- 검증기는 공개키만으로 구성할 수 있으며 서명·알고리즘·토큰 종류·필수 클레임·발급자·대상을 검증한다.
- 허용 시계 오차는 30초다. `now >= exp + 30초`, `iat > now + 30초`, `exp <= iat`이면 거절한다.
- 각 앱의 보호 경로·인증 필터 연결은 [JWT HTTP 인증](jwt-http-authentication.md)에서 다룬다. 갱신·로그아웃 API, 쿠키, 세션 테이블은 포함하지 않는다.

## 필수 실행 설정

| Spring 설정 | 환경변수 | 조건 |
| --- | --- | --- |
| popeye.auth.private-key-path | JWT_PRIVATE_KEY_PATH | 핵심 앱의 외부 PKCS#8 PEM 개인키 파일 경로 |
| popeye.auth.public-key-path | JWT_PUBLIC_KEY_PATH | 외부 X.509 SubjectPublicKeyInfo PEM 공개키 파일 경로 |
| popeye.auth.access-token-ttl | JWT_ACCESS_TOKEN_TTL | 양의 정수 초 단위 Duration. 실제 운영 기간 미정, 기본값 없음 |
| popeye.auth.max-concurrent-logins | AUTH_MAX_CONCURRENT_LOGINS | 양의 정수. 실제 운영 한도 미정, 기본값 없음 |

키는 저장소·JAR·이미지에 포함하지 않고 읽기 전용 파일 마운트로 공급한다. 앱 시작 시 읽어 재사용하며 자동 생성하지 않는다. 파일 누락·읽기 실패·잘못된 PEM 컨테이너·비RSA·2048비트 미만·핵심 앱의 키 쌍 불일치는 시작을 중단한다. 키 내용은 오류나 로그에 출력하지 않는다.

운영 유효기간은 로그인부터 예약 완료까지 보장할 시간과 여유 시간을 합의한 뒤 정한다. 동시 처리 한도는 배포 환경에서 부하 테스트 후 정한다. 운영값이 결정되기 전 설정 없이 앱을 시작하는 기본 동작을 제공하지 않는다.

## 동시 처리 제한

인스턴스별 Semaphore로 진행 중인 로그인 수를 제한한다. 입력 검증 후 슬롯 확보를 시도하며, 슬롯이 없으면 대기 없이 503을 반환한다. 거절된 요청은 DB 조회·해시 검증·발급을 수행하지 않는다. 슬롯을 확보한 요청만 성공·인증 실패·예외 종료 시 반환한다. 혼잡 중 입력 오류는 400이다.

## 검증 환경과 적용

로그인 테스트는 테스트용 PEM과 고정 Clock, TTL `120s`, 한도 `1`을 주입한다. 이 수치는 운영 정책이 아니다. 기존 회귀·시드 HTTP 테스트도 필수 설정이 필요하므로, CI는 `scripts/ci/prepare_auth_test_env.sh`로 저장소 밖의 임시 키와 같은 테스트 전용 설정을 공급한다.

키와 필수 설정을 준비하고 새 앱이 로그인 요청을 받기 전에 Flyway 마이그레이션 `V9__add_user_role.sql`을 적용한다. 이전 PBKDF2 전용 JAR는 신규 bcrypt 계정을 검증할 수 없으므로 JAR만 되돌리는 방식은 로그인 호환 복구가 아니다. 적용 전 전제와 복구 방법은 [bcrypt 전환](bcrypt-password-hash.md)을 참고한다. 실행 명령과 Red/Green 결과는 PR 본문에 기록한다.

## 응답 계약 전환

- 프론트는 `code=LOGIN_COMPLETED`로 성공을 판단하고 `data.accessToken`, `data.member`를 읽어야 한다. 회원 ID는 숫자로 강제 변환하지 않는다.
- 다른 API에는 `Authorization: Bearer <data.accessToken>` 헤더 하나를 보낸다. JWT 형식·서명·클레임·검증 정책은 바뀌지 않는다.
- Swagger의 auth 그룹에서도 같은 응답 스키마를 확인할 수 있다. 외부 경로는 공통 설정의 `/api/auth/login`이다.
- 이번 계약 전환에는 새 DB 마이그레이션·환경변수·의존성이 없다. 운영 JWT 유효기간·동시 처리 한도에는 기본값을 추가하지 않는다.
- 서버와 프론트의 응답 참조를 함께 전환한다. 이전 서버로 복구하면 응답도 최상위 accessToken/member 및 숫자 ID로 돌아가므로 프론트 참조도 함께 맞춰야 한다.
