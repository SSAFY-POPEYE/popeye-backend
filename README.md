# POPEYE 백엔드

팝업 방문 시간대를 예약하는 서비스의 백엔드입니다. 회원 인증, 팝업 조회·관리, 예약 대기열, 예약 확정을 구현할 예정입니다.

현재 Spring Boot 프로젝트 초기화와 로컬 실행 확인을 마쳤습니다. MySQL, Redis, Flyway는 저장 방식과 스키마가 정해진 뒤 연결합니다. GitHub Actions CI와 운영 배포는 이후 단계에서 구성합니다.

## 시작하기

Java 21이 필요합니다. Gradle은 저장소에 포함된 Wrapper를 사용합니다.

```bash
git clone https://github.com/SSAFY-POPEYE/popeye-backend.git
cd popeye-backend
./gradlew build
./gradlew bootRun
```

Windows에서는 `./gradlew` 대신 `.\gradlew.bat`를 실행합니다. IntelliJ에서는 프로젝트를 Gradle로 열고 Project SDK와 Gradle JVM을 Java 21로 설정합니다.

서버가 뜨면 다른 터미널에서 상태를 확인합니다.

```bash
curl http://localhost:8080/actuator/health
```

`{"status":"UP"}`이 반환되면 애플리케이션이 정상적으로 시작된 상태입니다. 현재 로컬 실행에 DB나 Redis가 필요하지 않습니다.

## 기술 구성

- Java 21, Spring Boot 4.2.0
- Gradle Wrapper, JUnit
- Spring Web MVC, Validation, Actuator

## 패키지 구조

기본 패키지는 `com.popeye.backend`입니다. 아래 패키지는 각 기능을 구현할 때 추가합니다.

| 패키지 | 담당 기능 |
| --- | --- |
| `member` | 회원가입, 로그인, 회원 인증 |
| `popup` | 팝업 목록·상세, 팝업 등록과 등록자 관리 API |
| `queue` | 번호표, 대기 상태, 입장 권한 |
| `reservation` | 정원 확인, 예약 확정, 예약 조회 |
| `common.error` | 공통 API 오류 응답과 예외 처리 |
| `common.logging` | 요청 ID와 공통 로깅 설정 |

기능 패키지 안에는 필요한 시점에 `controller`, `service`, `repository`, `domain`, `dto`를 추가합니다. 운영 로그에는 장애 추적에 필요한 정보와 요청 ID를 남기고, 비밀번호와 인증 토큰은 기록하지 않습니다.

## 다음 작업

- PR에서 Gradle 빌드와 테스트를 실행하는 CI 구성
- 저장 방식 확정 후 MySQL·Redis 로컬 환경과 Flyway 추가
- Spring 이미지 첫 배포 검증 후 CD와 롤백 절차 구성
