# JWT HTTP 인증 확장 — 테스트 계약 및 실행 기록

- 범위: 사용자가 승인한 권고안에 따른 테스트 작성·실행만 수행한다.
- 기능 구현, Spring Security 운영 의존성 추가, 공통 인증 모듈 생성은 이번 작업에 포함하지 않는다.
- 기존 RS256·PEM·클레임·30초 시계 오차·로그인 응답 계약을 유지한다.

## 인증 처리 계약

| 항목 | 테스트 기준 |
| --- | --- |
| 토큰 전달 | Authorization 헤더의 단일 Bearer 토큰만 허용 |
| 회원 식별 | 검증된 sub로 memberId를 만들며, Principal.getName()은 회원 ID 문자열 |
| 컨트롤러 전달 | @AuthenticationPrincipal로 받은 객체는 memberId()를 제공한다. 특정 클래스 이름은 강제하지 않는다 |
| 인증 실패 | 401, code=UNAUTHORIZED, message=로그인이 필요하거나 인증 정보가 유효하지 않습니다., fieldErrors=[] |
| 인증 실패 헤더 | WWW-Authenticate: Bearer. 로그인 화면으로 HTTP redirect하지 않는다 |
| 입력 검사 순서 | 보호 API는 인증 후 본문 파싱·업무 처리를 수행 |
| 공개 API | 토큰 누락·오류·만료와 관계없이 공개 동작 유지. 인증 토큰을 처리하지 않음 |
| 잘못된 헤더 | 빈 헤더/토큰, 다른 인증 방식, 깨진 토큰, 복수 Authorization 헤더는 401 |
| 다른 전달 위치 | 쿠키, 쿼리 access_token, JSON accessToken은 인증 수단으로 사용하지 않음 |
| 미분류 경로 | 공개로 취급하지 않음. 테스트용 미분류 컨트롤러는 익명 401 / 인증된 회원 403 |
| 요청 격리 | 요청 간 인증 정보가 남지 않음. 세션과 인증 쿠키를 생성하지 않음 |
| 저장소 접근 | 공통 인증 과정에서 회원 DB·Redis를 조회하지 않음 |
| POST 요청 | 헤더 Bearer 전용 API는 세션·CSRF 토큰 없이 호출 가능 |

위 message와 헤더 세부 규칙은 테스트 기대값을 구체화한 내부 계약이다. 로그인 자격증명 실패의 LOGIN_FAILED와 구분한다. 토큰 검증 실패의 상세 원인은 응답에 노출하지 않는다.

## 인증 경로

| 앱 | 보호 경로 |
| --- | --- |
| core-app | GET /members/me/reservations, GET /reservations/{id}, GET·POST /host/popups, GET /host/popups/{id}, GET /popups/{id}/time-slots, POST /popups/{id}/reservations |
| queue-app | GET /popups/{id}/me, POST /popups/{id}/queue/tickets, POST /popups/{id}/entry, POST /popups/{id}/entry/start |

공개 경로는 POST /auth/signup, POST /auth/login, GET /popups, GET /popups/{id}, GET /server-time, GET /popups/{id}/queue/status다. 메서드까지 구분하므로 GET /popups의 공개 규칙으로 POST /popups가 공개되면 안 된다.

입장 토큰·예약 소유권·팝업 소유권은 업무 기능에서 별도로 검사한다. 이번 테스트가 입장·등록·예약 기능을 구현하거나 해당 권한을 부여하지 않는다. API-18과 Swagger·Actuator의 환경별 노출 정책은 이번 HTTP 인증 테스트의 완료 범위에 포함하지 않는다.

## CORS

- 설정 연결 이름: popeye.auth.cors.allowed-origins
- 테스트 Origin: https://frontend.example.test (운영 주소가 아님)
- 허용 Origin의 OPTIONS 사전 요청은 JWT 없이 처리한다.
- Authorization, Content-Type, Idempotency-Key, X-Entry-Token을 사용하는 사전 요청을 검증한다.
- 허용 Origin에서 발생한 401도 프론트가 읽을 수 있도록 Access-Control-Allow-Origin이 있어야 한다.
- 다른 Origin의 사전 요청은 403이며 Access-Control-Allow-Origin을 반환하지 않는다.

## 테스트 구성

### JwtHttpAuthenticationTests

실제 로그인 컨트롤러·서비스·JWT 발급기를 거친 토큰을 보호된 테스트 컨트롤러에 전달한다. DB 조회와 비밀번호 계산만 통제하고 JWT 발급·HTTP 인증은 모킹하지 않는다. 로그인 완료 후 인증 경로에서 DB·Redis를 다시 사용하지 않는지도 확인한다.

실제 회원 데이터·DB가 없어도 실행할 수 있도록 JdbcClient, PasswordHash, PopupListService와 Redis 연결 팩터리는 테스트에서만 모킹한다. 고정 Clock과 런타임 임시 RSA PEM을 사용한다. Redis 연결 팩터리 모킹은 동기·비동기 인터페이스를 함께 제공하는 기존 Lettuce 구현 타입을 사용한다.

