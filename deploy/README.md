# 운영 컨테이너 배포

같은 VPC의 EC2 세 대에서 Docker Compose로 실행한다. 로컬 개발용 `compose.yaml`(고정 비밀번호, 개발 시드)은 운영에 쓰지 않는다.

| 서버 | 실행하는 것 | 여는 포트 |
| --- | --- | --- |
| 앱 서버 | Nginx, core-app, queue-app, Prometheus | Nginx `HTTP_PORT`(CloudFront에서만) |
| MySQL 서버 | MySQL 8.4 | `MYSQL_PORT`(앱 서버에서만) |
| Redis 서버 | Redis 7.4 (AOF, `noeviction`) | `REDIS_PORT`(앱 서버에서만) |

| 파일 | 역할 |
| --- | --- |
| `Dockerfile` | 두 앱 공통 이미지. `--build-arg APP=core-app` 또는 `APP=queue-app` |
| `compose.app.yaml` | 앱 서버 스택. `MYSQL_HOST`·`REDIS_HOST` 등 필수 환경변수가 비면 시작하지 않는다 |
| `compose.mysql.yaml` | MySQL 서버 스택. 포트를 `BIND_ADDRESS`(서버 사설 IP)에만 연다 |
| `compose.redis.yaml` | Redis 서버 스택. 포트를 `BIND_ADDRESS`(서버 사설 IP)에만 연다 |
| `nginx/default.conf` | 공개 경로 분기와 내부 경로 차단 |
| `prometheus/prometheus.yml` | 두 앱의 `/actuator/prometheus` 수집(5초 간격). 데이터는 7일 보관 |
| `.env.example` | 앱 서버 환경변수. 앱 서버에서 `deploy/.env`로 복사해 채운다 |
| `mysql.env.example`, `redis.env.example` | 저장소 서버 환경변수. 각 서버에서 `deploy/mysql.env`, `deploy/redis.env`로 복사한다 |

## 공개 경로

- queue-app: `/api/popups/{popupId}/me`, `/queue/tickets`, `/queue/status`, `/entry`, `/entry/start`
- core-app: 그 밖의 `/api/**`
- 차단(404): `/internal/**`, `/actuator/**`, `/swagger-ui/**`, `/swagger-ui.html`, `/v3/api-docs/**`, `/api` 밖의 경로

API 경로를 추가하거나 바꾸면 `nginx/default.conf`의 queue 경로 정규식을 함께 확인한다.

## 서버 준비

1. 세 서버 모두 Docker Engine과 Compose 플러그인을 설치하고 저장소를 받는다.
2. 보안 그룹을 나눈다. 저장소 서버는 Redis에 비밀번호가 없으므로 이 규칙이 유일한 접근 통제다.
   - 앱 서버: `HTTP_PORT`는 CloudFront 접두사 목록에서만(아래 "프론트와 HTTPS" 5번), SSH는 팀 IP에서만.
   - MySQL 서버: `MYSQL_PORT`는 앱 서버 보안 그룹에서만, SSH는 팀 IP에서만.
   - Redis 서버: `REDIS_PORT`는 앱 서버 보안 그룹에서만, SSH는 팀 IP에서만.
3. MySQL 서버에서 `cp deploy/mysql.env.example deploy/mysql.env && chmod 600 deploy/mysql.env` 후 채운다. `BIND_ADDRESS`는 그 서버의 사설 IP(`hostname -I`의 첫 값)이고, 비밀번호는 `openssl rand -base64 32`처럼 새로 만든다. Redis 서버도 `redis.env`로 같게 한다.

나머지는 앱 서버에서 한다.

1. 운영 전용 JWT 키 쌍을 만든다. 앱은 uid 10001로 실행되므로 키 소유자를 맞춘다.

   ```bash
   sudo mkdir -p /opt/popeye/secrets/jwt && cd /opt/popeye/secrets/jwt
   sudo openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out private.pem
   sudo openssl pkey -in private.pem -pubout -out public.pem
   sudo chown 10001:10001 private.pem public.pem && sudo chmod 400 private.pem public.pem
   ```

