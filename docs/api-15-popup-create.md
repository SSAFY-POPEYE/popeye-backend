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
| startsAt / endsAt | 오프셋 필수, 분 단위, 한국 시간 같은 날짜 또는 바로 다음 날 00:00 정각 종료, 운영 기간 내, 시작 < 종료 |
| capacity | 정수 1~10,000 |

시간대 중복·포함·부분 겹침을 거절하며, 종료와 다음 시작이 같은 인접 시간대는 허용한다. 오류 경로는 정렬 전 입력 인덱스인 `timeSlots[1].capacity` 형태를 유지한다. 독립적으로 확인 가능한 여러 오류를 함께 반환한다.

`23:00~다음 날 00:00`은 허용하며, 운영 종료일의 마지막 시간대도 다음 날 자정까지 등록할 수 있다. 다음 날 00:01, 초·소수초가 있는 자정, 이틀 뒤 자정은 거절한다. 날짜와 자정은 입력 오프셋을 한국 시간으로 변환한 뒤 판단한다.

## 응답과 재전송

| HTTP | 의미 |
| --- | --- |
| 201 | 최초 등록 성공 |
| 200 | 같은 회원·키·내용의 성공 요청 재전송 |
| 400 | `VALIDATION_FAILED`, `fieldErrors`에 입력 오류 |
| 401 | `UNAUTHORIZED`, JWT 인증 실패 또는 존재하지 않는 회원 |
| 409 | `IDEMPOTENCY_KEY_CONFLICT`, 같은 회원·키의 다른 내용. 자동 재시도하지 않음 |
| 503 | 코드 없이 빈 본문. DB 실패로 롤백됨. `Retry-After: 1` 후 같은 키로 재시도 |

성공 본문은 래퍼 없이 `{"popupId":"12"}`다. 응답에 `Cache-Control: no-store`를 설정한다. 409에는 `fieldErrors: []`를 반환한다. 503은 기존 API-02·12 명세처럼 본문과 오류 코드가 없으며 SQL 상세 정보도 노출하지 않는다. API-15의 `SERVICE_BUSY` 코드는 제거했다. 공통 401과 동일하게 `UNAUTHORIZED`는 메시지 `로그인이 필요하거나 인증 정보가 유효하지 않습니다.`와 `WWW-Authenticate: Bearer`를 반환한다.

409 프론트 안내: **같은 등록 요청 키로 다른 내용을 보낼 수 없어요. 내용을 바꿔 등록하려면 새 요청 키로 다시 등록해주세요.** 네트워크 오류·503 재시도는 기존 키를 유지하고, 내용을 변경한 별도 등록에만 새 키를 사용한다.

별도 기획 저장소의 공통 에러 코드 표와 API-15 항목을 동기화하는 패치는 `docs/patches/api-15-shared-spec.patch`다. 기획 저장소 루트에서 `git apply <패치 파일 경로>`로 적용한다. 기존 API-15의 옛 필드명과 숫자 popupId 예시도 현재 계약에 맞춘다.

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
- 롤백 검증은 `@MockitoSpyBean PopupCreateRepository`에서 실제 SQL 저장 후 `DataIntegrityViolationException`을 주입한다. 팝업·시간대 저장 직후와 멱등성 저장 직후를 각각 검증한다. 임시 트리거·SUPER 권한·`log_bin_trust_function_creators` 설정은 필요 없다. CI의 root `SET GLOBAL` 단계도 제거했다.

## 검증

빈 테스트 MySQL과 Redis를 준비하고 저장소 루트에서 실행한다. 운영 DB와 개발 시드가 들어 있는 DB를 사용하지 않는다. MySQL 8.4 Docker 기본 설정을 변경할 필요가 없다.

```sh
./gradlew cleanTest build
```

필요한 환경변수는 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_PRIVATE_KEY_PATH`, `JWT_PUBLIC_KEY_PATH`, `JWT_ACCESS_TOKEN_TTL`, `AUTH_MAX_CONCURRENT_LOGINS`다. 테스트 키는 임시 RSA 키를 사용하고 커밋하지 않는다. CI는 `scripts/ci/prepare_auth_test_env.sh`로 JWT 테스트 설정을 준비한다.

| 테스트 | 검증 내용 |
| --- | --- |
| PopupCreateValidationTests | 필수값·타입·범위·시간대 오류, 키 형식, 원래 입력 인덱스, 공통 401, 빈 본문 503 |
| PopupCreateMidnightValidationTests | 마지막 운영일 포함 다음 날 자정 허용, UTC 오프셋 변환, 자정 이외 날짜 넘김 거절 |
| PopupCreateDatabaseTests | 실제 MySQL 저장·공개 조회·멱등성·동시 요청·전체 롤백·같은 키 재시도·마지막 시간대 자정 종료 |

롤백 테스트는 실제 요청 트랜잭션에서 팝업·시간대 또는 멱등성 행을 저장한 사실을 먼저 확인하고 예외를 발생시킨다. 응답 후 별도 연결에서 모든 행이 사라졌는지 확인하며, 주입을 해제한 뒤 같은 키로 201 등록이 가능한지도 검증한다. 테스트마다 자신이 커밋한 데이터만 정리한다.

구현 전 Red 및 리뷰 후 검증 이력은 `api-15-popup-create-tests.md`를 참조한다. 실제 실행 환경, 실행 명령과 결과, 미실행 검증은 PR 본문에 기록한다. 개인 PC 경로와 로컬 전용 init script를 팀의 실행 절차로 요구하지 않는다.
