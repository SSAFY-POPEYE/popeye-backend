# 관리자 리포트 지표 수집 (Prometheus)

관리자 리포트(API-20)는 `REPORT_PROMETHEUS_URL`의 Prometheus에 범위 조회를 보내 15개 지표 표를 만든다. 이 문서는 두 앱이 내보내는 지표와 그 지표로 만든 조회식을 정리한다.

## 앱이 내보내는 지표

core-app과 queue-app은 `GET /actuator/prometheus`로 Prometheus 텍스트를 내보낸다.

- 인증 없이 열려 있다. Prometheus가 배포 내부망에서 수집하며, 공개 진입점(Nginx)은 `/actuator/**`를 막는다.
- actuator 엔드포인트는 `health`와 `prometheus`만 노출한다.
- 모든 지표에 `application` 라벨이 붙는다. core-app은 `popeye-backend`, queue-app은 `popeye-queue-app`이다.
- HTTP 요청 지표 `http_server_requests_seconds`는 히스토그램 버킷(`_bucket`)을 함께 내보낸다. `uri` 라벨은 `/api/popups/{popupId}/queue/tickets`처럼 경로 패턴이다.
- DB 연결 풀은 `hikaricp_connections_*`(core-app), Redis 명령 지연은 `lettuce_seconds_*`(두 앱)이다.

운영 스택은 [deploy/prometheus/prometheus.yml](../deploy/prometheus/prometheus.yml)로 수집한다. 설정 예시:

```yaml
scrape_configs:
  - job_name: popeye
    metrics_path: /actuator/prometheus
    scrape_interval: 5s
    static_configs:
      - targets: ["core-app:8080", "queue-app:8081"]
```

리포트 한 줄의 폭은 최대 60초다. 수집 간격은 15초 이하로 둔다.

## 리포트 조회식

[admin-report-prometheus.promql](admin-report-prometheus.promql)을 `REPORT_PROMETHEUS_QUERY`에 넣는다. PromQL은 줄바꿈을 공백과 같게 보므로, 환경변수 파일에는 줄바꿈을 공백으로 바꿔 한 줄로 넣는다.

```bash
echo "REPORT_PROMETHEUS_QUERY=$(tr '\n' ' ' < docs/admin-report-prometheus.promql)" >> deploy/.env
```

| 지표 | 계산 |
| --- | --- |
| `ticketRequests` | queue-app `POST /api/popups/{popupId}/queue/tickets` 요청 수 |
| `ticketSucceeded` / `ticketRejected` | 그중 2xx / 2xx 외 응답 수 |
| `ticketP50Ms` / `ticketP99Ms` | 번호표 요청 응답 시간 p50 / p99 (ms) |
| `reservationRequests` | core-app `POST /api/popups/{popupId}/reservations` 요청 수 |
| `reservationSucceeded` | 그중 2xx 응답 수 |
| `reservationP50Ms` / `reservationP99Ms` | 예약 요청 응답 시간 p50 / p99 (ms) |
| `serverErrors` | 두 앱의 5xx 응답 수 |
| `dbConnectionWaits` | core-app DB 연결을 기다린 요청 수의 구간 최댓값 |
| `redisResponseMs` | 두 앱 Redis 명령 평균 지연 (ms) |
| `queueWaiting`, `currentEntryNumber`, `reservationSoldOut` | 계측 없음, 항상 `null` |

- 건수는 `increase()` 결과를 반올림한다. `increase()`는 구간 경계를 외삽하므로 실제 요청 수와 몇 % 차이가 날 수 있다.
- 구간에 해당 API 요청이 있었는데 성공·실패·5xx가 없으면 0, 요청 자체가 없으면 `null`이다.
- p50·p99는 히스토그램 버킷으로 추정한 값이다.
- 앱이 시작된 뒤 처음 호출된 API는 그때 시계열이 생긴다. 첫 수집 전에 들어온 요청은 `increase()`가 세지 못해 그 구간의 건수가 적게 나온다(배포 검증에서 20건 중 6건). 시험 전에 각 API를 한 번씩 호출해 두면 피할 수 있다.
- 예약 매진(`SLOT_SOLD_OUT`, `POPUP_SOLD_OUT`)은 다른 409 응답과 상태 코드가 같아 HTTP 지표로 구분할 수 없다. 대기 인원과 현재 입장 번호도 업무 계측이 필요하다. 세 지표는 별도 작업으로 계측한다.

## 검증 기록

2026-12-20 로컬에서 두 앱 JAR와 Prometheus v3.5.0(수집 간격 5초)을 띄우고 이 조회식으로 확인했다.

- 약 100초 동안 번호표·예약·화면 오류·서버 시각 요청을 각 305건 보냈다(번호표는 없는 팝업이라 404, 예약은 400).
- API-20이 `201 ADMIN_REPORT_CREATED`로 리포트를 만들었고, API-21 상세에서 두 줄의 표를 확인했다.
- 각 줄에 `ticketRequests` 163·151, `ticketSucceeded` 0, `ticketRejected` 163·151, `reservationRequests` 163·152, `serverErrors` 0, `dbConnectionWaits` 0, 응답 시간과 Redis 지연이 채워졌다. 계측이 없는 3개 지표는 `null`이었다.

## GMS 근거 숫자 검증

리포트를 생성하거나 재분석할 때 Core는 AI가 병목 근거에 인용한 숫자가 지표 표에 있는지 확인한다. 날짜·시각과 백분위 지표명에 포함된 숫자는 대조에서 제외한다. 예를 들어 `ticketP99Ms=99ms`에서는 등호 오른쪽의 99만 확인한다. `reservationP50Ms=null`에는 대조할 숫자가 없다. `P50`, `p99` 단독 표기와 한글 조사가 붙은 표기도 같은 규칙을 적용한다.

표 전체에서 찾을 수 없는 숫자가 하나라도 있으면 상세 응답의 `evidenceMismatch`가 `true`다. 숫자가 인용한 지표나 시각에 정확히 대응하는지까지는 검사하지 않는다. 저장된 리포트의 경고는 재분석 전까지 유지된다.

2026-12-22 운영 Prometheus의 14시 43분 30초부터 60초간의 지표를 별도 DB에 연결한 Core에서 조회했다. 수정 전에는 GMS가 근거에 인용한 `ticketP50Ms`, `ticketP99Ms`, `reservationP50Ms`, `reservationP99Ms`가 모두 `null`인데도 불일치가 4건으로 집계됐다. 수정 후 같은 구간과 네 지표명으로 실제 GMS 리포트를 생성해 `COMPLETED`, `evidenceMismatch=false`, DB 불일치 0건을 확인했다. 표에 없는 50ms와 99ms를 측정값으로 인용하면 불일치 2건이 기록되는 경우도 자동 테스트로 확인했다.
