# API-15 팝업 등록

- 요구사항: API-15 / FN-13, Refs #53
- 브랜치: `feat/53-popup-create`
- 경로: `POST /host/popups`
- 권한: 유효한 Bearer JWT를 가진 일반 회원. 소유자는 JWT의 회원 ID로 지정한다.
- 필수 헤더: `Content-Type: application/json`, UUID `Idempotency-Key` 하나
- 보안 경로: core-app의 기존 인증 필요 POST 경로를 사용한다. CORS는 이미 `Idempotency-Key`를 허용한다.

```json
{
  "name": "여름 팝업",
  "location": "서울 성동구 성수동",
  "description": "첫 번째 줄\n두 번째 줄",
  "operationStartDate": "2030-06-03",
  "operationEndDate": "2030-06-04",
  "bookingOpensAt": "2030-06-02T09:00:00+09:00",
  "maxCompanions": 2,
  "timeSlots": [
    {
      "startsAt": "2030-06-03T10:00:00+09:00",
      "endsAt": "2030-06-03T11:00:00+09:00",
      "capacity": 50
    }
  ]
}
```

## 입력 규칙

모든 본문 필드는 필수다. 문자열·정수 타입을 엄격히 구분하며, 숫자 문자열·실수·boolean의 자동 변환과 알 수 없는 필드를 허용하지 않는다. `ownerId`, `visibility`, `bookedCount`는 클라이언트가 지정할 수 없다.

| 필드 | 규칙 |
| --- | --- |
| name | 앞뒤 공백 제거 후 1~200자 |
| location | 앞뒤 공백 제거 후 1~255자 |
| description | 공백뿐인 값 불가, 최대 10,000자, 줄바꿈과 공백 보존 |
| operationStartDate / operationEndDate | 한국 달력 날짜, 유효한 YYYY-MM-DD, 시작일 ≤ 종료일 |
| bookingOpensAt | 오프셋 필수, 신규 등록 시 현재보다 미래이고 모든 시간대 시작보다 이전 |
| maxCompanions | 정수 0~10 |
| timeSlots | 1~500개, 입력 순서 자유 |
| startsAt / endsAt | 오프셋 필수, 분 단위, 한국 시간 같은 날짜, 운영 기간 내, 시작 < 종료 |
| capacity | 정수 1~10,000 |

시간대 중복·포함·부분 겹침을 거절하며, 종료와 다음 시작이 같은 인접 시간대는 허용한다. 오류 경로는 정렬 전 입력 인덱스인 `timeSlots[1].capacity` 형태를 유지한다. 독립적으로 확인 가능한 여러 오류를 함께 반환한다.

## 응답과 재전송

| HTTP | 의미 |
| --- | --- |
| 201 | 최초 등록 성공 |
| 200 | 같은 회원·키·내용의 성공 요청 재전송 |
| 400 | `VALIDATION_FAILED`, `fieldErrors`에 입력 오류 |
| 401 | `UNAUTHORIZED`, JWT 인증 실패 또는 존재하지 않는 회원 |
| 409 | `IDEMPOTENCY_KEY_CONFLICT`, 같은 회원·키의 다른 내용 |
| 503 | `SERVICE_BUSY`, DB 실패로 롤백됨. `Retry-After: 1` 후 같은 키로 재시도 |

성공 본문은 래퍼 없이 `{"popupId":"12"}`다. 응답에 `Cache-Control: no-store`를 설정한다. 충돌·DB 오류에는 `fieldErrors: []`를 반환하며 SQL 상세 정보는 노출하지 않는다.

다른 회원의 같은 키는 독립적이다. 같은 내용도 다른 키라면 별도 팝업을 만든다. 성공한 키에는 만료 시각을 설정하지 않으며, 재전송은 예약 오픈과 운영 종료 이후에도 기존 ID를 반환한다. 신규 입력의 시간 검증은 저장된 성공 결과 조회 후 수행한다.

멱등성 비교에는 검증된 요청의 JSON 직렬화 결과를 SHA-256으로 해시한다. 필드 순서, 이름·장소의 앞뒤 공백, 같은 시각을 나타내는 오프셋 차이는 정규화된다. 설명의 공백과 시간대 배열 순서는 보존되므로 이들이 달라지면 다른 요청으로 취급한다.

## 저장과 동시성

`PopupCreateController`가 HTTP와 입력 검증을 담당하고 `PopupCreateService`가 트랜잭션을 관리한다. `PopupCreateRepository`는 기존 JdbcClient 방식으로 저장한다.

