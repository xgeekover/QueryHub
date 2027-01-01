# 아키텍처 결정 기록 (ADR)

QueryHub 의 기술 결정을 결정 하나에 파일 하나로 남긴다. 다른 문서는 결정의 이유를 되풀이하지 않고 여기에 링크한다.

## 상태 규칙

결정 상태(`상태`)와 구현 상태(`구현`)는 따로 적는다. 결정이 승인됐어도 구현은 계획일 수 있고, 구현됐어도 결정은 제안일 수 있다.

| 상태 | 뜻 |
|---|---|
| 승인됨 | 사용자가 결정했거나 승인했다. ADR 은 사용자의 문구와 날짜를 인용하거나, 2026-11-15 에 승인된 설계의 해당 절을 든다. |
| 제안 | 계획이나 리뷰 중에 정해졌고 구현도 됐을 수 있지만, 사용자가 명시적으로 결정하지 않았다. 사용자가 받아들이면 승인됨으로 바꾸고 그 문구와 날짜를 `근거`에 더한다. |
| 대체됨(ADR-nnn) | 뒤의 ADR 이 이 결정을 바꿨다. 이 파일은 지우지 않는다. |
| 폐기 | 더는 따르지 않는 결정이다. |

- 커밋이나 병합을 승인한 것은 그 코드를 승인한 것이다. ADR 에 적은 결정을 승인한 것으로 치지 않는다.
- `구현` 값: 구현됨 (P0-x, 커밋) | 일부 구현 | 계획 (Phase n). 일부 구현이면 무엇이 구현됐고 무엇이 계획인지 같은 줄에 적는다.
- 「설계 §n」은 사용자가 2026-11-15 에 승인한 설계의 n절을 말한다. 그 내용은 [ARCHITECTURE.md](../ARCHITECTURE.md)와 이 ADR 들로 옮겨져 있다. 사용자 결정 D1–D4 의 원문 인용은 [REQUIREMENTS.md](../REQUIREMENTS.md)의 AR-0 에 있다.
- 남은 문제(BACKLOG ID)는 [BACKLOG.md](../BACKLOG.md)에 있다.

## 목록

