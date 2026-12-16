# API-17 관리하는 팝업 상세 TDD 테스트

- 요구사항: API-17 / FN-12.
- 기준: [노션 API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 공통 규칙과 API-17.
- 이슈: [#72](https://github.com/SSAFY-POPEYE/popeye-backend/issues/72)
- 브랜치: `feat/72-host-popup-detail`. 신규 기능이므로 feat 유형을 사용했다.
- 기준 main: `695420ddcdafeef15d37fa67767ae7113f518610` (API-16 전환 PR #71 포함).
- 범위: 테스트 작성·실행과 Red 확인. 기능 구현·운영 소스·설정·스키마 변경 없음.

## 검증 계약

`GET /api/host/popups/{popupId}`는 JWT 회원이 등록한 팝업만 조회한다. 일반 USER도 본인 팝업은 조회하며 ADMIN이라고 타인 소유 상세를 열 수는 없다.

성공은 200, 최상위 code=HOST_POPUP_DETAIL 및 data다. data는 popupId/name/location/description/operationStartDate/operationEndDate/bookingOpensAt/maxCompanions/status/timeSlots/createdAt의 11개 필드다. timeSlots 항목은 slotId/startsAt/endsAt/capacity의 네 필드다. popupId와 slotId는 문자열, 시각은 오프셋 포함 ISO 8601이다. createdAt은 API-15·16의 기존 정책대로 DB 최초 생성 시각의 소수 초를 버린 값이다.

capacity는 등록 정원이다. bookedCount나 remainingCapacity로 대체하지 않는다. 과거·매진 시간대를 포함한 전체 등록 시간대를 시작 시각 순서로 반환하며 빈 배열도 허용한다. description 등 등록 정보는 유지하되 소유자·visibility·예약자 명단·실시간 지표·멱등키는 추가하지 않는다.

관리 상태는 API-16과 같은 UPCOMING/OPEN/SOLD_OUT/ENDED다. 운영 종료 시각 이상이면 ENDED가 우선한다. 종료 전에는 기존 예약 오픈·예약 가능한 미래 시간대의 잔여 정원 규칙을 따른다. 숨김·운영 종료 팝업도 본인은 조회하지만 공개 조회 API의 숨김·종료 제외 정책은 유지한다.

타인 소유와 존재하지 않는 팝업은 동일한 404 POPUP_NOT_FOUND, message=`찾을 수 없는 팝업이에요`, fieldErrors=[]다. 소유권 오류를 403으로 구별하거나 존재 여부를 노출하지 않는다.

명세에 상세 상한이 없는 경로 ID는 기존 공개 상세의 규칙을 적용했다. 1~Long.MAX_VALUE 범위의 십진 정수 문자열이며 0·음수·실수·지수·문자·공백·범위 초과·비ASCII 숫자는 400 VALIDATION_FAILED와 popupId 필드 오류로 거절한다. Long.MAX_VALUE는 유효한 경로지만 해당 데이터가 없으면 404다.

인증 누락·만료·변조·중복 Authorization·쿠키만 보낸 요청은 401 UNAUTHORIZED다. 인증은 ID 파싱과 DB 조회보다 앞서 수행한다. 성공·오류는 JSON/no-store, 세션·쿠키 미생성 계약을 적용한다. 여러 번 읽어도 팝업·시간대·멱등 성공 기록을 수정하지 않는다.

새 인프라 오류 코드나 처리 상한은 정하지 않았다. 운영 코드에 없는 DTO·서비스·저장소 클래스명을 테스트가 미리 요구하지 않는다.

## 테스트 구성

| 파일 | 검증 |
| --- | --- |
| HostPopupDetailDatabaseTests | 실제 JWT·HTTP·MySQL로 성공 필드와 등록 정원, 전체 시간대 정렬, 숨김·종료 조회, 상태/종료 경계, 본인·타인 및 ADMIN 소유권, 동일 404, 회원 전환·쿼리 위조, 반복 조회 불변, API-15·16·공개 상세 연계 |
| HostPopupDetailValidationTests | 잘못된 ID 9건과 DB 미호출, 인증 오류 7건, 중복 헤더·쿠키 대체 인증 거절. 실제 보안 필터 유지 |
| HostPopupDetailOpenApiTests | popup 그룹 경로, Bearer 인증, 200/400/401/404, 상세 11필드·시간대 4필드 스키마 |
| JwtHttpAuthenticationTests 수정 | 기존 인증 전용 GET probe를 /api/__authentication_probe/get으로 이동. API-17 업무 경로의 테스트 컨트롤러를 제거하여 실제 구현과 충돌하지 않도록 함 |

JWT probe의 테스트 전용 보안 체인은 probe GET/POST 두 경로에만 적용된다. 실제 API-17 요청을 대신 처리하는 테스트 컨트롤러나 가짜 기능 구현은 추가하지 않았다. 기존 관리 목록 fixture·테스트 RSA 키·이동 시계를 재사용하며 DB 사례는 테스트 트랜잭션으로 롤백된다.

## 작업 위치 및 실행

원본 `.git` 쓰기 제한을 앞선 작업에서 확인했으므로 GitHub에서 main 기준 브랜치를 생성하고 `C:\workspace\popeye-host-detail-72`에 clone하여 작업했다. 원본 `C:\SSAFY\popeye-backend`와 다른 작업 체크아웃은 수정하지 않았다. 테스트 변경은 커밋·push하지 않았다.

Java 21 / Gradle 9.9.3 / MySQL 8.0.36을 사용한다. loopback 임시 서버 127.0.0.1:33157과 전용 popeye_signup_test 스키마를 이용하며 운영 DB에는 접근하지 않는다. 테스트 키·TTL 120초·로그인 상한 1은 프로세스 환경변수로 공급한다. 기존 Gradle 캐시와 Mockito javaagent init script를 사용한다.

```powershell
& 'C:\Users\junhe\.gradle\wrapper\dists\gradle-9.9.3-bin\190gi9k6l4f1fob4sut7oct5\gradle-9.9.3\bin\gradle.bat' `
  -g C:\workspace\popeye-login-api02\gradle-home `
  -I C:\workspace\popeye-login-api02\test-agent.gradle `
  :core-app:test `
  --tests 'com.popeye.backend.popup.HostPopupDetail*Tests' `
  --tests 'com.popeye.backend.popup.HostPopupList*Tests' `
  --tests 'com.popeye.backend.popup.PopupCreate*Tests' `
  --tests com.popeye.backend.popup.PopupListApiTests `
  --tests com.popeye.backend.popup.PopupDetailApiTests `
  --tests com.popeye.backend.popup.PopupOpenApiTests `
  --tests com.popeye.backend.member.JwtHttpAuthenticationTests `
  --offline --no-daemon
```

## 실행 결과

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| JwtHttpAuthenticationTests | 40 | 40 | 0 |
| HostPopupDetailDatabaseTests | 24 | 0 | 24 |
| HostPopupDetailOpenApiTests | 1 | 0 | 1 |
| HostPopupDetailValidationTests | 18 | 9 | 9 |
| HostPopupListDatabaseTests | 33 | 33 | 0 |
| HostPopupListPaginationDefaultsTests | 3 | 3 | 0 |
| HostPopupListValidationTests | 25 | 25 | 0 |
| PopupCreateDatabaseTests | 21 | 21 | 0 |
| PopupCreateMidnightValidationTests | 7 | 7 | 0 |
| PopupCreateValidationTests | 124 | 124 | 0 |
| PopupDetailApiTests | 13 | 13 | 0 |
| PopupListApiTests | 30 | 30 | 0 |
| PopupOpenApiTests | 5 | 5 | 0 |
| 합계 | 344 | 310 | 34 |

컴파일·Spring 초기화·Flyway·실제 MySQL 연결은 성공했다. API-17 경로 구현이 없어 정상 상세 요청 24건과 ID 검증 9건이 기대 응답 대신 404로 실패한다. 타인·미존재의 경우도 단순 404가 아니라 명세의 POPUP_NOT_FOUND 오류 본문을 요구하므로 현재 일반 미등록 경로 응답은 계약을 충족하지 못한다. Swagger 경로 검증 1건도 실패한다.

신규 인증 오류 9건과 기존 API-15·16·공개 조회·JWT 테스트는 모두 통과했다. JWT probe 이동 후에도 기존 인증 테스트 40건이 통과함을 확인했다. 현재는 기능 부재로 인한 TDD Red이며 구현 완료를 뜻하지 않는다. 실패하는 HTTP 상태 검사 뒤의 응답·저장 검증까지 실행되었다고 해석하지 않는다.

- 로그: `C:\workspace\popeye-host-detail-72-red.log`
- HTML: `core-app/build/reports/tests/test/index.html`
- XML: `core-app/build/test-results/test/`
- `git diff --check` 통과. 운영 소스·설정·스키마 변경 없음.
- 전체 build와 원격 CI는 미실행. 테스트 실패 무시·비활성화 옵션 없음.
- 전용 스키마의 회원·팝업 생성 결과 기록이 모두 0건임을 확인한 후 스키마를 삭제했다. 임시 MySQL을 정상 종료하고 실행용 RSA 키를 정리했다.
- 원격에는 이슈·브랜치만 생성했으며 테스트 변경은 로컬 체크아웃에 있다. 커밋·push·PR은 진행하지 않았다.
