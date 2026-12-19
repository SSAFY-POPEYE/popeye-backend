# 문맥 예약 조회 생략: 테스트 범위

- 요구사항: REQ-QUEUE-CONTEXT-001
- 이슈: https://github.com/SSAFY-POPEYE/popeye-backend/issues/83
- 브랜치: `perf/83-skip-unneeded-reservation-lookup`
- 범위: 구현 완료된 회원 선택 문맥 조회와 예약 우선 응답·멱등성의 회귀 검증이다. 계약과 배포 순서는 [대기열 API](api-06-10-queue.md), 측정 요약은 [검증 결과](queue-context-83-results.md)를 참고한다.

## 완료 조건별 검증

| 조건 | 테스트 | 확인할 동작 |
| --- | --- | --- |
| 1 | core `QueueContextApiTests.contextWithoutMemberReturnsPopupAndControlWithoutQueryingReservations` | 실제 MVC 바인딩과 실제 repository를 사용한다. JDBC만 격리해 `memberId` 없는 요청의 200 및 명시적 `reservation:null`, 예약 SQL 미실행, control/popup SQL 각 1회를 검증한다. |
| 1·2 | `QueueContextIntegrationTests` 3건 | 실제 core HTTP/MySQL에 예약을 저장하고 회원 생략 및 회원 지정 시 예약 있음/없음·회원 간 격리를 검증한다. |
| 2 | core `contextWithMemberPreservesExistingReservationLookup` 2건 | 기존 예약 있음/없음 응답과 예약 SQL 1회 실행을 유지한다. |
| 3 | queue `QueueContextRequestTests` 전체 10건 중 문맥 호출 검증 7건 | 실제 CoreQueueClient의 HTTP 요청을 관측한다. snapshot/start/verify/begin의 query에는 popupId만 있고, me/issue/enter에는 memberId도 있어야 한다. 문맥 호출 1회와 서비스 인증 헤더, Redis 작업의 원래 회원 ID 전달도 검증한다. 나머지 예약 우선 응답 검증 3건은 다음 행에 해당한다. |
| 4·5 | queue `confirmedReservationStillTakesPrecedenceOverQueueState` 3건 및 기존 Workflow 테스트 | 예약 회원 issue의 409 ALREADY_RESERVED, me/enter의 RESERVATION_CONFIRMED와 Redis 미호출을 검증한다. 실제 MySQL을 사용하는 기존 예약 우선 시나리오도 재실행 대상으로 유지한다. |
| 6 | `ReservationQueueIntegrationTests.completedTicketBeginReplaysOriginalClaimAndBookingNeverDuplicates` | 실제 예약 확정·완료 전달 후 만료 시각이 지나도 동일 키 begin은 기존 claim을 반환한다. 동일 키/다른 키의 예약 재요청은 원래 예약을 반환하고 예약 행·재고 증가·COMMITTED claim은 각각 1개, PENDING은 0개여야 한다. |
| 필수 인자 유지 | core `popupIdRemainsRequired` | popupId 누락은 계속 400이며 JDBC를 호출하지 않는다. |

외부 HTTP 응답 및 권한/복구/동시성 회귀는 기존 테스트를 삭제하거나 완화하지 않았다. 단위 HTTP 서버는 내부 요청 형식 관측용이며, 실제 Redis/MySQL의 정합성을 대신 검증하지 않는다.

core 단위 테스트는 `FROM reservations` 등 SQL 문자열 일부로 JdbcClient 응답을 구분한다. 구현 중 SQL을 정리하면 이 매칭과 실제 연동 테스트를 함께 확인한다. 매칭 문자열 변경으로 인한 실패와 예약 조회 생략 계약 위반을 구분하며, 테스트를 맞추기 위해 SQL 미실행 검증을 제거하지 않는다.

## 검증 명령

격리된 MySQL·Redis와 시험 JWT 키를 준비한 환경에서 실행한다.

```powershell
.\gradlew.bat :core-app:test --tests '*QueueContextApiTests' :queue-app:test --tests '*QueueContextRequestTests' --continue
.\gradlew.bat :queue-app:integrationTest --tests '*QueueContextIntegrationTests' --tests '*ReservationQueueIntegrationTests' --tests '*QueueWorkflowIntegrationTests.confirmedReservationWinsOverExpiredEntryAndDuplicateIssuance' --tests '*QueueWorkflowIntegrationTests.confirmedReservationIsRecognisedEvenWithoutRedisTicketOrCompletionNotification'
```

전체 회귀는 `./gradlew cleanTest build`로 실행한다. Red 확인과 구현 후 회귀 실행 기록은 [PR #85](https://github.com/SSAFY-POPEYE/popeye-backend/pull/85)의 테스트 항목에 보존한다.