2. `cp deploy/.env.example deploy/.env && chmod 600 deploy/.env` 후 빈 값을 채운다. `MYSQL_HOST`·`REDIS_HOST`는 저장소 서버의 사설 IP, `MYSQL_PASSWORD`는 `mysql.env`와 같은 값이다. `QUEUE_INTERNAL_SECRET`은 새로 만든다.
3. 관리자 리포트 조회식을 한 줄로 넣는다. `.env.example`의 빈 `REPORT_PROMETHEUS_QUERY=` 줄은 지우고 다음을 실행한다.

   ```bash
   echo "REPORT_PROMETHEUS_QUERY=$(tr '\n' ' ' < docs/admin-report-prometheus.promql)" >> deploy/.env
   ```

   `REPORT_PROMETHEUS_URL`을 비워 두면 스택 안의 Prometheus(`http://prometheus:9090/api/v1/query_range`)를 쓴다. AI 해석은 `REPORT_AI_URL`·`REPORT_AI_MODEL`·`REPORT_AI_TOKEN`을 채운다. 비워 두면 숫자 표만 있는 리포트가 남는다.

## 실행

저장소 서버를 먼저 띄운다. core-app은 시작할 때 MySQL에 접속하지 못하면 종료되고, `restart` 정책으로 다시 시작한다.

```bash
# MySQL 서버
docker compose -f deploy/compose.mysql.yaml --env-file deploy/mysql.env up -d --wait
# Redis 서버
docker compose -f deploy/compose.redis.yaml --env-file deploy/redis.env up -d --wait
# 앱 서버
docker compose -f deploy/compose.app.yaml --env-file deploy/.env up -d --build
docker compose -f deploy/compose.app.yaml --env-file deploy/.env ps
```

앱 서버에서 저장소 서버에 닿는지 먼저 확인하려면 `nc -zv <MYSQL_HOST> 3306`, `nc -zv <REDIS_HOST> 6379`를 쓴다.

- 레지스트리 이미지를 쓰면 `.env`에 `CORE_APP_IMAGE`, `QUEUE_APP_IMAGE`를 넣고 `pull` 후 `up -d`로 실행한다(`--build` 없이).
- core-app이 시작할 때 Flyway가 스키마를 적용한다. 첫 실행 후 `flyway_schema_history`가 최신 버전인지 확인한다.
- `QUEUE_WORKER_ENABLED=true`는 대기열 회차 준비 후에만 켠다.
- 첫 ADMIN 계정은 회원가입 후 MySQL 서버에서 역할을 바꿔 만든다.

  ```bash
  docker compose -f deploy/compose.mysql.yaml --env-file deploy/mysql.env exec -T mysql sh -c \
    'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' <<'SQL'
  UPDATE users SET role='ADMIN' WHERE email='<관리자 이메일>';
  SQL
  ```

- Prometheus는 외부 포트가 없다. 수집 상태는 앱 서버에서 `docker compose -f deploy/compose.app.yaml --env-file deploy/.env exec prometheus wget -qO- http://127.0.0.1:9090/api/v1/targets`로 확인한다.

## 검증

배포 구성을 바꾸면 저장소 루트에서 다음을 실행한다. 일회용 키와 비밀번호로 세 스택을 한 Docker 호스트에 띄운다. 앱 스택은 저장소 스택의 공개 포트로 접속한다(운영의 사설 IP 접속과 같은 경로). 다음을 확인하고 정리한다.

- 앱 스택이 `MYSQL_HOST`·`REDIS_HOST` 없이는 시작하지 않는다.
- 각 스택이 맡은 서비스만 실행하고, 저장소 포트는 `BIND_ADDRESS`에만 열린다.
- 경로 분기, 내부 경로 차단, 공개 포트, Prometheus 수집, 관리자 리포트 생성(API-20).

```bash
python3 scripts/deploy/check_prod_stack.py
```

포트 18080·13306·16379를 쓰며 `DEPLOY_CHECK_HTTP_PORT`·`DEPLOY_CHECK_MYSQL_PORT`·`DEPLOY_CHECK_REDIS_PORT`로 바꿀 수 있다. 실행 결과의 키와 비밀번호는 운영값이 아니다.

