# JWT HTTP 인증

- 요구사항: AUTH-HTTP-001 / 이슈 #25
- 로그인 JWT 발급·응답, RS256과 6개 클레임, 허용 시계 오차 30초를 유지한다. 비밀번호 검증은 [bcrypt 전환](bcrypt-password-hash.md)의 API-01·02 정책을 따른다.
- 보호 API의 HTTP 요청을 인증한다. 예약·팝업 소유권과 입장 토큰은 각 업무에서 별도로 검증한다.

## 요청과 회원 식별

보호 API에는 `Authorization: Bearer <accessToken>` 헤더를 하나만 보낸다. 쿠키, 쿼리 `access_token`, JSON `accessToken`으로는 인증하지 않는다. 중복 헤더, 잘못된 방식·형식, 만료·변조 토큰은 거절한다.

공개키로 서명·알고리즘·토큰 종류·필수 클레임·발급자·대상·시간을 모두 검증한 뒤에만 `sub`를 회원 ID로 사용한다. 인증 과정에서 회원 DB·Redis를 조회하지 않는다.

컨트롤러는 `Principal.getName()`으로 회원 ID 문자열을 얻거나, 아래처럼 검증된 객체를 받는다.

```java
import com.popeye.auth.MemberPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

// 기존 보호 API의 핸들러 매개변수 예시
// @AuthenticationPrincipal MemberPrincipal member
// long memberId = member.memberId();
```

인증은 본문 파싱과 업무 로직보다 먼저 실행한다. 세션과 인증 쿠키는 만들지 않으며 요청 종료 후 인증 정보를 정리한다. 헤더 Bearer 전용 무상태 API이므로 CSRF 토큰은 요구하지 않는다. 폼 로그인·HTTP Basic·로그아웃 처리는 사용하지 않는다.

## 경로와 메서드

| 앱 | 공개 API | JWT가 필요한 API |
| --- | --- | --- |
| core-app | POST /auth/signup, POST /auth/login, GET /popups, GET /popups/{id}, GET /server-time | GET /members/me/reservations, GET /reservations/{id}, GET·POST /host/popups, GET /host/popups/{id}, GET /popups/{id}/time-slots, POST /popups/{id}/reservations |
| queue-app | GET /popups/{id}/queue/status | GET /popups/{id}/me, POST /popups/{id}/queue/tickets, POST /popups/{id}/entry, POST /popups/{id}/entry/start |

공개 API는 인증 헤더를 처리하지 않아 잘못되거나 만료된 토큰도 공개 동작에 영향을 주지 않는다. 메서드까지 구분하므로 GET /popups의 공개 규칙은 POST /popups에 적용되지 않는다. 미분류 경로는 익명 요청 401, 유효한 토큰이 있는 요청 403으로 거절한다.

기존 core-app의 GET Swagger UI·OpenAPI 문서 경로와 두 앱의 GET /actuator/health 및 하위 상태 경로는 공개로 유지한다. 최신 main의 Swagger 그룹과 문서화 범위는 유지한다. API-18과 문서·Actuator의 배포 환경별 노출 정책은 이 작업에서 확장하지 않는다.

이 목록은 인증 정책이며 아직 없는 업무 컨트롤러를 구현하지 않는다. 제공 테스트의 보호 API 응답은 테스트 전용 컨트롤러가 인증 전달을 관찰한 결과다.

### 공통 접두사와 미분류 경로

현재 요청 경로에는 `/api` 접두사가 없다. 이번 인증 변경에서 접두사를 새로 도입하지 않는다. 도입 시에는 `server.servlet.context-path=/api`로 앱의 컨텍스트를 옮기는 방식을 권장한다. 이 경우 두 앱의 보안 경로는 컨텍스트 내부 경로로 비교하므로 접두사 없는 목록을 유지할 수 있다. Swagger와 health의 외부 주소도 컨텍스트 아래로 이동한다.

MVC `addPathPrefix`는 컨트롤러 매핑 자체가 바뀌므로 보안 matcher에도 접두사를 함께 반영해야 한다. 접두사 적용 작업에서는 `/api/popups` 공개 요청, 보호 경로의 토큰 누락·유효 토큰, Swagger와 health를 실제 HTTP로 검증한다. 게이트웨이가 접두사를 제거하는 구성은 앱이 받는 경로를 기준으로 별도로 확인한다.

미분류 경로의 익명 401·유효 토큰 403은 확정된 HTTP 인증 테스트 계약이다. 오타 경로나 미등록 메서드에도 적용하며 프론트는 `FORBIDDEN`을 일반 접근 거절로 처리한다. 404로 바꾸는 경우 API 계약과 별도 세션의 테스트를 함께 갱신해야 한다. API-18은 제안 상태이므로 공개 경로에 추가하지 않는다. 새 API는 담당 앱의 보안 경로 목록에 반드시 등록한다.

