# 문맥 예약 조회 생략: 테스트 작성 결과

- 요구사항: REQ-QUEUE-CONTEXT-001
- 이슈: https://github.com/SSAFY-POPEYE/popeye-backend/issues/83
- 브랜치: `perf/83-skip-unneeded-reservation-lookup`
- 기준: `3627beaebd7e4328e81b149db5abfee1aab4b9c0` (원격 브랜치와 대조)
- 범위: 테스트만 작성했다. 운영 코드, Lua, 트랜잭션, 의존성은 변경하지 않았다. 기능 구현과 PR은 후속 단계다.
- 원래 작업 폴더의 `.git` 쓰기가 제한되어 `C:/workspace/popeye-context-tests`에 독립 체크아웃을 준비했다. 원래 `test/81-k6-load-tests` 작업 폴더는 변경하지 않았다.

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

## 실행 결과 (2026-12-19)

| 실행 | 결과 | 구분 |
| --- | --- | --- |
| core `QueueContextApiTests` 4건 | 3 통과, 1 실패 | 회원 생략 요청이 실제 400이므로 200 기대에 실패: Red 확인 |
| queue `QueueContextRequestTests` 10건 | 6 통과, 4 실패 | 4개 작업이 아직 memberId를 전달하므로 query 비교 실패: Red 확인 |
| 위 실제 연동 15건 | 15건 초기화 실패 | Docker 엔진 파이프 없음. 컴파일은 성공했으나 동작 실행·Red 확인은 하지 못함 |

일반 명령:

```powershell
.\gradlew.bat :core-app:test --tests '*QueueContextApiTests' :queue-app:test --tests '*QueueContextRequestTests' --continue
.\gradlew.bat :queue-app:integrationTest --tests '*QueueContextIntegrationTests' --tests '*ReservationQueueIntegrationTests' --tests '*QueueWorkflowIntegrationTests.confirmedReservationWinsOverExpiredEntryAndDuplicateIssuance' --tests '*QueueWorkflowIntegrationTests.confirmedReservationIsRecognisedEvenWithoutRedisTicketOrCompletionNotification'
```

이 세션에서는 기존 검증용 Gradle 캐시와 Mockito agent 설정을 사용했다. 로그는 `C:/workspace/queue-context-83-red.log`, `C:/workspace/queue-context-83-integration.log`에 있다. 테스트는 #83 작업 브랜치에서 관리하며 실패 상태는 위의 Red 결과 및 환경 오류로 구분한다.

## 다음 구현 단계

1. core의 memberId 바인딩을 선택 인자로 전환하고 회원이 없으면 reservation SQL을 실행하지 않는다.
2. core 테스트를 통과시킨 뒤 queue의 4개 호출을 회원 없는 문맥 호출로 바꾼다.
3. Docker 사용 가능한 격리 환경에서 실제 연동·전체 회귀를 실행한다.
4. core 먼저 배포, queue 나중 배포. 되돌릴 때는 queue부터 되돌린다.
5. 내부 계약 문서를 실제 구현에 맞춰 갱신하고 #83 범위만 커밋·PR로 묶는다. #84의 트랜잭션 제거는 포함하지 않는다.
6. 구현 전 PR을 열면 Draft로 유지한다. 현재 5건의 Red는 의도한 상태이며, 구현 및 필수 CI 검증이 끝나기 전에는 병합하지 않는다.
7. 테스트 준비 커밋의 `test(queue)`와 구분하여 최종 squash 커밋 제목은 `perf(queue): 예약 여부가 필요 없는 대기열 API의 예약 조회 생략`으로 작성한다.
