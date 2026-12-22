# 관리자 리포트 지표 수집 (Prometheus)

관리자 리포트(API-20)는 `REPORT_PROMETHEUS_URL`의 Prometheus에 범위 조회를 보내 15개 지표 표를 만든다. 이 문서는 두 앱이 내보내는 지표와 그 지표로 만든 조회식을 정리한다.

## 앱이 내보내는 지표

core-app과 queue-app은 `GET /actuator/prometheus`로 Prometheus 텍스트를 내보낸다.

- 인증 없이 열려 있다. Prometheus가 배포 내부망에서 수집하며, 공개 진입점(Nginx)은 `/actuator/**`를 막는다.
- actuator 엔드포인트는 `health`와 `prometheus`만 노출한다.
- 모든 지표에 `application` 라벨이 붙는다. core-app은 `popeye-backend`, queue-app은 `popeye-queue-app`이다.
- 요청 건수는 두 앱이 시작할 때 0으로 등록한 `popeye_api_requests_total`을 쓴다. Queue는 `operation="ticket"`, Core는 `operation="reservation"`을 내보낸다. 작업별로 `result`는 2xx인 `success`, 5xx인 `error`, 나머지인 `rejected`로 구분한다. 인증 거절과 멱등 재요청도 각각 HTTP 요청으로 센다. 팝업이나 사용자 ID를 라벨에 넣지 않는다.
- `popeye_http_server_errors_total`은 두 앱에서 5xx와 필터 밖으로 전파된 예외를 센다. 리포트는 `scope="api"`인 `/api/**`만 합산한다. 내부 통지와 상태 검사 등은 `scope="other"`로 따로 관측한다. 앱에 도달하기 전에 CloudFront나 ALB가 반환한 오류는 포함하지 않는다.
- `popeye_api_unavailable_total`은 작업별로 HTTP 503만 센다. 번호표 503은 `ticketRejected`와 `serverErrors` 양쪽에 포함된다. 401·404·409·500 등은 번호표 요청 수에 포함되지만 거절 수에서는 빠진다. 따라서 성공 수와 거절 수의 합이 전체 요청 수보다 작을 수 있다.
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
| `ticketSucceeded` / `ticketRejected` | 그중 2xx / 503 응답 수 |
| `ticketP50Ms` / `ticketP99Ms` | 번호표 요청 응답 시간 p50 / p99 (ms) |
| `reservationRequests` | core-app `POST /api/popups/{popupId}/reservations` 요청 수 |
| `reservationSucceeded` | 그중 2xx 응답 수 |
| `reservationP50Ms` / `reservationP99Ms` | 예약 요청 응답 시간 p50 / p99 (ms) |
| `serverErrors` | 두 앱의 공개 API 경로에서 발생한 5xx 응답 수 |
| `dbConnectionWaits` | core-app DB 연결을 기다린 요청 수의 구간 최댓값 |
| `redisResponseMs` | 두 앱 Redis 명령 평균 지연 (ms) |
| `queueWaiting`, `currentEntryNumber`, `reservationSoldOut` | 계측 없음, 항상 `null` |

