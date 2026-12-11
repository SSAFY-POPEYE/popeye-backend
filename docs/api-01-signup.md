# API-01 회원가입

- 요구사항: API-01 / FN-01
- 연결 이슈: [#9](https://github.com/SSAFY-POPEYE/popeye-backend/issues/9)
- 경로: `POST /auth/signup` (`/api` 접두사 없음)
- 권한: 인증 없이 요청 가능
- 요청: `Content-Type: application/json`

## 요청 계약

| 필드 | 필수 | 규칙 |
| --- | --- | --- |
| `email` | 예 | 앞뒤 공백 제거 후 이메일 형식, 최대 254자. 대소문자 무관 중복 불가 |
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
| 400 | `VALIDATION_FAILED` | JSON 파싱 실패·본문 누락·본문 구조 오류. `fieldErrors`는 빈 배열 |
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

## 비밀번호 저장

JDK의 `PBKDF2WithHmacSHA256`을 사용한다. 계정마다 무작위 16바이트 salt, 반복 600,000회, 256비트 결과를 생성하며 평문은 저장·응답하지 않는다. 추가 라이브러리는 필요하지 않다.

`users.password_hash` 저장 형식은 다음과 같다. 로그인(API-02) 구현 시 이 형식을 읽어 같은 파라미터로 검증해야 한다.

```text
pbkdf2-sha256$600000$<Base64 salt>$<Base64 hash>
```

기존 스키마를 사용하므로 DB 마이그레이션과 신규 환경변수는 없다. 배포는 기존 핵심 앱 JAR를 교체한다. 되돌릴 때 이전 JAR로 복구할 수 있고, 생성한 회원 데이터는 유지된다.

## TDD 검증 기록

격리된 MySQL 8.4의 빈 `popeye_api01_test` DB를 사용했다. DB 설정은 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` 환경변수로 전달했다. 개발 시드 DB에서는 기존 팝업 빈 목록 테스트가 실패할 수 있으므로 실행하지 않는다.

1. Red: `gradlew.bat :core-app:test --tests '*SignupApiTests' --console=plain`
   - 34건 실행, 34건 실패. API 부재로 요청이 `404`를 반환했다. 컴파일과 DB 연결·Flyway 적용은 성공했다.
2. Green: 같은 명령으로 34건 실행, 실패·오류 0건.
3. 전체 회귀: `gradlew.bat build --console=plain` 성공. 핵심 앱 45건, 대기열 앱 1건의 테스트 결과에 실패·오류가 없으며, 대기열 앱은 Gradle의 기존 통과 결과를 재사용했다.

검증 범위: 정상 저장·응답, 전체 필수값 오류, 형식·길이·날짜 경계, 서울 날짜 기준, 성별 선택지, 비밀번호 단일 문자 종류 허용, 이메일 반복·대소문자·동시 중복, salt 차이, JDK PBKDF2 독립 재계산, 잘못된 JSON.

`SignupApiTests.java`는 최초 생성 이후 수정하지 않았다. 최초 및 Green 확인 시 SHA-256:

```text
34FDCA26B0E9CFFE91F62A79C2585E50BF07E9EDE0B40752B9FFE75535A416D3
```