| 번호 | 제목 | 상태 | 구현 | 날짜 |
|---|---|---|---|---|
| [ADR-001](ADR-001-jvm-child-process.md) | JVM 런타임을 자식 프로세스로 실행하고 JRE 를 번들한다 | 승인됨 | 일부 구현 (P0-C) | 2026-11-15 |
| [ADR-002](ADR-002-single-http-port.md) | HTTP 포트는 하나, 관리·데이터 API 는 경로로 구분 | 승인됨 | 일부 구현 (P0-A) | 2026-11-15 |
| [ADR-003](ADR-003-single-dispatcher-route-registry.md) | 단일 디스패처와 메모리 라우트 레지스트리 | 승인됨 | 계획 (Phase 3, 4) | 2026-11-15 |
| [ADR-004](ADR-004-select-only-defense.md) | SELECT 전용 3중 방어, 파싱 실패는 거부 | 승인됨 | 일부 구현 (P1-12b (48fd558 (2026-12-09))) — 결정 2(실행 때의 읽기 전용 트랜잭션)는 MariaDB·PostgreSQL·Oracle 의 내부 조회 경로(ADR-032), SQL Server 는 P1-12c (78eb16b (2026-12-11))의 늘 롤백하는 트랜잭션(미검증). 결정 1(파서)은 P2-04 (927352a (2026-12-23))의 SQL 검사기([ADR-036](ADR-036-sql-inspector-select-only-rules.md))로 구현했고, P2-05 (57ab428 (2026-12-24))부터 조회 유스케이스가 모든 실행 전에 부른다. 저장할 때는 P2-06b (b6cd4f6 (2026-12-26))부터 저장 유스케이스가 부른다. 결정 2 만으로는 커밋되던 호출(Oracle DDL·PL/SQL COMMIT, PostgreSQL 여러 문장, MariaDB 겹친 SET STATEMENT DDL)은 이제 결정 1 이 먼저 거부한다(P112B-1, P112B-10–P112B-12 완료). 남는 위험은 P112B-4, P112B-6, P205-1 | 2026-11-15 |
| [ADR-005](ADR-005-streaming-single-path.md) | 스트리밍 단일 경로, 행 제한은 setMaxRows | 승인됨 | 일부 구현 (P1-12b (48fd558 (2026-12-09))) — `QueryExecutor`·`RowConsumer`, `setMaxRows(maxRows + 1)`, fetchSize(ADR-032). `ResultWriter` 와 HTTP 응답은 계획 (Phase 4, 5) | 2026-11-15 |
| [ADR-006](ADR-006-password-aes-gcm-api-key-hmac.md) | DB 비밀번호는 AES-256-GCM, API Key 는 HMAC-SHA-256 해시 | 승인됨 | 계획 (Phase 1, 4) | 2026-11-15 |
| [ADR-007](ADR-007-spring-jdbc-metadata.md) | 메타데이터 접근은 Spring JDBC (JPA 미사용) | 승인됨 | 구현됨 (P0-B, f913239) | 2026-11-15 |
| [ADR-008](ADR-008-openapi-ts-client.md) | 관리 API 의 OpenAPI 에서 TS 클라이언트 생성 | 승인됨 | 계획 (Phase 1, 6) | 2026-11-15 |
| [ADR-009](ADR-009-mariadb-metadata-db.md) | Metadata DB 는 두 모드 모두 MariaDB | 대체됨(ADR-026) | 일부 구현 (P0-B). P1-06 에서 MariaDB metadata 경로를 지웠다 | 2026-11-15 |
| [ADR-010](ADR-010-spring-boot-4-java-21.md) | Spring Boot 4.1 + Java 21 | 승인됨 (Java 21 부분은 ADR-025 가 대체, 2026-11-23) | 구현됨 (P0-A, ee00165) | 2026-11-15 |
| [ADR-011](ADR-011-metadata-secrets-env-only.md) | Metadata DB 비밀 값은 환경변수로만 받고, 프로세스에 보이는 출처는 거부 | 대체됨(ADR-026) | 구현됨 (P0-B, f913239). P1-06 에서 지웠다(프로세스 출처 검사는 토큰·키에 남는다) | 2026-11-18 |
| [ADR-012](ADR-012-flyway-connection-pin.md) | Flyway 는 검사한 메인 DataSource 로만 마이그레이션 | 승인됨 | 구현됨 (P0-B, f913239). P1-06 의 SQLite 저장소에서도 그대로. P1-12e 부터 그 키들은 기동 설정 검사와 풀을 쓰기 전의 다시 보기가 거부하고 이 고정은 세 번째 방어선이다(ADR-034) | 2026-11-18 |
| [ADR-013](ADR-013-desktop-child-env-allowlist.md) | Desktop 셸은 자식 런타임에 허용 목록의 환경변수만 넘긴다 | 승인됨 | 구현됨 (P0-C, f84c628). P1-06 에서 `QUERYHUB_DATA_DIR` 를 더하고 Metadata DB 변수를 뺐다 | 2026-11-18 |
| [ADR-014](ADR-014-runtime-parent-watch.md) | 런타임이 QUERYHUB_DESKTOP_PARENT_PID 로 부모 셸을 감시 | 승인됨 | 구현됨 (P0-C, f84c628) | 2026-11-15 |
| [ADR-015](ADR-015-desktop-fixed-port-and-cors.md) | Desktop 포트 18580 고정과 Tauri 출처용 관리 API CORS | 승인됨 (2026-12-19) | 구현됨 (P0-C, f84c628). 쓰기 메서드는 P1-09, caf7a72 (2026-12-07) | 2026-11-19 |
| [ADR-016](ADR-016-env-example-naming.md) | 개발용 compose 예시 파일 이름은 deploy/env.example | 승인됨 | 구현됨 (P0-B, f913239) | 2026-11-17 |
| [ADR-017](ADR-017-desktop-metadata-settings-from-env.md) | Phase 0 Desktop 은 Metadata DB 설정을 셸 환경변수에서 읽는다 | 대체됨(ADR-026) | 구현됨 (P0-C, f84c628). P1-06 에서 지웠다 | 2026-11-19 |
| [ADR-018](ADR-018-mariadb-connector-j-override.md) | MariaDB Connector/J 3.5.11 로 BOM 버전을 덮어쓴다 | 승인됨 (2026-12-19) | 구현됨 (P0-B, f913239). P1-06 부터 드라이버는 Provider 태스크까지 클래스패스에 없다(덮어쓰기 줄은 남겼다) | 2026-11-18 |
| [ADR-019](ADR-019-gate-scripts-judge-results.md) | 게이트 스크립트가 테스트 결과를 직접 판정한다 | 승인됨 | 구현됨 (P0-A, P0-B, P0-C) | 2026-11-15 |
| [ADR-020](ADR-020-ci-runs-gate-scripts.md) | CI 는 팩토리 게이트와 같은 스크립트를 같은 명령으로 실행한다 | 승인됨 (2026-12-19) | 구현됨 (P0-D) — 2026-11-23 부터 실행된다. P1-12g 코드의 실행 50290338350 은 세 작업 모두 성공. P1-12h 코드의 실행 50378650705 은 1회차 `gates` 가 Checkout 에서 러너의 네트워크로 실패한 뒤 다시 돌린 2회차에 성공. P2-01 코드의 실행 50413954535 은 1회차에 세 작업 모두 성공. P2-02 코드의 실행 50442509840 은 1회차에 세 작업 모두 성공. P2-03 코드의 실행 50494732360 은 1회차에 세 작업 모두 성공. P2-04 코드의 실행 51282989719 은 1회차에 세 작업 모두 성공. P2-05 코드의 실행 51590883734 은 macOS 작업이 러너를 받지 못한 1회차 뒤 2회차에 세 작업 모두 성공. P2-06a 코드는 풀 리퀘스트 #3 의 실행 51728935548 이 1회차에 세 작업 모두 성공. P2-06b 코드는 풀 리퀘스트 #4 의 실행 51895029319 가 1회차에 세 작업 모두 성공. Windows 작업(desktop 단계만)은 P1-12e3 코드부터 다시 통과(CI-1) | 2026-11-20 |
| [ADR-021](ADR-021-admin-token-bearer.md) | 관리 API 는 Bearer 관리자 토큰으로 인증하고, desktop 은 루프백과 Host 허용 목록으로 좁힌다 | 승인됨 | 구현됨 (P1-03, 2698115) | 2026-11-22 |
| [ADR-022](ADR-022-admin-token-implementation.md) | 관리자 토큰의 구현: Spring Security 관리 체인 하나, 토큰 형식, 셸에서 WebView 로의 전달 | 승인됨 (2026-12-19) | 구현됨 (P1-03, 2698115) | 2026-11-22 |
| [ADR-023](ADR-023-master-key-delivery.md) | 마스터 키 전달: server 는 환경변수나 시크릿 파일, desktop 은 셸이 만드는 키 파일(키체인 대신, 설계 §1.2·§7 과 다름) | 승인됨 (2026-12-19) | 구현됨 (P1-04, 037385b) — Windows·Linux 미검증. server 의 복호화 전용 이전 키는 P1-08c (e8d358a (2026-12-13)) | 2026-11-23 |
| [ADR-024](ADR-024-secret-cipher-format-and-rotation.md) | 비밀 값 암호 형식 v1(AES-256-GCM, AAD, 키 id)과 키 교체 | 승인됨 (2026-12-19) | 구현됨 (P1-04, 037385b. 이전 키 입력, 기동 때의 일괄 재암호화, `keyId` 는 P1-08c (e8d358a (2026-12-13)), 사람의 결정 K1·K4) — desktop 의 교체는 계획(P104-5) | 2026-11-23 |
| [ADR-025](ADR-025-java-17-baseline.md) | Java 기준선은 17 이다 (Spring Boot 4.1 은 그대로, ADR-010 의 Java 버전 결정을 대체) | 승인됨 | 구현됨 (P1-05, 6ceef51) — Linux·macOS 는 CI 통과(2026-11-23), Windows 미검증 | 2026-11-23 |
| [ADR-026](ADR-026-sqlite-embedded-metadata-store.md) | Metadata 저장소는 두 모드 모두 내장 SQLite 다 (ADR-009 를 대체) | 승인됨 | 구현됨 (P1-06, 39c90e1 (2026-11-23)), P1-07 보강 bb0cd8c (2026-11-23) — macOS arm64 와 Linux x86_64(CI) 실행, 다른 네이티브와 Windows 미검증 | 2026-11-23 |
| [ADR-027](ADR-027-database-provider.md) | 업무 DB Provider: 필드로 만든 URL, 옵션 허용 목록, 고정 속성, `Driver.connect`, 연결마다 읽기 전용 Hikari 풀(Spring 빈 아님), 고정 메시지 | 승인됨 (2026-12-19) | 구현됨 (P1-07, bb0cd8c (2026-11-23)) — MariaDB·PostgreSQL. Oracle 은 P1-10 (a2b6c39 (2026-12-07), ADR-030), MSSQL 은 P1-11 (720bb64 (2026-12-08), ADR-031). 풀 연결의 읽기 제한(결정 5)과 드라이버 메시지 정리(결정 9)는 P1-12a (c1d7884 (2026-12-08)). 조회 경로의 세션 되돌리기와 연결 내보내기(결정 8), 로그 수준(결정 9)은 P1-12b (48fd558 (2026-12-09), ADR-032) | 2026-11-23 |
| [ADR-028](ADR-028-connection-storage.md) | 연결 정보 저장: V2 테이블, 접속 대상에 묶은 비밀번호(AAD b1), 새 비밀번호 없는 수정의 정책(TLS 약화는 재입력), 짧은 쓰기 트랜잭션과 BEGIN 을 지키는 트랜잭션 관리자, 기동 때의 키 보고 | 승인됨 (2026-12-19) | 구현됨 (P1-08b, 1b04434 (2026-12-06)) — 로컬은 macOS arm64, CI 실행 47635943964(Linux) 통과. HTTP API 는 P1-09 (ADR-029). 기동 때의 재암호화(결정 9)는 P1-08c (e8d358a (2026-12-13)) | 2026-11-28 |
| [ADR-029](ADR-029-connection-admin-api.md) | 관리 API 의 연결 리소스: 계약, 오류 코드 22개, PUT 본문의 version, char[] 비밀번호 입력, CORS 쓰기 메서드, Provider 인증 제한 | 승인됨 (2026-12-19) | 구현됨 (P1-09, caf7a72 (2026-12-07)) — 로컬은 macOS arm64, CI 실행 47720014539(Linux) | 2026-12-06 |
| [ADR-030](ADR-030-oracle-provider.md) | Oracle Provider: 서비스 이름 URL, 해석하는 TLS 옵션 sslMode, 드라이버 파일을 막는 고정 속성, 따옴표 없는 사용자 이름, 읽기 전용은 P1-12 의 트랜잭션 | 승인됨 (2026-12-19) | 구현됨 (P1-10 (a2b6c39 (2026-12-07))) — 로컬 macOS arm64 와 로컬 이미지 gvenzl/oracle-free:23-slim. CI 는 P1-10a 코드의 실행 47817723214(Linux, 통합 86 건 통과). 실제 TCPS 서버 미검증. 결정 6 의 쓰기 거부는 P1-12b (48fd558 (2026-12-09), ADR-032) | 2026-12-07 |
| [ADR-031](ADR-031-mssql-provider.md) | SQL Server Provider: 상수 URL 과 고정 속성, 해석하는 TLS 옵션 sslMode(기본 verify-full), SqlPassword 고정, 역슬래시 사용자 이름 거부, 통합 시험 없음 | 승인됨 (2026-12-19) | 구현됨 (P1-11 (720bb64 (2026-12-08))) — 로컬 macOS arm64 의 단위 시험(닫힌 루프백 포트, 가짜 TDS 서버). CI 는 P1-11 코드의 실행 47959311733(Linux, 단위 2310 건 통과). 실제 SQL Server 미검증. TLS 순서 trust < disable 은 P1-12a (c1d7884 (2026-12-08)). 결정 6 의 늘 롤백하는 트랜잭션은 P1-12c (78eb16b (2026-12-11), 단위 시험과 javap 만) | 2026-12-08 |
| [ADR-032](ADR-032-read-only-query-path.md) | 읽기 전용 조회 경로: 콜백 포트, 조회마다 읽기 전용 트랜잭션과 늘 롤백, 실패한 조회 연결의 내보내기, JDK 형식의 값, 잘림 한도 | 승인됨 (2026-12-19) | 구현됨 (P1-12b (48fd558 (2026-12-09))) — MariaDB·PostgreSQL·Oracle 의 내부 경로(HTTP 없음), 로컬 macOS arm64 와 로컬 이미지 세 개. CI 는 P1-12b 코드의 실행 48223312919(모두 성공). SQL Server 의 늘 롤백하는 틀(결정 8, 11)은 P1-12c (78eb16b (2026-12-11)), 실제 서버로 미검증. 실행 전의 SQL 검사, 조회마다의 따옴표 모드 고정, 검사한 DB 종류의 풀에서만 실행하기(결정 12)는 P2-05 (57ab428 (2026-12-24)) | 2026-12-09 |
| [ADR-033](ADR-033-connection-test-write-privilege-warning.md) | 연결 시험의 쓰기 권한 경고: 경고만, 데이터·스키마를 바꾸는 권한, Provider 의 고정 쿼리, 코드와 고정 메시지의 `data.warnings` | 승인됨 (2026-12-19) | 구현됨 (P1-12c (78eb16b (2026-12-11))) — MariaDB·PostgreSQL·Oracle 은 로컬 이미지 세 개의 통합 시험, SQL Server 는 단위 시험만(미검증). CI 는 P1-12c 코드의 실행 48742701194(모두 성공) | 2026-12-09 |
| [ADR-034](ADR-034-startup-configuration-guard.md) | 기동 설정 검사: spring.factories 의 EnvironmentPostProcessor, 운영 소스의 자동 구성 제외 거부, 쓰지 않는 접속 설정 거부, Hikari 허용 목록, desktop 의 바인딩 가드(Tomcat 커넥터 검사 포함) | 승인됨 (2026-12-19) | 구현됨 (P1-12e (4904c35 (2026-12-11))) — 로컬 macOS arm64 의 단위 시험과 통합 시험(실행 JAR 네 건). 리뷰 1회차 REQUEST_CHANGES(A-R1) 뒤 2회차에 서블릿 컨텍스트 매개변수와 풀을 쓰기 전의 다시 보기를 더했다. CI 는 P1-12e 코드의 실행 48787264910(gates·macOS 성공, Windows 는 selftest d11 실패, 원인은 추론, 고침은 P1-12e1 (7ba3e45 (2026-12-12))) | 2026-12-11 |
| [ADR-035](ADR-035-gradle-dependency-verification.md) | Gradle 의존성 검증: Gradle 이 만든 sha256 파일(`runtime/gradle/verification-metadata.xml`), 엄격 모드, 빈 Gradle 홈에서 만든 첫 기록 | 승인됨 (2026-12-19) | 구현됨 (P1-12g (e2a4c3f (2026-12-18))) — macOS arm64 로컬의 빈 Gradle 홈에서 한 번 만들었고(2026-12-18) 그 홈에서 검증을 켠 오프라인 `help spotlessCheck` 와 컴파일 태스크가 통과했다. CI 는 P1-12g 코드의 실행 50290338350 에서 정확한 키로 복원한 Gradle 캐시로 통과했다(「Dependency verification failed」 없음, CI-1). 의존성 캐시가 비고 wrapper 캐시만 복원된 두 실행 51236373268 과 51282989719 도 통과했다(P112G-2 완료, P2-05 에서 적음). 체크섬은 처음 쓸 때 믿기이고 공개 체크섬과 대조하지 않았다(P112G-1). P2-04 (927352a (2026-12-23))가 JSqlParser 5.4 를 더하며 결정 3 의 방법으로 다시 만들었다(구성요소 307 개, 항목 574 개. 더한 항목은 jsqlparser 의 jar 와 POM 둘) | 2026-12-13 |
| [ADR-036](ADR-036-sql-inspector-select-only-rules.md) | SQL 검사기: SELECT 한 문장만 받는 규칙(이유 코드 14 개, 길이 100,000 자, 파싱 제한 5 초), 렉서가 만든 파서용 글(DB 의 주석은 공백, 문자열은 자리표), JSqlParser 5.4, DB 별 금지 함수 | 승인됨 (2026-12-20) | 일부 구현 (P2-04 (927352a (2026-12-23)), P2-05 (57ab428 (2026-12-24)), P2-06a (361b21b (2026-12-25)), P2-06b (b6cd4f6 (2026-12-26)), P2-07a (커밋 전)) — 포트 `SqlInspector`, `adapter-sql` 의 `JSqlParserSqlInspector` 와 경계 검사 `ParserViewGuard`, domain 의 파서용 글 `SqlParserView`. P2-05 가 조회 경로에 연결하고, 세션 따옴표 모드를 조회마다 고정하고, PostgreSQL 의 열 표기(`x.f`)로 부르는 금지 함수도 거부하고, SQL Server 에서는 구분자 없이 숨은 둘째 문장을 막으려고 T-SQL 의 SELECT 하나에 있는 낱말과 모양만 받고(결정 12), 네 DB 모두 숫자에 붙은 낱말과 `SEL` 을 거부하고, 가정과 PostgreSQL 의 금지 목록을 실제 서버와 대조했다(MariaDB·PostgreSQL·Oracle 의 시험 이미지. SQL Server 의 시험은 단위 시험만이고, SQL Server 2022 에서 한 번 확인했다, 결정 11). P2-06a 가 여러 줄이나 탭으로 쓴 글을 한 줄로 쓴 글과 같게 검사하고, 파서가 버리는 마지막 글자와 SQL Server 의 `X'…'` 토큰을 거부하고, P2-06b 가 콜론 바로 뒤의 접두사(`a:X'0A'`)를 거부한다(결정 10, 12). P2-07a 가 주석을 뺀 글을 검사하고 그 글을 실행하게 하고(사람의 결정 Q11), 남은 글 가운데 JDBC 드라이버가 고쳐 쓰거나 다르게 읽는 것을 거부하고, 실행 바로 앞에 드라이버의 답을 한 번 더 본다(결정 13). P2-06b 부터 SQL 정의를 저장할 때도 부른다 | 2026-12-20 |
| [ADR-037](ADR-037-named-parameters-and-binding.md) | 이름 있는 파라미터와 바인딩: `:name` 렉서(DB 종류마다의 따옴표·주석), 발견 사항, IN 목록의 컬렉션 펼침과 상한(1,000 / 2,000), 고정 메시지 | 승인됨 (2026-12-19) | 일부 구현 (P2-03 (dd24487 (2026-12-19)), P2-04 (927352a (2026-12-23)), P2-07a (커밋 전)) — 렉서와 JDBC `?` 변환(domain `com.queryhub.domain.sql`, 렉서의 로컬 단위 시험 242 건, pgjdbc 와 비교하는 차분 시험 5 건 포함. P2-04 가 P2-03 리뷰의 후속을 더했다). P2-07a (커밋 전)가 주석을 공백으로 바꾼 글을 다시 읽어 `?` 로 바꾸고, `?` 에 붙는 이름과 문자열 앞에(Oracle 은 `?` 뒤에도) 공백을 넣고, 네 드라이버의 읽기와 견준다. 저장 때의 거부는 P2-06b (b6cd4f6 (2026-12-26)), 준 값의 검사는 ADR-040, 바인딩은 계획 (P2-07b). 데이터 형식과 검증 규칙은 ADR-038 | 2026-12-19 |
| [ADR-038](ADR-038-sql-definition-domain-rules.md) | 저장하는 SQL 정의의 도메인 규칙: 데이터 형식 아홉과 하나뿐인 읽기, 형식별 검증 규칙, 정해진 걸음 안에 끝나는 자체 정규식 검사기, 정의의 상한, 정의와 SQL 의 일치, 고정 메시지 | 승인됨 (2026-12-25) | 일부 구현 (P2-06a (361b21b (2026-12-25)), P2-06b (b6cd4f6 (2026-12-26))) — domain 의 `com.queryhub.domain.sqldefinition` 과 단위 시험. P2-06b 가 검사하지 않은 값의 길, 정의 하나의 규칙의 글의 상한, 실패의 분류를 더했고 저장 유스케이스가 쓴다. 부를 때 준 값에 쓰는 것은 ADR-040 이다 | 2026-12-25 |
| [ADR-039](ADR-039-sql-definition-storage.md) | SQL 정의의 저장: V3 테이블 셋, 공개하는 저장과 트리거가 지키는 불변 버전, 저장할 때의 검사의 차례, 쓰이는 연결의 409, 규칙의 JSON, 망가진 행 | 승인됨 (2026-12-25) | 일부 구현 (P2-06b (b6cd4f6 (2026-12-26)), P2-07a (커밋 전)) — V3, `JdbcSqlDefinitionRepository`, `SqlDefinitionCatalog`, `CONNECTION_IN_USE`. HTTP 엔드포인트는 계획 (P2-08) | 2026-12-25 |
| [ADR-040](ADR-040-parameter-values-and-binding.md) | 파라미터의 값과 바인딩: 받는 다섯 모양(수는 글로), 검사의 순서와 한 호출의 131,072 자, 빠진 값과 null, DB 가 그대로 담지 못하는 값의 거부, 까닭 13 개, 값을 보이지 않는 예외 | 승인됨 (2026-12-27) | 일부 구현 (P2-07a (커밋 전)) — 값의 검사(`ParameterResolver`)와 단위 시험. 부르는 유스케이스는 아직 없고, 값을 묶는 것은 계획 (P2-07b) | 2026-12-27 |

