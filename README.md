# POPEYE 백엔드

팝업 방문 시간대를 예약하는 서비스의 백엔드입니다. 회원 인증, 팝업 조회·관리, 예약 대기열, 예약 확정을 구현할 예정입니다.

로컬 개발 환경은 Docker Compose로 MySQL과 Redis를 실행하고, Flyway로 스키마와 개발용 팝업 데이터를 적용합니다.

## 시작하기

Java 21이 필요합니다. Gradle은 저장소에 포함된 Wrapper를 사용합니다.

```bash
git clone https://github.com/SSAFY-POPEYE/popeye-backend.git
cd popeye-backend
docker compose up -d
docker compose wait flyway-dev
./gradlew :core-app:bootRun
```

Windows에서는 `./gradlew` 대신 `.\gradlew.bat`를 실행합니다. IntelliJ에서는 프로젝트를 Gradle로 열고 Project SDK와 Gradle JVM을 Java 21로 설정합니다.

서버가 뜨면 다른 터미널에서 상태를 확인합니다.

```bash
curl http://localhost:8080/actuator/health
```

`{"status":"UP"}`이 반환되면 애플리케이션이 정상적으로 시작된 상태입니다.

### API 기본 경로

`core-app`과 `queue-app`의 비즈니스 API는 `/api` 아래에 있습니다. 예를 들어 로컬 팝업 목록은 `http://localhost:8080/api/popups`입니다. 헬스체크 `/actuator/health`와 Swagger UI `/swagger-ui.html`, OpenAPI 문서 `/v3/api-docs/**`는 앱 루트에서 확인합니다.

새 비즈니스 컨트롤러에는 `@ApiController`를 사용하고 매핑에는 도메인 경로만 적습니다. 예를 들어 `@GetMapping("/popups")`는 `GET /api/popups`로 등록됩니다. 담당 앱의 인증 설정에 해당 경로와 HTTP 메서드를 함께 등록합니다.

배포할 때 프론트의 API 기본 URL과 프록시 라우팅을 앱 버전과 맞춥니다. 프론트 기본 URL에 이미 `/api`가 있으면 개별 요청 경로에는 추가하지 않고, 프록시는 앱에 `/api`가 포함된 경로를 전달합니다. 이전 버전으로 되돌릴 때는 앱과 프론트·프록시 경로 설정을 함께 원복합니다.

### 로컬 개발 DB와 시드

MySQL은 `mysql-data` 볼륨을 사용합니다. `docker compose up -d`로 시작하면 Flyway가 스키마를 적용한 뒤 개발 시드 V07~V11이 100개씩 최대 500개 팝업을 생성합니다. 서울 기준으로 월~목은 19시, 금·토는 20시, 일요일은 18시에 종료합니다. 금·토의 야간 책방·소리 전시·음반 청음회는 다음 날 00시에 종료합니다.

이미 실행 중인 개발 MySQL에 스키마와 현재 시드를 적용하거나 다시 실행할 때는 아래 명령을 사용합니다. 기존 팝업과 슬롯은 유지하고 누락된 시드 팝업과 그 슬롯을 생성합니다.

```bash
docker compose run --rm --no-deps flyway-dev
```

`scripts/seed-popups/migrate.sh`는 지역 배치 `01.sql`~`05.sql`를 각각 `apply-with-end-time.sql`과 결합해 V07~V11을 실행합니다. 이 결합 SQL의 체크섬을 `flyway_dev_seed_end_time_history`에 저장합니다. 01~05 파일의 첫 줄은 기존 체크섬을 유지하기 위해 보존한 과거 실행 안내입니다. 현재 실행은 위 Compose 명령을 사용합니다.

`scripts/seed-popups/legacy/`의 `apply.sql`과 `V06__set_seeded_popup_end_times.sql`은 과거 시드 SQL입니다. 기존 `flyway_dev_seed_history`와 함께 보존하며, `operation_end_date`가 없어진 V5 이후 스키마에서는 실행하지 않습니다.

API-03 화면 확인용 수동 시드는 현재 스키마를 적용한 별도 테스트 DB에서 실행합니다. 아래의 `popeye-api03-scratch`는 해당 DB를 실행한 Compose 프로젝트 이름입니다.