## 오류

인증 실패는 로그인 자격증명 오류 `LOGIN_FAILED`와 구분한다. 세부 검증 실패 원인이나 토큰은 노출하지 않는다.

```http
HTTP/1.1 401 Unauthorized
Content-Type: application/json;charset=UTF-8
WWW-Authenticate: Bearer
```

```json
{
  "code": "UNAUTHORIZED",
  "message": "로그인이 필요하거나 인증 정보가 유효하지 않습니다.",
  "fieldErrors": []
}
```

로그인 화면으로 리다이렉트하지 않는다. 인증된 요청의 접근 거절은 403 `FORBIDDEN`, `message: 접근 권한이 없습니다.`, 빈 `fieldErrors`를 반환한다. 일반 컨트롤러 오류를 전역으로 변경하는 이슈 #13은 포함하지 않는다.

## 모듈과 설정

`auth-common`은 공개키 로딩·JWT 검증·회원 식별 객체·HTTP 인증/CORS 처리를 제공하는 라이브러리다. 각 앱은 자체 `HttpAuthenticationConfiguration`에서 경로를 관리한다. queue-app은 운영 의존성에 core-app을 포함하지 않고 공개키만 공급받는다. 공용 Clock은 각 앱의 `applicationClock`을 사용하며 기존 회원가입의 서울 날짜 기준을 유지한다.

| 환경변수 | 적용 | 설명 |
| --- | --- | --- |
| JWT_PUBLIC_KEY_PATH | 두 앱 | 필수. 동일한 로그인 서명을 검증할 X.509 SPKI RSA 공개키 PEM 경로. 시작 시 형식·RSA 2048비트 이상 검사 |
| JWT_PRIVATE_KEY_PATH | core-app만 | 기존 로그인 서명용 개인키 경로. queue-app에는 불필요 |
| JWT_ACCESS_TOKEN_TTL | core-app만 | 기존 필수 설정. 운영값 미정, 기본값 없음 |
| AUTH_MAX_CONCURRENT_LOGINS | core-app만 | 기존 필수 설정. 운영값 미정, 기본값 없음 |
| AUTH_CORS_ALLOWED_ORIGINS | 두 앱 | 허용 Origin을 쉼표로 구분. 기본값은 빈 목록이며 교차 출처를 허용하지 않음. 운영 주소를 코드에 고정하지 않음 |

`popeye.auth.cors.allowed-origins`으로도 CORS를 설정할 수 있다. 허용된 Origin의 GET·POST·OPTIONS와 Authorization·Content-Type·Idempotency-Key·X-Entry-Token 헤더를 처리한다. 사전 요청은 JWT 없이 처리하며 인증 실패 응답에도 허용 Origin을 반영한다. 다른 Origin의 사전 요청은 403으로 거절한다. 브라우저 쿠키 인증은 사용하지 않는다.

queue-app도 시작 전에 공개키가 필요하다. 로컬 단독 실행 시 `JWT_PUBLIC_KEY_PATH`를 지정한다. 배포 시 공개키를 먼저 읽기 전용 마운트하고 Origin 설정을 공급한 뒤 각 앱 JAR를 교체한다. 추가 DB 마이그레이션은 없다. 복구 시 이전 JAR로 되돌리되 이전 버전에는 HTTP JWT 인증이 없었다는 점을 고려한다.

queue-app의 공용 UTC Clock은 `com.popeye.queue.common.ClockConfig`에서 제공한다. 두 앱은 사용하지 않는 메모리 사용자 계정 자동 설정을 제외하여 자동 생성 비밀번호 로그를 남기지 않는다. core-app의 `AccessTokenVerifier.verify()` 재정의는 변경 금지 테스트가 `getDeclaredMethod`로 선언을 확인하므로 호환 경계로 유지한다.

`Access-Control-Expose-Headers: Retry-After`를 설정하여 허용 Origin의 프론트가 재시도 간격을 읽을 수 있다. 이 설정이 `Retry-After` 값을 새로 생성하지는 않으며, 로그인 503의 빈 본문·해당 헤더 생략 계약은 유지한다.

## 테스트

제공된 테스트를 변경하지 않고 실행한다. 임시 키·고정 Clock·테스트 Origin·TTL 120초·한도 1은 테스트 입력이며 운영 정책이 아니다. 실행 명령, Red/Green 결과와 원본 해시 확인은 PR 본문에 기록한다.
