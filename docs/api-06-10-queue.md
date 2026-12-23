# API-06~10 대기열과 예매 입장

기준은 [Notion API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033), [아키텍처](https://app.notion.com/p/43219c9b9e0b801caad1d116da1cba58), 이슈 [#76](https://github.com/SSAFY-POPEYE/popeye-backend/issues/76)의 채택 정책이다. 외부 API는 queue-app이 제공하며 공통 접두사는 `/api`다.

## 외부 API

| API | 경로 | 성공 | 인증 |
| --- | --- | --- | --- |
| 06 | GET /api/popups/{popupId}/me | 200, 개인 상태 code와 data | Bearer JWT |
| 07 | POST /api/popups/{popupId}/queue/tickets | 새 표 201, 기존 표 200, QUEUE_WAITING / QUEUE_READY | Bearer JWT |
| 08 | GET /api/popups/{popupId}/queue/status | 200 QUEUE_STATUS, 공개 스냅샷 | 없음. JWT·쿠키로 결과가 달라지지 않음 |
| 09 | POST /api/popups/{popupId}/entry | 200 ENTRY_GRANTED 또는 RESERVATION_CONFIRMED | Bearer JWT |
| 10 | POST /api/popups/{popupId}/entry/start | 200 ENTRY_STARTED | Bearer JWT + X-Entry-Token |

API-07 본문은 최초 발급 시 `{}`, 명시적 재줄서기 시 `{"requeueFromTicketId":"이전 표 UUID"}`다. API-09는 `{"ticketId":"표 UUID"}`를 보낸다. API-10은 빈 본문이다. 회원 ID·클라이언트 시각은 외부 요청에서 받지 않는다.

popupId는 ASCII 십진 양의 64비트 정수다. 필드 타입·값·경로 오류는 400 VALIDATION_FAILED와 fieldErrors를 반환한다. 경로와 본문이 함께 잘못되면 두 필드의 오류를 함께 반환한다. 보호 경로의 JWT 인증은 입력 검증과 업무 처리보다 먼저 수행한다. 미인증·만료·변조·중복 Authorization은 기존 401 UNAUTHORIZED 계약을 적용한다.

API-06·07의 data는 `popupId`, `ticket`, `entry`, `reservationId`, `serverTime` 다섯 키를 항상 유지한다. ticket은 `ticketId`, `number`, `issuedAt`, `calledAt`, `entryDeadlineAt` 다섯 키 또는 null이다. entry는 아래 API-09의 data 또는 null이다. code는 NOT_QUEUED / QUEUE_WAITING / QUEUE_READY / TURN_MISSED / ENTRY_GRANTED / ENTRY_EXPIRED / RESERVATION_CONFIRMED다.

API-09의 entry data는 다음 열 개 키를 사용한다. API-06~10의 모든 응답 시각은 원본 시각의 소수 초를 버리고 서울 오프셋을 포함한 초 단위 ISO 8601 문자열로 반환한다. 대상은 serverTime, issuedAt, calledAt, entryDeadlineAt, observedAt, enteredAt, autoStartsAt, startedAt, expiresAt이다. 내부 저장과 기한 판정은 나노초 정밀도를 유지한다. remainingSeconds는 원본 종료 시각과 현재 시각의 차이를 올림하므로, 표시된 시각끼리 계산하지 않고 해당 값을 사용한다.

```json
{
  "code": "ENTRY_GRANTED",
  "data": {
    "popupId": "501",
    "entryId": "a16a5f2d-bc1a-4abb-922c-e01e0a181e52",
    "ticketId": "2756cccb-2b51-4a52-ac53-f9b69dc43aca",
    "entryToken": "로그인한 본인에게만 전달하는 불투명 토큰",
    "enteredAt": "2030-06-01T09:00:00+09:00",
    "autoStartsAt": "2030-06-01T09:01:00+09:00",
    "startedAt": null,
    "expiresAt": null,
    "remainingSeconds": null,
    "serverTime": "2030-06-01T09:00:00+09:00"
  }
}
```

API-10 data는 `entryId`, `startedAt`, `expiresAt`, `remainingSeconds`, `serverTime` 다섯 키다. API-09에 늦게 도착한 요청보다 MySQL 확정 예약이 우선하면 `RESERVATION_CONFIRMED`, `data={reservationId}`를 반환한다. API-06도 확정 예약을 우선하며 API-07은 409 ALREADY_RESERVED다.

API-08 data는 `popupId`, `currentEntryNumber`, `observedAt` 세 키다. 아직 호출 전이면 번호는 0이다. 번호는 호출한 가장 큰 대기번호이며 실제 대기 인원 수가 아니다. observedAt은 원본 스냅샷 생성 시각의 소수 초를 버린 값으로, 읽기 요청마다 갱신하지 않는다. 원본 성공 헤더는 `public, max-age=1, stale-while-revalidate=1, stale-if-error=0`이다. 외부 Nginx 응답은 `Cache-Control: no-store`이며 폴링 간격은 2초다. 캐시 응답은 원본의 `observedAt`을 유지한다. 공유 캐시는 1초간 유효하고 만료 후 1초 동안만 갱신 중 이전 응답을 허용한다. 원본 장애로 이 기간을 연장하지 않는다.

개인 성공·오류에는 `Cache-Control: no-store`를 적용하고 세션·쿠키를 생성하지 않는다. 오류는 `{code,message,fieldErrors}`이며 400 외에는 빈 fieldErrors를 반환한다. 공개 현황 오류도 캐시하지 않는다.

아래 오류 message는 Notion 공통 에러 코드 표의 화면 문구를 따른다. 화면 분기는 code로 처리한다.

| code | message |
| --- | --- |
| QUEUE_NOT_OPEN | 아직 열리지 않았어요 |
| TURN_MISSED | 이미 지나간 번호예요 |
| ENTRY_EXPIRED | 예약 시간이 끝났어요. 예약하려면 다시 줄을 서 주세요 |
| ALREADY_RESERVED | 이미 예약한 팝업이에요 |

## 순서·기한·한도

- Redis Lua로 회원·팝업·회차당 한 표, 번호 확정 순서, 호출·입장·재줄서기·슬롯 반환을 원자 처리한다. 대기자는 팝업별 Sorted Set으로 관리한다. 모든 관련 키는 같은 Redis hash tag를 사용한다.
- 호출 후 180초가 첫 입장 기한이다. 기한 정각부터 TURN_MISSED다. 이미 입장한 사람에게 호출 기한을 재적용하지 않는다.
- 최초 유효한 렌더링 알림과 입장 후 60초 중 이른 시각부터 예약 시간 300초를 계산한다. 알림·작업자가 늦어도 원래 자동 시작 시각을 사용한다. 조회로 새 기한을 만들지 않는다.
- 종료 정각부터 ENTRY_EXPIRED다. 남은 초는 `max(0, ceil(expiresAt-serverTime))`다. 시작 전 startedAt / expiresAt / remainingSeconds는 null이다.
- 재요청·다중 탭·새로고침으로 번호·토큰·기한을 갱신하지 않는다. 명시적 재줄서기는 만료된 이전 표에서 후속 표 하나만 발급하며, 같은 이전 ID를 재전송해 세 번째 표를 만들지 않는다.
- 예약 처리 중인 입장 회원의 API-07 일반 재요청·명시적 재줄서기는 기한 전·정각·이후에도 409 ALREADY_ENTERED다. 기존 표·입장·claim과 슬롯 보호를 유지하며 프론트는 API-06으로 기존 입장 권한·예약 결과를 확인한다. 대기열 장애를 뜻하는 503이나 자동 재시도를 안내하지 않는다.
- 재줄서기 연결과 만료 상태는 팝업 종료 후 24시간까지 보존하며 이후 작업자가 정리한다. 퇴역 회차도 보관 기한 이후 정리한다.
- G는 모든 팝업의 예매 입장 자격 합계, C는 팝업별 한도다. 호출 후 미입장과 입장 후 미완료 모두 점유한다. B는 작업 한 번의 신규 호출 상한이고 T는 작업 간격이다. 호출·입장·완료·만료 경합에서도 슬롯을 한 번만 반환한다.
- 매진이어도 줄서기·호출·입장을 허용한다. 로그인·회원가입·공개 조회·확정 예약 조회·관리 기능에는 예매 입장 토큰을 요구하지 않는다.

## core 연동과 장애 복구

queue-app은 MySQL에 직접 접속하지 않는다. core-app의 서비스 전용 API로 팝업 공개·운영 정보, 확정 예약, 회차 제어와 처리 중 예약 기록을 조회한다. 상태·순서는 Redis가 기준이며 확정 예약은 MySQL이 기준이다.

`GET /internal/queue/context`는 필수 `popupId`와 선택 `memberId`를 받는다. `memberId`가 없으면 control·popup만 조회하고 `reservation`을 명시적인 null로 반환한다. 이 null은 예약 여부를 조회하지 않았다는 뜻이며 예약이 없음을 보장하지 않는다. queue-app의 me·번호표 발급·entry는 회원 ID를 전달해 예약 우선 처리를 유지한다. 공개 현황·start·내부 verify·begin은 회원 없이 문맥을 한 번 요청하되 Redis 권한 검증에는 원래 회원 ID를 사용한다. begin의 예약 중복·멱등성 판단은 기존과 같이 core의 호출 전 조회·회원 잠금 후 재확인·DB UNIQUE 제약이 담당한다.

선택 인자를 지원하는 core-app을 먼저 배포한 뒤 queue-app을 배포한다. 예전 queue-app의 회원 포함 요청은 계속 지원한다. 되돌릴 때는 queue-app을 먼저 되돌린다. 새 queue-app을 예전 core-app과 연결하면 인자 누락 400이 queue의 503 SERVICE_BUSY로 처리될 수 있다.

V10 마이그레이션의 `queue_control`은 회차와 중단 상태, `queue_reservation_claims`는 최초 접수와 처리 중 상태를 Redis 외부에 보관한다. 처음 설치한 회차는 중단 상태다. Redis 연결 실패·회차 마커 유실·core 확인 불가를 빈 대기열이나 NOT_QUEUED로 대체하지 않고 503 SERVICE_BUSY로 처리한다. 503에는 Retry-After: 1을 반환한다.

입장 토큰은 32바이트 난수의 URL-safe 문자열이며 Redis의 회원·팝업·표·입장·회차에 묶인다. 이전 회차 토큰과 지연 완료 요청은 새 회차 슬롯을 변경하지 않는다. 번호표·입장 ID는 UUID다.

내부 경로는 `/internal/queue/**`이며 일반 `/api` 및 JWT 접근과 분리한다. core·queue 양쪽 모두 같은 `X-Internal-Secret`을 요구하고 설정이 없으면 거절한다. 비밀값 비교는 일정 시간 비교를 사용한다. 브라우저·공개 프록시에서 내부 경로를 노출하지 말고, 신뢰 네트워크와 TLS로 보호한다. 토큰·비밀값을 URL·로그에 기록하지 않는다.

| queue-app 내부 경로 | 용도 |
| --- | --- |
| POST /internal/queue/resume | 운영자가 대조 후 새 회차를 명시적으로 재개 |
| POST /internal/queue/reservations/verify | API-11의 회원·팝업·입장 토큰을 검증하고 번호표 ID와 선택적 예약 만료 시각을 반환 |
| POST /internal/queue/reservations/begin | API-12의 입장 권한과 최초 접수 시각을 검증하고 해당 claim의 ID·번호표 ID·입장 ID·최초 접수 시각을 반환 |
| POST /internal/queue/reservations/failed | MySQL에 실패가 기록된 claim을 Redis에서 해제. 이후 같은 키로 새 선점 가능 |
| POST /internal/queue/reservations/committed | memberId/popupId/ticketId/entryId/reservationId의 실제 MySQL 커밋 확인·멱등 완료 |

테스트와 앱 내부에서는 queueAdmissionWorker.runOnce(), queueRecoveryControl.resumeAfterReconciliation(), queueReservationLifecycle.beginReservation(...), reservationCommitted(...)를 같은 실제 구현의 진입점으로 사용한다. 자동 작업을 끈 테스트도 실제 Redis Lua와 core HTTP/MySQL을 사용한다.

사용자의 예약 기한과 서버의 선점 처리 기한은 별개다. 기본 처리 기한은 최초 접수 시각부터 30초이며, 그 안에 선점 행을 잠근 예약 트랜잭션이 행을 보유하는 동안 작업자는 해당 선점을 건너뛴다. 작업자는 기한이 지난 미확정 선점을 MySQL에서 종료하고 확정 예약은 보존한다. Redis에만 남은 선점은 MySQL에 실패를 기록한 뒤 Redis에서 해제한다. 같은 선점 ID의 지연 등록·실패 통지는 재시도한 새 선점에 영향을 주지 않는다. 사용자 예약 시간이 남아 있으면 입장을 유지하고, 이미 만료됐으면 슬롯을 반환한다.

수동 복구의 MySQL 대조는 Redis가 중단된 동안에도 진행된다. 처리 기한이 남았거나 예약 결과가 아직 정해지지 않은 선점이 있으면 회차 전환은 503을 반환한다. 운영자는 결과가 정해지거나 처리 기한이 지나면 재시도할 수 있다.

core·MySQL과 Redis가 정상이고 처리 중 요청의 최종 결과가 확인된 뒤 운영자가 resume을 한 번 실행한다. Redis 데이터가 남아 있는 일시 연결 장애도 수동 재개할 때는 항상 새 회차를 생성한다. 이전 대기 순서와 토큰을 복원하지 않으며 새 회차와 Redis 마커가 준비된 후에만 재개한다. queue는 core의 중단·처리 중 요청 검사가 끝난 뒤 Redis 마커를 쓰기 전에 공유 Redis 연결을 새로 만든다. 장애 뒤 재연결을 기다리던 기존 연결 때문에 재개가 실패하지 않게 하며, 이때 끊기는 요청은 이미 중단된 이전 회차라 실패로 끝난다. 연결 복구·앱 재시작으로 자동 재개하지 않는다. 과거 표의 입장은 NO_TICKET, 과거 토큰은 NOT_ENTERED, 오래된 재줄서기 기준은 QUEUE_TICKET_CHANGED다. 확정 예약은 보존된다.

## 배포 설정과 검증 범위

queue-app은 시작할 때 `queue.lua`를 UTF-8 문자열로 한 번 읽어 메모리에 보관한다. 읽기에 실패하면 시작을 중단한다. 실행 중 스크립트 파일 변경을 감지하지 않으므로 Lua 변경은 앱 재배포로 적용한다. Redis 스크립트 캐시가 사라지면 기존 Spring 실행기가 같은 원문을 다시 적재한다. 독립 모드는 Lua v2와 회차별 인덱스가 필요하다. 신·구 경로를 같은 회차에서 혼용하지 않는다. 전환과 원복 절차는 배포 안내의 R10을 따른다.

| 환경변수 | 적용 앱 / 의미 |
| --- | --- |
| QUEUE_INTERNAL_SECRET | core·queue / 동일한 서비스 인증 비밀값. 기본은 비어 있어 내부 접근 거절 |
| QUEUE_CORE_BASE_URL | queue / core 내부 주소 |
| QUEUE_CORE_CLIENT_MAX_CONNECTIONS_PER_ROUTE | queue / core 연결 풀의 대상별·전체 최대 연결. 기본 200 |
| QUEUE_CORE_CLIENT_CONNECTION_REQUEST_TIMEOUT | queue / 풀 획득 대기. 기본 1s, 초과 시 기존 SERVICE_BUSY |
| QUEUE_CORE_CLIENT_CONNECT_TIMEOUT | queue / 연결 제한. 기본 2s |
| QUEUE_CORE_CLIENT_RESPONSE_TIMEOUT | queue / 응답·소켓 읽기 제한. 기본 3s |
| QUEUE_CORE_CLIENT_IDLE_TIMEOUT | queue / 유휴 연결 정리 기준. 기본 10s |
| QUEUE_CLAIM_PROCESSING_SECONDS | core / 클레임 최초 접수부터의 처리 기한. 기본 30초, 양의 정수 |
| QUEUE_GLOBAL_CAPACITY | queue / G. 운영 수치 미정 |
| QUEUE_POPUP_CAPACITY | queue / C. 운영 수치 미정 |
| QUEUE_CALL_BATCH_SIZE | queue / B. 운영 수치 미정 |
| QUEUE_WORKER_ENABLED | queue / 기본 false. 활성화하려면 한도·간격·내부 연결을 명시해야 함 |
| QUEUE_WORKER_INTERVAL | queue / T. 운영 수치 미정, 예: 검증 시 1s |
| REDIS_HOST / REDIS_PORT | core·queue / Redis 주소 |
| JWT_PUBLIC_KEY_PATH | queue / core가 발급한 JWT 검증 키 |
| QUEUE_ACCEPT_COUNT | queue / Tomcat 연결 수락 대기열 크기. 미설정 시 기존 기본값 100 |

queue-app의 `server.tomcat.accept-count`는 `QUEUE_ACCEPT_COUNT`로 지정하며 기본값은 기존과 같은 100이다. 운영 Linux에서는 `net.core.somaxconn`을 선택한 accept-count 이상으로 맞춰야 하며 커널 설정 변경은 애플리케이션 배포와 별도 운영 작업이다. 운영 수치는 부하 시험으로 결정한다. 환경변수를 제거하거나 이 설정을 원복하면 기본값으로 돌아가며 Redis 정리는 필요 없다.

미설정 한도의 0은 운영 권장값이 아니라 발급·호출을 활성화하지 않는 안전한 초기 상태다. 정책 시간은 call-grace=180s, auto-start-delay=60s, booking-duration=300s, history-retention-after-close=24h이며 Spring `popeye.queue.*` 설정으로 공급한다. worker·한도 값과 인증 정책을 변경하면 명세·클라이언트·검증 기준도 함께 확인한다. `/actuator/health`는 기존 프로세스 생존 확인 용도이며 업무 의존성 준비 완료를 의미하지 않는다.

적용 순서는 V10~V12 스키마 적용 → core 배포 → queue 배포 → 처리 중 결과 확인과 수동 재개 → core의 API-11·12 연동 활성화다. core에 내부 queue 주소를 `QUEUE_BASE_URL`로 지정하고, queue에 내부 core 주소를 `QUEUE_CORE_BASE_URL`로 지정한다. 두 앱의 `QUEUE_INTERNAL_SECRET`은 같은 값을 사용한다. 원복 시 먼저 신규 호출을 중단하고 처리 중 결과를 확인한 뒤 앱을 되돌린다. 확정 예약을 삭제하지 않으며 V10 테이블은 진행 중 기록을 확인하기 전 삭제하지 않는다.

API-11은 입장 후 타이머 시작 전에도 조회할 수 있다. API-12는 대기열에서 선점을 받은 뒤 동일 트랜잭션에서 좌석 차감, 예약 저장, 선점 확정을 수행한다. MySQL 커밋이 끝나면 queue에 완료를 통지한다. 같은 키의 확정 예약은 대기열이 중단됐거나 입장 권한이 만료된 뒤에도 MySQL에서 반환한다. 다른 키의 요청이 진행 중인 선점과 충돌하면 `409 REQUEST_IN_PROGRESS`를 반환한다. 대기열 장애 시 신규 요청은 `503 SERVICE_BUSY`와 `Retry-After: 1`을 받는다.

예약 트랜잭션 실패 시 MySQL에서 선점을 실패 처리하고 queue에 알린다. 통지가 유실돼도 작업자가 MySQL의 확정·실패 상태를 확인해 반영한다. 운영자 권한 분리·실제 Nginx 캐시·폭주 트래픽·성능 목표는 별도 검증 범위다.

부하 시험 도구 `load-tests/loadtest.py`의 `retire`는 `queue.lua`의 `{popeye-queue}:<generation>:` 키와 `active`·팝업별 `active`·`deadlines`의 `popupId|ticketId` 연결 형식에 의존한다. Redis 구조를 변경할 때 도구의 정리·사후 검증도 함께 확인한다. 이 정리는 전용 시험 팝업에만 적용하며 서비스의 운영 복구 API를 대신하지 않는다.

### core 내부 HTTP 연결 풀

queue의 core 내부 호출은 Spring Boot가 버전을 관리하는 Apache HttpClient 5 연결 풀을 사용한다. `popeye.queue.core-client.*` 설정은 위 환경변수로 공급한다. 자동 재시도는 비활성화되어 응답을 받지 못한 POST를 클라이언트가 다시 전송하지 않는다. 앱 종료 시 연결 풀과 유휴 연결 정리 스레드를 닫는다. 기본 유휴 정리 기준 10초는 현재 core 설정의 Tomcat keep-alive 60초보다 짧으며, 배포 환경에서 core의 값을 더 짧게 바꾸면 유휴 기준도 그에 맞춰 조정해야 한다.

신·구 앱의 API와 Redis 형식은 같아 혼합 배포가 가능하다. 이 변경을 원복하면 JDK 클라이언트로 돌아간다. 부하 시험 하네스에서 `-Dhttp.maxConnections`를 지정했다면 원복 시 해당 하네스 옵션도 함께 복구한다. 저장소의 운영 배포 설정에는 이 옵션이 없으며, 해당 JVM 옵션은 새 Apache 연결 풀의 크기를 제어하지 않는다.

### R01 전환 전 비교 기준

HTTP 경로에서 발급(최초·중복·마감·예약 완료), 내 상태, 입장은 요청당 Context 1회와 SELECT 3회다. 공통 현황 원본, 시작, 검증, 선점은 각각 1회와 2회다. 캐시 적중은 두 값 모두 0이다. 유효한 최초 발급 20만 건이면 Context 20만 회와 SELECT 60만 회에 해당한다. 실측 처리량과는 구분한다.

Prometheus에서 operation별 popeye_queue_context_seconds_count와 popeye_queue_redis_seconds_sum/count, scope별 popeye_queue_context_select_total, popeye_queue_pool_waiting, reason별 popeye_queue_unavailable_total을 비교한다. Context 타이머는 연결 전 실패를 포함한 시도 횟수다. 개인 조회와 공통 폴링은 me와 snapshot으로 구분한다.

### R03 독립 회차 준비

기본값은 기존 HTTP 방식이다. 격리된 시험 환경의 core에 POPEYE_QUEUE_INDEPENDENT=true를 설정하면 기존 내부 인증을 사용하는 POST /internal/queue/recover가 먼저 Redis를 차단하고 미완료 선점을 확인한 뒤 비활성 회차를 적재한다. 반환된 generation으로 POST /internal/queue/activate를 호출해야 공개된다. POST /internal/queue/pause는 먼저 Redis에서 해당 회차의 허가를 제거한다. 재개는 항상 recover부터 다시 수행한다. 운영 중 SQL로 비공개·기간 단축을 직접 적용하지 않는다. 먼저 pause 성공을 확인하고 원본을 변경한 뒤 새 회차를 준비한다.

회차별 meta와 reserved 해시에 각각 ready와 _ready를 기록한다. 예약이 없는 경우에도 _ready가 필수다. 활성화 직전 원본을 다시 읽어 적재 중 변경과 대조한 뒤 미처리 Outbox를 반영한다. Redis 프로세스 run_id가 달라지면 이전 회차를 재사용할 수 없다. 동기화 기한 POPEYE_QUEUE_LEASE_MS의 시험 기본값은 10000ms다. 운영 적용 전 팀에서 지연 한도를 확정해야 한다.

### R04 발급 경로

queue에도 POPEYE_QUEUE_INDEPENDENT=true를 지정하면 발급은 queue.lua v2 단일 호출로 검증과 발급을 수행한다. Redis에서 회차, run_id와 유효기간, 팝업 목록 및 준비 표식, 공개·마감, 확정 예약, 오픈 시각 순으로 검증한다. HTTP 경로로 자동 우회하지 않는다. 혼합 버전은 격리하고 전체 전환 전 기존 회차를 중단한다.

### R06 예약

독립 모드에서 core는 QUEUE_BASE_URL 없이도 입장 확인과 예약 선점을 같은 Lua v2로 수행한다. 같은 키의 선점은 최초 접수 시각을 유지한다. MySQL 기록 실패 시 즉시 해제하지 않는다. 확정 트랜잭션에서 운영 회차를 공유 잠금으로 확인하고 선점, 회원, 정원을 검증한다. 커밋 후 확정 ID와 완료 상태 및 슬롯을 한 번에 반영한다. 두 앱의 booking-duration은 동일하게 설정한다.

### R07 대조와 워커

독립 모드의 queue 워커는 Redis 호출과 만료만 처리한다. core의 대조 작업은 기본 500ms마다 실행하며 POPEYE_QUEUE_SYNC_MS로 조절한다. Redis pending과 DB에만 남은 선점을 모두 검사한다. 실패 확정 후 동일 claimId만 해제하며 커밋된 예약은 Outbox를 통해 재전달한다. 대조 실패, 만료된 허가, 미처리 배치가 남아 있으면 허가를 갱신하지 않는다. popeye_queue_outbox_oldest_seconds를 확인한다.

대조 작업은 예약과 분리된 전용 DB 연결 풀(queue-sync, 최대 2개, 연결 대기 2초)만 사용한다. 접수 후 2초가 지난 선점을 한 번에 조회해 대조하고, 그보다 최근 선점은 예약 요청이 직접 정리하도록 다음 주기로 넘긴다. 미전달 이벤트는 100건씩 별도 트랜잭션으로 이어서 전달하며, 모두 비운 뒤에만 허가를 갱신한다. 앱 인스턴스마다 MySQL 연결이 최대 2개 늘어나므로 max_connections 여유를 확인한다. 풀 지표는 hikaricp_connections_*의 pool 라벨로 구분한다.

### R08 운영 명령과 호출 한도

독립 모드에서 기존 POST /internal/queue/resume 명령은 core 사설 주소에 전송한다. 기존 내부 보안 체인이 X-Internal-Secret을 요구한다. 이 명령은 새 회차 준비와 활성화를 한 번에 수행하므로, 적재 결과를 먼저 살펴볼 때는 recover와 activate를 분리한다. queue의 기존 내부 HTTP 컨트롤러는 독립 모드에서 비활성화한다. 한 회차의 모든 워커가 동일한 interval과 batch를 사용해야 한다. 호출 수는 UTC 기준 interval 구간마다 한 번만 충전하고 전역·팝업 한도는 호출마다 다시 검증한다.
