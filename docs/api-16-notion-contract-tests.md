# API-16 관리 팝업 목록 명세 전환 테스트

- 기준: [노션 API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 공통 규칙 및 API-16.
- 이슈: [#70](https://github.com/SSAFY-POPEYE/popeye-backend/issues/70)
- 브랜치: `refactor/70-host-popup-list-notion-contract` (사용자 지정 유형).
- 현재 기준 main: `c8b40b3` (PR #69 API-15 명세 전환 병합 포함). 최초 작성 기준은 `632ceeb4e51fec46fc8eaa81ecd124db063726d3`였다.
- 범위: 기존 테스트 수정·추가 및 실행. 기능 구현·운영 설정·스키마 변경 없음.

## 계약

`GET /api/host/popups`는 JWT 회원 본인이 등록한 팝업만 조회한다. 성공은 200 HOST_POPUP_LIST와 data(items/page/size/totalElements/totalPages/hasNext)다. 빈 목록과 범위 밖 페이지도 200이다.

| 항목 | 새 테스트 계약 |
| --- | --- |
| 목록 항목 | popupId/name/location/operationStartDate/operationEndDate/bookingOpensAt/status/createdAt의 8개 필드 |
| ID 및 시각 | popupId 문자열, createdAt 오프셋 포함 ISO 8601 문자열 |
| 관리 상태 | UPCOMING / OPEN / SOLD_OUT / ENDED |
| 종료 경계 | 서버 현재가 operation_ends_at 이상이면 ENDED. 예약 오픈·잔여 정원보다 종료 상태가 우선 |
| 조회 범위 | 숨김·운영 종료 팝업도 본인 것이라면 포함. visibility 필드는 외부에 노출하지 않음 |
| 정렬 | DB 등록 시각 내림차순, 동률이면 ID 내림차순. 같은 초의 서로 다른 마이크로초 순서도 보존 |
| 페이지 | 기본 page=0, size=20, 크기 1~100. 기존 외부 설정의 기본값·상한 지원 유지 |
| 입력 오류 | 400 VALIDATION_FAILED, 잘못된 page/size를 함께 fieldErrors에 반환 |
| 인증 오류 | 입력 해석·DB 조회보다 먼저 401 UNAUTHORIZED. 잘못된 JWT·중복 헤더·쿠키 대체 로그인 거절 |
| 캐시·상태 | no-store 지시자, JSON 오류 계약, 세션·쿠키 미생성, 반복 조회의 DB 상태 불변 |

과거 테스트에서 제외했던 ENDED는 현재 노션 명세에 명시되어 이번에 추가한다. visibility 비노출은 유지한다. 공개 API-03·04의 기존 7개 항목 필드와 UPCOMING/OPEN/SOLD_OUT 정책은 변경하지 않는다.

API-15 연계에서는 새 생성 응답의 data.popupId/data.createdAt을 참조한다. API-15에서 확정한 초 단위 생성 시각과 같은 값을 관리 목록에서 제공하는지 검증한다. 단독 목록 fixture의 생성 시각은 초 단위이며, 소수 초 정렬 사례는 표현 정밀도와 별개로 원본 DB 정렬을 확인한다.

기존의 미지원 ownerId/memberId 쿼리는 거절 또는 무시할 수 있지만 타인의 데이터 조회에 사용해서는 안 된다. 기존 DB 일시 장애의 빈 본문 503/Retry-After: 1 정책은 유지한다.

## 변경한 테스트

| 파일 | 변경 |
| --- | --- |
| HostPopupListDatabaseSupport | 공통 항목 8개·createdAt·ENDED, 세션·쿠키 검증 |
| HostPopupListDatabaseTests | 정확한 항목 계약, 종료 직전/정각/직후 경계, API-15 ID·생성 시각 연계 수정. 종료 상태 우선순위·마이크로초 정렬·종료 후 반복 조회 불변 추가 |
| HostPopupListContractSupport | no-store 지시자 및 공통 JSON 오류 구조·세션·쿠키 미생성 검증 |
| HostPopupListValidationTests | 기존 인증·페이지·DB 미호출 검증 유지, page/size 다중 오류 3건 추가 |
| PopupOpenApiTests | 관리 목록의 createdAt·ENDED 문서화 및 공개 목록 스키마 분리 검증 |

등록 시각과 ID 정렬, 회원 간 격리, 전체 건수·페이지 수·hasNext, 큰 페이지 offset, 숨김·종료 팝업 포함, 기존 입력 상한과 외부 설정 테스트를 유지한다. 운영 구현을 테스트 안에 추가하지 않는다.

## 기준 브랜치의 의존성

최초 브랜치 생성 시점의 main에는 API-15 전환이 없었다. 이후 사용자 요청에 따라 PR #69가 병합된 최신 main `c8b40b3`으로 fast-forward했다. 미완료 API-16 테스트를 보존하고 복원 충돌 2개(생성 응답 연계, Swagger)를 해결하여 API-15·16 검증을 모두 유지했다. 이제 API-15 전환은 기준 브랜치에 포함되어 있다.

## 작업 위치 및 실행

원본 `.git` 쓰기 제한을 앞선 작업에서 확인했으므로 GitHub에서 main 기준 브랜치를 생성하고 `C:\workspace\popeye-host-list-70`으로 clone해 작업했다. 원본 `C:\SSAFY\popeye-backend`와 앞선 체크아웃의 변경을 덮어쓰지 않았다. 커밋·push·PR은 진행하지 않는다.

Java 21, Gradle 9.9.3 및 기존 캐시·Mockito javaagent를 사용했다. loopback 전용 임시 MySQL 8.0.36의 127.0.0.1:33157과 전용 popeye_signup_test 스키마를 사용하며 운영 DB에는 접근하지 않는다. 실행용 RSA 키와 TTL 120초·로그인 상한 1은 프로세스 환경변수로 공급한다. 테스트별 자체 키·고정 시계도 유지한다.

```powershell
& 'C:\Users\junhe\.gradle\wrapper\dists\gradle-9.9.3-bin\190gi9k6l4f1fob4sut7oct5\gradle-9.9.3\bin\gradle.bat' `
  -g C:\workspace\popeye-login-api02\gradle-home `
  -I C:\workspace\popeye-login-api02\test-agent.gradle `
  :core-app:test `
  --tests 'com.popeye.backend.popup.HostPopupList*Tests' `
  --tests 'com.popeye.backend.popup.PopupCreate*Tests' `
  --tests com.popeye.backend.popup.PopupListApiTests `
  --tests com.popeye.backend.popup.PopupDetailApiTests `
  --tests com.popeye.backend.popup.PopupOpenApiTests `
  --tests com.popeye.backend.member.JwtHttpAuthenticationTests `
  --offline --no-daemon
```

## 최초 작성 시 실행 결과

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| JwtHttpAuthenticationTests | 40 | 40 | 0 |
| HostPopupListDatabaseTests | 33 | 5 | 28 |
| HostPopupListPaginationDefaultsTests | 3 | 2 | 1 |
| HostPopupListValidationTests | 25 | 22 | 3 |
| PopupCreateDatabaseTests | 15 | 15 | 0 |
| PopupCreateMidnightValidationTests | 7 | 7 | 0 |
| PopupCreateValidationTests | 122 | 122 | 0 |
| PopupDetailApiTests | 13 | 13 | 0 |
| PopupListApiTests | 30 | 30 | 0 |
| PopupOpenApiTests | 4 | 3 | 1 |
| 합계 | 292 | 259 | 33 |

컴파일, Spring 초기화, Flyway 및 실제 DB 연결은 성공했다. 실패는 새 계약과 현재 구현의 차이로 확인했다.

- 목록 항목은 아직 7개여서 createdAt 기대값이 없다. 공통 항목 검사에서 먼저 실패하는 기존 사례의 뒤쪽 검증은 후속 구현 후 재실행해야 한다.
- 종료 직전/정각/직후 중 정각과 이후에 ENDED 대신 SOLD_OUT을 반환한다. 종료 후 예약 오픈이나 잔여 정원이 있는 경우에도 ENDED 우선순위가 없다. 이 사례들은 createdAt 검사와 분리해서 확인했다.
- 여러 page/size 입력이 잘못되면 현재는 첫 필드 오류만 반환하여 다중 오류 3건이 실패한다.
- 관리 Swagger 항목도 기존 7개 필드다.
- API-15 연계 1건은 기준 main의 생성 응답이 아직 최상위 popupId인 반면 새 테스트는 data.popupId를 요구해서 실패한다. API-16 자체의 회귀가 아니라 위에 기록한 미병합 의존성이다.

기존 API-15 테스트 144건, 공개 목록·상세 43건, JWT 인증 40건은 통과했다. API-16의 기존 인증·단일 페이지 오류·DB 장애 검증도 유지했다. 현재는 TDD Red이며 기능 구현 완료가 아니다. 실패 무시·비활성화 옵션을 사용하지 않았다.

- 로그: `C:\workspace\popeye-host-list-70-red.log`
- HTML: `core-app/build/reports/tests/test/index.html`
- XML: `core-app/build/test-results/test/`
- `git diff --check` 통과. 운영 소스·설정·스키마 변경 없음.
- 전체 build 및 원격 CI는 미실행. 테스트 변경은 로컬 체크아웃에 있으며 커밋·push하지 않았다.
- API-16 fixture 회원이 0건임을 확인하고 전용 스키마를 삭제했다. 임시 MySQL을 정상 종료하고 실행용 RSA 키를 정리했다.

## 최신 main 반영 후

| 테스트 | 실행 | 통과 | 실패 |
| --- | ---: | ---: | ---: |
| JwtHttpAuthenticationTests | 40 | 40 | 0 |
| HostPopupListDatabaseTests | 33 | 5 | 28 |
| HostPopupListPaginationDefaultsTests | 3 | 2 | 1 |
| HostPopupListValidationTests | 25 | 22 | 3 |
| PopupCreateDatabaseTests | 21 | 21 | 0 |
| PopupCreateMidnightValidationTests | 7 | 7 | 0 |
| PopupCreateValidationTests | 124 | 124 | 0 |
| PopupDetailApiTests | 13 | 13 | 0 |
| PopupListApiTests | 30 | 30 | 0 |
| PopupOpenApiTests | 5 | 4 | 1 |
| 합계 | 301 | 268 | 33 |

API-15 전환을 포함한 최신 main으로 올리고 충돌을 해결한 뒤 위 명령을 재실행했다. API-15 테스트 152건과 기존 공개 조회·JWT 검증은 통과했다. API-15 연계의 생성 응답 참조 오류는 해소되었고, 현재는 API-16 항목의 createdAt 부재 때문에 해당 검증이 실패한다. 남은 실패는 API-16의 새 계약 미구현에 따른 Red다. 로그: C:\workspace\popeye-host-list-70-updated-main.log

로컬 브랜치 HEAD는 c8b40b3이다. 원격 push는 Git 자격증명 도우미가 이 환경에서 실행되지 않아 실패했으며 원격 브랜치는 아직 이전 기준이다. 미완료 테스트는 로컬 작업 트리에 보존했으며 커밋하지 않았다.
