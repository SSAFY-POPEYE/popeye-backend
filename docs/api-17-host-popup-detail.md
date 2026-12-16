# API-17 관리하는 팝업 상세

`GET /api/host/popups/{popupId}`는 Bearer JWT 회원이 등록한 팝업의 정보와 전체 시간대의 등록 정원을 조회한다. 기준은 [Notion API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 API-17이며 연결 이슈는 [#72](https://github.com/SSAFY-POPEYE/popeye-backend/issues/72)다.

## 요청과 접근 범위

```http
GET /api/host/popups/501
Authorization: Bearer <access-token>
```

- 소유자는 JWT의 회원 ID만 사용한다. ownerId/memberId 쿼리는 조회 범위를 바꾸지 않는다.
- 별도 진행자 권한은 필요 없다. ADMIN도 타인 소유 팝업을 조회할 수 없다.
- 본인 소유라면 숨김·운영 종료 팝업도 조회한다.
- popupId는 1~9223372036854775807 범위의 ASCII 십진 정수 문자열이다. 0·음수·소수·지수·부호·공백·범위 초과·비ASCII 숫자는 400이다. 인증은 ID 검증·DB 접근보다 먼저 수행된다.

## 성공 응답

200, `Cache-Control: no-store`를 반환한다. ID는 문자열이며 시각은 서울 오프셋을 포함한다.

```json
{
  "code": "HOST_POPUP_DETAIL",
  "data": {
    "popupId": "501",
    "name": "POP-EYE 체험 팝업",
    "location": "서울 성동구",
    "description": "팝업 소개",
    "operationStartDate": "2026-12-21",
    "operationEndDate": "2026-12-23",
    "bookingOpensAt": "2026-12-20T14:00:00+09:00",
    "maxCompanions": 1,
    "status": "UPCOMING",
    "timeSlots": [{
      "slotId": "701",
      "startsAt": "2026-12-21T13:00:00+09:00",
      "endsAt": "2026-12-21T14:00:00+09:00",
      "capacity": 20
    }],
    "createdAt": "2026-12-19T10:00:00+09:00"
  }
}
```

- data는 위 11개 필드, 각 시간대는 4개 필드다. 소유자·visibility·예약자·예약 건수·실시간 지표·멱등키는 노출하지 않는다.
- timeSlots는 과거·매진을 포함한 전체 등록 시간대를 `starts_at ASC, id ASC`로 반환한다. 시간대가 없으면 빈 배열이다. capacity는 최초 등록 정원이며 잔여 정원으로 대체하지 않는다.
- createdAt은 API-15·16과 동일하게 DB 최초 생성 시각의 소수 초를 버린 값이다. DB의 TIMESTAMP(6) 정밀도는 유지한다.
- 운영 종료일은 UTC operation_ends_at에서 1마이크로초를 뺀 뒤 서울 날짜로 변환한다.
- 조회는 읽기 전용 트랜잭션에서 수행하며 팝업·시간대·멱등 결과를 변경하지 않는다.

## 관리 상태

API-16과 같은 네 값을 사용하며 공용 applicationClock의 현재 시각을 마이크로초 단위로 비교한다.

| status | 판정 |
| --- | --- |
| ENDED | 현재 시각이 운영 종료 시각 이상. 예약 오픈·잔여 정원보다 우선 |
| UPCOMING | 운영 종료 전이며 예약 오픈 시각 이전 |
| OPEN | 운영 종료 전·오픈 이후이며 예약 가능한 미래 시간대에 잔여 정원이 있음 |
| SOLD_OUT | 운영 종료 전·오픈 이후이며 예약 가능한 미래 시간대의 잔여 정원이 없음 |

예약 가능한 시간대는 시작 시각이 현재보다 엄격히 미래이고 종료 시각이 운영 종료 이내인 해당 팝업의 시간대다. 전체 시간대를 응답하는 범위와 상태 판정에 기여하는 시간대 범위를 구분한다.

## 오류와 Swagger

| 상태 | code | 처리 |
| --- | --- | --- |
| 400 | VALIDATION_FAILED | popupId 형식·범위 오류. fieldErrors에 popupId와 이유를 반환 |
| 401 | UNAUTHORIZED | 기존 JWT 인증 계약 적용. ID 파싱·소유권 조회보다 우선 |
| 404 | POPUP_NOT_FOUND | 없거나 타인 소유. message는 `찾을 수 없는 팝업이에요`, fieldErrors는 빈 배열로 동일 |

성공·오류 응답에 no-store를 적용하고 세션·쿠키를 생성하지 않는다. 상세와 시간대 쿼리 모두 팝업 ID와 소유자 ID로 제한한다. 소유권이 확인되지 않으면 시간대 조회를 실행하지 않는다.

Swagger의 popup 그룹에 `/api/host/popups/{popupId}`와 Bearer 인증, 200/400/401/404 스키마를 문서화한다. Authorize에 로그인 토큰을 입력한 뒤 본인 팝업 ID로 조회할 수 있다. 공개 API-03·04의 응답·필터는 유지하며 공개 상세에는 createdAt·capacity를 추가하지 않는다.

DB 마이그레이션·신규 환경변수·의존성은 없다. 서버 적용 후 관리 화면에서 신규 상세 API를 사용할 수 있다. 서버를 이전 버전으로 복구할 때는 관리 화면의 신규 상세 호출도 함께 되돌린다.