## 프론트와 HTTPS (S3·CloudFront)

프론트는 S3에 두고, CloudFront 배포 하나가 프론트와 API를 같은 주소로 내보낸다. 브라우저에는 한 Origin이므로 CORS 설정이 필요 없고, HTTPS는 CloudFront가 맡는다. 도메인이 없으면 `https://<배포 ID>.cloudfront.net`을 쓴다. EC2의 Nginx는 HTTP 80 그대로 둔다.

| CloudFront 동작 | Origin | 캐시 정책 | Origin 요청 정책 | 허용 메서드 |
| --- | --- | --- | --- | --- |
| `/api/*` | EC2 Nginx (HTTP만) | `CachingDisabled` | `AllViewerExceptHostHeader` | GET, HEAD, OPTIONS, PUT, POST, PATCH, DELETE |
| 기본값 `*` | S3 버킷 (OAC) | `CachingOptimized` | 없음 | GET, HEAD |

1. **S3:** 버킷은 퍼블릭 액세스를 모두 차단한다. CloudFront의 OAC(Origin Access Control)로만 읽게 하고, 콘솔이 제안하는 버킷 정책을 적용한다. 기본 루트 객체는 `index.html`이다.
2. **EC2 Origin:** Origin 주소는 IP가 아니라 EC2 퍼블릭 DNS 이름이다. 재시작해도 바뀌지 않게 탄력적 IP를 붙인다. 프로토콜은 HTTP만, 포트는 `.env`의 `HTTP_PORT`(기본 80)다.
3. **`/api/*` 동작:** 위 표대로 캐시를 끄고 모든 뷰어 헤더를 전달한다. 그래야 `Authorization`, `Idempotency-Key`, 쿼리 문자열이 앱까지 간다. 뷰어 프로토콜은 "Redirect HTTP to HTTPS"로 둔다.
4. **SPA 경로:** 배포 설정의 "오류 페이지(사용자 지정 오류 응답)"로 403·404를 `/index.html`에 돌리지 않는다. 이 설정은 배포 전체에 걸려 API의 404 JSON(`POPUP_NOT_FOUND` 등)까지 HTML로 바꾼다. 대신 기본값 `*` 동작의 뷰어 요청에만 CloudFront Function을 붙인다.

   ```js
   function handler(event) {
       var request = event.request;
       // Paths without a file extension are client-side routes.
       if (request.uri.indexOf('.') === -1) {
           request.uri = '/index.html';
       }
       return request;
   }
   ```

5. **보안 그룹:** 앱 서버 EC2의 HTTP 포트는 CloudFront 관리형 접두사 목록 `com.amazonaws.global.cloudfront.origin-facing`에서만 받는다. CloudFront를 거치지 않는 직접 호출이 막힌다. SSH는 팀 IP로 제한한다.
6. **`.env`:** `AUTH_CORS_ALLOWED_ORIGINS`는 비워 둔다. 프론트를 다른 Origin에서 따로 서비스할 때만 채운다.
7. **프론트 배포:** 빌드 결과를 버킷에 올린 뒤 `/index.html`을 무효화한다. 해시가 붙은 정적 파일은 무효화할 필요가 없다.

확인(배포 주소를 `$CF`에 넣는다):

```bash
curl -s "$CF/api/server-time"                       # 200, JSON
curl -s "$CF/api/popups/999999" | head -c 200      # 404 POPUP_NOT_FOUND JSON (HTML이면 4번 설정 오류)
curl -s "$CF/popups/1" | head -c 100               # index.html
curl -m 5 "http://<EC2 퍼블릭 DNS>/api/server-time" # 시간 초과 (5번 보안 그룹)
```

- CloudFront와 EC2 사이 구간은 HTTP라 암호화되지 않는다. 막으려면 EC2 Nginx에 인증서를 두고 Origin 프로토콜을 HTTPS로 바꾼다.
- 부하 시험을 CloudFront 주소로 돌리면 CloudFront를 거친 결과가 나온다. 백엔드 자체 한계를 재려면 시험하는 동안만 부하 발생기 IP를 보안 그룹에 열고 EC2로 직접 보낸다.

