# 운영 컨테이너 배포

한 서버에서 core-app, queue-app, MySQL, Redis, Prometheus, Nginx를 Docker Compose로 실행한다. 외부에 여는 포트는 Nginx 하나다. 로컬 개발용 `compose.yaml`(고정 비밀번호, 개발 시드)은 운영에 쓰지 않는다.

| 파일 | 역할 |
| --- | --- |
| `Dockerfile` | 두 앱 공통 이미지. `--build-arg APP=core-app` 또는 `APP=queue-app` |
| `compose.prod.yaml` | 운영 스택. 필수 환경변수가 비면 시작하지 않는다 |
| `nginx/default.conf` | 공개 경로 분기와 내부 경로 차단 |
| `prometheus/prometheus.yml` | 두 앱의 `/actuator/prometheus` 수집(5초 간격). 데이터는 7일 보관 |
| `.env.example` | 운영 환경변수 목록. 서버에서 `deploy/.env`로 복사해 채운다 |

## 공개 경로

- queue-app: `/api/popups/{popupId}/me`, `/queue/tickets`, `/queue/status`, `/entry`, `/entry/start`
- core-app: 그 밖의 `/api/**`
- 차단(404): `/internal/**`, `/actuator/**`, `/swagger-ui/**`, `/swagger-ui.html`, `/v3/api-docs/**`, `/api` 밖의 경로

API 경로를 추가하거나 바꾸면 `nginx/default.conf`의 queue 경로 정규식을 함께 확인한다.

## 서버 준비

1. Docker Engine과 Compose 플러그인을 설치하고 저장소를 받는다.
2. 운영 전용 JWT 키 쌍을 만든다. 앱은 uid 10001로 실행되므로 키 소유자를 맞춘다.

   ```bash
   sudo mkdir -p /opt/popeye/secrets/jwt && cd /opt/popeye/secrets/jwt
   sudo openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out private.pem
   sudo openssl pkey -in private.pem -pubout -out public.pem
   sudo chown 10001:10001 private.pem public.pem && sudo chmod 400 private.pem public.pem
   ```

3. `cp deploy/.env.example deploy/.env && chmod 600 deploy/.env` 후 빈 값을 채운다. 비밀번호와 `QUEUE_INTERNAL_SECRET`은 `openssl rand -base64 32`처럼 새로 만든다.
4. 관리자 리포트 조회식을 한 줄로 넣는다. `.env.example`의 빈 `REPORT_PROMETHEUS_QUERY=` 줄은 지우고 다음을 실행한다.

   ```bash
   echo "REPORT_PROMETHEUS_QUERY=$(tr '\n' ' ' < docs/admin-report-prometheus.promql)" >> deploy/.env
   ```

   `REPORT_PROMETHEUS_URL`을 비워 두면 스택 안의 Prometheus(`http://prometheus:9090/api/v1/query_range`)를 쓴다. AI 해석은 `REPORT_AI_URL`·`REPORT_AI_MODEL`·`REPORT_AI_TOKEN`을 채운다. 비워 두면 숫자 표만 있는 리포트가 남는다.

## 실행

```bash
docker compose -f deploy/compose.prod.yaml --env-file deploy/.env up -d --build
docker compose -f deploy/compose.prod.yaml --env-file deploy/.env ps
```

- 레지스트리 이미지를 쓰면 `.env`에 `CORE_APP_IMAGE`, `QUEUE_APP_IMAGE`를 넣고 `pull` 후 `up -d`로 실행한다(`--build` 없이).
- core-app이 시작할 때 Flyway가 스키마를 적용한다. 첫 실행 후 `flyway_schema_history`가 최신 버전인지 확인한다.
- `QUEUE_WORKER_ENABLED=true`는 대기열 회차 준비 후에만 켠다.
- 첫 ADMIN 계정은 회원가입 후 DB에서 역할을 바꿔 만든다.

  ```bash
  docker compose -f deploy/compose.prod.yaml --env-file deploy/.env exec -T mysql sh -c \
    'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' <<'SQL'
  UPDATE users SET role='ADMIN' WHERE email='<관리자 이메일>';
  SQL
  ```

- Prometheus는 외부 포트가 없다. 수집 상태는 서버에서 `docker compose ... exec prometheus wget -qO- http://127.0.0.1:9090/api/v1/targets`로 확인한다.

## 검증

배포 구성을 바꾸면 저장소 루트에서 다음을 실행한다. 일회용 키와 비밀번호로 스택을 띄워 경로 분기, 내부 경로 차단, 공개 포트, Prometheus 수집, 관리자 리포트 생성(API-20)을 확인하고 정리한다.

```bash
python3 scripts/deploy/check_prod_stack.py
```

포트 18080을 쓰며 `DEPLOY_CHECK_HTTP_PORT`로 바꿀 수 있다. 실행 결과의 키와 비밀번호는 운영값이 아니다.

## 아직 포함하지 않은 것

- HTTPS 인증서와 도메인 설정
- 이미지 빌드·푸시 CI와 자동 배포
- MySQL 정기 백업