- 건수는 인스턴스별 `increase()`를 합산해 반올림한다. 수집된 카운터에 증가가 없으면 0이고, 표본이 부족하면 `null`일 수 있다. 구간 경계를 외삽하므로 발급·예약의 확정 건수는 저장소와 대조한다.
- 새 인스턴스에 트래픽을 보내기 전에 5초 간격으로 초기값을 두 번 이상 수집한다. 조회 구간에도 첫 요청 전후 표본이 필요하다. 첫 수집보다 먼저 들어온 요청이나 수집 공백을 소급 복원하지 않는다.
- 지연 시간 p50·p99는 기존 HTTP 히스토그램으로 추정한다. 첫 요청 때 버킷이 생기므로 단발 요청에서는 건수가 1이어도 지연 시간이 `null`일 수 있다. [부하 시험 예열](../load-tests/README.md#측정-전-자동-예열)로 측정 전에 요청 경로를 한 번 통과한다. 한 번의 예열이 모든 인스턴스의 버킷 생성을 보장하지는 않는다.
- 변경 전 구간을 새 조회식으로 다시 조회하면 새 카운터가 없어 건수가 비어 있을 수 있다. 이미 저장한 리포트는 유지된다. 과거 구간을 조사할 때는 `git show 4f397fd:docs/admin-report-prometheus.promql`로 당시 조회식을 확인한다.
- 예약 매진(`SLOT_SOLD_OUT`, `POPUP_SOLD_OUT`)은 다른 409 응답과 상태 코드가 같아 HTTP 지표로 구분할 수 없다. 대기 인원과 현재 입장 번호도 업무 계측이 필요하다. 세 지표는 별도 작업으로 계측한다.

## 검증 기록

2026-12-22 격리 환경에서 두 앱과 5초 주기의 Prometheus를 기동했다. 첫 발급 1건과 첫 예약 1건을 보낸 뒤 14시 37분 10초부터 60초간의 관리자 리포트에서 번호표 요청·성공 각 1건, 예약 요청·성공 각 1건, 번호표 거절과 서버 오류 각 0건을 확인했다. 첫 요청의 p50·p99는 비어 있었다.

### 변경 전 기록

아래 수치는 2xx 외 응답 전체를 거절로 세던 이전 조회식의 결과다.

2026-12-20 로컬에서 두 앱 JAR와 Prometheus v3.5.0(수집 간격 5초)을 띄우고 이 조회식으로 확인했다.

- 약 100초 동안 번호표·예약·화면 오류·서버 시각 요청을 각 305건 보냈다(번호표는 없는 팝업이라 404, 예약은 400).
- API-20이 `201 ADMIN_REPORT_CREATED`로 리포트를 만들었고, API-21 상세에서 두 줄의 표를 확인했다.
- 각 줄에 `ticketRequests` 163·151, `ticketSucceeded` 0, `ticketRejected` 163·151, `reservationRequests` 163·152, `serverErrors` 0, `dbConnectionWaits` 0, 응답 시간과 Redis 지연이 채워졌다. 계측이 없는 3개 지표는 `null`이었다.

## GMS 근거 숫자 검증

리포트를 생성하거나 재분석할 때 Core는 AI가 병목 근거에 인용한 숫자가 지표 표에 있는지 확인한다. 날짜·시각과 백분위 지표명에 포함된 숫자는 대조에서 제외한다. 예를 들어 `ticketP99Ms=99ms`에서는 등호 오른쪽의 99만 확인한다. `reservationP50Ms=null`에는 대조할 숫자가 없다. `P50`, `p99` 단독 표기와 한글 조사가 붙은 표기도 같은 규칙을 적용한다.

표 전체에서 찾을 수 없는 숫자가 하나라도 있으면 상세 응답의 `evidenceMismatch`가 `true`다. 숫자가 인용한 지표나 시각에 정확히 대응하는지까지는 검사하지 않는다. 저장된 리포트의 경고는 재분석 전까지 유지된다.

2026-12-22 운영 Prometheus의 14시 43분 30초부터 60초간의 지표를 별도 DB에 연결한 Core에서 조회했다. 수정 전에는 GMS가 근거에 인용한 `ticketP50Ms`, `ticketP99Ms`, `reservationP50Ms`, `reservationP99Ms`가 모두 `null`인데도 불일치가 4건으로 집계됐다. 수정 후 같은 구간과 네 지표명으로 실제 GMS 리포트를 생성해 `COMPLETED`, `evidenceMismatch=false`, DB 불일치 0건을 확인했다. 표에 없는 50ms와 99ms를 측정값으로 인용하면 불일치 2건이 기록되는 경우도 자동 테스트로 확인했다.
