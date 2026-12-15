# API-16 관리하는 팝업 목록

기준은 [Notion API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)의 API-16이다. 제공 테스트의 계약과 Red 기록은 [api-16-notion-contract-tests.md](api-16-notion-contract-tests.md)에 있다.

`GET /api/host/popups`는 Bearer JWT의 회원 ID로 자신이 등록한 팝업을 조회한다. 별도 진행자 권한, 요청 본문, Idempotency-Key는 필요하지 않다. `ownerId`·`memberId` 쿼리는 무시하며 조회 범위를 변경하지 않는다.

## 요청과 페이지

```http
GET /api/host/popups?page=0&size=20
Authorization: Bearer <access-token>
```

- 기존 `popeye.popups.pagination` 설정을 재사용한다. 기본 page=0, size=20, 최대 size=100이며 설정으로 변경할 수 있다.
- page는 0 이상의 정수, size는 1 이상 최대 크기 이하의 정수여야 한다.
- 정수 형식이지만 처리 범위를 벗어난 값은 허용 상한·하한을 안내한다. 예를 들어 `page=99999999999`는 `2147483647 이하의 정수를 입력해 주세요.`, `size=99999999999`는 기본 설정에서 `100 이하의 정수를 입력해 주세요.`다. 문자·소수 등은 `정수를 입력해 주세요.`로 안내한다.
- 본인 팝업 전체를 `created_at DESC, id DESC`로 조회한다. 숨김·운영 종료 팝업도 포함한다. 응답 생성 시각이 같아도 DB 원본의 마이크로초 정렬은 유지한다.
- 목록 조회는 팝업·시간대·멱등성 기록을 생성하거나 변경하지 않는다.

## 성공 응답

200과 `Cache-Control: no-store`를 반환한다. ID는 문자열이며 날짜·시각은 서울 기준이다.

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
      "status": "UPCOMING",
      "createdAt": "2030-06-01T09:00:00+09:00"
    }],
    "page": 0,
    "size": 20,
    "totalElements": 1,
    "totalPages": 1,
    "hasNext": false
  }
}
```

조회 대상이 없으면 items는 빈 배열, totalElements와 totalPages는 0, hasNext는 false다. 마지막 페이지를 넘겨도 200 빈 배열을 반환하며 본인 팝업의 전체 건수·페이지 수는 유지한다.

항목은 공개 목록의 7개 필드에 `createdAt`을 더한 8개다. `createdAt`은 API-15와 동일하게 DB 최초 등록 시각의 소수 초를 버린 서울 오프셋 시각이다. 저장 정밀도는 변경하지 않는다. visibility는 응답하지 않는다.

| status | 판정 |
| --- | --- |
| ENDED | 현재 시각이 운영 종료 시각 이상. 예약 오픈·잔여 정원보다 우선 |
| UPCOMING | 운영 종료 전이며 예약 오픈 시각 이전 |
| OPEN | 운영 종료 전·예약 오픈 이후이며 예약 가능한 미래 시간대에 잔여 정원이 있음 |
| SOLD_OUT | 운영 종료 전·예약 오픈 이후이며 예약 가능한 미래 시간대의 잔여 정원이 없음 |

예약 가능한 시간대는 시작 시각이 현재보다 엄격히 미래이고 종료 시각이 운영 종료 이내인 본인 팝업의 시간대다. 공용 applicationClock과 마이크로초 정밀도로 종료 경계를 판정한다. 운영 종료일은 UTC 운영 종료 시각에서 1마이크로초를 뺀 뒤 서울 날짜로 변환한다.

## 오류와 Swagger

| 상태 | 응답 |
| --- | --- |
| 400 | VALIDATION_FAILED, message, 잘못된 page/size 모두 fieldErrors에 반환. 형식·범위 검증은 DB 접근 전에 수행. Cache-Control: no-store |
| 401 | 기존 JWT 인증 규칙의 UNAUTHORIZED. 인증 검증을 입력 검증보다 먼저 수행 |
| 503 | 일시적인 DB 연결·처리 실패. 빈 본문, Retry-After: 1, Cache-Control: no-store |

Swagger UI에서 popup 그룹을 선택한 뒤 Authorize에 로그인 토큰을 입력하면 호출할 수 있다. `/v3/api-docs/popup`에도 문서화한다.

공개 API-03·04의 필터와 응답은 유지한다. 공개 목록에는 숨김·종료 팝업이 나타나지 않으며 공개 상세는 404다. 관리 목록의 DTO·상태·Swagger 스키마는 공개 목록과 분리하여 공개 응답에 createdAt·ENDED를 추가하지 않는다. DB 마이그레이션과 신규 환경변수는 없다.

연결 이슈: [#70](https://github.com/SSAFY-POPEYE/popeye-backend/issues/70). 프론트는 관리 목록의 status에 ENDED를 처리하고 추가된 createdAt을 사용할 수 있다. 서버와 클라이언트를 함께 적용하며, 복구 시 이전 서버·클라이언트 계약으로 함께 되돌린다.
