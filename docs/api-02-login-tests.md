# API-02 로그인 확정 요구사항 테스트

> 이 문서는 API-02 최초 테스트 작성·실행 이력이다. 이후 이슈 #41에서 비밀번호 정책과 제공 테스트가 bcrypt cost 10·UTF-8 72바이트 제한으로 변경됐다. 현재 계약과 추가 테스트 목록은 [bcrypt 전환](bcrypt-password-hash.md)을 참고한다. 아래 PBKDF2 실행 기록은 당시 결과로 보존한다.

- 요구사항: API-02 / FN-02 / UC-02
- 이슈: https://github.com/SSAFY-POPEYE/popeye-backend/issues/15
- 브랜치: `test/15-login-api`
- 기준: 첨부 `api-02-login-requirements.md` (2026-12-11), 이전 초안보다 우선한다.
- 범위: 테스트와 이 실행 기록만 수정. 기능 구현·의존성·빌드 설정 변경 없음.
- 첨부 요구사항 원문은 저장소에 복사하지 않는다.

## 테스트 연결 계약

사용자가 승인한 내부 이름을 사용한다.

| 항목 | 연결 이름 | 테스트 값 |
| --- | --- | --- |
| 개인키 파일 | popeye.auth.private-key-path | 런타임 임시 PKCS#8 PEM |
| 공개키 파일 | popeye.auth.public-key-path | 런타임 임시 SPKI PEM |
| 고정 유효기간 | popeye.auth.access-token-ttl | 120s |
| 인스턴스별 처리 한도 | popeye.auth.max-concurrent-logins | 1 |
| 검증기 | AccessTokenVerifier.verify(String token) | 정상 토큰은 예외 없이 통과, 잘못된 토큰은 예외 또는 false로 거절 |

120초와 한도 1은 테스트 값이다. 운영 유효기간·운영 한도는 여전히 미정이다.

`LoginContractSupport`에 RSA 키 생성·외부 PEM 경로·고정 UTC Clock·설정 연결을 모았다. 키는 테스트 실행 때 임시 디렉터리에 생성하고 JVM 종료 시 정리한다. 저장소에 개인키를 저장하지 않는다. 실제 서명과 독립적으로 만든 RS256 토큰을 Java 암호화 API로 검증한다.

검증기가 아직 없으므로 해당 호출에 한해서 리플렉션을 사용한다. 필수 빈이나 메서드가 없으면 명시적인 assertion으로 실패한다. 누락된 검증기를 잘못된 토큰의 정상 거절로 처리하지 않으며, 전체 저장소의 컴파일도 막지 않는다. 공개키 전용 검증 테스트는 발급기와 별도 컨텍스트에서 실행한다. 구현 시 검증기가 별도 키 로딩 빈에 의존한다면 그 테스트 컨텍스트에 필요한 구성만 연결하되 동작 검증은 유지한다.

## 요구사항과 테스트 대응

| 요구사항 | 테스트 | 확인하는 동작 |
| --- | --- | --- |
| 9.1 입력 | LoginRequestValidationTests | 누락/null/빈 값/공백, 이메일 형식·255자, 값 오류 전체 수집, 숫자·불리언·객체·배열 변환 금지, 식별 가능한 필드와 비어 있지 않은 reason, 식별 불가 본문의 빈 fieldErrors |
| 9.1 회원·인증 | LoginApiTests | 실제 회원가입 후 로그인, 정확한 응답, 이메일 trim·대소문자·254자·점 없는 도메인, PBKDF2 저장값 연동, 가입용 비밀번호 규칙 재적용 금지, 정확하고 동일한 401, 토큰 미발급, 반복 로그인 |
| 9.2 발급 | AccessTokenIssuerTests | RS256 실제 서명, typ, 필수 6개 클레임, 개인정보·입장 클레임 금지, 고정 Clock과 exp=iat+T, 같은 초에도 다른 UUID와 토큰 |
| 9.2 검증 | AccessTokenVerifierTests | 정상 RS256, 다른 키·변조·alg·typ·필수 헤더·필수 클레임·형식·iss·aud, 만료 +29/+30초, 미래 iat +30/+31초, exp<=iat |
| 9.3 키 | LoginKeyConfigurationTests | 정상 PEM, 누락·읽기 실패·형식·컨테이너 라벨·비RSA·1024비트·키 불일치 시작 거절, 키 재사용, 재구성 후 이전 토큰, 공개키 전용 검증, 키 내용 로그 미출력 |
| 9.4 한도 | LoginOverloadTests | 한도 1, 슬롯 점유 중 즉시 503·빈 본문·Retry-After 생략, 초과 요청의 조회/해시/발급 미실행, 반복 거절의 슬롯 증가 방지, 혼잡 중 400, 성공·인증 실패·예외 후 슬롯 반환 |
| 9.4 연결 | LoginConnectionTests | 실제 JdbcClient 자원 정리 경로와 제어한 JDBC 연결로 해시 검증 전 close 확인 |
| 9.4 연결 통합 | LoginDatabaseConnectionTests | 별도 실제 DB에서 해시 검증 중 Hikari 활성 연결 0, 트랜잭션·연결 바인딩 없음 |
| 9.1 PBKDF2 | PasswordHashTests | 독립적으로 생성한 PBKDF2 fixture 대조, 원문·공백 보존, 잘못된 저장값 거절 |
| 9.4 회귀 | 기존 Signup*Tests, Popup*Tests | 기존 테스트·기대값 보존 후 실행 |

