# API-15 팝업 등록 명세 전환 테스트

- 기준: [노션 API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 공통 규칙과 API-15.
- 이슈: [#68](https://github.com/SSAFY-POPEYE/popeye-backend/issues/68)
- 브랜치: `refactor/68-popup-create-notion-contract` (사용자 지정 유형).
- 기준 main: `632ceeb4e51fec46fc8eaa81ecd124db063726d3` (API-02 전환 PR #67 병합 포함).
- 범위: 기존 테스트 수정·추가와 TDD Red 실행. 기능 구현은 후속 단계에서 같은 브랜치로 진행한다.

## 새 계약과 기존 정책

경로는 `POST /api/host/popups`이며 일반 USER 회원도 등록 가능하다. 소유자는 JWT에서 결정하며 클라이언트가 지정할 수 없다. UUID `Idempotency-Key` 하나가 필수다.

```json
{
  "code": "POPUP_CREATED",
  "data": {
    "popupId": "501",
    "createdAt": "2026-12-19T10:00:00+09:00"
  }
}
```

| 항목 | 기대 동작 |
| --- | --- |
| 신규 등록 | 201, 최상위 code/data, data에 문자열 popupId와 오프셋 포함 createdAt만 반환 |
| 완료 후 재전송 | 200, 최초 ID와 createdAt을 보존. 응답 시각을 새 생성 시각으로 쓰지 않음 |
| 생성 시각 | DB에 저장된 팝업 생성 시각의 소수 초를 버린 값과 일치. 반올림하지 않으며 JSON 표현의 특정 오프셋을 강제하지 않음. 최초·재전송 응답은 동일 |
| 같은 키·다른 내용 | 409 IDEMPOTENCY_KEY_REUSED, 원래 팝업·시간대·성공 기록 보존 |
| 동일 제출 처리 중 | 409 REQUEST_IN_PROGRESS. 완료된 결과의 200 재전송과 구별 |
| 다른 키 | 같은 내용이라도 별도 등록 |
| 다른 회원 | 같은 키를 독립적으로 사용 |
| 오류 | code/message/fieldErrors 배열. 400에서만 필드 오류를 채움 |
| 캐시와 세션 | 성공·오류 no-store, 세션·쿠키 미생성 |
| 저장 | 팝업·모든 시간대·멱등 성공 결과가 함께 커밋되거나 전부 롤백. 실패 후 같은 키 재시도 가능 |

요청 필드 이름은 조회 API와 통일한 name/location/description/operationStartDate/operationEndDate/bookingOpensAt/maxCompanions/timeSlots를 유지한다. 등록 응답에 visibility나 운영 상태를 추가하지 않는다. 기존 DB 기본값 검증은 내부 저장 검증으로 유지한다.

노션에서 추가 확정 대상으로 남긴 상한은 기존 승인 정책을 유지한다. name 200자, location 255자, description 10,000자, maxCompanions 0~10, timeSlots 1~500개, capacity 1~10,000이다. 문자열·정수 타입을 엄격히 검사하며 ownerId 등 미지원 필드를 거절한다.

운영일은 서울 날짜, 시간은 오프셋 필수다. 기존 분 단위 시간대 정책, 당일 종료 또는 바로 다음 날 정확한 자정 종료, 마지막 운영일 다음 자정 경계를 유지한다. 인접 구간은 허용하고 중복·포함·부분 겹침을 거절한다. 오픈은 서버 현재보다 미래이며 실제 가장 빠른 시간대보다 이전이다. 원래 입력 인덱스와 다중 필드 오류를 유지한다.

새 운영 기간 상한이나 성공 기록의 보관 기한은 정하지 않았다. 노션의 24시간 보관은 제안이므로 기존 성공 재전송 검증을 임의로 삭제하지 않는다. 기존 DB 일시 장애의 빈 본문 503, Retry-After: 1, no-store 정책도 유지한다. 이는 명세에 확정되지 않은 인프라 오류 코드 추가를 피하기 위한 기존 계약 유지다.

## 테스트 변경

| 파일 | 변경 |
| --- | --- |
| PopupCreateContractSupport | 실제 경로·JWT 유지. 공통 JSON 오류 형태, no-store, 세션·쿠키 미생성을 검사 |
| PopupCreateDatabaseTests | 새 성공 래퍼·문자열 ID·createdAt, IDEMPOTENCY_KEY_REUSED 전환. 완료 후 재전송·서로 다른 회원/키·동시성·입력 상한·공개 조회 연계·전체 롤백 검증 유지 |
| PopupCreateDatabaseTests 추가 사례 | DB 생성 시각을 초 단위로 절삭한 값과 응답 비교, 시계 이동 후 최초 전체 응답 보존, 이름/설명/정원 변경 충돌, 처리 중 중복 409, USER 및 소유자 위조 거절 후 같은 키 재시도 |
| PopupCreateValidationTests | 공통 오류 계약 추가, Idempotency-Key 복수 헤더 거절 및 저장소 미호출, 무인증 시 입력 해석/저장소 접근 금지 강화 |
| PopupOpenApiTests | 201·200 성공 스키마의 code/data/popupId/createdAt 문서 검증. Java 클래스명에 고정하지 않고 스키마 참조를 따라감 |

동시 요청은 최초 성공 201이 정확히 하나여야 한다. 완료된 재전송은 200, 처리 중 충돌은 REQUEST_IN_PROGRESS 409를 허용하고 완료 후 재전송 200과 같은 ID를 재확인한다. 서로 다른 내용의 동시 제출은 처리 시점에 따라 REQUEST_IN_PROGRESS 또는 IDEMPOTENCY_KEY_REUSED가 가능하며, 순차 변경 요청 테스트는 반드시 IDEMPOTENCY_KEY_REUSED를 요구한다.

처리 중 테스트는 실제 트랜잭션의 멱등 기록 저장 직전을 CountDownLatch로 정지한다. 별도 연결에서 미커밋 팝업이 보이지 않는지 확인하고, 중복 HTTP 요청이 첫 요청을 풀어주기 전에 409로 끝나기를 요구한다. 2초 Future 제한은 운영 SLA가 아닌 테스트 교착 방지 장치다. 현재 구현이 완료까지 회원 행 잠금을 기다리면 명시적인 AssertionError로 실패한다. finally에서 요청을 해제하고 모든 작업 종료를 확인한다. sleep이나 운영 DB 잠금 시간 설정 변경은 사용하지 않는다.

롤백 테스트는 기존 저장소 spy로 실제 SQL 저장 후 예외를 주입한다. 트리거·SUPER 권한·CI 변경은 추가하지 않는다. 실제 인증 필터를 비활성화하거나 새 API를 구현하는 테스트 컨트롤러도 추가하지 않는다.

## 작업 위치와 실행

테스트 작성은 GitHub에서 main 기준 브랜치를 생성한 뒤 별도 체크아웃에서 진행했다. 당시 원본 작업 트리나 다른 테스트 세션의 미완료 변경을 덮어쓰지 않았고 테스트 변경을 커밋·push하지 않았다. 개인 체크아웃·캐시·javaagent 경로와 실행 로그 위치는 구현 PR의 테스트 항목에서 관리한다.

- Java 21, Gradle 9.9.3, MySQL 8.0.36, 기존 Gradle 캐시 및 Mockito javaagent 사용.
- loopback 전용 임시 MySQL `127.0.0.1:33157`과 전용 `popeye_signup_test` 스키마 사용. 운영 DB를 사용하지 않는다.
- 실행용 RSA 키·테스트 TTL 120초·동시 로그인 상한 1은 프로세스 환경변수로만 공급한다. 팝업 등록 테스트는 자체 임시 키·고정/이동 시계도 사용한다.

같은 테스트 대상을 재현할 때는 저장소 루트의 Gradle Wrapper를 사용한다.

```powershell
.\gradlew.bat `
  :core-app:test `
  --tests 'com.popeye.backend.popup.PopupCreate*Tests' `
  --tests 'com.popeye.backend.popup.HostPopupList*Tests' `
  --tests com.popeye.backend.popup.PopupListApiTests `
  --tests com.popeye.backend.popup.PopupDetailApiTests `
  --tests com.popeye.backend.popup.PopupOpenApiTests `
  --tests com.popeye.backend.member.JwtHttpAuthenticationTests
```

## 테스트 작성 시점의 Red 결과

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| JwtHttpAuthenticationTests | 40 | 40 | 0 |
| HostPopupListDatabaseTests | 29 | 29 | 0 |
| HostPopupListPaginationDefaultsTests | 3 | 3 | 0 |
| HostPopupListValidationTests | 22 | 22 | 0 |
| PopupCreateDatabaseTests | 21 | 1 | 20 |
| PopupCreateMidnightValidationTests | 7 | 7 | 0 |
| PopupCreateValidationTests | 124 | 124 | 0 |
| PopupDetailApiTests | 13 | 13 | 0 |
| PopupListApiTests | 30 | 30 | 0 |
| PopupOpenApiTests | 4 | 3 | 1 |
| 합계 | 293 | 272 | 21 |

테스트 소스 컴파일, Spring 초기화, Flyway와 실제 MySQL 연결은 성공했다. 최종 실패는 다음 기능 차이 때문이다.

- 기존 성공 본문은 최상위 popupId 하나다. 새 POPUP_CREATED/code/data/createdAt 계약이 아직 없어서 관련 검증이 실패한다.
- 변경 내용의 키 재사용은 아직 IDEMPOTENCY_KEY_CONFLICT다. 새 IDEMPOTENCY_KEY_REUSED 기대값과 다르다.
- 현재 구현은 동일 회원 행 잠금으로 중복 요청을 완료까지 대기시킨다. 첫 트랜잭션을 의도적으로 잡고 있는 동안 REQUEST_IN_PROGRESS를 반환하지 않아 처리 중 테스트가 실패한다. 환경 설정 오류나 MySQL 잠금 만료를 Red로 계산한 결과가 아니다.
- Swagger의 201·200 스키마도 기존 응답 형태여서 새 문서 계약 테스트가 실패한다.

입력 검증 124건, 자정 경계 7건, 관리 목록 54건, 공개 목록·상세 43건, JWT 인증 40건은 통과했다. 생성 DB 테스트 중 일반 USER/소유자 위조 거절 후 재시도 사례 1건이 통과했다. 일부 기존 DB 테스트는 첫 성공 응답 구조 검사에서 실패하므로 뒤쪽 저장·조회 검증까지 완료된 것으로 해석하지 않는다. 기존 롤백 검증문은 유지되어 있으며 후속 구현 후 전체 재실행이 필요하다.

캐시 검증은 Cache-Control의 no-store 지시자 존재를 검사한다. 공통 인증 응답에 다른 안전한 지시자가 함께 있는 것을 계약 위반으로 처리하지 않는다. 처음 작성한 전체 헤더 문자열 일치 검증을 지시자 검사로 바로잡고 전체 선택 테스트를 재실행했다. 위 표는 수정 후 최종 실행 결과다.

- 로그 위치는 구현 PR의 테스트 항목을 참고한다.
- HTML: `core-app/build/reports/tests/test/index.html`
- XML: `core-app/build/test-results/test/`
- `git diff --check` 통과. 운영 소스·설정·마이그레이션·CI 변경 없음.
- 전체 build 및 원격 CI는 미실행. 테스트 실패 무시·비활성화 옵션 없음.
- API-15 fixture 회원과 생성 결과 기록이 모두 0건임을 확인하고 전용 스키마를 삭제했다. 임시 MySQL을 정상 종료하고 실행용 RSA 키를 정리했다.

현재는 TDD Red이며 기능 구현 완료가 아니다. 테스트 변경은 로컬 체크아웃에 있고 커밋·push·PR은 진행하지 않았다.

## 생성 시각 초 단위 정책 후속 검증

사용자 확정에 따라 `PopupCreateDatabaseTests`의 생성 시각 기대값을 DB epoch의 소수 부분을 버린 Instant로 변경했다. 응답 자체를 절삭해서 비교하지 않으므로 소수 초가 남은 응답은 실패한다. 최초·재전송 전체 JSON 응답의 동일성 검증은 유지한다.

테스트 작성 세션의 격리 MySQL에서 `:core-app:test --tests com.popeye.backend.popup.PopupCreateDatabaseTests --offline --no-daemon`을 실행했다. 21건 중 20건 통과, 1건 실패다. 최초·재전송 응답 동일성은 통과했으나 당시 응답이 `2026-12-15T12:44:39.231207Z`에 해당하는 소수 초를 포함하여 기대값 `2026-12-15T12:44:39Z`와 달랐다. 해당 세션은 기능 코드를 수정하지 않았다. 개인 실행 설정·로그 위치와 이후 Green 결과는 구현 PR의 테스트 항목을 참고한다. 전용 스키마와 임시 MySQL은 검증 후 정리했다.