## 아직 포함하지 않은 것

- 사용자 도메인 연결(Route 53, ACM 인증서는 `us-east-1`에서 발급)
- 이미지 빌드·푸시 CI와 자동 배포
- MySQL 정기 백업

## R09 공통 현황 캐시의 사설 대상 설정

독립 캐시는 공개 ALB의 공통 현황 GET 전용 대상이다. 캐시 서버에서 대기열 서버 사설 TCP 8081만 허용하고 외부와 내부 서비스 경로는 차단한다. UPSTREAM_DIR에는 생성 파일 전용 디렉터리를 지정한다. 아래 사설 주소는 예시이며 실제 배포 대상 목록으로 대체한다.

```bash
export UPSTREAM_DIR=/var/lib/popeye/status BIND_ADDRESS=10.0.1.10 CACHE_EPOCH=initial
python3 scripts/deploy/status_upstreams.py "$UPSTREAM_DIR" 10.0.2.11 10.0.2.12
docker compose -f deploy/compose.cache.yaml up -d
container=$(docker compose -f deploy/compose.cache.yaml ps -q nginx)
python3 scripts/deploy/status_upstreams.py "$UPSTREAM_DIR" 10.0.2.12 10.0.2.13 --container "$container"
```

대상 교체 시 이전 목록을 보관하고 새 목록 전체를 전달한다. 생성기가 사설 IPv4를 검증하고 파일을 원자적으로 교체한 뒤 nginx -t 성공 시에만 reload한다. 명령 실패 시 기존 파일을 복원한다. 상태 확인 실패 시 이전 목록으로 같은 명령을 실행한다. 회차 교체 시 CACHE_EPOCH도 변경하고 컨테이너를 다시 생성한다. 내부 ALB 삭제는 별도 승인과 복원 리허설이 필요하다.

### API-08 대기 현황 캐시

- 개인 정보가 없는 공통 현황 200 응답에만 적용한다. 인증 헤더, 쿠키, 입장 토큰 또는 쿼리가 있는 요청은 캐시를 우회한다.
- 원본의 `public, max-age=1, stale-while-revalidate=1, stale-if-error=0`을 따른다. Nginx는 만료 후 1초 이내에 요청이 들어오면 이전 값을 반환하며 백그라운드에서 갱신한다. 요청이 없으면 갱신하지 않는다. 허용 기간이 지난 요청은 원본 응답을 기다린다. Nginx는 초 단위로 만료를 판단하므로 실제 저장 후 경과 시간과 차이가 날 수 있다.
- `proxy_cache_use_stale off`를 유지해 원본 헤더의 범위를 따른다. `updating`을 설정하면 헤더의 1초 제한보다 우선한다. 장애 시 추가 유예는 없다. 캐시 경로와 일반 게이트웨이 모두 외부에는 `Cache-Control: no-store`만 전달한다. CloudFront의 API 캐시는 비활성 상태를 유지한다.
- Nginx를 먼저 적용한 뒤 대기열 앱을 교체한다. 공개 경로에서 `no-store`와 MISS → HIT → STALE → HIT를 확인한다. 복구는 대기열 앱을 먼저 되돌리고 기존 캐시가 만료된 뒤 Nginx를 복원한다.
- 격리 Docker 검증은 `python3 scripts/deploy/test_status_upstreams.py`로 실행한다.

## R10 독립 경로 검증과 복원

**기본 배포는 HTTP를 유지한다.** 독립 모드는 격리한 MySQL·Redis와 전용 팝업에서만 먼저 검증한다. 현재 queue_control은 단일 회차이므로 같은 데이터베이스의 일부 서버만 전환하지 않는다. 공개 ALB·CloudFront 및 기존 보안 차단 정책은 변경하지 않는다.

