# API-06~10 대기열·예매 입장 TDD 테스트

- 이슈: [#76](https://github.com/SSAFY-POPEYE/popeye-backend/issues/76)
- 브랜치: `test/76-queue-entry-contract`
- 기준 main: `1683c2439611f256b96a0766de88ec2e335ce434` (API-17 PR #73 병합)
- 기준: [노션 API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033), [아키텍처](https://app.notion.com/p/43219c9b9e0b801caad1d116da1cba58), 2026-12-16 사용자가 채택한 정책
- 이 문서는 별도 세션이 작성한 테스트의 계약과 실행 방법이다. 구현·최종 검증 결과와 초기 실행 환경 기록은 연결 PR 본문에서 관리한다.

## 확정 계약

| API | 외부 경로 | 주요 계약 |
| --- | --- | --- |
| 06 | GET /api/popups/{popupId}/me | 로그인한 본인의 상태 조회, 5개 data 키 유지, 입장 토큰 재전달, 확정 예약 우선, 조회로 새 자격·기한 생성 금지 |
| 07 | POST /api/popups/{popupId}/queue/tickets | 신규 201·기존 200, 원자적 발급 순서, 회원·팝업·회차당 한 장, 명시적 재줄서기와 후속 표 연결 |
| 08 | GET /api/popups/{popupId}/queue/status | 공개 스냅샷 3개 data 키, 인증 정보에 무관한 응답, 원본 observedAt 유지, 개인 정보 비노출 |
| 09 | POST /api/popups/{popupId}/entry | 본인·팝업·현재 표 확인, 동일 입장 ID·토큰·시각 유지, 만료된 권한 부활 금지 |
| 10 | POST /api/popups/{popupId}/entry/start | JWT와 입장 토큰 결합 검증, 최초 시작·종료 시각 유지, 남은 초만 감소 |

공통 인증은 기존 RS256 JWT 검증기를 사용한다. 테스트 토큰도 실제 core 발급기로 생성한다. 잘못된 ID·필드 타입은 400 VALIDATION_FAILED, 미인증·만료·변조 JWT는 401 UNAUTHORIZED이며 인증이 업무 처리보다 앞선다. 성공은 code/data, 오류는 code/message/fieldErrors 구조를 검증한다. JSON, no-store 지시어, 세션·쿠키 미생성도 확인한다. no-store와 의미가 같은 추가 캐시 금지 지시어는 허용한다.

API-08 원본 성공 헤더는 `public, max-age=1, stale-while-revalidate=1, stale-if-error=0`이다. 외부 Nginx 응답은 `Cache-Control: no-store`이며 폴링 간격은 2초다. 캐시 응답은 원본의 `observedAt`을 유지한다. 실제 캐시 동작은 `python3 scripts/deploy/test_status_upstreams.py`로 검증한다.

### 시간과 재줄서기

- API-06~10의 모든 응답 시각은 소수 초를 버린 초 단위 문자열이다. 내부 기한은 나노초 단위이며 remainingSeconds는 원본 시각 차이를 올림한다. 응답 문자열의 차이로 남은 시간을 재계산하지 않는다.
- 호출 기한: calledAt + 180초. now >= 기한이면 첫 입장은 409 TURN_MISSED.
- 자동 시작: enteredAt + 60초. startedAt은 첫 유효한 시작 알림 수신 시각과 자동 시작 시각 중 빠른 값이다.
- 예약 종료: startedAt + 300초. now >= 종료이면 미완료 권한은 403 ENTRY_EXPIRED.
- 남은 초: max(0, ceil((expiresAt - serverTime) / 1초)). 예약 시작 전에는 startedAt/expiresAt/remainingSeconds가 null이다.
- 조회·새로고침·재로그인·다중 탭·재요청으로 번호·기한을 초기화하지 않는다. 작업자가 늦어도 원래 자동 시작 시각을 사용한다.
- 만료된 표는 일반 재요청으로 대체하지 않는다. requeueFromTicketId를 명시한 재줄서기만 새 표를 발급한다. 같은 이전 ID의 동시 요청은 후속 표 하나만 만들고, 후속 표까지 만료되면 세 번째 표를 자동 발급하지 않는다.
- 이전 표·후속 표 연결과 만료 사유는 운영 종료 후 24시간까지 유지한다. 이번 사례는 운영 중 연결 유지·재시도를 검증하며, 종료 후 실제 정리 작업·보관 TTL 검증은 후속 구현 검증에 남긴다.

### 예매 입장 한도

- G는 모든 팝업의 **예매 입장 자격 합계**에 대한 한도이며 일반 서비스 접속 한도가 아니다. 팝업마다 C도 적용한다.
- 호출됐지만 미입장인 사람과 입장 후 예약 미완료인 사람이 슬롯을 점유한다. 만료·완료 시 한 번만 반환한다. 처리 중인 유효 예약 요청은 최종 결과가 확인될 때까지 보호한다.
- 로그인·회원가입·팝업 조회·확정 예약 조회·관리 기능에는 예매 입장 토큰을 요구하지 않는다. 기존 로그인·소유권·역할 검사는 유지한다.
- 한도가 차도 API-06~09를 호출하고 대기할 수 있다. 새 호출·입장 권한 발급은 한도 내에서만 처리한다. 예매용 시간대 조회(API-11)·확정(API-12)에는 유효한 입장 자격이 필요하다.
- 테스트 기본값은 G=2/C=2/B=2/T=1초. 팝업별 한도를 독립적으로 증명하는 별도 클래스는 G=4/C=2다. 운영 수치는 확정하지 않았다.
- 두 앱을 별도 컨텍스트·HTTP 서버로 실행해 공유 Redis에서 중복 발급·중복 호출·초과 입장이 없는지 검증하는 사례를 작성했다.
- 일반 기능의 지연·가용성을 물리적으로 보장했다는 의미는 아니다. 실제 폭주 트래픽과 공용 DB·스레드·연결 풀 경합은 별도 부하 시험 대상이다.

### 예약 연계와 Redis 유실

- 확정 예약의 최종 기준은 MySQL이다. Redis 완료 통지가 없어도 API-06/07은 기존 확정 예약을 확인해야 한다.
- API-12 접수 시각을 유지하고, 기한 안에 접수된 처리 중 요청은 중복 키와 결합해 보호한다. API-11의 단순 조회는 처리 중 선점이 아니다.
- MySQL 커밋 후 완료 통지를 멱등하게 처리한다. 만료·중복 완료·지연 통지가 슬롯을 두 번 반환하지 않는다. 이전 회차의 통지가 새 회차 슬롯을 반환하지 않는다.
- Redis 연결 장애는 의존 API에 503 SERVICE_BUSY로 처리한다. 빈 대기열·0번·NOT_QUEUED 성공으로 대체하지 않는다. 비의존 일반 API는 계속 접근할 수 있어야 한다.
- 운영은 비영속 Redis 정책이다. 데이터가 남은 일시 장애와 실제 유실 모두 연결 복구만으로 재개하지 않는다. MySQL의 확정·처리 중 예약을 대조한 뒤 수동 재개하며, 항상 새 회차를 생성하고 이전 회차의 표·토큰을 무효화한다. 회차·중단 상태는 Redis 외부에서 보존해야 한다.
- 기존 대기 순서는 복구하지 않는다. 재개 후 과거 표는 NO_TICKET, 과거 입장 토큰은 NOT_ENTERED, 오래된 재줄서기 기준은 QUEUE_TICKET_CHANGED다. 확정 예약은 보존한다.
- 로컬 compose의 AOF/볼륨은 변경하지 않았다. 유실 시험은 별도 Redis를 `--save "" --appendonly no`로 시작해 실제 재시작 후 DBSIZE=0을 확인한다.

## 테스트 구성

| 위치 / 클래스 | 검증 |
| --- | --- |
| src/test / QueueApiHttpTests | 실제 업무 라우팅, 인증 12건, ID 경계 20건, 필드 타입·누락 7건. 공개 미존재·core 장애는 실제 연동 테스트에서 검증 |
| src/test / QueueContractSupport, QueueTestTokens | 실제 발급기·RSA 키·이동 Clock·응답 검증. 업무 컨트롤러·상태 머신 구현 없음 |
| src/test / QueueJwtHttpAuthenticationTests 변경 | 기존 인증 probe를 /api/__authentication_probe/*로 이동, 테스트 보안 체인은 그 경로에만 적용 |
| src/integrationTest / QueueWorkflowIntegrationTests | 번호 발급·상태·동시성·기한 경계·재줄서기·개인 정보·스냅샷·core 장애·확정 예약 우선 35건 |
| src/integrationTest / QueueAdmissionIntegrationTests | 전체 예매 한도·단일 슬롯 반환·일반 서비스 접근·처리 중 보호·지연 시작 및 API-07 일반/재줄서기의 기한 경계·반복 요청 409·정보 불변 8건 |
| src/integrationTest / QueuePerPopupLimitIntegrationTests | G와 별도로 팝업별 C가 적용됨 1건 |
| src/integrationTest / QueueRecoveryIntegrationTests | 실제 중단·유실·수동 재개·기존 예약 보존·이전 회차 통지와 데이터 유지 장애 후 새 회차 재개 8건 |
| src/integrationTest / QueueTimestampIntegrationTests | 응답 시각 절삭·재시도 불변·호출/자동 시작/종료의 나노초 경계·남은 초 올림 10건 |
| src/integrationTest / QueueMultiInstanceIntegrationTests | 독립 앱 두 개의 공유 Redis 발급·호출 경쟁 1건 |

integrationTest 전용 클래스패스에 core-app의 전이 의존성을 추가했다. 일반 test의 core-app 의존성은 기존처럼 transitive=false이며, JDBC/Flyway 의존성 때문에 기존 queue 독립 실행 테스트가 영향을 받지 않게 분리했다. `check`/`build`에는 integrationTest를 연결해 CI에서 누락되지 않도록 했다. 테스트 비활성화·실패 무시·가짜 Redis로 원자성 대체는 하지 않았다.

연동 fixture는 Docker CLI로 테스트 이름이 붙은 MySQL 8.4·Redis 7.4 컨테이너를 만들고 임의 loopback 포트를 사용한다. 운영·개발용 3306/6379에는 연결하지 않는다. MySQL은 실제 core 앱의 Flyway 마이그레이션을 적용하고, 테스트마다 고유 회원·팝업을 만든다. Redis FLUSHDB/중단/재시작/삭제는 fixture가 직접 만든 컨테이너에만 수행한다. 종료 시 해당 컨테이너를 제거한다. 이미지 최초 다운로드를 위한 네트워크와 실행 중인 Docker 엔진이 필요하다.

### 후속 구현에서 연결할 단일 진입점

테스트 작성 당시 아래 진입점과 설정 이름을 제안 계약으로 한곳에 모았다. 테스트에서 같은 이름의 가짜 빈을 만들지는 않는다. 구현은 아래 이름의 실제 빈을 제공하며 현재 동작·내부 경로·배포 설정은 [api-06-10-queue.md](api-06-10-queue.md)를 따른다.

| 빈 / 메서드 | 의미 |
| --- | --- |
| queueAdmissionWorker.runOnce() | 한 번의 실제 호출·만료 처리. 테스트에서는 자동 스케줄러를 끄고 직접 실행 |
| queueRecoveryControl.resumeAfterReconciliation() | Redis 외부 회차 제어와 MySQL 대조를 마친 수동 재개 |
| queueReservationLifecycle.beginReservation(long member, long popup, String entryToken, String requestKey, Instant receivedAt) | 실제 선점·처리 중 보호, 같은 요청에는 같은 불투명 claim 식별자를 반환 |
| queueReservationLifecycle.reservationCommitted(long member, long popup, String ticketId, String entryId, String reservationId) | 실제 커밋 확인·완료 처리, 중복·이전 회차 통지에 안전 |

제안 테스트 설정 접두사는 `popeye.queue`이며 `core-base-url`, `internal-secret`, `global-capacity`, `popup-capacity`, `call-batch-size`, `worker.enabled`, `worker.interval`, `call-grace`, `auto-start-delay`, `booking-duration`, `history-retention-after-close`를 사용한다. Redis 연결은 Spring의 `spring.data.redis.*`를 사용한다. 비밀값·G/C/B/T는 테스트 전용이며 운영 기본값을 결정하지 않는다.

처리 중·완료 사례는 실제 lifecycle 진입점을 호출하고 실제 MySQL 커밋을 fixture로 만든다. 실제 API-12 HTTP 요청이 이 진입점을 호출하는지, 최초 접수 시각을 전달하는지, DB 트랜잭션 지연·실패를 끝까지 조정하는지는 API-12 연계 구현 후 추가 검증해야 한다. 내부 서비스 인증의 wire 계약, 장애 후 운영자 절차, 성능 목표 달성도 현재 검증 완료로 주장하지 않는다.

## 실행 방법

Java 21, 저장소 Gradle Wrapper, Docker CLI와 실행 중인 Docker 엔진이 필요하다. 실제 연동 테스트는 자신의 loopback 전용 MySQL·Redis 컨테이너를 생성하고 종료 시 제거한다. 테스트 실행 사용자가 Docker 엔진에 접근할 수 있어야 하며 컨테이너 이미지의 첫 다운로드에는 네트워크가 필요하다.

```powershell
# 기존 QueueApplicationTests용 테스트 공개 키를 준비한 뒤 경로를 지정한다.
$env:JWT_PUBLIC_KEY_PATH = '<테스트 RSA 공개 키 PEM 경로>'
.\gradlew.bat :queue-app:test
.\gradlew.bat :queue-app:integrationTest
```

core를 포함한 전체 검증에는 격리된 core 테스트 DB·Redis와 기존 JWT 테스트 설정도 준비하고 `./gradlew cleanTest build`를 실행한다. integrationTest는 check/build에 연결되어 CI에서도 수행된다. 운영·개발 DB와 Redis에 테스트를 연결하지 않는다.

초기 실행의 로컬 경로·Red 및 환경 실패 이력, 별도 세션의 fixture 수정과 최종 결과는 PR 본문에 보존한다. Docker 접근 실패·포트 재할당·해시 fixture 불일치를 기능 부재에 따른 Red로 계산하지 않는다. 테스트 소스는 구현 세션에서 변경하지 않는다.