1. `READ_COMMITTED` 트랜잭션에서 회원 행을 `FOR UPDATE`로 잠근다.
2. 회원·키로 기존 성공 결과를 조회하고 내용이 같으면 반환한다.
3. 신규 요청의 오픈 시각을 검증한다.
4. 팝업, 시간대 전체, 멱등성 결과를 저장하고 함께 커밋한다.

회원 행 잠금은 앱 인스턴스가 여러 개여도 같은 회원의 등록 요청을 직렬화한다. 같은 회원이 서로 다른 키로 등록하는 경우도 직렬화되며, 다른 회원은 서로 다른 행을 사용한다. 시간대 저장이나 멱등성 저장이 실패하면 전체 트랜잭션을 롤백하므로 키를 소비하지 않는다. Redis는 사용하지 않는다.

팝업은 `visibility=ENABLED`, 시간대는 `booked_count=0`으로 생성한다. `operation_ends_at`은 운영 종료일 다음 날 한국 자정의 UTC DATETIME이다. TIMESTAMP 컬럼인 예약 오픈·시간대는 `FROM_UNIXTIME`으로 저장하여 DB 세션 시간대와 독립적으로 절대 시각을 보존한다. 기존 목록·상세 조회와 연결된다.

## 적용과 복구

- Flyway `V8__popup_create_idempotency.sql`이 `popup_create_requests`를 추가한다. 회원·키 복합 기본키, 요청 해시, 팝업 외래키를 저장한다.
- 먼저 V8이 적용된 DB에서 새 앱을 실행한다. 기존 데이터 변환과 새 환경변수는 없다.
- 앱을 이전 버전으로 되돌릴 때 추가 테이블은 유지한다. 운영에서 Flyway 이력을 직접 지우거나 성공 요청 기록을 임의 삭제하지 않는다.
- Swagger의 `popup` 그룹에 등록 API를 포함한다.
- CI의 격리 MySQL에서만 `log_bin_trust_function_creators=1`을 설정하여 롤백 테스트의 임시 트리거 생성을 허용한다. 운영 MySQL 설정은 변경하지 않는다.

## 검증

구현 전 입력 검증 테스트 120개 중 117개가 API 부재로 실패하는 Red를 재확인했다. 구현 후 격리 MySQL 8.0.36과 Java 21에서 전체 `build`를 실행했다.

| 검증 | 실행 | 실패 / 오류 / 건너뜀 |
| --- | ---: | ---: |
| PopupCreateValidationTests | 120 | 0 |
| PopupCreateDatabaseTests | 13 | 0 |
| core-app 전체 | 454 | 0 |
| queue-app 전체 | 23 | 0 |
| 전체 | 477 | 0 |

```powershell
& 'C:\Users\junhe\.gradle\wrapper\dists\gradle-9.9.3-bin\190gi9k6l4f1fob4sut7oct5\gradle-9.9.3\bin\gradle.bat' `
  -g C:\workspace\popeye-login-api02\gradle-home `
  -I C:\workspace\popeye-login-api02\test-agent.gradle `
  build --offline --no-daemon
```

결과: `BUILD SUCCESSFUL`. `git diff --check`도 통과했다. API-15 테스트가 실제 MySQL에서 소유자·초기값·UTC 시각 저장, 목록·상세 연결, 멱등성 재전송·충돌·회원 격리, 동시 요청, 트리거로 유도한 저장 실패와 롤백 후 동일 키 재시도를 검증했다. 기존 테스트 검증문을 완화하거나 비활성화하지 않았다.

DB_URL/DB_USERNAME/DB_PASSWORD와 테스트 전용 JWT 키·TTL·동시 로그인 설정을 프로세스 환경변수로 제공했다. Mockito javaagent는 기존 로컬 init script로 제공했다. 운영 DB·Redis는 사용하지 않았다. Docker 실행이 불가능하여 로컬 MySQL 8.0.36의 폐기 가능한 스키마를 사용했다. GitHub CI 실행과 MySQL 8.4 Docker 검증, 별도 `seededHttpTest`는 실행하지 않았다.

DB 없는 검증 테스트는 회원 존재·재전송 조회를 모의 저장소로 제공한다. DB 테스트는 실제 커밋·동시 연결을 사용하고 각 테스트가 생성한 회원의 팝업·시간대·멱등성 기록을 정리한다. 인증 테스트의 테스트 전용 보안 체인은 서블릿 컨텍스트에만 적용한다. 기대값과 기존 검증문은 유지했다.
