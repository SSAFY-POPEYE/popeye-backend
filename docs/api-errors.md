# 공통 API 오류 응답

핵심 앱은 프레임워크 오류를 `Content-Type: application/json`과 `Cache-Control: no-store`로 응답합니다. 클라이언트는 HTTP 상태와 `code`로 처리 흐름을 결정하고 `message`를 사용자에게 표시할 수 있습니다.

| HTTP 상태 | code | 발생 조건 | 자동 재시도 |
| --- | --- | --- | --- |
| 400 | `VALIDATION_FAILED` | 요청 본문을 읽을 수 없거나 입력값을 바인딩·검증할 수 없을 때 | 입력을 수정한 뒤 다시 요청 |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | 요청의 `Content-Type`을 지원하지 않을 때 | 요청 형식을 수정한 뒤 다시 요청 |
| 500 | `INTERNAL_ERROR` | 요청 처리 중 예기치 않은 서버 오류가 발생했을 때 | 자동 재시도 규칙은 이 계약에서 정의하지 않음 |

`fieldErrors`는 배열입니다. 400에서는 확인할 수 있는 입력 항목을 `field`와 `reason`으로 반환하며, 오류 항목을 식별할 수 없거나 다른 HTTP 상태이면 빈 배열을 반환합니다.

```json
{
  "code": "UNSUPPORTED_MEDIA_TYPE",
  "message": "요청의 Content-Type을 확인해 주세요.",
  "fieldErrors": []
}
```

기존 API가 정의한 오류에는 해당 HTTP 상태, 응답 코드, 필드 오류와 헤더를 적용합니다. 예를 들어 회원가입 이메일 중복은 `409 EMAIL_DUPLICATED`, 팝업 목록의 잘못된 페이지는 `400 VALIDATION_FAILED`와 `page` 필드 오류를 반환합니다. 인증 오류와 API별 과부하 응답도 각 API 명세를 따릅니다.

Spring MVC에서 놓친 오류는 서블릿 오류 처리에서 같은 JSON 형식으로 반환합니다. 다른 프레임워크 상태의 기본 코드는 `HTTP_<상태 번호>`이며 프레임워크가 정한 HTTP 상태를 사용합니다. 응답에는 내부 예외 상세, 스택 트레이스, 요청 원문을 넣지 않습니다.

프록시나 게이트웨이에서 생성한 `502`, `503`, `504`는 HTML 또는 빈 본문일 수 있습니다. 프론트는 이 경우 HTTP 상태와 `Retry-After`에 따라 기존 재시도 규칙을 적용합니다.
