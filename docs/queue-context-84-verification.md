# 문맥 읽기 전용 트랜잭션 제거: 검증 기준

- 요구사항: REQ-QUEUE-CONTEXT-002
- 이슈: https://github.com/SSAFY-POPEYE/popeye-backend/issues/84
- 브랜치: `perf/84-remove-context-transaction`

## 이번 작업의 경계

`QueueControlRepository.context()`의 읽기 전용 트랜잭션만 제거하는 성능 변경이다. 외부 계약을 유지하므로 새 실패 테스트 없이 기존 회귀와 실제 DB 문장 수로 검증한다. claim 기록·예약 저장·복구 제어 등 다른 트랜잭션은 유지한다. 단독 변경과 #83 동시 적용 결과는 [검증 결과](queue-context-84-results.md)에서 구분한다.

## 회귀 검증

격리된 MySQL·Redis 및 시험 JWT 키를 준비하고 전체 회귀를 실행한다. 공유 개발 DB나 운영 DB를 연결하지 않는다.

```powershell
.\gradlew.bat cleanTest build
```

특히 `QueueRecoveryIntegrationTests`, `QueueMultiInstanceIntegrationTests`, `QueueAdmissionIntegrationTests`, `ReservationQueueIntegrationTests`의 복구·경합·중복 예약·동일 키 멱등성을 확인한다. SERVICE_BUSY JSON과 예약 처리 중 409 ALREADY_ENTERED 정책이 유지되는지도 검증한다. #83과 통합할 때는 회원 없는 문맥 요청과 회원별 예약 응답 회귀를 함께 실행한다.

## 일관성 검토 메모

트랜잭션 제거 후 control/popup/reservation 조회가 같은 스냅샷을 보장하지 않는다. 조회 간 시차를 항상 몇 ms라고 단정할 수 없고, 원래 트랜잭션의 스냅샷 보장과 HTTP 이후의 값 노후화는 별개의 문제다. generation/running이 바뀌는 순간의 요청을 집중 검증한다. Redis 세대 비교, core의 저장 시 재검증·회원 잠금·UNIQUE 제약이 실제 코드 경로에서 유지되는지 PR에서 확인한다.

## MySQL 측정 절차

- 이 작업만 적용한 전후를 비교한다. #83 효과와 혼합하지 않는다. 같이 적용된 경우에는 회원 있음/없음 요청을 분리한다.
- 전용 시험 DB에서 앱·풀을 먼저 워밍업하고, 다른 트래픽·시드 작업이 없는 상태로 같은 요청 N회를 보낸다.
- 별도 관측 연결에서 전후 `SHOW GLOBAL STATUS WHERE Variable_name IN ('Com_select','Com_set_option','Com_commit')`를 기록한다. 풀 안의 여러 연결을 쓰므로 단일 연결의 SESSION 카운터를 앱 전체 수치로 해석하지 않는다.
- `(사후 - 사전) / N`을 기록한다. 성공·오류 요청 수, 워커 동작 여부, 연결 재생성 여부도 함께 남긴다.
- 드라이버/풀 설정에 따라 문장 수가 달라질 수 있으므로 측정 수치를 고정 기대값으로 테스트하지 않는다.
- 기존 P2u 4 vCPU 조건에서 2,000/4,000/6,000 req/s 발급 부하를 재측정한다. 처리 한계, 지연, 오류율, core CPU, MySQL QPS를 기록한다. k6 시나리오는 추가하지 않는다.
- 측정 결과는 해당 PR에 보존하며 저장소에는 요약과 실행 ID를 남긴다.

실행 기록과 원본 측정 자료는 [PR #86](https://github.com/SSAFY-POPEYE/popeye-backend/pull/86), 회귀 및 SQL·P2u 비교 요약은 [검증 결과](queue-context-84-results.md)를 참고한다.
