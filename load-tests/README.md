# k6 부하 시험 도구

- 연결 이슈: [#81](https://github.com/SSAFY-POPEYE/popeye-backend/issues/81)
- 작업 브랜치: `test/81-k6-load-tests`
- 준비 기준: `main`의 `3627bea` (예약·대기열 연동 반영)
- 범위: 데이터 준비 → 실행 계획 → k6 최초 발급 → Redis 대조 → 전체 표본 판정 → 시험 팝업 종료.
- 기존 백엔드 CI는 유지한다. **k6 전용 CI는 추가하지 않으며 모든 검증은 수동 실행한다.**

## 구성

```text
load-tests/
  README.md
  docs/decisions.md  # 확정 기준과 작성 전 결정사항
  scenarios/        # 승인된 k6 시나리오
  lib/              # HTTP 요청, 응답 검증, 사용자 분배, 공통 지표
  config/           # 비밀값 없는 실행 설정 예시
  loadtest.py       # 준비·분산 실행·대조·판정 CLI
  tools/smoke.py    # 전용 DB/Redis와 실제 앱을 띄우는 100건 수동 검증
  tests/            # 도구의 설정·분배·판정 계약 검증 (백엔드 테스트와 별도)
  data/             # 로컬 계정·토큰·팝업 입력 데이터 (Git 제외)
  results/          # 실행 결과와 검증 산출물 (Git 제외)
```

`data/`, `results/`의 실제 파일과 `.env` 등 로컬 비밀값은 커밋하지 않는다. 토큰·로그인 비밀번호·내부 인증 비밀값·JWT 개인키를 결과나 로그에 남기지 않는다. 재현에 필요한 비밀값 없는 설정·대상 커밋·시험 조건은 결과와 함께 기록할 예정이다.

계정·JWT JSON은 내용을 쓰기 전에 Linux에서는 모드 0600, Windows에서는 `icacls`로 상속을 제거하고 현재 사용자 SID에만 전체 제어 권한을 부여한다. 권한 적용이 실패하면 비밀값을 기록하지 않고 중단하며 기존 출력은 유지한다. 이 보호는 새로 쓰는 파일에 적용되므로 과거 버전에서 만든 파일은 다시 생성하거나 별도로 권한을 제한한다.

## 설치와 고정 버전

Python 3.12+, **k6 2.4.0**, 실행할 앱의 Java 21이 필요하다. 공식 k6 배포물의 체크섬을 확인해 설치하고 모든 노드에서 같은 버전을 사용한다. k6는 직접 설치한 실행 파일 경로를 `--k6` 또는 `K6_BINARY`로 지정할 수 있다.

```powershell
python -m venv load-tests/.venv
load-tests/.venv/Scripts/python -m pip install -r load-tests/requirements.txt
python -m unittest discover -s load-tests/tests -v
```

Linux에서는 `load-tests/.venv/bin/python`을 사용한다. 이하 명령의 `python`은 이 가상환경 실행 파일을 의미한다. 버전 2.4.0 외의 k6 실행은 거절한다.

## 전용 환경에서 100건 수동 검증

Docker 엔진을 시작하고 두 앱 JAR를 준비한다. 기존 개발용 DB/Redis와 분리한 임의 loopback 포트의 MySQL 8.4·비영속 Redis 7.4, 실제 core/queue 앱, 테스트 RSA 키를 생성한다. 종료·실패 시 자신이 생성한 프로세스·컨테이너만 정리한다. 실제 회원 일괄 생성과 로그인, 팝업 등록, worker 호출을 사용한다.

```powershell
./gradlew.bat :core-app:bootJar :queue-app:bootJar
python load-tests/tools/smoke.py --k6 '<k6 실행 파일 경로>'
# 같은 호스트의 독립 발생기 2개에 각 50명을 배정하는 분산 검증
python load-tests/tools/smoke.py --k6 '<k6 실행 파일 경로>' --nodes 2
```

소규모 결과는 LT-01 목표 달성이 아니다. 이 도구는 AWS 자원을 생성하지 않는다. Docker 이미지 다운로드 및 로컬 디스크 사용은 발생한다.

수동 검증이 남기는 자료는 `results/<실행-ID>/`의 측정·대조 결과 외에 `data/<실행-ID>/{core.log,queue.log,config.json}`이 있다. 앱 시작 실패 진단과 실행 조건 확인을 위해 보존하며 Git에서 제외한다. 임시 개인키·공개키·계정/JWT 파일은 검증 종료 시 삭제한다. 앱 로그를 팀에 공유하기 전 비밀값이 없는지 확인한다.

## 일반 실행과 외부 설정

`config/smoke.json`을 복사해 대상 주소·부하·VU·명시적 시험용 queue 설정을 지정한다. 주소에는 `/api` 접두사를 넣지 않는다. `route`는 `direct` 또는 `deployed`다. `queue` 값은 실제 배포 설정과 일치시켜야 하며 도구는 서버의 G/C/B/T나 worker 설정을 자동 변경하지 않는다.

단계는 10 / 100 / 1,000 / 5,000 / 10,000 / 20,000건/초를 각각 10초로 실행한다. 기존 100건/초·30초 성능 예열은 별도 시나리오다. 아래 자동 예열은 지표 수집 확인용이며 k6를 실행하지 않는다. 낮은 단계가 실패하면 원인을 확인한 뒤 다음 단계로 진행한다. 사용자·팝업·토큰 준비는 측정에 포함하지 않는다. VU는 노드별 값이며 서버 응답과 발생기 자원 실측에 따라 외부에서 지정한다. 목표 프로파일도 설정 변경만으로 만들 수 있지만 20만 유효 사용자를 미리 준비해야 한다.

환경변수로 연결·비밀값을 공급한다. 값을 코드·JSON 설정·커맨드 인수에 저장하지 않는다.

| 변수 | 용도 |
| --- | --- |
| LT_DB_HOST / LT_DB_PORT / LT_DB_NAME / LT_DB_USER / LT_DB_PASSWORD | 전용 시험 MySQL. 회원 시드와 읽기 전용 대조에 사용 |
| LT_DB_SSL_CA | 선택: MySQL TLS CA 경로 |
| LT_REDIS_HOST / LT_REDIS_PORT / LT_REDIS_DB | 시험 Redis. DB 번호 기본 0 |
| LT_REDIS_USERNAME / LT_REDIS_PASSWORD | 선택: Redis 인증 |
| LT_REDIS_TLS / LT_REDIS_SSL_CA | TLS 사용 시 1, 선택 CA 경로 |
| LT_PUBLIC_KEY_PATH | 실제 서버 JWT 서명 검증용 공개 PEM. 개인키를 발생기에 배포하지 않음 |
| LT_TEST_PASSWORD | 전용 시드 회원의 공통 시험 비밀번호. 재사용 시 동일 값 유지 |
| LT_ALLOW_FIXTURES | 회원 시드/시험 팝업 종료처럼 쓰기 작업을 할 때 전용 DB임을 확인하고 1 지정 |
| LT_WARMUP_TARGET | 격리된 부하 시험 주소. 배포형 계획 생성 시 필수 |
| LT_PROMETHEUS_URL | 시험 전용 Prometheus 기본 주소. 배포형 계획 생성 시 필수 |
| LT_CLOCK_SYNC_VERIFIED | 분산 시 노드 시계 동기화를 확인한 뒤 1 지정 |

시드 계정의 이메일은 `lt-<namespace>-<index>@example.test`다. 기존 동일 계정의 비밀번호를 덮어쓰지 않는다. bcrypt $2b$ cost 10의 전용 공통 비밀번호 해시를 일괄 삽입하고 **실제 로그인 API**를 순차 호출한다. 로그인은 측정 밖이며 20만 건의 사전 로그인은 시간이 걸린다. 토큰 준비 시간까지 고려한 **시험용** 수명을 서버에 지정해야 한다. 입력은 서명·issuer/audience·회원 ID·중복·잔여 수명을 확인하며, 부족하거나 만료된 토큰을 자동 생성/갱신하지 않는다.

```powershell
# 먼저 위 연결 환경변수·공개 키·전용 비밀번호를 공급한다.
python load-tests/loadtest.py prepare --config load-tests/config/smoke.json --namespace demo --count 100 --output load-tests/data/accounts.json
python load-tests/loadtest.py plan --config load-tests/config/smoke.json --accounts load-tests/data/accounts.json --run-id demo-001 --lead-seconds 60
python load-tests/loadtest.py run --plan load-tests/results/demo-001/manifest.json --node-index 0 --k6 '<k6 경로>'
python load-tests/loadtest.py audit load-tests/results/demo-001
python load-tests/loadtest.py report load-tests/results/demo-001
python load-tests/loadtest.py retire load-tests/results/demo-001
```

`plan`은 실제 API로 새 팝업을 생성하고 측정 시작 시각·회차·사용자 배정을 고정한다. queue는 운영자가 최초 준비·대조 후 명시적으로 재개한 상태여야 한다. 이 명령은 일반 환경을 자동 재개하지 않는다. 이전 실행에 호출 가능한 대기자나 활성 슬롯이 있으면 실행을 막는다.

## 측정 전 자동 예열

배포 환경에서는 **서비스와 DB·Redis·회차가 분리된 시험 스택**에서만 `plan`을 실행한다. `target_url`과 `core_url`은 같은 시험용 HTTPS 주소로 지정한다. 현재 운영 CloudFront 주소는 도구가 차단한다. 운영 주소를 변경하면 호스트 이름을 소문자로 바꾸고 끝의 점을 제거한 뒤 UTF-8 바이트의 SHA-256으로 `LIVE_HOST_SHA256`을 갱신한다. 주소 차단만으로 DB와 Redis가 분리됐는지 확인할 수 없으므로 시험 전 접속 대상을 대조한다. 조정 노드에서 아래 예시의 주소를 시험 환경 값으로 교체한다.

```sh
export LT_ALLOW_FIXTURES=1
export LT_WARMUP_TARGET=https://test.example.invalid
export LT_PROMETHEUS_URL=http://monitor:9090
```

1. `LT_WARMUP_TARGET`은 설정의 `target_url`과 정확히 일치해야 한다. 워커가 실행 중이어야 한다. 내부 Prometheus의 `popeye` 작업에서 모든 대상이 정상이고 각 인스턴스의 결과별 카운터가 두 번 이상 수집됐는지 확인한다. 수집 주기는 5초다.
2. 조정 노드가 일회용 계정으로 가입·로그인하고 정원 1명의 `LT-WARM-*` 팝업을 만든다. 번호표 발급, 호출 대기, 입장, 예약 확정과 본인 예약 조회를 한 번 수행한다. 발급·예약 성공 카운터가 각각 1 증가하지 않거나 표본이 누락되면 계획 생성을 중단한다.
3. 회차와 활성 슬롯, 측정용 JWT 만료를 다시 확인한다. 측정용 계정과 새 팝업으로 계획을 만들고 예열 검증 후 최소 65초 뒤에 측정을 시작한다. 60초 리포트 구간에서 예열을 제외하려면 측정 시작 시각부터 조회한다.
4. `manifest.json`의 `warmup`에 예열 팝업 ID, 검증 시각, 대상 수를 기록한다. 배포 환경의 `run`은 예열 증빙이 없거나 측정용 팝업을 재사용한 계획을 거부한다. Prometheus가 없는 로컬 루프백 `direct` 점검은 예외다.

예열 예약은 확정 상태이므로 `retire` 대상에서 제외한다. 중간 실패 시 생성된 데이터도 시험 환경에 남을 수 있다. 시험 스택 폐기 시 함께 정리한다.

## 측정용 팝업 정리

`retire`는 대조 자료를 먼저 보존한 이 실행 소유의 팝업에만 적용한다. 예약이 있거나 입장·처리 중 권한이 있으면 거절한다. 해당 팝업을 숨기고 worker의 신규 호출을 막고 미입장 호출 슬롯만 회수하며, 번호표 이력은 보존한다. **FLUSHDB, 전체 Redis 초기화, 전체 회차 변경은 하지 않는다.** 계정 삭제나 전체 fixture 삭제도 자동 수행하지 않는다.

먼저 MySQL의 숨김 처리를 커밋하고 그 뒤 Redis를 변경한다. DB 커밋이 실패하면 Redis는 변경하지 않는다. 두 저장소를 하나의 트랜잭션으로 묶지는 않으므로, DB 커밋 후 Redis 정리/검증이 실패하면 팝업은 숨긴 상태로 남기고 실패 종료한다. `retirement.json`의 단계와 키 형식을 확인한 뒤 같은 실행에 `retire`를 재시도한다. 완료는 팝업별 활성 슬롯 0건과 전역 `active`의 해당 팝업 member 0건을 확인한 경우에만 기록한다.

이 정리는 `queue.lua`의 `{popeye-queue}:<generation>:` 키와 `popupId|ticketId` member 형식에 의존한다. 회차·로컬/전역 활성 연결·기한 키가 예상 형식과 다르면 조용히 성공 처리하지 않는다. queue 저장 구조를 바꿀 때 이 도구의 정리와 사후 검증도 함께 확인해야 한다.

## 분산 실행

1. 한 조정 노드에서 `node_count`를 정해 `plan`을 한 번 생성한다. 모든 노드는 같은 팝업을 사용한다.
2. `manifest.json`과 각 노드의 `data/<실행-ID>/node-N.json`, 공개 키를 해당 발생기에 안전하게 전달한다. 토큰 파일은 Git/공용 결과에 올리지 않는다.
3. NTP 등으로 호스트 시계를 동기화하고 `LT_CLOCK_SYNC_VERIFIED=1`을 지정한다. 충분히 미래의 공통 시작 시각을 사용한다.
4. 각 노드에서 같은 manifest와 서로 다른 `--node-index N`을 사용한다. 필요하면 `--accounts '<노드 입력 파일>'`로 경로를 바꾼다. node_count=4, rate=20,000이면 각 노드 5,000건/초·50,000명을 담당한다.
5. 각 `nodes/node-N/` 결과를 조정 노드의 같은 실행 폴더 아래에 모은 뒤 `audit`, `report`를 수행한다. 한 노드의 결과가 누락돼도 합격하지 않는다.

발생기마다 전체 rate를 다시 설정하거나 k6 execution-segment를 추가해 이중 분할하지 않는다. 요청 수·원래 회원 배정·실제 시작 시각을 대조한다. 공통 10초 구간은 실제 최초 요청 시작을 기준으로 확인하고 계획 시각도 함께 기록한다. 초 단위 요청 분포를 남긴다. 소스·설정과 실행 ID가 같은 자료만 합친다.

## 측정·판정·보관

- 응답은 201과 명세의 code/data·유효 번호표를 함께 확인한다. 기존 표 200, 429/503, timeout은 최초 발급 성공이 아니다. 재시도하지 않는다.
- 지연은 HTTP 호출 직전~본문 수신 직후이며 JSON 검증은 제외한다. 전체 표본으로 p99를 계산하고 노드별 p99를 평균 내지 않는다.
- k6 raw metrics의 **metadata**로 사용자·번호표 대조 증거를 저장한다. 고유 ID를 metric tag로 만들거나 응답 전체를 콘솔에 출력하지 않는다. 공개 manifest는 테스트 회원 ID만 포함하고 JWT를 포함하지 않는다.
- `PASS`: 지정한 해당 단계의 요청/응답/지연/Redis 대조 통과. 20,000건/초·10초 목표 조건까지 충족할 때만 `lt01_achieved=true`다.
- `INVALID`: 목표 발생량/사용자/공통 발생 구간 등 시험 조건 미달. 발생한 서버 오류도 별도 기록한다.
- `FAIL`: 응답·지연·정합성 실패. `INCOMPLETE`: 대조 자료 부족. 모든 비PASS 판정과 k6 실패는 명령 실패로 종료한다.
- 관측은 발생기 OS/프로세스와 Redis INFO·활성 슬롯 샘플·MySQL 상태를 1초 간격으로 수집한다. JVM·스레드/연결 풀 및 ALB/Nginx 지표는 기존 관측 도구의 export를 `monitoring/`에 추가한다. 수집하지 못한 항목은 미수집으로 남긴다.
- 슬롯 샘플링은 순간 한도 초과 0건의 증명이 아니다. 별도 앱 계측이 필요하며 이 도구에서 앱 코드를 변경하지 않는다. 예약 정합성도 발급 단독 범위 밖이다.

결과 폴더에는 `manifest.json`, `nodes/node-N/{metrics.json.gz,summary.json,execution.json,observations.jsonl,k6.log}`, `audit/audit.json`, `verdict.json`, `report.md`가 생성된다. 결과는 Git에서 제외하고 실패 자료도 보존한다. 최종 목표 시험의 근거는 접근 제한된 팀 보관소에 검수 완료까지 보관한다. k6 전용 CI·CI 아티팩트 보관은 이번 범위에서 제외한다. 별도 보관소 업로드·자동 삭제는 수행하지 않는다.

## 기준 문서

- [Notion 아키텍처 문서: 정상 부하 시험 합격 기준](https://app.notion.com/p/43219c9b9e0b801caad1d116da1cba58)
- [Notion API 명세서](https://app.notion.com/p/API-42f19c9b9e0b808e8063e4ef13c00033)
- [대기열·예매 입장 구현 계약](../docs/api-06-10-queue.md)
- [k6 시나리오](https://grafana.com/docs/k6/latest/using-k6/scenarios/)
- [k6 합격 기준](https://grafana.com/docs/k6/latest/using-k6/thresholds/)