### QueueJwtHttpAuthenticationTests

core-app의 실제 AccessTokenIssuer로 발급한 토큰을 queue-app 컨텍스트에 전달한다. queue-app에는 공개키 경로만 공급하고 개인키 경로는 비운다. 큐 애플리케이션 컨텍스트에 발급기와 DataSource가 없어야 한다.

실제 발급기를 사용하기 위해 queue-app에 core-app 프로젝트와 JOSE 라이브러리를 **testImplementation으로만** 연결했다. 프로젝트 의존성은 transitive=false로 지정해 core-app의 JDBC·Redis 자동 설정이 기존 queue-app 테스트에 유입되지 않도록 했다. 운영 앱 의존성은 바꾸지 않았다.

각 앱의 테스트용 컨트롤러는 아직 없는 보호 경로의 인증 여부와 전달된 회원 ID만 관찰한다. 테스트용 인증 필터나 토큰 검증 대체 구현은 없다. 컨트롤러의 200 응답은 인증 확인용이며 실제 발권·등록 API의 성공 상태를 재정의하지 않는다.

## 실행 명령

```powershell
.\gradlew.bat :core-app:test --tests com.popeye.backend.member.JwtHttpAuthenticationTests :queue-app:test --tests com.popeye.backend.member.QueueJwtHttpAuthenticationTests --continue
```

Gradle의 --tests는 각 test 작업 바로 뒤에 지정한다. 기존 큐 시작 테스트의 회귀 확인은 다음 명령으로 수행했다.

```powershell
.\gradlew.bat :queue-app:test --tests com.popeye.backend.member.QueueJwtHttpAuthenticationTests --tests com.popeye.queue.QueueApplicationTests
```

이 세션에서는 사용자 Gradle 캐시 쓰기와 Mockito 동적 agent 연결 제한을 피하기 위해 기존 Gradle 9.9.3 배포본을 직접 사용하고 다음 임시 실행 옵션을 적용했다. 저장소의 빌드 설정에는 추가하지 않았다.

```text
-g C:\workspace\popeye-login-api02\gradle-home
-I C:\workspace\popeye-login-api02\test-agent.gradle
--offline --no-daemon
```

쓰기 가능한 캐시에 기존 사용자 캐시의 최신 의존성을 복사했다. agent init 스크립트는 기존 Mockito JAR을 JVM 시작 시 연결한다.

## 실행 결과

최종 집계와 실패 원인은 아래에 기록한다. 컨텍스트 설정 오류는 수정한 뒤 재실행하며, 인증 미구현에 따른 실패와 구분한다. 성공 경로에서 먼저 실패하면 이후 세션·조회 미실행 assertion은 구현 후 확인이 필요하다.

2026-12-14 원본 저장소에서 실행한 최종 결과:

| 대상 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| JwtHttpAuthenticationTests | 36 | 7 | 29 |
| QueueJwtHttpAuthenticationTests | 7 | 1 | 6 |
| 새 인증 테스트 합계 | 43 | 8 | 35 |
| 기존 QueueApplicationTests 회귀 | 1 | 1 | 0 |

- 두 앱의 테스트 소스 컴파일 성공. 최종 실행에서는 컨텍스트가 정상 시작했으며 DB·키 설정 오류는 없다.
- 보호 요청이 기대 401 대신 200으로 통과한다. 미등록 메서드는 인증 없이 405까지 진행하고, 잘못된 본문도 인증 전 400으로 처리된다.
- 실제 로그인 응답의 JWT와 실제 발급기의 JWT 모두 HTTP 인증으로 연결되지 않아 테스트 컨트롤러에는 회원 ID 42 대신 익명 표시값 -1이 전달된다.
- 미허용 Origin이 기대 403 대신 200으로 처리되고, 허용 Origin의 사전 요청에 Access-Control-Allow-Origin이 없다.
- 위 35건은 HTTP 인증·CORS 기능 부재에 따른 Red다. 오류 응답 구조, 인증 정보 정리, 저장소 미조회 등 앞선 assertion 이후의 조건은 구현 후 추가 확인이 필요하다.
- 공개 목록·공개 상세·서버 시각·회원가입/로그인 입력 검증·공통 대기 현황의 기존 공개 동작은 테스트 기준에 맞게 유지된다.
- 기존 회원가입·JWT 암호화·실제 DB 연동 테스트 전체는 이번 작업에서 다시 실행하지 않았다. 이번 변경의 회귀로는 기존 큐 시작 테스트를 실행했다.

수정 파일은 새 테스트 2개, 이 문서, queue-app/build.gradle의 테스트 의존성 3줄이다. src/main과 운영 의존성은 변경하지 않았다. 커밋·push·PR 생성은 수행하지 않았다.
