# #83 대기열 문맥 예약 조회 축소: 구현 및 검증

## 변경

`GET /internal/queue/context`의 `popupId`는 필수이며 `memberId`는 선택이다. 회원을 생략하면 예약 SQL을 실행하지 않고 `reservation: null`을 반환한다. 이 null은 예약 없음의 증명이 아니라 조회 생략을 뜻한다.

queue의 `snapshot`, `start`, `verify`, `begin`만 회원 없는 문맥을 요청한다. `me`, `issue`, `enter`는 기존 회원 문맥을 요청한다. 문맥 요청은 한 번이며 팝업 검증, Redis 회원 식별, Lua, 예약 저장 로직은 변경하지 않았다. 이 브랜치는 문맥의 읽기 전용 트랜잭션을 유지한다. 트랜잭션 제거는 #84에서 독립적으로 진행한다.

## 실행 결과 (2026-12-19)

제공된 테스트 소스를 수정하지 않았다. 작업 전후 모든 test/integrationTest 소스의 SHA-256을 비교해 변경 0건을 확인했다.

- Red: `./gradlew :core-app:test --tests '*QueueContextApiTests' :queue-app:test --tests '*QueueContextRequestTests' --continue`. 14건 중 core 1건은 회원 미지정 시 400, queue 4건은 불필요한 memberId 전달 때문에 실패했다.
- Green: 같은 대상 14건이 통과했다.
- 전체: 격리된 MySQL 8.4·Redis 7.4·시험 JWT 키를 공급해 `./gradlew cleanTest build --continue` 실행, `BUILD SUCCESSFUL`.

| 작업 | 실행 | 실패 / 오류 / 건너뜀 |
| --- | ---: | --- |
| core-app:test | 712 | 0 / 0 / 0 |
| queue-app:test | 58 | 0 / 0 / 0 |
| queue-app:integrationTest | 76 | 0 / 0 / 0 |

실제 core HTTP/MySQL 문맥 조회, 예약 완료 후 동일 키 begin 재실행, 다른 키 예약 재요청, 한 건의 예약·좌석 차감·COMMITTED claim 유지, 복구·다중 앱·입장 동시성 회귀를 포함한다. 시험용 컨테이너와 키는 종료 후 정리했다.

## SQL 실측

전용 로컬 시험 DB에서 작업자와 다른 요청을 중단하고 연결 풀을 100회 워밍업했다. 같은 내부 요청 200회가 모두 200인지 확인하고 별도 연결의 GLOBAL 카운터 차이를 요청 수로 나눴다. JDBC의 `useLocalSessionState` 옵션은 사용하지 않았다.

| 조건 | SELECT / 요청 | SET / 요청 | COMMIT / 요청 |
| --- | ---: | ---: | ---: |
| 변경 전, 회원 포함 | 3 | 4 | 1 |
| #83, 회원 포함 | 3 | 4 | 1 |
| #83, 회원 생략 | 2 | 4 | 1 |

이 결과는 예약 SQL 1개 생략을 확인한다. 발급 LT-01은 회원을 포함하므로 이 변경만으로 발급 SQL 수가 감소하지 않는다. 상태 조회 k6 시나리오는 추가하지 않았다.

## 적용 및 인계

core를 먼저 배포하고 queue를 배포한다. 되돌릴 때는 queue를 먼저 되돌린다. 새 queue가 구 core에 회원 없이 요청하면 400이 되어 외부 503으로 이어질 수 있다. 공개 API·DB 스키마·환경변수 변경은 없다.

로그와 해시 대조 자료는 작업 체크아웃의 `build/context-verification/`에, SQL 원본은 로컬 시험 저장소의 `load-tests/results/context-84-20261219/sql-counts.json`에 보존했다. 비밀값·토큰·빌드 산출물은 커밋하지 않았다. 외부 「로컬 시험 회차」 편집은 생략하고 이 브랜치와 PR을 Claude의 후속 작업 인계점으로 사용한다.