과부하 테스트는 래치로 첫 요청을 붙잡고 Future의 유한 타임아웃으로 추가 요청의 즉시 반환을 확인한다. 타임아웃은 테스트 중 무한 대기를 막기 위한 장치이며 운영 응답시간 목표가 아니다.

## 실행

프로젝트 표준 실행:

```powershell
.\gradlew.bat :core-app:test --tests 'com.popeye.backend.member.Login*Tests' --tests 'com.popeye.backend.member.AccessToken*Tests' --tests com.popeye.backend.member.PasswordHashTests
```

실제 DB 연동 테스트와 회원가입·팝업 회귀에는 운영·개발 DB와 분리한 테스트 DB의 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`가 필요하다. API 테스트는 테스트별 UUID와 롤백을 사용하고, 연결 점유 통합 테스트는 자체 생성한 회원만 finally에서 제거한다.

이번 세션에서는 기본 Gradle 캐시 쓰기와 Mockito 동적 agent 연결이 제한되어 기존 Gradle 9.9.3 배포본에 다음 실행 옵션을 사용했다. 프로젝트 설정에는 추가하지 않았다.

```text
-g C:\workspace\popeye-login-api02\gradle-home
-I C:\workspace\popeye-login-api02\test-agent.gradle
--offline --no-daemon
```

init 스크립트는 기존 mockito-core JAR을 -javaagent로 지정한다. 의존성이나 기능 코드를 추가하지 않는다.

## 실행 결과

2026-12-11, 원본 저장소에서 실행했다. 아래 수치는 반복 실행을 중복 합산하지 않고 각 클래스의 최종 결과를 집계했다.

| 클래스 | 실행 | 통과 | 요구사항 불일치 | DB 환경 오류 |
| --- | ---: | ---: | ---: | ---: |
| LoginRequestValidationTests | 33 | 13 | 20 | 0 |
| AccessTokenIssuerTests | 2 | 1 | 1 | 0 |
| AccessTokenVerifierTests | 41 | 0 | 41 | 0 |
| LoginKeyConfigurationTests | 16 | 1 | 15 | 0 |
| LoginOverloadTests | 3 | 0 | 3 | 0 |
| LoginConnectionTests | 1 | 1 | 0 | 0 |
| PasswordHashTests | 7 | 7 | 0 | 0 |
| LoginApiTests | 21 | 0 | 0 | 21 |
| LoginDatabaseConnectionTests | 1 | 0 | 0 | 1 |
| 기존 회원가입·팝업 회귀 | 56 | 15 | 0 | 41 |
| 합계 | 181 | 38 | 80 | 63 |

- 전체 테스트 소스 컴파일 성공. 기능 코드는 작업 시작 시점의 해시와 비교해 변경하지 않았음을 확인했다.
- 입력 오류 일부는 400 대신 회원 조회까지 도달한다. 타입 오류의 식별 가능한 fieldErrors도 누락된다.
- 발급기는 RS256 기대값에 대해 HS256을 반환한다.
- JWT 검증기 부재로 해당 41건과 관련 키 재사용 검증은 아직 개별 동작까지 확인할 수 없다. 누락을 통과로 처리하지 않는다.
- 잘못된 키를 설정해도 시작을 거절하지 않는다. 테스트는 정상 키의 기준 컨텍스트가 먼저 정상 시작하는지 확인해, 관련 없는 시작 오류를 거절 성공으로 오인하지 않도록 했다.
- 과부하 3건은 테스트 준비 오류를 수정한 최종 재실행에서 첫 요청이 해시 검증 중인 상태를 재현했다. 추가 요청이 기대 503 대신 200을 반환해 실패한다. 따라서 슬롯 반환·거절 요청의 미실행 등 후속 assertion은 구현 후 확인이 필요하다.
- 실제 JDBC 자원 반환 단위 테스트와 독립 PBKDF2 fixture 검증은 통과했다. 실제 풀 연결 검증은 DB 환경 오류로 확인하지 못했다.
- DB 연동 실행은 전용 주소 `127.0.0.1:13362/popeye_api02_test`를 사용했고, MySQL 연결 실패로 컨텍스트 시작이 막혔다. 기존 개발·운영 DB는 사용하지 않았다. 해당 63건은 Red 확인이나 회귀 통과로 보고하지 않는다.

DB 없는 실행은 위 옵션에 `:core-app:test`와 다음 필터를 함께 사용했다.

```text
--tests com.popeye.backend.member.LoginRequestValidationTests
--tests com.popeye.backend.member.AccessTokenIssuerTests
--tests com.popeye.backend.member.AccessTokenVerifierTests
--tests com.popeye.backend.member.LoginKeyConfigurationTests
--tests com.popeye.backend.member.LoginOverloadTests
--tests com.popeye.backend.member.LoginConnectionTests
--tests com.popeye.backend.member.PasswordHashTests
```

DB 연동·회귀 실행 필터:

```text
--tests com.popeye.backend.member.LoginApiTests
--tests com.popeye.backend.member.LoginDatabaseConnectionTests
--tests com.popeye.backend.member.Signup*Tests
--tests com.popeye.backend.popup.Popup*Tests
```

DB 실행에는 `DB_URL=jdbc:mysql://127.0.0.1:13362/popeye_api02_test?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectTimeout=1000`과 전용 계정을 지정했다. Hikari 연결·초기화 타임아웃도 테스트 실행에 한해 1000ms로 지정했다. 이는 운영 설정이 아니다.

한도 테스트 수정 후 해당 클래스만, 키 로그 검증 추가 후 키 설정 클래스만 재실행했다. 기존 회원가입·팝업 테스트의 소스와 기대값은 변경하지 않았다. 커밋·push·PR 생성은 하지 않았다.