```bash
docker compose -p popeye-api03-scratch exec -T mysql \
  sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' \
  < scripts/seed-api-03.sql
```

빈 목록을 검증하는 기본 Gradle 테스트는 별도의 빈 MySQL에서 실행합니다. 로컬에서는 `DB_URL`로 테스트 DB를 지정합니다.

### IntelliJ에서 API-03 HTTP 테스트 실행

팝업 시드 V07~V11을 적용한 로컬 테스트 DB를 준비합니다. IntelliJ의 **Gradle 실행 구성**에서 Tasks에 `:core-app:seededHttpTest`를 넣고, 환경 변수 `SEEDED_HTTP_DB_URL`에 해당 DB의 JDBC URL을 지정합니다. 같은 환경 변수를 설정했다면 IDE의 JUnit 러너에서 `PopupSeededHttpTests` 클래스나 개별 메서드를 실행해도 됩니다.

```bash
SEEDED_HTTP_DB_URL=jdbc:mysql://127.0.0.1:3306/popeye ./gradlew :core-app:seededHttpTest
```

기본 `./gradlew build`는 빈 DB 테스트를 실행하고, GitHub Actions는 별도 작업에서 Python으로 Flyway 시드 재실행을 확인한 뒤 `:core-app:seededHttpTest`를 실행합니다.

### 팝업 운영 상태와 종료 시각

V6에서 DB의 공개 상태 컬럼을 `popups.visibility`로 바꿨습니다. 이 컬럼은 운영자가 관리하는 공개 상태(`ENABLED` 또는 `DISABLED`)입니다. `operation_ends_at`은 UTC로 저장하는 운영 종료 시각이며, 팝업을 등록할 때 명시합니다. V4에서 종료일 단독 인덱스를 제거하고, V5에서 `operation_end_date`를 제거했습니다. API 응답의 `operationEndDate`는 종료 시각을 서울 기준 마지막 운영일로 변환한 값입니다. 다음 날 00:00에 종료하는 팝업은 전날을 마지막 운영일로 반환합니다.

API-03 목록과 API-04 상세는 `visibility = 'ENABLED'`이고 `operation_ends_at`이 조회 시각보다 늦은 팝업을 노출합니다. 회차가 없어도 목록과 `totalElements`에 포함하며, 상세는 `200 OK`와 빈 `timeSlots` 배열을 반환합니다. 두 조건에 대응하는 복합 인덱스는 `(visibility, operation_ends_at)`입니다.

예약 상태는 오픈 전이면 `UPCOMING`입니다. 오픈 정각부터는 아직 시작하지 않은 회차에 잔여석이 있으면 `OPEN`, 그 외에는 `SOLD_OUT`입니다. 회차가 없는 경우도 같은 규칙을 적용합니다. 각 요청은 조회와 상태 계산에 공용 UTC Clock에서 읽은 같은 시각을 사용합니다.

종료 시각이 지나면 조회에서 즉시 제외됩니다. 추후 배치가 종료된 `ENABLED` 행을 `DISABLED`로 바꿀 수 있습니다. 배치를 도입할 때는 운영자가 직접 숨긴 팝업과 자동으로 비활성화된 팝업을 구분하는 방법과 운영 기간 연장 시 재활성화 기준을 함께 정합니다.

### API-03 빈 페이지 응답

목록에 표시할 팝업이 453개일 때 `GET /api/popups?page=10000&size=20`은 `200 OK`를 반환합니다.

```json
{
  "code": "POPUP_LIST",
  "data": {
    "items": [],
    "page": 10000,
    "size": 20,
    "totalElements": 453,
    "totalPages": 23,
    "hasNext": false
  }
}
```

`data.items`의 각 항목은 문자열 `popupId`, `name`, `location`, `operationStartDate`, `operationEndDate`, `bookingOpensAt`, `status`를 포함합니다. `page`와 `size`는 요청값이며, 조회 대상이 없으면 `totalElements`와 `totalPages`가 모두 `0`입니다. 프론트는 `hasNext`가 `true`일 때 다음 페이지를 요청합니다. 성공과 입력 오류 응답은 `Cache-Control: no-store`로 제공합니다.

