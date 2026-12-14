> Historical Red record. Implementation is now complete: all 477 tests passed, including 133 API-15 tests. See [api-15-popup-create.md](api-15-popup-create.md) for current implementation, test-fixture isolation, deployment and verification details.

# API-15 팝업 등록: 확정 계약과 TDD Red 기록

- 요구사항: API-15 / FN-13
- 이슈: [#53](https://github.com/SSAFY-POPEYE/popeye-backend/issues/53)
- 브랜치: `feat/53-popup-create`
- 기준 main: `e8cf945e1b1f6ff8e846f23229003bad95e581f0`
- 실행일: 2026-12-14 (한국 시간)
- 범위: 테스트 작성·실행만 수행했다. 기능 구현, 운영 스키마 변경, 커밋·PR은 수행하지 않았다.

## 확정 HTTP 계약

`POST /host/popups`, `Content-Type: application/json`, 유효한 Bearer JWT와 UUID `Idempotency-Key`가 필요하다. 로그인한 일반 회원이 등록하며 서버는 JWT 회원 ID를 등록자로 저장한다.

```json
{
  "name": "겨울 문구 팝업",
  "location": "서울 성동구 성수동",
  "description": "팝업 소개",
  "operationStartDate": "2030-06-03",
  "operationEndDate": "2030-06-04",
  "bookingOpensAt": "2030-06-02T09:00:00+09:00",
  "maxCompanions": 2,
  "timeSlots": [
    {"startsAt":"2030-06-03T10:00:00+09:00","endsAt":"2030-06-03T11:00:00+09:00","capacity":50}
  ]
}
```

- 최초 성공은 `201`, 같은 회원·키·본문의 재전송은 `200`. 응답은 문자열 ID만 담은 `{"popupId":"12"}`.
- 같은 회원·키에 다른 본문이면 `409 IDEMPOTENCY_KEY_CONFLICT`, `fieldErrors: []`.
- 다른 회원이 같은 키를 사용하면 독립 처리한다. 같은 본문이라도 다른 키는 다른 팝업을 생성한다.
- 성공 기록은 자동 만료하지 않는다. 오픈 시각·운영 종료가 지난 후에도 같은 요청은 기존 결과를 반환한다.
- 팝업·시간대·멱등성 기록은 MySQL의 고유 제약 및 하나의 트랜잭션으로 처리한다. 동시 요청도 한 세트만 생성한다. 실패 후 같은 키 재시도가 가능해야 한다. Redis는 추가하지 않는다.
- 입력 오류는 `400 VALIDATION_FAILED`, 인증 실패는 기존 `401 UNAUTHORIZED`. 시간대 오류 필드는 원래 요청 인덱스인 `timeSlots[1].capacity` 등의 형식을 따른다.
- 명세의 이전 `place/startDate/endDate/openAt/date/startTime/endTime` 이름은 사용하지 않는다.

## 입력 및 저장 정책

| 항목 | 계약 |
| --- | --- |
| name/location | 앞뒤 공백 제거 후 각각 1~200자, 1~255자 |
| description | 공백뿐인 값 거절, 줄바꿈 유지, 최대 10,000자 |
| maxCompanions | 정수 0~10 |
| capacity | 정수 1~10,000, 예약 건수 기준 |
| timeSlots | 1~500개. 500/501 경계 fixture도 서로 겹치지 않도록 작성 |
| JSON | 필수값 누락/null 및 잘못된 타입 거절. 숫자 문자열·소수·boolean 자동 변환 및 미정의 필드 허용 안 함 |
| 운영 날짜 | 서울 기준 시작일·종료일 포함, 시작일 <= 종료일 |
| DB 운영 종료 | 종료일 다음날 서울 자정을 UTC `operation_ends_at`으로 저장 |
| bookingOpensAt | 오프셋 필수, 현재 시각보다 미래이며 가장 이른 시간대 시작보다 이전. 동등 시각 거절 |
| 시간대 | 오프셋 필수, 분 단위, 서울 기준 당일 내, 운영 기간 안, 시작 < 종료 |
| 겹침 | 동일·포함·부분 겹침 거절, 종료와 다음 시작이 같으면 허용. 미정렬 입력 허용 |
| 서버 초기값 | `visibility=ENABLED`, `booked_count=0`. 본문의 등록자·공개 여부·예약 건수 지정 거절 |

## 테스트 구성

| 파일 | 검증 |
| --- | --- |
| PopupCreateContractSupport | 테스트용 RSA 키/JWT, applicationClock, 요청 fixture. 등록 가짜 컨트롤러나 서비스는 제공하지 않음 |
| PopupCreateValidationTests | 필수값·길이·타입·숫자·시간·중첩 오류·겹침·키·JSON·인증 검사. DB는 모킹하고 실제 JWT 인증과 HTTP 경로 사용 |
| PopupCreateDatabaseTests | 실제 저장·공개 조회 연동·상한·UTC 변환·재전송·회원별 격리·동시 요청·전체 롤백 및 재시도 |
| JwtHttpAuthenticationTests 변경 | 등록 API와 충돌하던 POST 가짜 컨트롤러를 테스트 전용 경로로 이동. 해당 경로의 보안 체인도 테스트 설정 안에서만 구성 |

DB 테스트는 테스트 트랜잭션으로 감싸지 않는다. 실제 요청 커밋과 다른 연결의 동시성을 검증하며, 매 테스트마다 UUID 이메일로 새 회원을 만들어 격리한다. 동시 요청은 latch로 동시에 출발시키고 제한 시간 내 결과를 확인한다. 시각 이동에는 sleep 대신 테스트 Clock을 사용한다.

롤백 테스트는 `popup_slots`의 두 번째 입력 정원 7777에 대해 SQLSTATE 45000을 발생시키는 임시 트리거를 생성하고 finally에서 삭제한다. 트리거를 제거한 뒤 **같은 키와 본문**으로 201 생성이 가능한지 검증한다. 특정 멱등성 테이블 이름은 가정하지 않는다. DB 실패의 상세 HTTP 코드는 아직 확정하지 않아 5xx 또는 주입한 SQL 오류의 전파를 허용한다.

## 실행 환경과 명령

원본 저장소 `.git` 쓰기가 제한되어 `C:\workspace\popeye-popup-53`에 해당 원격 브랜치를 clone한 뒤 작업했다. 원본 작업 트리는 변경하지 않았다.

- Java 21.0.4 / Gradle 9.9.3 / 로컬 MySQL 8.0.36
- Docker 엔진이 실행 중이지 않아 설치된 MySQL로 격리된 인스턴스를 실행했다.
- 테스트 인스턴스: loopback `127.0.0.1:33153`, 전용 스키마 `popeye_popup_create_test`.
- 테스트 전용 계정에 이 스키마 권한만 부여했다. binary logging 환경의 테스트 트리거 생성을 위해 **이 임시 인스턴스에서만** `log_bin_trust_function_creators=1`을 설정했다.
- `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`와 테스트 전용 JWT 키·TTL·로그인 처리 상한 환경변수를 설정했다. 기존 `.env` 및 운영 설정은 수정하지 않았다.
- Mockito javaagent는 기존 로컬 검증용 init script로 설정했다.

```powershell
& 'C:\Users\junhe\.gradle\wrapper\dists\gradle-9.9.3-bin\190gi9k6l4f1fob4sut7oct5\gradle-9.9.3\bin\gradle.bat' `
  -g C:\workspace\popeye-login-api02\gradle-home `
  -I C:\workspace\popeye-login-api02\test-agent.gradle `
  :core-app:test `
  --tests 'com.popeye.backend.popup.PopupCreate*Tests' `
  --tests com.popeye.backend.member.JwtHttpAuthenticationTests `
  --tests com.popeye.backend.popup.PopupListApiTests `
  --tests com.popeye.backend.popup.PopupDetailApiTests `
  --offline --no-daemon
```

DB 테스트는 **폐기 가능한 전용 DB**에서 실행해야 한다. 요청 커밋을 검증하므로 테스트 회원 등 fixture가 남으며, 검증 종료 후 runner에서 전용 스키마 전체를 폐기한다. 일반 개발 DB·운영 DB로 실행하지 않는다. 향후 CI에서도 테스트 트리거 생성 권한 및 스키마 폐기 수순을 준비해야 한다.

## Red 결과

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| PopupCreateValidationTests | 120 | 3 | 117 |
| PopupCreateDatabaseTests | 13 | 0 | 13 |
| JwtHttpAuthenticationTests | 37 | 37 | 0 |
| PopupListApiTests | 30 | 30 | 0 |
| PopupDetailApiTests | 13 | 13 | 0 |
| 합계 | 213 | 83 | 130 |

컴파일·Spring 초기화·Flyway V1~V7 적용·DB 연결·트리거 생성은 성공했다. API-15 컨트롤러가 없으므로 인증된 요청이 404로 반환되어 신규 등록·입력 검증 테스트가 실패한다. SQL 실패 주입 테스트 역시 실제 등록 경로에 진입하지 못해 실패한다. 환경 오류를 Red로 계산하지 않았다. 신규 인증 실패 3건과 기존 회귀 80건은 통과했다.

이 단계에서 등록 성공, 멱등성, 롤백이 구현·검증 완료됐다는 의미는 아니다. 구현 이후 모든 신규 테스트가 Green인지 확인해야 한다. 위 선택한 테스트 외 전체 프로젝트 테스트는 실행하지 않았다.

- HTML: `core-app/build/reports/tests/test/index.html`
- XML: `core-app/build/test-results/test/`
- `git diff --check` 통과, 운영 코드·마이그레이션 변경 없음.
- 검증 종료 후 임시 트리거가 0개임을 확인하고 전용 스키마를 삭제했다. 테스트 MySQL 인스턴스를 종료하고 생성했던 로컬 JWT 키 파일도 정리했다.