ADR-036 은 사람의 결정 R1·R9·R10(2026-12-19, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-16)과 P2-04 의 Q1·Q2·Q3(2026-12-20, AR-17. Q3 은 첫 코드 리뷰 뒤에 물었다), P2-05 의 세션 따옴표 모드(2026-12-23, AR-18)이고, 규칙의 순서, 목록, 파서용 글의 세부는 P2-04 와 P2-05 의 구현 세부다. ADR-037 은 사람의 결정 R2·R3(2026-12-19, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-16)이고, 렉서의 세부 규칙은 P2-03 의 구현 세부다. ADR-038 은 사람의 결정 R3·R4·R5·R8(2026-12-19, AR-16)과 P2-06 의 Q3·Q4·Q5(2026-12-24, 2026-12-25, AR-19)이고, 글의 문법, 단위, 상태의 상한은 P2-06a 의 구현 세부다. ADR-039 는 사람의 결정 R3·R5·R7·R8·R9(2026-12-19, AR-16)와 P2-06 의 Q1·Q2·Q6(2026-12-24, 2026-12-25, AR-19)이고, 스키마의 모양, 트리거, 검사의 차례는 P2-06b 의 Queen 의 정함과 구현 세부다. ADR-040 은 사람의 결정 R3·R4·R5(2026-12-19, AR-16), P2-06 의 Q3·Q5(AR-19)와 P2-07 의 Q8·Q9·Q10(2026-12-27, AR-20)이고, 받는 모양, 검사의 순서, 글자의 상한은 P2-07a 의 구현 세부다.