## Swagger API 문서

핵심 앱을 실행한 뒤 [Swagger UI](http://localhost:8080/swagger-ui.html)의 `auth` 그룹에서 API-01 회원가입과 API-02 로그인의 요청 필드·예시·상태별 응답을 확인하고 `Try it out`으로 호출할 수 있습니다. [auth OpenAPI JSON](http://localhost:8080/v3/api-docs/auth)도 제공합니다.

회원가입과 로그인은 인증 헤더 없이 호출합니다. 회원가입은 실제 계정을 생성하므로 같은 이메일로 다시 호출하면 409를 반환합니다. 비밀번호는 요청 전용 필드로 표시하며, 로그인 503은 빈 본문과 `Retry-After` 생략을 문서화합니다.

`popup` 그룹에서는 API-03 팝업 목록(`GET /api/popups`)의 페이지네이션, 예약 상태, 빈 페이지와 입력 오류 예시를 확인할 수 있습니다. `Try it out`으로 인증 없이 조회할 수 있습니다. 명세는 [popup OpenAPI JSON](http://localhost:8080/v3/api-docs/popup)에서도 제공합니다.

API-04 팝업 상세는 같은 그룹의 `GET /api/popups/{popupId}`에서 확인합니다. 공개 상태이며 운영 종료 전인 팝업의 기본 정보와 회차를 반환합니다. 잘못된 ID는 `400 VALIDATION_FAILED`, 존재하지 않거나 숨김·운영 종료 상태인 팝업은 `404 POPUP_NOT_FOUND`입니다. 상세 응답은 `Cache-Control: no-store`로 제공합니다.

API-11 회차 잔여석 조회(`GET /api/popups/{popupId}/time-slots`)는 동일한 `popup` 그룹에 있습니다. 회원 JWT와 `X-Entry-Token`이 필요합니다. 조회 가능한 회차가 없거나 조회 대상 회차가 전부 매진이면 `409 POPUP_SOLD_OUT`을 반환합니다. API-03·04의 예약 상태와 API-11은 현재 시각 이후에 시작하고 팝업 운영 종료 시각까지 끝나는 회차를 예약 대상으로 봅니다.

API-11은 JWT 인증이 제공하는 회원 Principal과 API-09·10이 제공할 `EntryAccessVerifier`에 의존합니다. 입장 토큰 검증기를 연결하기 전에는 인증 및 헤더 확인을 통과한 요청에 `501 NOT_IMPLEMENTED`를 반환합니다. 검증 성공 결과에는 번호표 ID와 예약 타이머가 시작된 경우의 만료 시각이 포함됩니다.

API-12 예약 확정(`POST /api/popups/{popupId}/reservations`)은 Swagger `reservation` 그룹에 있습니다. 회원 JWT와 `X-Entry-Token`, UUID 형식의 `Idempotency-Key`, 문자열 `slotId`가 필요합니다. 신규 예약은 `READ COMMITTED` 트랜잭션에서 회원과 선택한 회차를 잠그고 예약 건수 증가와 예약 저장을 함께 커밋합니다. 대기열 연동 시 선점 행도 잠그고 같은 트랜잭션에서 확정합니다. 최초 확정은 `201`, 이미 확정된 본인 예약은 `200`입니다.

입장 검증기 연결 전 신규 예약은 `501 NOT_IMPLEMENTED`를 반환합니다. 기존 예약으로 처리된 새 요청 키는 Flyway V7의 `reservation_request_aliases`에 기록합니다. 이 키로 경로나 회차를 변경해 다시 제출하면 `409 IDEMPOTENCY_KEY_REUSED`를 반환합니다. DB 잠금 충돌로 롤백한 요청은 `503 SERVICE_BUSY`를 반환하며, 서버는 자동으로 재실행하지 않습니다.

`common` 그룹에서 API-05 서버 시각(`GET /api/server-time`)을 인증 없이 조회할 수 있습니다. 응답 시각은 서울 오프셋의 ISO 8601 문자열로 밀리초까지 표시되며, `Cache-Control: no-store`를 사용합니다. [common OpenAPI JSON](http://localhost:8080/v3/api-docs/common)에서 응답 예시와 헤더를 확인할 수 있습니다.

API-18 화면 오류 수집(`POST /api/client-errors`)은 인증 없이 `eventId`(UUID), 사용자 기기의 관측 시각 `occurredAt`(오프셋 포함), `pagePath`, `errorType`, `message`를 받습니다. `errorType`은 `RENDER_ERROR`, `SCRIPT_ERROR`, `RESOURCE_LOAD_ERROR` 중 하나이며, `stack`과 `appVersion`은 선택입니다. 본문 한도는 16 KiB이고 `pagePath`는 200자, `message`는 1,000자, `stack`은 4,000자, `appVersion`은 100자까지 받습니다. 한도를 넘긴 본문에는 `413 PAYLOAD_TOO_LARGE`를 반환합니다.

접수 응답은 `202`와 `{"code":"CLIENT_ERROR_ACCEPTED","data":{"eventId":"..."}}`입니다. Redis로 동일한 `eventId`를 24시간 동안 한 번만 기록하며, 중복에도 같은 접수 응답을 반환합니다. Redis에서 중복을 확인할 수 없으면 수신한 오류를 기록하고 같은 `202`를 반환하므로 장애 중에는 중복 로그가 남을 수 있습니다. 애플리케이션 로그에 별도 서버 수신 시각을 남기고 화면 경로와 스택 URL에서 쿼리와 해시를 제거합니다. 프론트는 토큰·개인정보·폼 입력·네트워크 응답 원문을 보내지 않으며, 전송 실패를 화면 오류로 다시 기록하거나 자동 재시도하지 않습니다. [Notion API 명세](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)

API-19 관리자 리포트 목록(`GET /api/admin/reports`)은 Swagger `admin` 그룹에서 확인할 수 있습니다. Bearer JWT가 필요하며 요청마다 DB의 `ADMIN` 권한을 확인합니다. 생성 시각 내림차순(동일하면 ID 내림차순)으로 저장된 리포트를 조회합니다. `page`는 0부터 시작하고 `size`는 기본 20, 최대 100입니다. 빈 목록도 `200 ADMIN_REPORT_LIST`를 반환합니다. 응답 시각에는 서울 오프셋이 포함됩니다. [admin OpenAPI JSON](http://localhost:8080/v3/api-docs/admin)


API-20 리포트 생성(`POST /api/admin/reports`)은 관리자 Bearer JWT와 UUID `Idempotency-Key`를 받습니다. 오프셋이 있는 `from`, `to`와 메모를 본문에 넣습니다. 시각은 마이크로초까지 입력할 수 있으며, 구간은 60분 이하여야 하고 서버 시각을 넘길 수 없습니다. 같은 관리자가 같은 키와 본문으로 재전송하면 성공 결과를 24시간 동안 조회할 수 있습니다. 처리 중이거나 같은 키의 본문이 달라졌을 때는 각각 `REQUEST_IN_PROGRESS`와 `IDEMPOTENCY_KEY_REUSED`를 반환합니다.

| 설정 | 값 |
| --- | --- |
| `REPORT_PROMETHEUS_URL` | Prometheus의 전체 `/api/v1/query_range` URL |
| `REPORT_PROMETHEUS_QUERY` | 각 지표를 1개 시계열로 집계하는 PromQL. `%WINDOW%`는 서버가 계산한 구간 폭으로 치환됩니다. |
| `REPORT_PROMETHEUS_TOKEN` | 모니터링 Bearer 토큰. 서버가 요구할 때 설정합니다. |
| `REPORT_AI_URL` | OpenAI Chat Completions 호환 전체 URL |
| `REPORT_AI_MODEL` | 공급자의 모델 ID |
| `REPORT_AI_TOKEN` | AI 공급자 Bearer 토큰. 서버가 요구할 때 설정합니다. |

PromQL 결과의 각 시계열은 `report_metric` 라벨에 API 명세의 값 이름을 넣습니다. 예를 들어 티켓 카운터가 `popeye_ticket_requests_total`이면 `label_replace(sum(increase(popeye_ticket_requests_total[%WINDOW%])), "report_metric", "ticketRequests", "__name__", ".*")`를 사용하고, 나머지 지표의 식은 `or`로 연결합니다. 실제 카운터·게이지 이름과 집계식은 배포 환경의 모니터링 설정을 따릅니다. 집계 결과는 최대 60줄이고 값이 없는 지표는 `null`입니다. 전체 구간에 자료가 없으면 422, 설정이 없거나 지표 조회가 실패하면 502를 반환합니다. 이 경우 리포트는 생성되지 않으며 502의 재시도에 동일한 키를 사용할 수 있습니다.

두 앱은 `GET /actuator/prometheus`로 HTTP 요청 히스토그램, DB 연결 풀, Redis 명령 지연 지표를 내보냅니다. 이 지표로 만든 조회식과 지표별 계산 방식은 [관리자 리포트 지표 수집](docs/admin-report-prometheus.md)을 참고합니다.

Flyway V14로 숫자 표, AI 해석과 상태, 생성 요청의 멱등 키를 저장합니다. 생성에 성공하면 `201`과 `ANALYZING`을 반환합니다. 응답 처리 후 작업자가 저장된 표와 메모를 AI에 전달합니다. 연결 종료로 완료 처리를 받지 못한 리포트도 저장 후 처리됩니다. AI 응답의 총 제한 시간은 60초이며 형식 오류는 한 번 재시도합니다. AI 오류 시 숫자 표를 보존하고 `FAILED`로 기록합니다. 설정 예시는 [Prometheus HTTP API](https://prometheus.io/docs/prometheus/latest/querying/api/)와 [Chat Completions API](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)를 참고하세요.

API-21 관리자 리포트 상세(`GET /api/admin/reports/{reportId}`)는 Swagger `admin` 그룹에서 확인할 수 있습니다. 관리자 Bearer JWT로 저장된 리포트, 집계표, AI 상태를 조회합니다. 지표가 없는 열은 `null`이며 집계표가 없는 기존 리포트는 `metrics.rows: []`를 반환합니다. AI 해석과 근거 불일치 판정은 완료된 해석에서 제공합니다. 잘못된 ID는 `400 VALIDATION_FAILED`, 없는 리포트는 `404 REPORT_NOT_FOUND`입니다. 조회 응답은 `Cache-Control: no-store`를 사용합니다.

API-22 AI 해석 다시 받기(`POST /api/admin/reports/{reportId}/ai-analysis`)는 관리자 Bearer JWT를 사용합니다. `202 ADMIN_REPORT_AI_STARTED`의 상태는 `ANALYZING`이며, 같은 리포트를 분석하는 동안 다시 요청하면 기존 작업을 이어갑니다. 기존 메모와 숫자 표를 사용하고, 완료 상태는 API-19 또는 API-21에서 조회합니다. 집계표가 없는 기존 리포트는 `422 REPORT_NO_METRICS`를 반환합니다. Prometheus 연결 없이도 `REPORT_AI_URL`과 `REPORT_AI_MODEL`을 설정하면 저장된 리포트의 재분석을 처리할 수 있습니다. 분석 작업자가 비활성화된 환경에서는 리포트 상태를 유지하고 503을 반환합니다.

GitHub Actions의 **관리자 리포트 API HTTP 통합 테스트**는 PR과 `main` push에서 API-20 생성 → API-19 목록 → API-21 상세 → API-22 재분석을 검증합니다. 테스트는 새 MySQL·Redis와 모의 Prometheus·AI를 사용합니다. 로컬에서는 새 `COMPOSE_PROJECT_NAME`으로 MySQL과 Redis를 띄우고 테스트용 JWT 환경을 설정한 뒤, `./gradlew :core-app:bootJar`와 `python3 scripts/ci/check_admin_report_flow.py`를 저장소 루트에서 실행합니다.

문서의 공통 제목·설명은 `OpenApiConfig`의 `OpenAPI` 빈에서, 도메인별 경로는 각각의 `GroupedOpenApi` 빈에서 관리합니다. Swagger UI에는 등록한 `auth`, `popup`, `reservation`, `common`, `admin` 그룹이 표시됩니다. 기본 `/v3/api-docs` 문서는 비활성화합니다.

Swagger도 기존 핵심 앱 안에서 실행되므로 DB와 필수 JWT 키·유효기간·동시 처리 한도 설정이 필요합니다. 실행 환경은 [API-02 필수 설정](docs/api-02-login.md#필수-실행-설정)을 참고합니다. Swagger 추가로 운영 설정 기본값을 정하지 않습니다.

### API-13·14 예약 조회 연동

[Swagger UI](http://localhost:8080/swagger-ui.html)의 `reservation` 그룹에서 **Authorize**를 눌러 로그인 응답의 `data.accessToken`을 입력합니다. 두 GET은 `Authorization: Bearer <accessToken>`만 사용합니다. [예약 OpenAPI JSON](http://localhost:8080/v3/api-docs/reservation)

| API | 경로 | 성공 |
| --- | --- | --- |
| API-13 | `GET /api/reservations/{reservationId}` | `200 RESERVATION_DETAIL` |
| API-14 | `GET /api/members/me/reservations?page=0&size=20` | `200 MY_RESERVATION_LIST` |

API-14는 0부터 시작하며 기본 크기는 20, 허용 범위는 1~100입니다. 확정 시각 내림차순으로 조회하고 시각이 같으면 예약 ID 내림차순입니다. 목록 항목은 상세 응답의 `data`와 같은 구조입니다. ID는 문자열이고 시각은 서울 오프셋을 포함합니다. 팝업이 숨겨지거나 운영이 종료되어도 확정 예약은 조회됩니다.

예약이 없는 회원의 첫 페이지는 아래와 같습니다. 마지막 페이지를 넘겨도 `items`가 비고 `hasNext`가 `false`이며 전체 건수와 전체 페이지 수는 그대로 반환됩니다.

```json
{"code":"MY_RESERVATION_LIST","data":{"items":[],"page":0,"size":20,"totalElements":0,"totalPages":0,"hasNext":false}}
```

다른 회원의 예약과 없는 예약은 모두 `404 RESERVATION_NOT_FOUND`입니다. 잘못된 예약 ID나 페이지 값의 경우 `400 VALIDATION_FAILED`의 `fieldErrors`에서 입력 필드를 확인합니다. JWT 누락·만료·검증 실패 시 `401 UNAUTHORIZED`를 반환합니다.

#### 테스트 예약으로 호출하기

1. 로컬 테스트 DB에 연결한 앱에서 `POST /api/auth/signup`으로 `reservation-owner@example.test`와 `reservation-viewer@example.test` 두 테스트 계정을 만든 뒤 각각 로그인합니다.
2. 같은 테스트 DB(MySQL)에 [예약 조회 시드](scripts/seed-reservation-queries.sql)를 한 번 실행합니다. 아래는 DB가 `popeye-reservation-local` Compose 프로젝트에 있는 경우입니다. 시드가 출력한 `reservationId`를 사용합니다.

```bash
docker compose -p popeye-reservation-local exec -T mysql \
  sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql --default-character-set=utf8mb4 -u "$MYSQL_USER" "$MYSQL_DATABASE"' \
  < scripts/seed-reservation-queries.sql
```

3. 각 자리표시자에 두 계정의 액세스 토큰과 시드가 출력한 ID를 넣습니다. 처음 두 요청은 예약 한 건을 돌려줍니다. 마지막 두 요청은 각각 `404 RESERVATION_NOT_FOUND`와 `200` 빈 목록을 돌려줍니다.

```bash
curl -i -H "Authorization: Bearer $OWNER_TOKEN" "http://localhost:8080/api/reservations/$RESERVATION_ID"
curl -i -H "Authorization: Bearer $OWNER_TOKEN" 'http://localhost:8080/api/members/me/reservations?page=0&size=20'
curl -i -H "Authorization: Bearer $VIEWER_TOKEN" "http://localhost:8080/api/reservations/$RESERVATION_ID"
curl -i -H "Authorization: Bearer $VIEWER_TOKEN" 'http://localhost:8080/api/members/me/reservations'
```

## 기술 구성

등록한 팝업을 조회하는 인증 API는 [API-16 관리하는 팝업 목록](docs/api-16-host-popup-list.md)을 참고합니다. Swagger의 popup 그룹에서 로그인 토큰으로 호출할 수 있습니다.

로그인 JWT를 다른 API에서 사용하는 방법과 앱별 보호 경로·CORS 설정은 [JWT HTTP 인증](docs/jwt-http-authentication.md)을 참고합니다. `auth-common` 라이브러리를 두 앱이 공유하며, queue-app도 실행 전에 `JWT_PUBLIC_KEY_PATH`가 필요합니다. 최신 main의 Swagger 그룹과 문서화 범위는 유지합니다.

회원가입 요청·응답과 검증 정책은 [API-01 회원가입](docs/api-01-signup.md), 로그인과 필수 실행 설정은 [API-02 로그인](docs/api-02-login.md)을 참고합니다. 핵심 앱 시작 전 외부 JWT 개인키·공개키 경로와 유효기간·동시 로그인 처리 한도를 설정해야 합니다. 운영 유효기간과 운영 한도에는 기본값이 없습니다.

핵심 앱의 오류 본문과 프레임워크 오류 코드 `400`, `415`, `500`은 [공통 API 오류 응답](docs/api-errors.md)을 참고합니다.

- Java 21, Spring Boot 4.2.0
- Gradle Wrapper, JUnit
- Spring Web MVC, Validation, Actuator

## 패키지 구조

핵심 앱의 기본 패키지는 `com.popeye.backend`, 대기열 앱은 `com.popeye.queue`입니다. 아래 패키지는 각 기능을 구현할 때 추가합니다.

| 패키지 | 담당 기능 |
| --- | --- |
| `member` | 회원가입, 로그인, 회원 인증 |
| `popup` | 팝업 목록·상세, 팝업 등록과 등록자 관리 API |
| `com.popeye.queue` (queue-app) | 번호표, 대기 상태, 입장 권한 |
| `reservation` | 정원 확인, 예약 확정, 예약 조회 |
| `common.error` | 공통 API 오류 응답과 예외 처리 |
| `common.logging` | 요청 ID와 공통 로깅 설정 |

기능 패키지 안에는 필요한 시점에 `controller`, `service`, `repository`, `domain`, `dto`를 추가합니다. 운영 로그에는 장애 추적에 필요한 정보와 요청 ID를 남기고, 비밀번호와 인증 토큰은 기록하지 않습니다.

## 다음 작업

- PR에서 Gradle 빌드와 테스트를 실행하는 CI 구성
- 저장 방식 확정 후 MySQL·Redis 로컬 환경과 Flyway 추가
- Spring 이미지 첫 배포 검증 후 CD와 롤백 절차 구성

## 모노레포 구성

- `core-app/`: 기존 핵심 앱의 소스, 테스트, 스키마 마이그레이션 (포트 8080)
- `queue-app/`: 독립 실행하는 대기열 앱의 기본 구성 (포트 8081, `QUEUE_SERVER_PORT`로 변경 가능)
- 루트 Gradle Wrapper와 공통 빌드 설정, Compose, `scripts/`는 함께 사용합니다.

기존 핵심 앱의 Java 코드·테스트·설정·SQL 내용은 유지하며 `core-app/src/`로 이동했습니다. 대기열 업무 기능은 이후 요구사항에서 구현합니다. 두 앱은 서로의 코드를 직접 참조하지 않습니다.

```bash
# 전체 모듈 빌드 및 테스트 (빈 테스트 DB와 Redis 필요)
./gradlew build

# 앱별 실행 (각각 별도 터미널)
./gradlew :core-app:bootRun
./gradlew :queue-app:bootRun

# 앱별 독립 배포 파일 생성
./gradlew :core-app:bootJar :queue-app:bootJar
```

실행 JAR는 각각 `core-app/build/libs/`, `queue-app/build/libs/`에 생성됩니다. 대기열 앱의 기본 상태 확인 주소는 `http://localhost:8081/actuator/health`입니다. 대기열 앱만 테스트할 때는 `./gradlew :queue-app:test`를 사용하며 DB 없이 실행할 수 있습니다.
