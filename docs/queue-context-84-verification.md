# 문맥 읽기 전용 트랜잭션 제거: 검증 준비

> 아래는 테스트 준비 당시 기록이다. 구현 완료 후의 전체 회귀·SQL 실측·성능 측정 및 인계는 [검증 결과](queue-context-84-results.md)를 참고한다.

- 요구사항: REQ-QUEUE-CONTEXT-002
- 이슈: https://github.com/SSAFY-POPEYE/popeye-backend/issues/84
- 브랜치: `perf/84-remove-context-transaction`
- 기준: `3627beaebd7e4328e81b149db5abfee1aab4b9c0`
- 체크아웃: `C:/workspace/popeye-context-transaction`

## 이번 작업의 경계

사용자 계획에 따라 새 실패 테스트는 작성하지 않는다. 외부 계약을 유지하는 최적화이므로 기존 회귀와 실제 DB 문장 측정으로 검증한다. 이번 요청은 이슈·브랜치·테스트 준비까지이며, 운영 `@Transactional(readOnly = true)`는 제거하지 않았다. #83의 새 테스트·구현을 이 브랜치에 섞지 않는다.

## 구현 후 필수 검증

1. `QueueControlRepository.context()`의 읽기 전용 트랜잭션 어노테이션만 제거한다. claim 기록·예약 저장·복구 제어 등 다른 트랜잭션은 유지한다.
2. 격리된 MySQL/Redis 및 테스트 키를 준비하고 아래 전체 회귀를 실행한다. 공유 개발 DB나 운영 DB를 연결하지 않는다.

```powershell
.\gradlew.bat :core-app:test :queue-app:test :queue-app:integrationTest
```

3. 특히 `QueueRecoveryIntegrationTests`, `QueueMultiInstanceIntegrationTests`, `QueueAdmissionIntegrationTests`, `ReservationQueueIntegrationTests`의 복구·경합·중복 예약·동일 키 멱등성을 확인한다.
4. 트랜잭션 제거 전후 응답을 비교하고 SERVICE_BUSY JSON과 예약 처리 중 409 ALREADY_ENTERED 정책이 유지되는지 확인한다.

## 일관성 검토 메모

트랜잭션 제거 후 control/popup/reservation 조회가 같은 스냅샷을 보장하지 않는다. 조회 간 시차를 항상 몇 ms라고 단정할 수 없고, 원래 트랜잭션의 스냅샷 보장과 HTTP 이후의 값 노후화는 별개의 문제다. generation/running이 바뀌는 순간의 요청을 집중 검증한다. Redis 세대 비교, core의 저장 시 재검증·회원 잠금·UNIQUE 제약이 실제 코드 경로에서 유지되는지 PR에서 확인한다.

## MySQL 측정 절차

- 이 작업만 적용한 전후를 비교한다. #83 효과와 혼합하지 않는다. 같이 적용된 경우에는 회원 있음/없음 요청을 분리한다.
- 전용 시험 DB에서 앱·풀을 먼저 워밍업하고, 다른 트래픽·시드 작업이 없는 상태로 같은 요청 N회를 보낸다.
- 별도 관측 연결에서 전후 `SHOW GLOBAL STATUS WHERE Variable_name IN ('Com_select','Com_set_option','Com_commit')`를 기록한다. 풀 안의 여러 연결을 쓰므로 단일 연결의 SESSION 카운터를 앱 전체 수치로 해석하지 않는다.
- `(사후 - 사전) / N`을 기록한다. 성공·오류 요청 수, 워커 동작 여부, 연결 재생성 여부도 함께 남긴다.
- SET 약 4개·COMMIT 1개 감소, SELECT 2/3개는 측정 전 예상이다. 드라이버/풀 설정에 따라 실제 값이 다르므로 고정 기대값으로 테스트하지 않는다.
- 기존 P2u 4 vCPU 조건에서 2,000/4,000/6,000 req/s 발급 부하를 재측정한다. 처리 한계, 지연, 오류율, core CPU, MySQL QPS를 기록한다. k6 시나리오는 추가하지 않는다.
- 결과를 「로컬 시험 회차」의 새 회차 탭 및 #84 PR에 첨부한다. 이번 테스트 준비 단계에서는 성능 개선 수치를 주장하지 않는다.

## 실행 기록

이번 세션의 기준 회귀 실행 명령과 로그:

```powershell
# DB 없는 기존 인증/비밀번호/queue HTTP 회귀 및 전체 연동 소스 컴파일
.\gradlew.bat :core-app:test --tests '*PasswordHashTests' --tests '*AccessTokenIssuerTests' --tests '*AccessTokenVerifierTests' :queue-app:test --tests '*QueueApiHttpTests' --tests '*QueueJwtHttpAuthenticationTests' :queue-app:compileIntegrationTestJava --continue
```

실제 실행에는 기존 검증용 Gradle 캐시와 Mockito agent 설정을 사용했다. 기존 테스트 103건(AccessTokenIssuer 2, AccessTokenVerifier 41, PasswordHash 13, QueueJwtHttpAuthentication 8, QueueApiHttp 39)이 모두 통과했고 전체 연동 소스 컴파일도 성공했다. 로그: `C:/workspace/queue-context-84-baseline.log`. 전체 DB 회귀·SQL 카운터·부하 재측정은 격리된 Docker 엔진이 없어 실행하지 못했다. 이 문서는 변경 후 검증 완료 보고가 아니다.