ADR-015, ADR-018, ADR-020, ADR-022, ADR-023, ADR-024, ADR-027, ADR-028, ADR-029, ADR-030, ADR-031, ADR-032, ADR-033, ADR-034, ADR-035 는 제안이었고 2026-12-19 에 사람이 승인했다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-15, ADR-022 는 결정 8 을 고친 뒤). 지금 제안인 ADR 은 없다. ADR-009, ADR-011, ADR-017 은 2026-11-23 에 ADR-026 이 대체했다.

## 템플릿

새 ADR 은 다음 번호로 `ADR-NNN-<english-slug>.md` 파일을 만들고 위 목록에 한 줄을 더한다. 첫 줄은 제목 줄 `# ADR-NNN 제목` 하나이고, 그 아래는 다음과 같다.

```markdown
- 상태: 승인됨 | 제안 | 대체됨(ADR-nnn) | 폐기
- 날짜: YYYY-MM-DD
- 구현: 구현됨 (P0-x, 커밋) | 일부 구현 | 계획 (Phase n)

## 맥락
결정이 필요했던 상황과 제약.

## 결정
정한 것. 코드가 있으면 저장소 상대 경로와 심볼을 적는다.

## 결과
좋아지는 점, 치르는 값, 남은 문제(BACKLOG ID).

## 근거
사용자 결정의 문구와 날짜, 또는 승인된 설계의 절. 제안이면 누가 어느 단계에서 정했는지.
```
