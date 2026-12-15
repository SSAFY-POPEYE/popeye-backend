# API-16 관리하는 팝업 목록: 계약과 TDD Red 기록

- 요구사항: API-16 / FN-12
- 이슈: [#55](https://github.com/SSAFY-POPEYE/popeye-backend/issues/55)
- 브랜치: `feat/55-host-popup-list`
- 기준 main: `c3e7fbbcab58c46f9aa838a1a4accda9417f8abb` (API-15 병합 이후)
- 실행일: 2026-12-15, 한국 시간
- 범위: 테스트 작성·실행만 수행. 기능 구현, 마이그레이션, 커밋·push·PR은 수행하지 않았다.

## API 명세에 맞춘 계약 수정

사용자 요청에 따라 추가했던 visibility 응답 필드와 ENDED 상태 기대값을 제거했다. 응답 항목은 API-03과 같은 7개 필드, status는 UPCOMING/OPEN/SOLD_OUT 세 값으로 검사한다. 종료 상태를 요구하던 4개 파라미터 케이스는 삭제하고, 운영 종료 경계 테스트는 목록 포함 여부를 검증하도록 수정했다. 숨김·종료 데이터의 조회 범위는 유지하며 DB fixture의 visibility 컬럼이나 운영 스키마는 변경하지 않았다.

## 확정 계약

`GET /host/popups`는 유효한 Bearer JWT가 필요하다. 별도 진행자 권한은 필요하지 않으며 JWT 회원 ID로 자신이 등록한 팝업만 조회한다. 요청 본문과 Idempotency-Key는 필요 없다.

| 항목 | 정책 |
| --- | --- |
| 조회 범위 | 본인 팝업 전체. 숨김 `DISABLED` 및 운영 종료 포함 |
| 소유자 지정 | JWT만 사용. ownerId/memberId 쿼리로 다른 회원을 선택할 수 없음 |
| 정렬 | created_at DESC, id DESC |
| 페이지 | 0부터 시작. 기본 page=0, size=20, 최대 size=100. 기존 popeye.popups.pagination 설정 재사용 |
| 성공 | 200, code=HOST_POPUP_LIST, data.items 및 페이지 통계 |
| 빈 목록 | items=[], totalElements=0, totalPages=0, hasNext=false |
| 페이지 초과 | 200 빈 items, 본인의 전체 건수·페이지 수는 유지 |
| 입력 오류 | 정수 범위 밖·소수·숫자가 아닌 값·음수 page·범위 밖 size는 400 VALIDATION_FAILED 및 해당 fieldErrors |
| 캐시 | 성공·입력 오류·503은 Cache-Control: no-store. 401은 공통 JWT 인증 오류 계약 유지 |
| 일시 DB 오류 | 빈 본문 503, Retry-After: 1. 내부 SQL 정보 미노출 |
| 변경 금지 | 조회는 팝업·시간대·멱등성 기록을 생성하거나 변경하지 않음 |

비지원 소유자 쿼리의 **거절/무시 여부는 확정되지 않았다**. 해당 보안 테스트는 400 VALIDATION_FAILED로 거절하거나 200으로 무시하되 본인 결과만 반환하는 경우를 허용한다. 타인 결과와 통계가 반환되는 것은 허용하지 않는다. 새로운 필터 기능을 추가하는 계약이 아니다.

```json
{
  "code": "HOST_POPUP_LIST",
  "data": {
    "items": [{
      "popupId": "12",
      "name": "팝업 이름",
      "location": "서울",
      "operationStartDate": "2030-06-03",
      "operationEndDate": "2030-06-04",
      "bookingOpensAt": "2030-06-02T09:00:00+09:00",
      "status": "UPCOMING"
    }],
    "page": 0, "size": 20,
    "totalElements": 1, "totalPages": 1, "hasNext": false
  }
}
```

항목은 기존 API-03과 같은 7개 필드다. visibility 응답 필드는 제거했다. 문자열 ID와 서울 날짜·오프셋 시각을 유지한다. 설명, 시간대, 정원, 예약 건수, 소유자 ID, 요청 키는 목록 항목에 추가하지 않는다. 기존 명세의 content 배열은 앞서 확정한 페이지 구조로 대체한다.

## 상태와 공개 API의 분리

| status | 판정 |
| --- | --- |
| UPCOMING | bookingOpensAt 이전 |
| OPEN | 오픈 이후이며 예약 가능한 미래 시간대에 잔여 정원이 하나 이상 존재 |
| SOLD_OUT | 오픈 이후이며 예약 가능한 미래 시간대가 없음 |

status는 API-03과 같은 UPCOMING/OPEN/SOLD_OUT 세 값만 허용하며 관리 전용 종료 상태를 요구하지 않는다. DB fixture의 visibility=ENABLED/DISABLED는 숨김 팝업 포함 여부를 검증하기 위해 유지하지만 응답에는 요구하지 않는다. 시간대는 시작 시각이 현재보다 엄격히 미래이고 종료 시각이 운영 종료 이내인 경우에만 예약 가능 여부에 기여한다. 시작 시각이 현재와 같거나 지난 시간대, 정원이 모두 찬 시간대, 운영 종료를 넘는 시간대, 다른 팝업의 시간대는 OPEN을 만들지 않는다.

현재 시각과 DB 경계 비교는 기존 applicationClock 및 마이크로초 정밀도를 따른다. 운영 종료일은 UTC operation_ends_at에서 1마이크로초를 뺀 뒤 서울 날짜로 변환하는 기존 규칙을 유지한다.

공개 API-03·04의 필터와 응답은 유지한다. 숨김·종료 팝업은 공개 목록에 나타나지 않고 공개 상세는 404다. 공개 응답은 기존 7개 필드와 세 가지 상태를 유지한다. 관리 목록 구현을 위해 공개 조회 필터를 완화해서는 안 된다.

## 테스트 구성

| 파일 | 검증 |
| --- | --- |
| HostPopupListContractSupport | 기존 테스트용 RSA/JWT/Clock 재사용 및 관리 목록 HTTP 요청 도구 |
| HostPopupListDatabaseSupport | 독립 회원·팝업·시간대 fixture, 응답·페이지 검증, 조회 전후 DB snapshot |
| HostPopupListValidationTests | 인증·쿠키/쿼리 위조·중복 헤더, 잘못된 페이지·크기, DB 일시 장애 |
| HostPopupListDatabaseTests | 회원별 목록과 통계, 정확한 항목, 숨김·종료 포함, 정렬, 페이지 경계, 상태 및 마이크로초 경계, API-15 연동, 공개 조회 회귀, 저장 데이터 불변 |
| HostPopupListPaginationDefaultsTests | 기존 설정의 기본 page/size/max-size 재사용 및 요청값 우선 |

신규 등록 목록 컨트롤러나 서비스의 가짜 구현은 제공하지 않았다. 기존 JwtHttpAuthenticationTests에서 실제 API-16과 충돌할 GET /host/popups 가짜 매핑만 제거했다. 보호 경로의 401 검증과 다른 인증 probe는 유지했다.

DB 테스트는 실제 MySQL과 실제 HTTP/JWT/서비스를 사용한다. 클래스에 @Transactional을 적용해 fixture와 같은 스레드에서 호출한 API-15 등록을 테스트마다 롤백한다. 신규 회원을 매번 생성하고 count·페이징 검증은 그 회원 기준으로 수행한다. 소유권 필터를 LIMIT/OFFSET 이후에 적용하는 오류도 잡도록 타인 데이터를 더 많고 더 최신으로 배치한다.

## 실행 환경

- 원본 C:\SSAFY\popeye-backend의 .git/FETCH_HEAD 쓰기가 차단되어 C:\workspace\popeye-host-popup-55에 생성한 원격 브랜치를 별도 clone했다. 원본 작업 트리는 변경하지 않았다.
- Java 21.0.4, Gradle 9.9.3, MySQL 8.0.36의 loopback 전용 임시 인스턴스 127.0.0.1:33155를 사용했다.
- 전용 스키마 popeye_host_popup_test와 그 스키마에만 권한을 가진 테스트 계정을 생성했다. Flyway V1~V8이 적용됐다. 트리거·SUPER 권한·서버 전역 설정 변경은 필요하지 않다.
- DB_URL/DB_USERNAME/DB_PASSWORD, 테스트 JWT 키 경로·TTL·로그인 상한 및 기본 페이지 설정을 해당 실행 프로세스 환경에만 설정했다. .env나 운영 설정은 수정하지 않았다.
- Mockito javaagent는 기존 로컬 테스트용 init script를 사용했다.
- 로컬 plan/docs 문서는 참고만 했으며 저장소에 복사하지 않았다.

```powershell
& 'C:\Users\junhe\.gradle\wrapper\dists\gradle-9.9.3-bin\190gi9k6l4f1fob4sut7oct5\gradle-9.9.3\bin\gradle.bat' `
  -g C:\workspace\popeye-login-api02\gradle-home `
  -I C:\workspace\popeye-login-api02\test-agent.gradle `
  :core-app:test `
  --tests 'com.popeye.backend.popup.HostPopupList*Tests' `
  --tests com.popeye.backend.member.JwtHttpAuthenticationTests `
  --tests com.popeye.backend.popup.PopupListApiTests `
  --tests com.popeye.backend.popup.PopupDetailApiTests `
  --tests com.popeye.backend.popup.PopupCreateDatabaseTests `
  --offline --no-daemon
```

## Red 결과

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| HostPopupListValidationTests | 22 | 9 | 13 |
| HostPopupListDatabaseTests | 29 | 0 | 29 |
| HostPopupListPaginationDefaultsTests | 3 | 0 | 3 |
| JwtHttpAuthenticationTests | 37 | 37 | 0 |
| PopupListApiTests | 30 | 30 | 0 |
| PopupDetailApiTests | 13 | 13 | 0 |
| PopupCreateDatabaseTests | 15 | 15 | 0 |
| 합계 | 149 | 104 | 45 |

테스트 컴파일·Spring 초기화·DB 마이그레이션은 성공했다. 같은 경로의 POST API-15는 있지만 GET API-16 핸들러가 없어 인증된 요청이 405를 반환하며, 기능·입력 오류·503 기대 테스트가 실패한다. 인증 검사 9개와 기존 회귀 95개는 통과했다. 환경 설정 실패나 컴파일 실패를 Red로 계산하지 않았다.

기능 구현 후에는 위 45개 실패가 모두 Green이 되어야 한다. 현재 결과는 관리 목록 기능이나 DB 일시 장애 처리가 구현됐다는 의미가 아니다. 선택한 테스트 외 전체 build/전체 프로젝트 테스트와 원격 CI는 실행하지 않았다.

- HTML 보고서: core-app/build/reports/tests/test/index.html
- XML 보고서: core-app/build/test-results/test/
- 운영 코드·설정·마이그레이션 변경 없음. git diff --check 통과.
- 종료 전 api16 테스트 회원과 팝업이 각각 0건임을 확인했다. 전용 스키마를 삭제하고 임시 MySQL을 정상 종료했으며 생성한 로컬 JWT 키도 정리했다.