1. V15 적용 후 두 앱에서 같은 queue.lua v2를 사용한다. 전용 Redis 7.4에 noeviction을 적용하고 deploy/redis-independent.acl.template의 core와 queue에 서로 다른 임의의 긴 비밀번호를 부여한다. 템플릿에는 비밀번호가 없다. Redis ACL 파일에 각 사용자 줄 끝에 암호 해시를 추가하고 별도 관리자 접근 및 복구 경로 확인 후 default 사용자를 비활성화한다. 앱 계정에는 ACL 관리 권한을 부여하지 않는다. 기존 무인증 Redis Compose만으로는 활성화되지 않는다.
2. 두 계정의 비밀값은 CORE_REDIS_PASSWORD, QUEUE_REDIS_PASSWORD로 주입한다. 앱 스택은 compose.app.yaml 뒤에 compose.independent.yaml을 추가한다. 운영 제어는 core에만 전달하며 내부 시크릿을 외부로 보내지 않는다. 전용 캐시는 R09 설정을 사용한다. cache → queue 8081과 각 앱 → 데이터 서버의 필요한 포트만 사설 경로로 허용한다. 공개 진입점에서 /internal/**를 계속 차단한다.
3. 회차 준비 후 읽기 결과를 표본 대조한다. core의 내부 context와 queue의 내 상태에서 같은 회원의 확정 예약 ID가 일치하는지 확인한다. 발급·선점·예약을 이중 실행하지 않는다. 예약·미완료 건과 동기화 상태를 확인한 후 트래픽을 연다.
4. 로컬에서 아래 두 검증을 실행한다. 새로 만든 일회용 DB와 Redis만 사용한다. 첫 번째는 두 실행 JAR을 띄워 ACL 거부 범위, 로그인, 발급, 입장, 예약 실패와 성공, Outbox 소진, 수동 회차 교체, 기존 HTTP 모드 복원 후 예약 보존을 검증한다. 두 번째는 캐시 교체와 장애를 검증한다.

```bash
./gradlew :core-app:bootJar :queue-app:bootJar
python3 scripts/deploy/check_independent.py
python3 scripts/deploy/test_status_upstreams.py
```

### 실제 전환 전 확인 사항

- 별도 부하 환경에서 동일 사양으로 최초 발급과 2초 폴링·예약 혼합 시나리오를 분리하고 1천, 2천, 5천, 1만, 2만 RPS 순으로 검증한다. 실제 발송 시각과 누락을 포함해 유효 20만 건을 10초 내 발송, 전부 정상 발급, 정상 응답 p99 1초 미만, 정합성 위반 0건을 확인한다. 기준 위반 시 확대를 중단한다. 중복·초과 예약, 구 회차 허용, 잘못된 슬롯 반환 발생 시 즉시 pause한다.
- Redis CPU·메모리·Lua 시간, Outbox 최장 대기, 503 원인, HTTP·SQL 횟수, 워커 전체 호출량을 비교한다. QUEUE_SYNC_MS와 QUEUE_LEASE_MS의 기본값은 시험용이다. 운영 한도와 비용은 실측 후 확정한다.
- ALB 접근 로그와 네트워크 기록으로 상태 검사 외 호출 0건을 확인한다. 시험 환경에서 내부 ALB 차단과 이전 이미지·리스너·대상 그룹·보안 그룹 복원까지 리허설한다. 로컬 HTTP 모드 복원은 AWS 복원 검증을 대체하지 않는다.
- 삭제 전 구성과 원본을 보존하고 예약 LCU 해제 여부를 먼저 검토한다. 실제 제거는 별도 결정 사항이다. 비용은 사용 완료분, Redis 증설과 재시험을 포함해 재산정한다. 공개 ALB 공유 인스턴스는 유지한다.
- 원복 시 신규 발급부터 중단하고 선점 및 예약 대조를 완료한다. 이미 제거한 내부 ALB가 있으면 사설 경로와 상태 검사부터 복원한다. 이전 앱 설정·Redis 권한·Nginx 목록을 복원한 뒤 HTTP 복구 명령으로 새 회차를 시작한다. 확정 예약과 미처리 이벤트는 삭제하지 않는다.
