# #83 대기열 문맥 예약 조회 축소: 구현 및 검증

## 변경

`GET /internal/queue/context`의 `popupId`는 필수이며 `memberId`는 선택이다. 회원을 생략하면 예약 SQL을 실행하지 않고 `reservation: null`을 반환한다. 이 null은 예약 없음의 증명이 아니라 조회 생략을 뜻한다.

queue의 `snapshot`, `start`, `verify`, `begin`만 회원 없는 문맥을 요청한다. `me`, `issue`, `enter`는 기존 회원 문맥을 요청한다. 문맥 요청은 한 번이며 팝업 검증, Redis 회원 식별, Lua, 예약 저장 로직은 변경하지 않았다. #83은 예약 조회 생략만 다루며 문맥 트랜잭션 제거는 #84의 별도 변경이다. 아래 표는 두 변경의 단독·동시 적용을 구분한다.

테스트의 Red·Green 및 전체 회귀 기록은 [PR #85](https://github.com/SSAFY-POPEYE/popeye-backend/pull/85)에 보존한다.

## SQL 실측

전용 로컬 시험 DB에서 작업자와 다른 요청을 중단하고 연결 풀을 100회 워밍업했다. 같은 내부 요청 200회가 모두 200인지 확인하고 별도 연결의 GLOBAL 카운터 차이를 요청 수로 나눴다. JDBC의 `useLocalSessionState` 옵션은 사용하지 않았다.

| 조건 | SELECT / 요청 | SET / 요청 | COMMIT / 요청 |
| --- | ---: | ---: | ---: |
| 변경 전, 회원 포함 | 3 | 4 | 1 |
| #83, 회원 포함 | 3 | 4 | 1 |
| #83, 회원 생략 | 2 | 4 | 1 |
| #83 + #84, 회원 포함 (리뷰 측정) | 3 | 0 | 0 |
| #83 + #84, 회원 생략 (리뷰 측정) | 2 | 0 | 0 |

동시 적용 행은 2026-12-19 코드리뷰에서 별도 병합본으로 검증한 결과다. 단독 변경 실측과 출처를 구분하며 최신 main에 통합한 뒤 수행할 회귀를 대신하지 않는다. 수치는 명시한 세 GLOBAL 카운터의 합이며 모든 SQL을 추적한 값은 아니다.

이 결과는 예약 SQL 1개 생략을 확인한다. 발급 LT-01은 회원을 포함하므로 이 변경만으로 발급 SQL 수가 감소하지 않는다. 상태 조회 k6 시나리오는 추가하지 않았다.

## 배포 및 복구

core를 먼저 배포하고 queue를 배포한다. 되돌릴 때는 queue를 먼저 되돌린다. 새 queue가 구 core에 회원 없이 요청하면 400이 되어 외부 503으로 이어질 수 있다. 공개 API·DB 스키마·환경변수 변경은 없다.

실행 이력은 [PR #85](https://github.com/SSAFY-POPEYE/popeye-backend/pull/85), 측정 원본은 [PR #86](https://github.com/SSAFY-POPEYE/popeye-backend/pull/86)에 보존한다.
