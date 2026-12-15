# API-16 관리하는 팝업 목록

`GET /host/popups`는 Bearer JWT의 회원 ID로 자신이 등록한 팝업을 조회한다. 별도 진행자 권한, 요청 본문, Idempotency-Key는 필요하지 않다. `ownerId`·`memberId` 쿼리는 무시하며 조회 범위를 변경하지 않는다.

## 요청과 페이지

```http
GET /host/popups?page=0&size=20
Authorization: Bearer <access-token>
```

- 기존 `popeye.popups.pagination` 설정을 재사용한다. 기본 page=0, size=20, 최대 size=100이며 설정으로 변경할 수 있다.
- page는 0 이상의 정수, size는 1 이상 최대 크기 이하의 정수여야 한다.
- 본인 팝업 전체를 `created_at DESC, id DESC`로 조회한다. 숨김·운영 종료 팝업도 포함한다.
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
      "visibility": "ENABLED"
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

| status | 판정 순서 |
| --- | --- |
| ENDED | 현재 시각이 운영 종료 시각 이상 |
| UPCOMING | 운영 종료 전이며 예약 오픈 시각 이전 |
| OPEN | 예약 오픈 이후이며 예약 가능한 미래 시간대에 잔여 정원이 있음 |
| SOLD_OUT | 예약 오픈 이후이며 예약 가능한 미래 시간대의 잔여 정원이 없음 |

예약 가능한 시간대는 시작 시각이 현재보다 엄격히 미래이고 종료 시각이 운영 종료 이내인 본인 팝업의 시간대다. visibility는 ENABLED/DISABLED이며 status와 독립적이다. 공용 applicationClock과 마이크로초 정밀도를 사용한다. 운영 종료일은 UTC 운영 종료 시각에서 1마이크로초를 뺀 뒤 서울 날짜로 변환한다.

## 오류와 Swagger

| 상태 | 응답 |
| --- | --- |
| 400 | VALIDATION_FAILED, message, 잘못된 page/size의 fieldErrors. Cache-Control: no-store |
| 401 | 기존 JWT 인증 규칙의 UNAUTHORIZED. 인증 검증을 입력 검증보다 먼저 수행 |
| 503 | 일시적인 DB 연결·처리 실패. 빈 본문, Retry-After: 1, Cache-Control: no-store |

Swagger UI에서 popup 그룹을 선택한 뒤 Authorize에 로그인 토큰을 입력하면 호출할 수 있다. `/v3/api-docs/popup`에도 문서화한다.

공개 API-03·04의 필터와 응답은 유지한다. 공개 목록에는 숨김·종료 팝업이 나타나지 않으며 공개 상세는 404다. 공개 응답에 visibility나 ENDED를 추가하지 않는다. DB 마이그레이션과 신규 환경변수는 없다.

연결 이슈: [#55](https://github.com/SSAFY-POPEYE/popeye-backend/issues/55)
