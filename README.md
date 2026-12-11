# POPEYE 백엔드

팝업 방문 시간대를 예약하는 서비스의 백엔드입니다. 회원 인증, 팝업 조회·관리, 예약 대기열, 예약 확정을 구현할 예정입니다.

로컬 개발 환경은 Docker Compose로 MySQL과 Redis를 실행하고, Flyway로 스키마와 개발용 팝업 데이터를 적용합니다.

## 시작하기

Java 21이 필요합니다. Gradle은 저장소에 포함된 Wrapper를 사용합니다.

```bash
git clone https://github.com/SSAFY-POPEYE/popeye-backend.git
cd popeye-backend
docker compose up -d
docker compose wait flyway-dev
./gradlew :core-app:bootRun
```

Windows에서는 `./gradlew` 대신 `.\gradlew.bat`를 실행합니다. IntelliJ에서는 프로젝트를 Gradle로 열고 Project SDK와 Gradle JVM을 Java 21로 설정합니다.

서버가 뜨면 다른 터미널에서 상태를 확인합니다.

```bash
curl http://localhost:8080/actuator/health
```

`{"status":"UP"}`이 반환되면 애플리케이션이 정상적으로 시작된 상태입니다.

### 로컬 개발 DB와 시드

MySQL은 `mysql-data` 볼륨을 사용합니다. `docker compose up -d`로 처음 시작하면 Flyway가 스키마를 만들고 `scripts/seed-popups/01.sql`부터 `05.sql`까지 개발용 팝업 배치를 적용합니다. 기존 볼륨에서는 스키마를 유지하고 `flyway_dev_seed_history`에 아직 기록되지 않은 배치만 적용합니다. 수동으로 넣어둔 배치가 있으면 기존 팝업과 슬롯을 재사용합니다.

스키마 마이그레이션 이력은 `flyway_schema_history`에, 개발용 시드 이력은 `flyway_dev_seed_history`에 저장합니다. Spring Boot의 기본 Flyway 위치에는 서비스 스키마만 포함됩니다. 기존 로컬 MySQL 컨테이너를 재시작하지 않고 시드만 적용하려면 `docker compose run --rm --no-deps flyway-dev`를 실행합니다.

Flyway는 각 배치와 `apply.sql`을 합친 SQL의 체크섬을 저장합니다. 시드 변경이 필요하면 이미 적용한 배치나 공통 SQL을 수정하는 대신 새 버전의 마이그레이션을 추가합니다.

빈 목록도 검증하는 통합 테스트는 시드가 들어간 개발 DB와 분리해 실행합니다. CI는 `mysql`과 `redis` 서비스만 시작하며, 로컬에서 통합 테스트를 실행할 때는 `DB_URL`로 별도의 빈 테스트 DB를 지정합니다.

## 기술 구성

회원가입 요청·응답과 검증 정책은 [API-01 회원가입](docs/api-01-signup.md)을 참고합니다.

- Java 21, Spring Boot 4.2.0
- Gradle Wrapper, JUnit
- Spring Web MVC, Validation, Actuator

## 패키지 구조

핵심 앱의 기본 패키지는 `com.popeye.backend`, 대기열 앱은 `com.popeye.queue`입니다. 아래 패키지는 각 기능을 구현할 때 추가합니다.

| 패키지 | 담당 기능 |
| --- | --- |
| `member` | 회원가입, 로그인, 회원 인증 |
| `popup` | 팝업 목록·상세, 팝업 등록과 등록자 관리 API |
| `com.popeye.queue` (queue-app) | 번호표, 대기 상태, 입장 권한 |
| `reservation` | 정원 확인, 예약 확정, 예약 조회 |
| `common.error` | 공통 API 오류 응답과 예외 처리 |
| `common.logging` | 요청 ID와 공통 로깅 설정 |

기능 패키지 안에는 필요한 시점에 `controller`, `service`, `repository`, `domain`, `dto`를 추가합니다. 운영 로그에는 장애 추적에 필요한 정보와 요청 ID를 남기고, 비밀번호와 인증 토큰은 기록하지 않습니다.

## 다음 작업

- PR에서 Gradle 빌드와 테스트를 실행하는 CI 구성
- 저장 방식 확정 후 MySQL·Redis 로컬 환경과 Flyway 추가
- Spring 이미지 첫 배포 검증 후 CD와 롤백 절차 구성

## 모노레포 구성

- `core-app/`: 기존 핵심 앱의 소스, 테스트, 스키마 마이그레이션 (포트 8080)
- `queue-app/`: 독립 실행하는 대기열 앱의 기본 구성 (포트 8081, `QUEUE_SERVER_PORT`로 변경 가능)
- 루트 Gradle Wrapper와 공통 빌드 설정, Compose, `scripts/`는 함께 사용합니다.

기존 핵심 앱의 Java 코드·테스트·설정·SQL 내용은 유지하며 `core-app/src/`로 이동했습니다. 대기열 업무 기능은 이후 요구사항에서 구현합니다. 두 앱은 서로의 코드를 직접 참조하지 않습니다.

```bash
# 전체 모듈 빌드 및 테스트 (빈 테스트 DB와 Redis 필요)
./gradlew build

# 앱별 실행 (각각 별도 터미널)
./gradlew :core-app:bootRun
./gradlew :queue-app:bootRun

# 앱별 독립 배포 파일 생성
./gradlew :core-app:bootJar :queue-app:bootJar
```

실행 JAR는 각각 `core-app/build/libs/`, `queue-app/build/libs/`에 생성됩니다. 대기열 앱의 기본 상태 확인 주소는 `http://localhost:8081/actuator/health`입니다. 대기열 앱만 테스트할 때는 `./gradlew :queue-app:test`를 사용하며 DB 없이 실행할 수 있습니다.
