# QueryHub 데이터베이스 지원

두 종류의 DB 를 다룬다. 둘은 서로 다른 것이다.

- **Metadata 저장소**는 QueryHub 자신의 설정과 정의를 두는 내부 저장소다. P1-06 부터 두 모드 모두 **내장 SQLite** 다([ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md)). 사용자가 따로 설치하거나 접속할 DB 가 없다. P1-05 까지는 외부 MariaDB 였다([ADR-009](ADR/ADR-009-mariadb-metadata-db.md), 대체됨).
- **업무 DB** 는 API 가 조회하는 DW·운영 DB 다(MSSQL, Oracle, MariaDB, PostgreSQL). DB Provider 로 붙인다. P1-07 부터 MariaDB·PostgreSQL Provider 의 연결 시험과 읽기 전용 풀이 구현됐다([ADR-027](ADR/ADR-027-database-provider.md)). P1-10 (a2b6c39 (2026-12-07))이 Oracle Provider 를 더했다([ADR-030](ADR/ADR-030-oracle-provider.md)). P1-11 (720bb64 (2026-12-08))이 SQL Server Provider 를 더했다([ADR-031](ADR/ADR-031-mssql-provider.md), 통합 시험 없음). **MariaDB 는 업무 DB 로서 지원한다.** metadata 저장소 선택지로만 남기지 않았다(사용자 결정 2026-11-23 「3. 권장하는 반식으로 진행」).

테이블은 [ERD.md](ERD.md), 데이터 디렉터리·설정·백업은 [DEPLOYMENT.md](DEPLOYMENT.md), 파일 규칙의 보안 측면은 [SECURITY.md](SECURITY.md)에 있다.

## Metadata 저장소: 내장 SQLite (구현됨, P1-06)

결정: 두 모드 모두 내장 SQLite([ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md)). 접근은 Spring JDBC([ADR-007](ADR/ADR-007-spring-jdbc-metadata.md)).

| 항목 | 내용 | 근거 |
|---|---|---|
| 드라이버 | `org.xerial:sqlite-jdbc` **3.53.4.0**. Spring Boot 4.1.2 BOM 이 관리한다(카탈로그 항목에 버전이 없고 덮어쓰지 않는다). `runtime/adapter-metadata` 의 `runtimeOnly`. 운영 코드는 `org.sqlite` 클래스를 참조하지 않는다(ArchUnit R6) | `runtime/gradle/libs.versions.toml` 의 `sqlite-jdbc`, `runtime/adapter-metadata/build.gradle` |
| 라이선스 | sqlite-jdbc 는 **Apache License 2.0**(POM 의 `<licenses>`, 매니페스트 `Bundle-License`, JAR 안의 `META-INF/maven/org.xerial/sqlite-jdbc/LICENSE`). 원래 Zentus 코드의 `LICENSE.zentus` 도 들어 있다. 번들된 SQLite 라이브러리는 **public domain** 이다(JAR 에 따로 SQLite 라이선스 파일은 없다) | 내려받은 POM 과 JAR (P1-06 개발 기록) |
| 크기 | JAR 12,002,370 바이트(약 12.0 MB). 실행 JAR 의 `BOOT-INF/lib/sqlite-jdbc-3.53.4.0.jar` 로 들어간다. `mariadb-java-client`(793,387 바이트)와 `flyway-mysql`(29,694 바이트)이 빠져 실행 JAR 은 약 11.2 MB 커졌다(P1-06 의 빌드에서 40,215,981 바이트) | 같다 |
| 전이 의존성 | 없다. POM 의 `slf4j-api` 는 optional 이라 해석되지 않는다. 클래스패스의 외부 모듈 변화는 sqlite-jdbc 추가와 `flyway-mysql`·`mariadb-java-client`(통합 테스트는 Testcontainers 와 그 의존성까지) 제거뿐이다 | `:app:dependencies` 전후 비교 |
| SQLite 버전 | sqlite-jdbc 3.53.4.0 에 번들된 SQLite 3.53.x. STRICT 테이블(3.37 이상)과 UPSERT(3.24 이상)를 쓴다 | `V1__create_app_setting.sql` |
| Flyway | `flyway-core` 12.4.0 이 SQLite 지원(`org/flywaydb/core/internal/database/sqlite/`, 플러그인 등록 `SQLiteDatabaseType`)을 담고 있어 Flyway 모듈을 더하지 않았다 | `flyway-core-12.4.0.jar` |
| 파일 | `<data-dir>/queryhub.db` 와 `-wal`, `-shm`(롤백 저널 `-journal` 은 새 DB 나 롤백 모드 사본을 처음 WAL 로 바꿀 때만 잠깐 생긴다). 데이터 디렉터리는 `QUERYHUB_DATA_DIR` 이고 필수다. 로컬 디스크만 쓴다 | [DEPLOYMENT.md](DEPLOYMENT.md) 「데이터 디렉터리」 |
| 풀 | HikariCP, 풀 이름 `queryhub-metadata`, `maximum-pool-size: 4`(운영자가 바꿀 수 있다), 연결 제한 10 초(`connection-timeout: 10000`) | `runtime/app/src/main/resources/application.yml` |
| 동시 쓰기 | 한 번에 쓰기 하나(SQLite). WAL 이라 읽기는 쓰기와 함께 돈다. `transaction_mode=IMMEDIATE` 가 트랜잭션 시작 때 쓰기 잠금을 잡고, 다른 쓰기는 `busy_timeout` 5 초 동안 기다린다. 5 초 넘게 막히면 그 쓰기는 `DataAccessException`(`SQLITE_BUSY`)으로 실패한다. `IMMEDIATE` 에서는 읽기 전용 트랜잭션도 쓰기 잠금을 잡는다(P106-6) | 단위 시험 `SqliteAppSettingRepositoryTest` (8 스레드 × 50 쓰기, 1 초·5 초 넘는 잠금) |
| 권한과 전송 | 계정, 비밀번호, 네트워크 연결이 없다. 저장소를 지키는 것은 데이터 디렉터리와 파일의 권한이다(unix 0700/0600) | [SECURITY.md](SECURITY.md) 「Metadata 저장소 파일」 |

### JDBC URL 과 연결 설정 (구현됨, P1-06)

런타임이 URL 을 만든다(`runtime/adapter-metadata/src/main/java/com/queryhub/adapter/metadata/store/StoreLayout.java` 의 `URL_OPTIONS` 와, P1-07 부터 그 밖에서 붙이는 `open_mode=2`). 운영자가 URL 을 주는 설정은 없다. `open_mode=2` 는 읽기·쓰기이고 만들기가 없다. 파일은 런타임이 늘 먼저 만들므로, 실행 중에 사라진 `queryhub.db` 를 다음 새 연결이 빈 DB 로 만들지 않고 실패한다(P1-06 리뷰 N5).

```
jdbc:sqlite:<절대 경로>/queryhub.db?journal_mode=WAL&synchronous=FULL&foreign_keys=true&busy_timeout=5000&transaction_mode=IMMEDIATE&open_mode=2
```

- 기동할 때 부트스트랩 연결과, Flyway 전과 뒤에 최대 풀 크기만큼 동시에 빌린 풀 연결에서 `PRAGMA journal_mode` = `wal`, `foreign_keys` = 1, `synchronous` = 2(FULL), `busy_timeout` = 5000 을 확인한다. 하나라도 다르면 포트를 열기 전에 기동을 거부한다. `spring.datasource.hikari.connection-init-sql` 로 바꾼 값도 이 확인이 잡는다.
- `spring.datasource.hikari.data-source-properties` 에 `journal_mode`, `synchronous`, `foreign_keys`, `busy_timeout`, `transaction_mode`, `open_mode`(P1-07. sqlite-jdbc 는 연결 속성을 URL 보다 앞세운다)가 있으면(대소문자, `-`, `.` 무시) 이름만으로 거부한다. 메시지는 이 여섯 이름을 `StorePragmas.MANAGED_KEYS` 에서 만들어 든다.
- 데이터 디렉터리 경로에 `?` 가 있으면 거부한다(sqlite-jdbc 는 파일 이름의 `?` 뒤를 URL 옵션으로 읽는다).

### 기동 동작 (구현됨, P1-06)

- 순서는 [ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) 결정 10 이다. 데이터 디렉터리 설정과 규칙(Windows UNC 경로는 아무것도 만들기 전에 거부), 네트워크 파일 시스템, 잠금, 네이티브 디렉터리, DB 파일 머리글(빈 DB 옆에 데이터가 든 `-wal`·`-journal` 이 있으면 거부), **읽기 전용 연결**의 `quick_check`, PRAGMA 를 확인한 뒤 Flyway 가 마이그레이션(지금은 V1 `app_setting`)을 적용한다. 풀 연결마다 연 파일(`PRAGMA database_list`)이 검사한 `queryhub.db` 인지와 PRAGMA 를 Flyway 전과 뒤에 확인한다. `spring.flyway.enabled=false` 여도 앞의 검사와 풀 연결 확인은 돈다(단위 시험 `MetadataStartupFailureTest` 가 나쁜 저장소와 약해진 PRAGMA 로 확인한다). 거부할 때 파일을 바꾸지 않는 범위는 [DEPLOYMENT.md](DEPLOYMENT.md) 「권한과 거부」에 있다.
- 실패는 모두 웹 서버가 포트를 열기 전에 일어나고(`spring.main.lazy-initialization=true` 여도 같다) 종료 코드는 1 이다. 메시지는 한국어로 설정 이름과 경로, 고치는 법을 말한다.
- 새 데이터 디렉터리에서는 디렉터리(0700), `native/`(0700), `queryhub.db`(0600)를 만들고 V1 과 V2 를 적용한다(V2 는 P1-08b(1b04434 (2026-12-06))의 `database_connection`·`database_connection_option`, [ERD.md](ERD.md)). V1 만 있는 저장소는 다음 시작에서 V2 만 적용하고 기존 행을 그대로 둔다(통합 시험). 다음 시작은 같은 파일(같은 inode)을 다시 쓰고 마이그레이션을 다시 적용하지 않는다.
- 트랜잭션(P1-08b): 연결 정보의 읽기는 자동 커밋 문장 하나, 쓰기는 짧은 `BEGIN IMMEDIATE` 트랜잭션 하나다. 다른 쓰기가 잠금을 5 초(`busy_timeout`) 넘게 쥐면 쓰기는 `STORE_BUSY` 로 끝난다(측정 약 5.2–5.3 초). 열린 연결의 `setReadOnly(true)` 는 sqlite-jdbc 에서 `SQLException` 이라 읽기 전용 트랜잭션을 쓰지 않는다. sqlite-jdbc 3.53.4.0 은 BEGIN 이 실패해도 자동 커밋 표시를 되돌리지 않으므로 앱의 트랜잭션 관리자는 BEGIN 을 지키는 것 하나뿐이다([ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) 결정 15, [ADR-028](ADR/ADR-028-connection-storage.md) 결정 5).
- `GET /actuator/health` 는 저장소 상태(`db`)를 포함한다([API_SPECIFICATION.md](API_SPECIFICATION.md)).

### 네이티브 라이브러리 (구현됨, P1-06)

sqlite-jdbc 는 SQLite C 라이브러리를 JAR 안에 OS·아키텍처별로 담고, 첫 연결 때 맞는 것을 파일로 풀어 불러온다(JVM 마다 한 번). 그래서 닫힌 사내망의 장비도 실행 JAR 하나만 받으면 된다.

- 푸는 곳: 런타임이 JVM 시스템 속성 `org.sqlite.tmpdir` 을 `<data-dir>/native`(0700)로 정한다. 기본값인 `java.io.tmpdir` 에는 풀지 않는다. 파일 이름은 `sqlite-<버전>-<uuid>-libsqlitejdbc.<확장자>` 와 `.lck` 다. 옮기려면 `QUERYHUB_SQLITE_NATIVE_DIR`([DEPLOYMENT.md](DEPLOYMENT.md) 「SQLite 네이티브 라이브러리 디렉터리」).
- 불러오지 못하면(원인 사슬의 `UnsatisfiedLinkError` 나 `NativeLibraryNotFoundException`) 포트를 열기 전에 기동을 거부하고, 메시지는 `os.name`/`os.arch`, 네이티브 디렉터리, `QUERYHUB_SQLITE_NATIVE_DIR`(`queryhub.sqlite.native-dir`), 원인 후보(`noexec` 마운트, Windows 백신, 이 플랫폼의 네이티브 없음)를 말한다. 이 메시지를 만드는 분류기는 단위 시험만 있다. 실제 `noexec` 마운트와 Windows 백신은 재현하지 않았다.
- 들어 있는 네이티브는 **20개**다(P1-06 에서 내려받은 JAR 의 `unzip -l`, 경로 `org/sqlite/native/<OS>/<arch>/`). 실행해 본 것은 **Mac/aarch64**(로컬, macOS arm64)와 **Linux/x86_64**(CI 의 `gates (ubuntu-24.04)` 작업, 2026-11-23, P1-06 코드) 둘이다. 나머지 18개는 모두 **미검증**이다(PLAT-1, [BACKLOG.md](BACKLOG.md) P106-3). `Linux-Android` 네이티브는 이 JAR 에 없다.

| OS | 아키텍처 | 파일 | 바이트 | 상태 |
|---|---|---|---|---|
| Mac | aarch64 | `libsqlitejdbc.dylib` | 1,124,176 | 실행함 (P1-06 단위·통합·실행 JAR 자식 프로세스 시험, Queen 의 desktop 수동 확인) |
| Mac | x86_64 | `libsqlitejdbc.dylib` | 1,288,092 | 미검증 (PLAT-1) |
| Linux | aarch64 | `libsqlitejdbc.so` | 1,113,360 | 미검증 (PLAT-1) |
| Linux | arm | `libsqlitejdbc.so` | 994,056 | 미검증 (PLAT-1) |
| Linux | armv6 | `libsqlitejdbc.so` | 985,884 | 미검증 (PLAT-1) |
| Linux | armv7 | `libsqlitejdbc.so` | 981,784 | 미검증 (PLAT-1) |
| Linux | ppc64 | `libsqlitejdbc.so` | 1,330,224 | 미검증 (PLAT-1) |
| Linux | riscv64 | `libsqlitejdbc.so` | 776,872 | 미검증 (PLAT-1) |
| Linux | x86 | `libsqlitejdbc.so` | 985,112 | 미검증 (PLAT-1) |
| Linux | x86_64 | `libsqlitejdbc.so` | 1,097,664 | CI 에서 실행함 (`gates (ubuntu-24.04)` 작업의 단위·통합 시험, 2026-11-23) |
| Linux-Musl | aarch64 | `libsqlitejdbc.so` | 1,117,208 | 미검증 (PLAT-1) |
| Linux-Musl | x86 | `libsqlitejdbc.so` | 1,091,960 | 미검증 (PLAT-1) |
| Linux-Musl | x86_64 | `libsqlitejdbc.so` | 1,104,256 | 미검증 (PLAT-1) |
| FreeBSD | aarch64 | `libsqlitejdbc.so` | 1,220,120 | 미검증 (PLAT-1) |
| FreeBSD | x86 | `libsqlitejdbc.so` | 976,996 | 미검증 (PLAT-1) |
| FreeBSD | x86_64 | `libsqlitejdbc.so` | 1,081,280 | 미검증 (PLAT-1) |
| Windows | aarch64 | `sqlitejdbc.dll` | 1,125,376 | 미검증 (PLAT-1) |
| Windows | armv7 | `sqlitejdbc.dll` | 832,000 | 미검증 (PLAT-1) |
| Windows | x86 | `sqlitejdbc.dll` | 953,856 | 미검증 (PLAT-1) |
| Windows | x86_64 | `sqlitejdbc.dll` | 1,014,784 | 미검증 (PLAT-1) |

- 이 표에 없는 OS·아키텍처에서는 런타임이 기동하지 않는다(위 메시지). 사용자의 세 플랫폼(macOS, Linux, Windows) 가운데 Windows 에서는 실행해 보지 않았다(CI 의 Windows 작업에는 Java 단계가 없다). Linux 는 CI 의 시험만 돌았다.
- Windows 에서는 불러온 DLL 이 열려 있는 동안 그 파일과 디렉터리를 지울 수 없다(미검증).

## 업무 DB (P1-07: MariaDB·PostgreSQL 구현됨, P1-10 (a2b6c39 (2026-12-07)): Oracle 구현됨, P1-11 (720bb64 (2026-12-08)): SQL Server 구현됨)

결정은 [ADR-027](ADR/ADR-027-database-provider.md)(제안)이다. P1-07 은 연결 시험과 연결마다 읽기 전용 풀까지다. P1-08a 는 P1-07 리뷰 후속(옵션 값의 허용 목록, pgjdbc 의 클라이언트 인증서, 통합 시험의 Ryuk)이다. 연결 정보 저장(`database_connection`, 암호화한 비밀번호)은 P1-08b, 관리 API 는 P1-09, Oracle 은 P1-10 (a2b6c39 (2026-12-07), [ADR-030](ADR/ADR-030-oracle-provider.md)), SQL Server 는 P1-11 (720bb64 (2026-12-08), [ADR-031](ADR/ADR-031-mssql-provider.md)), SELECT·타입 변환·네 DB 의 쓰기 거부·쓰기 권한 경고는 P1-12 다.

### 드라이버 (P1-07, P1-10, P1-11 에서 해석한 JAR)

| 드라이버 | 버전 | JAR 바이트 | 라이선스 | 출처 |
|---|---|---|---|---|
| MariaDB Connector/J `org.mariadb.jdbc:mariadb-java-client` | 3.5.11 ([ADR-018](ADR/ADR-018-mariadb-connector-j-override.md) 의 덮어쓰기) | 793,387 | LGPL-2.1-or-later | POM 의 `<licenses>` |
| pgjdbc `org.postgresql:postgresql` | 42.7.14 (Boot BOM 관리) | 1,221,004 | BSD-2-Clause | 매니페스트 `Bundle-License`, JAR 안의 `META-INF/LICENSE`(PostgreSQL Global Development Group) |
| pgjdbc 의 의존성 `org.checkerframework:checker-qual` | 3.55.1 | 241,885 | MIT | POM |
| pgjdbc JAR 안에 셰이드된 `com.ongres.scram` 의 scram-client·scram-common 3.2, `com.ongres.stringprep` 의 saslprep·stringprep 2.2 | pgjdbc JAR 안 | (pgjdbc 에 포함) | 네 파일 모두 BSD 2-조항 문구(Copyright OnGres, Inc. 2017 은 scram, 2019 는 stringprep) | JAR 안의 `META-INF/licenses/<그룹>/<이름>-<버전>/META-INF/LICENSE`. 캐시의 JAR 을 읽기만 해서 확인했다(P1-07) |
| Oracle JDBC thin `com.oracle.database.jdbc:ojdbc17` (P1-10 (a2b6c39 (2026-12-07))) | 23.26.3.0.0 (Boot BOM 관리, 카탈로그 항목에 버전 없음) | 7,781,120 | Oracle Free Use Terms and Conditions (FUTC). 오픈 소스 라이선스가 아니다 | POM 의 `<licenses>`(https://www.oracle.com/downloads/licenses/oracle-free-license.html), JAR 안의 `META-INF/license.txt` |
| Microsoft JDBC Driver for SQL Server `com.microsoft.sqlserver:mssql-jdbc` (P1-11 (720bb64 (2026-12-08))) | 13.4.0.jre11 (Boot BOM 관리, 카탈로그 항목에 버전 없음) | 1,547,706 | MIT | POM 의 `<licenses>`(MIT License), 매니페스트 `Bundle-License`. JAR 안에 라이선스 글 파일은 없다 |

- SHA-256: `mariadb-java-client-3.5.11.jar` 42604178b9e57ec08ee0035079961516f086e455d0141f0b22c6eff29fb2fff4, `postgresql-42.7.14.jar` 73914527305a40cce504b0d3d90b23caf565136912d607ae8ae7c5895512332c, `checker-qual-3.55.1.jar` 857658c8bdcbff794949a8d9922f88d63ee3751c203c7cd7d21ea97f9e745288, `ojdbc17-23.26.3.0.0.jar` 17ad1c2d5242432cc4db9e2a7f67762bc8a4086cbcb3cd81f6ffaa2a510c41d8(P1-10), `testcontainers-oracle-free-2.0.5.jar` 5f26ce776446f48427fedd27b5d6357da0de3450f67295fa89872ef1c9ed1fea(P1-10).
- 내려받기: 사람의 결정(2026-11-23)에 따라 PostgreSQL 드라이버와 Testcontainers PostgreSQL 모듈만 받았다(repo.maven.apache.org): `postgresql-42.7.14` 의 JAR·POM, `checker-qual-3.55.1` 의 JAR·`.module`·POM, `testcontainers-postgresql-2.0.5` 의 JAR(14,864 바이트)·POM. Connector/J 3.5.11, HikariCP 7.0.2, 나머지 Testcontainers 2.0.5 모듈은 이미 Gradle 캐시에 있었다. Gradle 의존성 검증은 없다(CI-2, P1-12).
- 내려받기 (P1-10 (a2b6c39 (2026-12-07))): 사람의 결정(2026-12-07) Q1 「ojdbc17 + Testcontainers 모듈 (권장)」([REQUIREMENTS.md](REQUIREMENTS.md) AR-6)에 따라 두 아티팩트만 받았다. Gradle 캐시에 새로 생긴 파일은 정확히 아래 넷이다(앞뒤 목록 비교). 출처는 네 파일 모두 Maven Central(repo.maven.apache.org, `runtime/settings.gradle` 의 유일한 저장소)이고, 네 파일의 SHA-1 은 Maven Central 의 `.sha1` 과 같다. 라이선스는 각 POM 의 `<licenses>` 이고 POM 파일도 그 아티팩트의 라이선스를 따른다. 이미지는 받지 않았다(`docker pull` 없음, 아래 「시험한 이미지와 메모리」).
  - `ojdbc17-23.26.3.0.0.jar`: 7,781,120 바이트, SHA-256 17ad1c2d5242432cc4db9e2a7f67762bc8a4086cbcb3cd81f6ffaa2a510c41d8, 라이선스 Oracle FUTC, 출처 Maven Central.
  - `ojdbc17-23.26.3.0.0.pom`: 1,463 바이트, SHA-256 26e41e2c41a8aee5a6c44aad515a02a8b751a7012adf7310b36de2873219e86e, 라이선스 Oracle FUTC, 출처 Maven Central. 부모와 의존성이 없다.
  - `testcontainers-oracle-free-2.0.5.jar`: 8,177 바이트, SHA-256 5f26ce776446f48427fedd27b5d6357da0de3450f67295fa89872ef1c9ed1fea, 라이선스 MIT, 출처 Maven Central.
  - `testcontainers-oracle-free-2.0.5.pom`: 1,559 바이트, SHA-256 6676d6f07c565adf1ecb204a16ee46f3c83ef6d67df4117bacaa4d1d4f78fc5c, 라이선스 MIT, 출처 Maven Central. `testcontainers-jdbc` 2.0.5 에 의존하고 그 그래프는 이미 캐시에 있었다.
- 내려받기 (P1-11 (720bb64 (2026-12-08))): 사람의 결정(2026-12-07) (a) 「JAR+POM 두 개만 (권장)」([REQUIREMENTS.md](REQUIREMENTS.md) AR-7)에 따라 `com.microsoft.sqlserver:mssql-jdbc:13.4.0.jre11` 의 JAR 과 POM 만 Gradle 의 온라인 실행 한 번(2026-12-07)으로 받았다. Gradle 캐시에 새로 생긴 파일은 정확히 아래 둘이다(앞뒤 목록 비교 544 → 546, `--info` 로그의 `Downloading` 줄 둘). 출처는 둘 다 Maven Central(repo.maven.apache.org)이다. POM 이 적은 `<repositories>` 항목(sqlclientdrivers.pkgs.visualstudio.com)은 Gradle 이 쓰지 않고 요청도 없었다. Maven Central 의 `.sha1` 대조는 동의 범위 밖의 요청이라 하지 않았다(P1-10 과 다르다). Gradle 이 기록한 SHA-1 은 두 파일 모두 캐시 디렉터리 이름과 맞는다.
  - `mssql-jdbc-13.4.0.jre11.jar`: 1,547,706 바이트, SHA-256 e36f5237c1267983e5b88dc2169f6b9d7e50eceec6dc1ca31018e3877e14af66, 라이선스 MIT, 출처 Maven Central. 서명된 JAR(`META-INF/MSFTSIG.SF`·`.RSA`)이고 클래스 458 개가 모두 major 55(Java 11)이며 `META-INF/versions/` 가 없다.
  - `mssql-jdbc-13.4.0.jre11.pom`: 25,921 바이트, SHA-256 50a3aefd261ca3ea7e2cc451370247d59f55766926e5149fbbc4b650b04ab1aa, 라이선스 MIT, 출처 Maven Central. 부모 POM 과 `<dependencyManagement>` 가 없다. 의존성은 선택(compile + optional: azure-security-keyvault-keys, azure-identity, antlr4-runtime, gson, bcprov·bcpkix), provided(osgi), test 뿐이라 `:provider-mssql` 의 `runtimeClasspath` 에 전이 모듈이 없다(`--offline` 해석).
- 클래스패스: `:app` 의 `runtimeClasspath` 는 68 에서 71 모듈(두 드라이버와 checker-qual), `integrationTestRuntimeClasspath` 는 103 에서 122 모듈이다. 실행 JAR 의 `BOOT-INF/lib` 에 두 드라이버 JAR 이 들어가고 `BootJarClassVersionIntegrationTest` 가 확인한다. P1-10 (a2b6c39 (2026-12-07)): `runtimeClasspath` 는 71 에서 72 모듈(ojdbc17), `integrationTestRuntimeClasspath` 는 122 에서 124 모듈(ojdbc17, testcontainers-oracle-free)이다(caf7a72 와 P1-10 트리에서 `:app:dependencies --offline` 의 외부 모듈을 셌다). 실행 JAR 에는 `ojdbc17-23.26.3.0.0.jar` 와 `provider-oracle` 모듈 JAR 이 들어가고 같은 시험이 확인한다. ojdbc17 의 클래스 2,835 개는 모두 major 61 이하이고 `META-INF/versions/` 가 없다. 매니페스트의 `Class-Path: oraclepki.jar` 는 받지 않은 JAR 이라 어느 클래스패스에도 없다(JVM 은 없는 항목을 무시하고, 실행 JAR 은 중첩 JAR 의 `Class-Path` 를 보지 않는다). `orai18n.jar` 도 없다(P110-2).
- 설치본의 라이선스 고지(LGPL 드라이버, Oracle FUTC, BSD·MIT 고지 파일)는 Phase 8 에서 정한다.

### 연결 동작 (구현됨, P1-07, P1-08a, Oracle 은 P1-10 (a2b6c39 (2026-12-07)))

| | MariaDB | PostgreSQL | Oracle (P1-10 (a2b6c39 (2026-12-07)), [ADR-030](ADR/ADR-030-oracle-provider.md)) | SQL Server (P1-11 (720bb64 (2026-12-08)), [ADR-031](ADR/ADR-031-mssql-provider.md)) |
|---|---|---|---|---|
| URL (필드로 만든다) | `jdbc:mariadb://<호스트>:<포트>/<DB>` | `jdbc:postgresql://<호스트>:<포트>/<DB>` | `databaseName` 은 서비스 이름이다. sslMode 없음·disable: `jdbc:oracle:thin:@//<호스트>:<포트>/<서비스>`, verify-ca·verify-full: `jdbc:oracle:thin:@tcps://<호스트>:<포트>/<서비스>`. SID·TNS 별칭은 만들지 않는다 | 상수 `jdbc:sqlserver://` 하나. 호스트·포트·DB 는 고정 속성 `serverName`(IPv6 는 대괄호 없이)·`portNumber`·`databaseName` 으로 주고 속성이 URL 값을 이긴다. URL 의 `;키=값` 은 만들지 않는다 |
| 받는 옵션 | `sslMode` 하나. 값은 `disable`, `trust`, `verify-ca`, `verify-full` 가운데 하나(P1-08a, 아래 「옵션 값」) | `sslmode` 하나. 값은 `disable`, `allow`, `prefer`, `require`, `verify-ca`, `verify-full` 가운데 하나(P1-08a) | `sslMode` 하나. 값은 `disable`, `verify-ca`, `verify-full` 가운데 하나(P1-10 의 사람의 결정 Q2). 드라이버 속성이 아니라 Provider 가 URL 과 고정 속성을 고르는 데 쓰고 드라이버에 넘기지 않는다(`interpretedOptions()`) | `sslMode` 하나. 값은 `disable`, `trust`, `verify-full`, `strict` 가운데 하나(P1-11 의 사람의 결정 (b)). Provider 가 해석해 `encrypt`·`trustServerCertificate` 로 바꾸고 `sslMode` 자체는 드라이버에 넘기지 않는다 |
| 고정 속성 (옵션보다 이긴다) | `connectTimeout`·`socketTimeout`(밀리초, connectTimeout), `allowLocalInfile=false`, `readOnlyPropagatesToServer=true`, `permitRedirect=false`, `restrictedAuth`(P1-09, TLS 모드마다, 아래 「인증 방식의 제한」) | `connectTimeout`·`socketTimeout`(초, 올림, connectTimeout), `loginTimeout`(connectTimeout + 3 초), `readOnlyMode=always`, `sslcert=""`·`sslkey=""`(P1-08a: 클라이언트 인증서·키 파일을 어떤 sslmode 에서도 읽지 않는다, 단위 시험), `requireAuth`(P1-09, TLS 모드마다, 아래 「인증 방식의 제한」) | `oracle.net.CONNECT_TIMEOUT`·`oracle.jdbc.ReadTimeout`(밀리초, connectTimeout), `oracle.jdbc.fanEnabled=false`, `oracle.jdbc.config.file=""`(TNS 관리 디렉터리의 ojdbc.properties 를 읽지 않는다, 통합 시험), `oracle.jdbc.diagnostic.enableDiagnoseFirstFailure=false`, `oracle.jdbc.allowedLogonVersion=12`, TCPS 모드만 `oracle.net.ssl_server_dn_match`(verify-full true, verify-ca false)·`oracle.net.ssl_allow_weak_dn_match=false`. `oracle.net.tns_admin` 은 고정하지 않는다(빈 값은 일반 TCP 를 드라이버 오류 17869 로 깬다) | `loginTimeout`(초, 올림)·`socketTimeout`(밀리초, connectTimeout), `encrypt`·`trustServerCertificate`(모드마다), `integratedSecurity=false`, `authenticationScheme=NativeAuthentication`, `authentication=SqlPassword`(Q-A1), `columnEncryptionSetting=Disabled`, `applicationIntent=ReadWrite`, `multiSubnetFailover=false`, `connectRetryCount=0`(드라이버 기본값 1), `applicationName=QueryHub` |
| 읽기 전용 (통합 시험) | 풀 연결의 INSERT 가 SQLState 25006 으로 거부된다. `readOnlyPropagatesToServer` 가 없으면 성공했다 | 풀 연결의 INSERT 가 25006 으로 거부된다. pgjdbc 기본값 `transaction` 에서는 성공했다 | 풀 연결의 INSERT 가 **받아들여진다**(ojdbc17 의 `setReadOnly` 는 클라이언트 표시뿐). autoCommit 을 끄고 `SET TRANSACTION READ ONLY` 하면 INSERT 가 ORA-01456 으로 거부되고, autoCommit 이 켜져 있으면 받아들여진다. 적용은 P1-12b(P1-10 의 사람의 결정 Q3, P110-1) | 통합 시험 없음. `setReadOnly` 는 아무것도 하지 않는다(javap, `isReadOnly()` 는 언제나 false). `SET TRANSACTION READ ONLY` 가 없다. 방식은 늘 롤백하는 트랜잭션(P1-12 의 사람의 결정 Q2, 2026-12-08)이고 적용은 P1-12c(P111-2) |
| 실패 분류 | 1049·1044 → `DATABASE_NOT_FOUND`(1044 는 권한 없음일 수도 있어 메시지가 두 원인을 말한다, P107-10), 1045 → `AUTHENTICATION_FAILED`, 나머지는 표준 분류 | 표준 SQLState 분류 | 오류 코드 표가 먼저(원인 사슬 16 단계): 1017·1005 → `AUTHENTICATION_FAILED`, 12514 → `DATABASE_NOT_FOUND`, 12541·12543·12545 → `UNREACHABLE`, 12170·12535 → `TIMEOUT`, 28000·28001·1045 → `CONNECTION_FAILED`(P110-5), 17002 는 접속 실패 원인이 있고 SSLException 이 없을 때만 `UNREACHABLE`. 나머지는 표준 분류. 실제 서버에서 1017(72000), 12514(08006), 28000(99999)을 봤다 | 오류 코드 표가 먼저(원인 사슬 16 단계): 18456 → `AUTHENTICATION_FAILED`, 4060 → `DATABASE_NOT_FOUND`, 18470·18486·18487·18488 → `CONNECTION_FAILED`, 나머지는 표준 분류. 가짜 TDS 서버의 ERROR 토큰 18456·4060·18488 은 SQLState S0001, 원인 없는 `SQLServerException` 이었다 |
| 그 밖에 확인한 것 | 서버가 LOCAL INFILE 을 허용해도(`--local-infile=1`) `LOAD DATA LOCAL INFILE` 이 실패하고 표가 비어 있다 | `.pgpass`·`pg_service.conf` 를 쓰지 않는다(맞는 비밀번호를 담은 파일이 있어도 틀린 비밀번호는 `AUTHENTICATION_FAILED`, `service` 옵션은 거부) | 사용자 이름은 따옴표 없는 식별자 `[A-Za-z][A-Za-z0-9_$#]{0,127}` 만(P1-10 의 사람의 결정 Q4. `sys as sysdba`, 프록시 `a[b]`, 공백, 큰따옴표 이름은 필드 `username` 으로 거부). 함정 TNS 관리 디렉터리(`ojdbc.properties`, `tnsnames.ora`, `sqlnet.ora`)를 시스템 속성으로 주어도 Provider 연결이 바뀌지 않는다. `allowedLogonVersion=12` 로 23.26.4 에 로그인된다 | 사용자 이름에 역슬래시가 있으면 거부한다(필드 `username`, P1-11 의 사람의 결정 (c)). `user@domain` 은 받는다. 각 sslMode 의 실제 동작은 가짜 TDS 서버로 관찰했다(아래 「TLS 모드의 순서」, [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 4) |
| 미검증 | `permitRedirect=false`(P107-7) | `verify-ca`·`verify-full` 이 읽는 `~/.postgresql/root.crt` 와 실제 TLS 서버(P107-6. 통합 시험의 서버는 SSL 이 꺼져 있다), 응답 없는 서버의 시간 차이(P107-9) | 실제 TCPS 서버와 TLS 실패 코드(P110-3), 19c·21c 서버(P107-8), 비유니코드 문자 집합(orai18n 없음, P110-2) | 실제 서버 전부: 로그인 성공, 인증서·호스트 이름 확인, SQL Server 2022 의 strict, 실제 오류 사슬, Hikari 동작(P111-5), 경로 바꾸기(P111-3) |

- 공통(네 DB): 연결 시험의 마감은 connectTimeout + 2 초이고 결과와 예외는 고정 한국어 메시지만 담는다. 풀은 연결마다 `queryhub-conn-<id>`, 읽기 전용(Oracle 과 SQL Server 에서는 쓰기를 막지 않는다, 위 표), MBean 없음, 열어도 연결하지 않는다. 기본 한도는 connectTimeout 1–120 초, maxPoolSize 1–20, 비밀번호 1,024 자, 옵션 32 개, 옵션 값 512 자다(사람이 바꿀 수 있다, ADR-027 결정 11).
- 읽기 제한: 위 고정 속성의 읽기 제한(Oracle 은 `oracle.jdbc.ReadTimeout`, 나머지는 `socketTimeout`)은 connectTimeout 이고 연결 시험과 풀 연결 모두 이 속성으로 로그인한다. 풀 연결은 로그인 뒤 330 초로 올린다(P1-12a (c1d7884 (2026-12-08)), 아래 「풀 연결의 읽기 제한」, BACKLOG P107-5 완료).

#### 풀 연결의 읽기 제한 (구현됨, P1-12a (c1d7884 (2026-12-08)))

사람의 결정 Q7 「30초·상한 300초 (권장)」(2026-12-08, [REQUIREMENTS.md](REQUIREMENTS.md) AR-8): 업무 조회는 `Statement.setQueryTimeout` 으로 끊고 기본 30 초, 상한 300 초다(조회는 P1-12b). 풀 연결의 드라이버 읽기 제한은 상한 + 30 초 = 330 초(`QueryTimeouts.POOL_READ_TIMEOUT`)이고 응답하지 않는 서버를 위한 마지막 경계다([ADR-027](ADR/ADR-027-database-provider.md) 결정 5).

- 로그인: 풀 연결도 연결 시험과 같은 고정 속성으로 로그인한다. 그래서 로그인의 읽기 제한은 connectTimeout 이다.
- 로그인 뒤: 풀용 `DriverConnectDataSource` 가 `Driver.connect` 바로 뒤, 연결을 감싸 HikariCP 에 주기 전에 `Connection.setNetworkTimeout(실행기, 330000)` 을 한 번 부른다. 실패하면 연결을 닫고 정리된 `DriverCallFailedException`(분류, SQLState, 벤더 코드)을 던진다. 그래서 짧은 제한이나 제한 없는 연결은 풀에 들어가지 않는다.
- HikariCP 7.0.2 는 첫 연결에서 `getNetworkTimeout` 으로 330000 을 읽고, 자기 연결 준비와 확인 동안 다른 값을 걸었다가 330000 으로 되돌린다(단위 시험 `PoolNetworkTimeoutTest`).
- 실행기: 공유 데몬 `ThreadPoolExecutor`(스레드 하나, 일이 들어올 때만 생기고 10 초 쉬면 끝난다, 이름 `queryhub-pool-network-timeout`). ojdbc17 이 null 을 거부하기 때문이다. 호출한 스레드에서 바로 돌리는 실행기는 Oracle 의 비동기 close 를 드라이버의 읽기 경로 안에서 돌리므로 쓰지 않는다.

| 드라이버 | `setNetworkTimeout(Executor, int)` 이 로그인 뒤에 하는 일 (javap, Gradle 캐시의 JAR, P1-12a run B2) | 실행기 |
|---|---|---|
| Connector/J 3.5.11 | `org.mariadb.jdbc.Connection` → `client.setSocketTimeout` → `StandardClient.setSocketTimeout`: 필드 `socketTimeout` 과 `Socket.setSoTimeout`. `getNetworkTimeout` 은 `client.getSocketTimeout()` | 읽지 않는다 (null 가능) |
| pgjdbc 42.7.14 | `PgConnection` → `QueryExecutor.setNetworkTimeout` → `PGStream.setNetworkTimeout`: `Socket.setSoTimeout` 과 `VisibleBufferedInputStream.setTimeoutRequested`. IOException 은 `PSQLException`(COMMUNICATION_ERROR) | 읽지 않는다 (null 가능) |
| ojdbc17 23.26.3.0.0 | `PhysicalConnection.setNetworkTimeout`(final) → `T4CConnection.doSetNetworkTimeout` → `Communication.setSocketReadTimeout` → `NSProtocol.setOption(101)` → `TcpNTAdapter.setTcpReadTimeout`: `readTimeout` 과 `Socket.setSoTimeout`(NIO 면 `SocketChannelWrapper.setSoTimeout` → `TimeoutSocketChannel.soTimeout`) | **null 이 아니어야 한다**: 제한 시간이 0 보다 크고 실행기가 null 이면 `DatabaseError.createSqlException(conn, 284)`(드라이버 안의 번호, 사용자가 보는 ORA 코드는 확인하지 않았다, BACKLOG P112A-6). 받은 실행기를 `closeExecutor` 로 두었다가 LOB 의 zero-copy 읽기 실패(`T4C8TTILobd.unmarshalLobData`) 때 `doAsynchronousClose` 로 연결의 close 를 맡긴다 |
| mssql-jdbc 13.4.0.jre11 | `SQLServerConnection.setNetworkTimeout` → `TDSChannel.setNetworkTimeout` → `tcpSocket.setSoTimeout` | 읽지 않는다 (null 가능) |

관찰 (P1-12a run B2, macOS arm64 로컬, `env -u CI -u GITHUB_ACTIONS`, 한 번의 실행, connectTimeout 2 초):

| 드라이버 | 응답 없는 서버(`SilentServer`: 127.0.0.1 의 소켓을 받고 답하지 않는다, Docker 없음)에서 빌리기 실패까지 | closeAll | 받은 소켓 / 드라이버가 닫은 소켓 | closeAll 뒤 남은 풀 스레드·드라이버 로그인 스레드 | 실제 서버에서 풀 연결의 4 초 잠 | 같은 속성, `setNetworkTimeout` 없는 대조 |
|---|---|---|---|---|---|---|
| MariaDB | 4010 ms | 36 ms | 2 / 2 | 없음 | `SELECT SLEEP(4)` 4012 ms | 08000 `TIMEOUT`, 2001 ms |
| PostgreSQL | 4008 ms | 54 ms | 2 / 2 | 없음 | `SELECT pg_sleep(4)` 4013 ms | 08006 `TIMEOUT`, 2002 ms |
| Oracle | 4006 ms | 52 ms | 2 / 2 | 없음 | `BEGIN DBMS_SESSION.SLEEP(4); END;` 4008 ms | 08006·18730 `TIMEOUT`, 2003 ms |
| SQL Server | 4005 ms | 73 ms | 2 / 2 | 없음 | 시험하지 않았다(통합 시험 없음, P111-5) | — |

- 통합 시험: `PoolLoginSilentServerIntegrationTest`(네 드라이버, 빌리기가 connectTimeout + 5 초 안에 실패하고 closeAll 뒤 10 초 안에 풀 스레드, 드라이버 로그인 스레드, 드라이버 프레임이 있는 새 스레드(ojdbc17 의 JVM 에 하나뿐인 `BlockReleaser` 는 뺀다), 받은 소켓이 남지 않는다. 비밀번호는 로그와 실패 사슬에 없다)와 `DatabaseProviderContainerTest.aPoolConnectionCompletesAServerSleepLongerThanTheConnectTimeout`(MariaDB·PostgreSQL·Oracle). Oracle 의 시험 계정은 `DBMS_SESSION` 을 권한 부여 없이 실행했다(PUBLIC).
- 풀과 대조가 같은 속성으로 로그인하므로, 풀 연결이 4 초 잠을 끝내는 것은 `setNetworkTimeout` 이 실제 서버에서 읽기 제한을 올렸기 때문이다.
- run A 의 방식(풀 전용 고정 속성의 읽기 제한 330 초)에서는 응답 없는 서버에서 Oracle 의 로그인(`NSProtocolNIO.negotiateConnection`)이 `oracle.jdbc.ReadTimeout` 에 묶여 Hikari 의 연결 추가 스레드와 소켓이 closeAll 10 초 뒤에도 남았고, pgjdbc 는 「PostgreSQL JDBC driver connection thread」가 socketTimeout 에 묶인 소켓 읽기에 남아 소켓 하나가 열려 있었다(run B, 세 번 같았다. 330 초를 기다려 끝나는 시점은 보지 않았다). 그래서 로그인 뒤의 `setNetworkTimeout` 으로 바꿨다.

#### 옵션 값 (구현됨, P1-08a)

TLS 모드 옵션은 값도 허용 목록이다([ADR-027](ADR/ADR-027-database-provider.md) 결정 3). 이름과 값은 대소문자까지 정확히 같아야 한다. 목록 밖의 값은 연결하기 전에 `OPTION_REJECTED` 로 거부되고, 메시지는 옵션 이름만 말한다(「허용되지 않은 접속 옵션입니다: <옵션 이름>」, 값은 메시지·결과·로그에 없다). P1-07 까지는 값을 보지 않아, 틀린 값이 드라이버 안에서 실패해 `UNREACHABLE`(pgjdbc 의 08001)이나 `CONNECTION_FAILED`(Connector/J 의 `IllegalArgumentException`)라는 틀린 안내가 되었다.

| | MariaDB `sslMode` (Connector/J 3.5.11) | PostgreSQL `sslmode` (pgjdbc 42.7.14) | Oracle `sslMode` (Provider 가 해석, P1-10 (a2b6c39 (2026-12-07))) | SQL Server `sslMode` (Provider 가 해석, P1-11 (720bb64 (2026-12-08))) |
|---|---|---|---|---|
| 받는 값 | `disable`, `trust`, `verify-ca`, `verify-full` | `disable`, `allow`, `prefer`, `require`, `verify-ca`, `verify-full` | `disable`, `verify-ca`, `verify-full` | `disable`, `trust`, `verify-full`, `strict` |
| 드라이버는 받지만 일부러 거부하는 모양 | `allow`, 별칭 `DISABLED`, `0`, `false`, `REQUIRED`, `VERIFY_CA`, `VERIFY_IDENTITY`, `1`, `true`, 대소문자 변형(예: `Trust`, `Disable`) | 대소문자 변형(pgjdbc 는 대소문자를 무시한다. 예: `REQUIRE`, `Prefer`, `VERIFY-FULL`) | 해당 없음(드라이버 속성이 아니다). 대소문자 변형(예: `Disable`, `VERIFY-CA`, `Verify-Full`)은 거부한다 | 해당 없음(드라이버 속성이 아니다). 드라이버의 `encrypt` 값 모양(`true`, `false`, `mandatory`, `optional`, `no`)과 대소문자 변형(예: `Strict`, `Disable`, `Verify-Full`)은 거부한다 |
| 그 밖에 거부하는 것 | 오타와 앞뒤 공백(예: `verify_full`, `verify-full `), 빈 값 | 오타와 앞뒤 공백(예: `requir`, `verify_full`, `require `), 빈 값. 옵션 이름 `sslcert`·`sslkey`(고정 속성이라 대소문자와 상관없이)와 `sslrootcert`(허용 목록 밖) | 오타와 앞뒤 공백(예: `verify_ca`, `verify-full `, ` disable`), 빈 값, 다른 DB 의 값(`require`, `trust`, `allow`, `prefer`), `tcps`, `true`, `1`. 옵션 이름 `sslmode`·`SSLMODE`·`SslMode`, 고정 속성의 이름(대소문자와 상관없이), `oracle.net.tns_admin`·`TNS_ADMIN`, `oracle.net.wallet_location`, `internal_logon`, `oracle.net.authentication_services`, `oracle.jdbc.accessToken`, `oracle.jdbc.proxyClientName`, `javax.net.ssl.trustStore`, `oracle.net.encryption_client` 등(허용 목록 밖, `OracleJdbcProviderTest`) | 오타와 앞뒤 공백(예: `verify_full`, `verify-full `, ` strict`), 빈 값, 다른 DB 의 값(`verify-ca`, `require`). 옵션 이름 `encrypt`·`trustServerCertificate`·`hostNameInCertificate` 와 PostgreSQL 의 `sslmode` 등(고정 속성이거나 허용 목록 밖, `SqlServerJdbcProviderTest`) |

- 별칭을 받지 않는 까닭: 별칭은 드라이버 버전마다 다르고, 옵션 이름도 이미 대소문자를 구분한다. 저장된 값이 드라이버를 바꾼 뒤 다른 뜻이 되지 않게 한 가지 철자만 받는다.
- MariaDB 의 `allow` 는 별칭이 아니다: Connector/J 3.5.11 에서 `allow` 는 `SslMode` 의 주 값(`ALLOW`)이므로 위 까닭에 들지 않는다. 받지 않는 까닭(사람의 결정 Q5 「계속 받지 않음 (권장)」, P1-09, [REQUIREMENTS.md](REQUIREMENTS.md) AR-5): 기회적 TLS 는 중간자를 막지 못한다. 암호화만 원하면 `trust`, 보호가 필요하면 `verify-ca`·`verify-full` 을 쓴다. 그래서 MariaDB 에는 기회적 TLS 모드가 없다. PostgreSQL 의 `allow`·`prefer` 는 드라이버 기본값(`prefer`)과 맞추기 위해 둔다([ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 11, [BACKLOG.md](BACKLOG.md) P108A-R5 완료).
- Provider 가 값 집합 없이(또는 빈 집합으로) 옵션을 허용하면 공통 코드가 `IllegalStateException` 을 던진다(값을 검사하지 않는 옵션은 둘 수 없다).
- `sslrootcert` 는 고정하지 않았다: 빈 값으로 고정하면 verify-ca·verify-full 이 그 경로를 열다가 실패한다. 두 모드는 런타임 사용자의 `~/.postgresql/root.crt` 를 읽는다(P107-6).

#### TLS 모드의 순서 (구현됨, P1-08b, 1b04434 (2026-12-06))

Provider 는 받는 값을 약한 것부터의 순서(`tlsModeOrder()`)로 주고, 허용 값은 그 순서에서 나온다([ADR-027](ADR/ADR-027-database-provider.md) 결정 3). 저장한 연결을 새 비밀번호 없이 고칠 때 순번이 작아지면 비밀번호를 다시 받는다([ADR-028](ADR/ADR-028-connection-storage.md) 결정 4, 사람의 결정 Q1).

| | 순서 (약함 → 강함) | 옵션이 없을 때 | 근거 |
|---|---|---|---|
| MariaDB `sslMode` | disable < trust < verify-ca < verify-full | disable | Connector/J 3.5.11 의 `Configuration.parse` 가 옵션 없이 `DISABLE`(단위 시험) |
| PostgreSQL `sslmode` | disable < allow < prefer < require < verify-ca < verify-full | prefer | pgjdbc 42.7.14 의 `SslMode.of` 가 옵션 없이 `PREFER`, 드라이버의 모드 목록과 순서가 같다(단위 시험) |
| Oracle `sslMode` (P1-10 (a2b6c39 (2026-12-07))) | disable < verify-ca < verify-full | disable | P1-10 의 사람의 결정 Q2. 옵션이 없으면 URL 이 일반 TCP(`//`)다. 순서는 Provider 의 `TLS_MODE_ORDER` 하나에서 나온다(단위 시험 `allowedOptionsTlsModeOrderAndInterpretedOptionsArePinned`) |
| SQL Server `sslMode` (P1-11 (720bb64 (2026-12-08)), 순서는 P1-12a (c1d7884 (2026-12-08))) | trust < disable < verify-full < strict | verify-full | P1-11 의 사람의 결정 (b) 「기본 verify-full (권장)」(드라이버 기본값 `encrypt=true` 와 같다). 순서는 P1-12 의 사람의 결정 Q3 「trust < disable로 변경 (권장)」(2026-12-08)이 바꿨다(P1-11 은 disable < trust < verify-full < strict). 순서는 Provider 의 `TLS_MODE_ORDER` 하나에서 나온다. 까닭: `authentication=SqlPassword`(Q-A1) 때문에 disable 도 암호화를 요구하고 verify-full 과 같은 확인하는 신뢰 관리자를 쓰며(TLS 없는 서버에는 LOGIN7 전에 포기), trust 는 인증서를 확인하지 않는다(가짜 TDS 서버 시험 `SqlServerWireTest`). 인증서 거부 자체는 관찰하지 않았다(javap 추론, P111-5). 그래서 trust 는 disable 보다 약해질 수 있고, 이제 새 비밀번호 없는 disable → trust 는 비밀번호를 다시 받는다(P111-1 완료). 저장된 연결은 그대로다 |

- 옵션을 지우면 옵션이 없을 때의 값으로 옮긴 것으로 본다. 그래서 PostgreSQL 의 `require` 를 지우면 약해진 것이고(`prefer`), MariaDB 와 Oracle 의 `disable` 을 지우는 것은 같은 세기다. SQL Server 는 옵션이 없으면 verify-full 이라 disable·trust 를 지우는 것은 강해진 것이고 strict 를 지우는 것은 약해진 것이다.
- 검증하지 않는 모드(verify-ca 아래)에서는 중간자가 서버인 척할 수 있다. P1-09 부터 그 모드에서는 드라이버가 평문 계열 인증을 거부한다(아래 「인증 방식의 제한」, [BACKLOG.md](BACKLOG.md) P108-5 완료). Oracle 의 disable 은 다르다: 평문 비밀번호 경로는 없지만 인증 방식을 좁히는 속성도 없다(아래 표의 Oracle 행).

#### 인증 방식의 제한 (구현됨, P1-09, caf7a72 (2026-12-07))

사람의 결정 Q4 「검증 없는 TLS에서만 평문 차단 (권장)」([REQUIREMENTS.md](REQUIREMENTS.md) AR-5)에 따라 두 Provider 가 고정 속성으로 드라이버가 받아들일 인증 방식을 좁힌다. 기준은 실제 TLS 모드(옵션 값, 없으면 위 표의 「옵션이 없을 때」)다. 값과 근거는 [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 10 이다.

| | 서버를 검증하지 않는 모드 | verify-ca, verify-full |
|---|---|---|
| PostgreSQL `requireAuth` (pgjdbc 42.7.14, 거부 목록) | 옵션 없음(=prefer), disable, allow, prefer, require: `!password,!gss,!sspi` | `!gss,!sspi` |
| MariaDB `restrictedAuth` (Connector/J 3.5.11, 허용 목록) | 옵션 없음(=disable), disable, trust: `mysql_native_password,client_ed25519,parsec` | 위 셋과 `caching_sha2_password,mysql_clear_password,dialog` |
| Oracle (ojdbc17 23.26.3.0.0, P1-10 (a2b6c39 (2026-12-07))). 인증 방식의 목록은 없다 | 옵션 없음(=disable), disable: 인증 방식을 좁히는 속성이 없다. `allowedLogonVersion=12` 와 사용자 이름 규칙만 강제한다. 서버를 인증하지 않으므로 중간자가 O3LOGON 으로 낮출 수 있다(아래) | verify-ca, verify-full: 같은 강제. 서버 인증서를 확인하므로 중간자가 끼어들지 못한다(실제 TCPS 서버로는 시험하지 않았다, P110-3) |

- 검증하지 않는 모드에서는 평문 계열(PostgreSQL `password`, MariaDB `mysql_clear_password`·PAM `dialog`)과 MariaDB `caching_sha2_password` 가 막히고, GSS/SSPI(PostgreSQL `gss`·`sspi`, MariaDB `auth_gssapi_client`)는 모든 모드에서 막힌다. scram-sha-256, md5, mysql_native_password, client_ed25519 같은 일반 방식은 영향이 없다. `parsec` 은 비밀번호를 싣지 않는 플러그인이라 허용했다. 허용하는 셋은 Connector/J 3.5.11 바이트코드에서 어느 모드에서도 비밀번호를 싣지 않는다(native 는 SHA-1 스크램블, client_ed25519 는 서명, parsec 은 클라이언트 난수와 서명).
- `caching_sha2_password` 를 검증하지 않는 모드에서 막는 까닭(P1-09 리뷰 RA1): Connector/J 3.5.11 은 서버가 전체 인증(0x04)을 요구하면 TLS 연결에서 sslMode 가 trust 일 때 평문 비밀번호를 보낸다(S1010 거부는 trust 가 아닐 때만). TLS 가 없으면(disable) RSA 공개 키가 없어 평문은 나가지 않지만 같은 목록으로 막는다. MariaDB 서버는 이 플러그인을 쓰지 않는다(MySQL 8 의 기본). 이 플러그인을 쓰는 계정은 verify-ca·verify-full 에서만 접속된다.
- 드라이버가 막힌 방식에 아무것도 보내기 전에 거부한다(pgjdbc `AuthMethod.checkAuth`, Connector/J `AuthenticationPluginLoader.get`: 첫 인사의 플러그인은 인증 응답 전에, 인증 전환의 플러그인은 그 응답 전에). `PostgreSqlJdbcProviderTest` 의 가짜 PostgreSQL 서버 시험 `cleartextPasswordRequestIsRefusedBeforeThePasswordIsSent` 는 평문 요청에 비밀번호가 나가지 않는 것을, `withoutRequireAuthTheDriverSendsTheCleartextPassword` 는 그 속성이 없으면 나가는 것을 확인한다. 가짜 MariaDB 서버 시험 `MariaDbAuthenticationWireTest` 는 옵션 없음·disable·trust(TLS) 에서 서버가 `caching_sha2_password` 를 골라도(첫 인사, 인증 전환) 그 플러그인의 응답과 비밀번호 바이트가 나가지 않는 것을, 대조 시험은 그 플러그인을 허용한 목록과 trust 로는 평문 비밀번호가 나가는 것을 확인한다. P1-10(P1-09 리뷰 C2-R2)부터 trust 에서 서버가 `mysql_clear_password` 를 고르는 두 길(첫 인사의 기본 플러그인이면 인증 응답이 없고, 인증 전환이면 그 응답이 없다)과 그 대조(그 플러그인을 허용한 목록과 trust 면 비밀번호가 나간다)도 확인한다.
- Connector/J 3.5.11 은 P1-09 전에도 `mysql_clear_password`·`dialog` 를 TLS 나 유닉스 소켓 없이는 거부했다. MariaDB 에서 새로 막힌 것은 검증 없는 TLS 인 `trust` 의 세 플러그인(`mysql_clear_password`, `dialog`, `caching_sha2_password`)과 disable 의 `caching_sha2_password`(평문은 원래 나가지 않았다)다.
- `requireAuth`·`restrictedAuth` 는 고정 속성이라 같은 이름의 사용자 옵션은 대소문자와 상관없이 `OPTION_REJECTED` 다.
- 거부는 연결 시험에서 `UNREACHABLE` 로 보인다([BACKLOG.md](BACKLOG.md) P109-2). pgjdbc 의 거부(SQLState 08004)는 가짜 PostgreSQL 서버 시험 `cleartextPasswordRequestIsRefusedBeforeThePasswordIsSent` 가, Connector/J 의 거부(08004/1251)는 가짜 MariaDB 서버 시험 `MariaDbAuthenticationWireTest` 가 Provider 를 거친 결과로 고정한다(P1-10, P1-09 리뷰 C2-R1. 가짜 서버이고 실제 서버로는 아직 보지 않았다, P107-6).
- **SQL Server (P1-11 (720bb64 (2026-12-08)), [ADR-031](ADR/ADR-031-mssql-provider.md)).** 인증 방식은 고정 속성으로 SQL 로그인 하나다: `authentication=SqlPassword`, `integratedSecurity=false`, `authenticationScheme=NativeAuthentication`. Windows 통합 인증, Kerberos, Entra ID 는 쓸 수 없다. SqlPassword 때문에 드라이버는 모든 모드에서 PRELOGIN 에 암호화를 요구하므로 LOGIN7(난독화한 비밀번호를 담는다)은 TLS 안에서만 나간다. TLS 를 지원하지 않는 서버에는 LOGIN7 전에 포기한다(`SqlServerWireTest` 의 관찰). 서버를 검증하지 않는 모드는 trust 하나이고, 거기서는 서버인 척하는 중간자가 TLS 를 끝내고 비밀번호를 받을 수 있다.
- 드라이버를 올릴 때: `MariaDbJdbcProviderTest.theDriverShipsExactlyTheReviewedAuthenticationPlugins`(Connector/J 의 플러그인 일곱 개)와 `PostgreSqlJdbcProviderTest.requireAuthFollowsTheTlsMode`(pgjdbc 의 `AuthMethod` 목록)가 바뀐 것을 알린다. 허용 목록인 `restrictedAuth` 에서 새 플러그인은 검토해서 더하기 전까지 막힌다.
- 실제 TLS 서버로는 시험하지 않았다(P107-6). verify-ca·verify-full 의 신뢰 출처(`root.crt`)는 그대로다.
- **Oracle (P1-10 (a2b6c39 (2026-12-07)), [ADR-030](ADR/ADR-030-oracle-provider.md) 결정 3–5, 7).** P1-09 의 사람의 결정 Q4(AR-5)는 MariaDB·PostgreSQL 의 평문 계열 차단이고 Oracle 에는 해당하지 않는다. Oracle 의 thin 드라이버에는 비밀번호 로그온의 평문 경로가 없다(O5LOGON 은 `O5Logon.generateOAuthResponse`, O3LOGON 은 `O3LoginClientHelper.getEPasswd` 의 암호화된 값, 바이트코드). 정확히 이렇다:
  - 강제하는 것: (1) 사용자 이름은 따옴표 없는 식별자뿐이다(P1-10 의 사람의 결정 Q4 「따옴표 없는 식별자만 허용 (권장)」, AR-6). 그래서 `AS SYSDBA|SYSOPER|SYSASM|SYSBACKUP|SYSDG|SYSKM` 관리자 로그온과 `a[b]` 프록시 로그온을 만들 수 없고, 거부는 드라이버를 부르기 전이다(필드 `username`). (2) `oracle.jdbc.allowedLogonVersion=12`: 서버가 O5LOGON 의 「12」 로그온 종류(능력 비트 0x02)를 알리지 않으면 인증 전에 드라이버 오류 17292 로 끝난다. (3) `oracle.jdbc.config.file=""`: TNS 관리 디렉터리의 ojdbc.properties 가 인증 서비스, `internal_logon`, 프록시 이름, 액세스 토큰, 지갑 위치를 넣지 못한다(통합 시험의 함정 디렉터리). (4) 사용자 옵션으로는 `oracle.net.authentication_services`, `internal_logon`, `oracle.jdbc.proxyClientName`, `oracle.jdbc.accessToken`, `oracle.jdbc.passwordAuthentication`, `oracle.net.wallet_location` 을 줄 수 없다(허용 목록 밖이라 `OPTION_REJECTED` 이고 메시지는 옵션 이름만 말한다).
  - 강제하지 않는 것: (1) 인증 방식(Kerberos, RADIUS 같은 ANO 인증)을 좁히는 고정 속성이 없다. `oracle.net.authentication_services` 는 「없음」을 뜻하는 값이 없어 고정하지 않았고, 운영자가 JVM `-Doracle.net.authentication_services` 를 주면 그 값이 쓰인다. (2) 평문 TCP(옵션 없음·disable)의 O3LOGON 낮추기: 서버인 척하는 중간자가 세션 키 응답에 검증자 종류를 싣지 않으면 드라이버는 DES 시대의 암호화된 비밀번호를 보낸다(평문은 아니지만 오프라인 추측에 약하다). `allowedLogonVersion` 은 서버가 알린 비트만 보므로 막지 못하고, 막는 드라이버 속성은 찾지 못했다(P110-7). (3) Oracle 자체 암호화를 요구하지 않는다(`oracle.net.encryption_client` 는 고정하지 않았고 옵션으로도 거부한다). 통합 시험 이미지에 sslMode 없이 접속한 세션은 암호화되지 않았다. (4) 계정의 검증자 종류는 서버 설정이 정한다(이 이미지 계정의 `password_versions` 는 `11G 12C`).
  - 실패의 모양 (P109-2 의 Oracle 메모): pgjdbc 의 requireAuth·Connector/J 의 restrictedAuth 같은 드라이버 쪽 인증 방식 거부는 Oracle 에 없으므로, 그 거부가 `UNREACHABLE` 로 보이는 문제도 없다. Oracle 의 인증 실패는 서버의 ORA-01017(SQLState 72000)이고 `AUTHENTICATION_FAILED` 다. 잠긴 계정 ORA-28000(SQLState 99999)은 `CONNECTION_FAILED` 다(실제 서버 23.26.4 의 통합 시험 `realServerCodesAreClassifiedAndTheVendorCodeStaysInTheLog`). 만료된 비밀번호(28001)와 CREATE SESSION 권한 없음(1045)도 `CONNECTION_FAILED` 다(단위 시험의 코드 표, P110-5). `allowedLogonVersion` 의 17292 가 어떤 종류로 보이는지는 보지 않았다.

### 시험한 이미지와 메모리 (P1-07, P1-10, macOS arm64 로컬)

| 이미지 (arm64, 로컬에 있던 것) | 서버 | 쓰는 시험 | 메모리 |
|---|---|---|---|
| `mariadb:12.3` (103,246,639 바이트) | MariaDB 12.3.3 | `MariaDbProviderIntegrationTest` 14 (P1-12a 의 실행. P1-10 은 13, P1-07 은 10) | 약 125 MiB (run D 의 통합 게이트 중 `docker stats`) |
| `postgres:16-alpine` (113,895,262 바이트) | PostgreSQL 16.15 (이미지의 `PG_VERSION`) | `PostgreSqlProviderIntegrationTest` 13 (P1-12a 의 실행. P1-10 은 12, P1-07 은 9) | 재지 못했다(시험이 짧아 `docker stats` 가 잡기 전에 끝났다) |
| `gvenzl/oracle-free:23-slim` (715,403,505 바이트, 이미지 ID `sha256:48a3d9db7fa7c2a2fdbdf5fff7502c93e807349a2d625718fe61668cc3daa844`, 2026-11-17 생성) | Oracle AI Database 26ai Free Release 23.26.4.0.0 | `OracleProviderIntegrationTest` 17 (P1-12a 의 실행: 상속 12, Oracle 5. P1-10 (a2b6c39 (2026-12-07)) 은 16) | 최고 약 2.15 GiB / 7.75 GiB(첫 실행 2.152 GiB, 마지막 실행 2.087 GiB, `docker stats` 를 약 3 초마다). 기동 17.5 초(첫 실행)와 23.1 초(마지막 실행, Testcontainers 의 「started in」). 클래스 전체 시험 시간 35–41 초 |
| `testcontainers/ryuk:0.14.0` (2,124,447 바이트) | — | Testcontainers 의 정리 컨테이너. P1-08a 부터 통합 시험에서 끈다(8080/tcp 를 모든 인터페이스에 열었다, P107-11) | 약 11.5 MiB (P1-07 run D 의 게이트 때) |

- 세 이미지는 모두 이미 로컬에 있었고 받은 것(`docker pull`)은 없다. P1-10 의 Oracle 이미지도 이미 로컬에 있었고 받지 않았다. 이미지 ID 는 P1-10 의 모든 실행과 P1-10a 의 로컬 실행 앞뒤로 같았고, P1-11 run D 의 로컬 통합 실행(`env -u CI -u GITHUB_ACTIONS`) 앞뒤로도, P1-12a (c1d7884 (2026-12-08)) run C2 의 통합 게이트 앞뒤로도 세 이미지가 같았다(`mariadb:12.3` sha256:99c125f103f5d081ebbc9ffe064e63daf7f688ac33a5f7f29af2d7260a96debf, `postgres:16-alpine` sha256:cf78e76683b9ca8c5733cbbdce6c9262b45b6767934dd0a95e671f9a0fc20685, Oracle 은 아래 표). Oracle 의 시험 계정은 `FAILED_LOGIN_ATTEMPTS UNLIMITED` 프로필이라 틀린 비밀번호 시험에 잠기지 않는다. CI 의 `gates` 작업(Linux 컨테이너)에서는 `mariadb:12.3`·`postgres:16-alpine` 의 통합 시험이 P1-07 코드 bb0cd8c 의 실행 45194878756 의 2회차(2026-11-23)부터 통과했고, `gvenzl/oracle-free:23-slim` 은 CI 러너가 받아 P1-10a (1b30d29 (2026-12-07)) 코드의 실행 47817723214(2026-12-07 UTC)에서 통합 시험 86 건이 모두 통과했다(클래스별 수와 이미지를 받은 시간은 그 실행의 요약에 없다). P1-11 (720bb64 (2026-12-08)) 코드(공개 저장소의 e69810b)의 실행 47959311733(2026-12-08 UTC)에서도 통합 junit-check `tests=95 executed=95 skipped=0 failures=0` 이 통과했다(142 초). 건너뜀이 0 이라 CI 러너가 세 이미지를 받아 돈 것으로 보지만, 요약에 클래스별 목록과 이미지를 받은 시간이 없어 추론이다.
- **이미지 규칙 (P1-10a (1b30d29 (2026-12-07)), P1-11 (720bb64 (2026-12-08))에서 넓힘):** 로컬(이 머신)에서는 통합 시험 이미지를 받지 않는다. 세 컨테이너 시험(`MariaDbProviderIntegrationTest`, `PostgreSqlProviderIntegrationTest`, `OracleProviderIntegrationTest`)의 끌어오기 정책은 모두 통합 시험 도우미 `ImagePolicies.pullOnlyOnCi()` 다(P1-11 의 사람의 결정 (d)+(e) 「둘 다 적용 (권장)」). 환경 변수 `CI` 와 `GITHUB_ACTIONS` 가 **둘 다** 정확히 `true` 일 때만 Testcontainers 의 기본 정책(로컬에 없는 이미지만 받는다)이고, 그 밖에는 받지 않아 이미지가 없으면 내려받는 대신 시험이 실패한다(Docker 의 `No such image`). GitHub Actions 는 모든 단계에 두 변수를 두고 `.github/workflows/ci.yml` 은 둘 다 덮어쓰지 않으므로 CI 는 매 실행 받는다(Oracle 약 715MB). 전역으로 `CI=true` 만 둔 로컬 셸도 받지 않는다(P1-10a 는 `CI` 하나만 봤고 Oracle 시험에만 썼다). 읽는 환경 변수는 이 둘뿐이다(`ImagePoliciesTest` 19 건). `23-slim` 은 움직이는 태그라 CI 가 받는 이미지는 로컬과 다를 수 있다(P110-6). P1-10 에서는 Oracle 정책이 언제나 「받지 않음」이어서 P1-10 코드의 CI 실행 47789847400 에서 Oracle 시험이 `No such image` 로 실패했고, P1-10a 코드의 실행 47817723214 에서는 통과했고, 같은 규칙의 P1-11 코드도 실행 47959311733 에서 통과했다([TEST_PLAN.md](TEST_PLAN.md) 「CI」). Testcontainers 의 Ryuk 이미지는 이 정책 밖이지만 통합 시험은 `TESTCONTAINERS_RYUK_DISABLED=true`(`runtime/app/build.gradle`)로 Ryuk 를 띄우지 않는다.
- 컨테이너는 시험 클래스마다 하나씩, 차례로 뜬다. run D 의 통합 게이트 전체는 75 초였다. 컨테이너 포트는 127.0.0.1 에만 묶는다. P1-08a 부터 Ryuk 없이 돌고, 세션 검사가 세션의 모든 컨테이너가 127.0.0.1 에만 열리는지 본다. 강제로 죽은 실행이 남긴 컨테이너는 사람이 세션 라벨로 지운다([TEST_PLAN.md](TEST_PLAN.md) 「integration.sh」).
- 호스트 메모리 16 GB, Docker VM 약 8 GB(`docker stats` 의 한도 7.75 GiB). SQL Server 는 통합 시험이 없다(사람의 결정 2026-11-23 「Oracle만, MSSQL은 테스트 생략」, P1-11 (720bb64 (2026-12-08))): 이 머신에 띄울 arm64 이미지가 없고, CI 전용 시험에 쓸 `testcontainers-mssqlserver` 는 P1-11 의 내려받기 결정 (a) 에서 고르지 않았다. 대신 단위 시험의 가짜 TDS 서버(`SqlServerWireTest`, 127.0.0.1)가 PRELOGIN·TLS 시작·LOGIN7 앞까지와 오류 토큰의 분류를 고정한다([ADR-031](ADR/ADR-031-mssql-provider.md) 결정 9).

### 네 DB 의 비교 (설계 §6)

아래 표의 스트리밍, 페이지네이션, 타입 주의점은 문헌으로만 확인했으며 **미실측**이다. P1-12 와 Phase 2–5 의 통합 테스트에서 DB 마다 「쓰기 시도가 거부되는가」, 「대량 조회가 힙에 쌓이지 않는가」로 실증한다.

| | PostgreSQL | MariaDB | Oracle | SQL Server |
|---|---|---|---|---|
| 드라이버 (라이선스) | pgjdbc 42.7.14 (BSD-2-Clause) | Connector/J 3.5.11 (LGPL-2.1-or-later) | ojdbc17 23.26.3.0.0 (Oracle FUTC, P1-10 (a2b6c39 (2026-12-07))) | mssql-jdbc 13.4.0.jre11 (MIT, P1-11 (720bb64 (2026-12-08))) |
| 스트리밍 조건 | autoCommit off + fetchSize | fetchSize | fetchSize 상향 (기본 10) | 기본 동작(adaptive buffering) |
| 읽기 전용 강제 | 읽기 전용 트랜잭션. P1-07: `readOnlyMode=always` 와 풀 readOnly 로 INSERT 거부를 실측 | 읽기 전용 트랜잭션. P1-07: `readOnlyPropagatesToServer=true` 와 풀 readOnly 로 INSERT 거부를 실측 | `SET TRANSACTION READ ONLY`. P1-10: autoCommit 을 끈 연결에서만 INSERT 를 ORA-01456 으로 거부하는 것을 실측했다. 풀 readOnly 는 INSERT 를 막지 않았다(실측). 적용은 P1-12b (P110-1) | 트랜잭션 수준 수단 없음. P1-11: `setReadOnly` 는 아무것도 하지 않는다(javap). 방식은 늘 롤백하는 트랜잭션(P1-12 의 사람의 결정 Q2, 2026-12-08), 적용은 P1-12c (P111-2) |
| 페이지네이션 | LIMIT/OFFSET | LIMIT/OFFSET | OFFSET…FETCH (12c+) | OFFSET…FETCH, ORDER BY 필수 (2012+) |
| 주요 주의점 | timestamptz, jsonb, 배열 | TINYINT(1) 이 boolean, `Instant` 바인딩이 JVM 시간대를 탄다 | DATE 에 시간 포함, 빈 문자열이 NULL, IN 1,000개 한도(23ai 이전) | 암호화 기본 켜짐, 파라미터 2,100개 한도 |
| arm64 테스트 이미지 | 있음 (`postgres:16-alpine`, 시험함) | 있음 (`mariadb:12.3`, 시험함) | 있음 (`gvenzl/oracle-free:23-slim`, 시험함, 서버 23.26.4) | 없음 — 통합 시험 없음 (사람의 결정 「Oracle만, MSSQL은 테스트 생략」, P1-11). 가짜 TDS 서버의 단위 시험만 |
| 상태 | 연결 시험·읽기 전용 풀 구현됨 (P1-07). 조회는 계획 | 연결 시험·읽기 전용 풀 구현됨 (P1-07). 조회는 계획 | 연결 시험·풀 구현됨 (P1-10 (a2b6c39 (2026-12-07))). 쓰기 거부와 조회는 계획 (P1-12b) | 연결 시험·풀 구현됨 (P1-11 (720bb64 (2026-12-08))), 통합 시험 없음. 쓰기 거부는 계획 (P1-12c 의 늘 롤백하는 트랜잭션, P111-2), 조회는 계획 |

- **읽기 전용:** SELECT 전용 정책은 파서, 읽기 전용 트랜잭션, 읽기 전용 계정 권장의 3중 방어다([ADR-004](ADR/ADR-004-select-only-defense.md)). SQL Server 는 읽기 전용을 트랜잭션으로 강제할 수 없으므로 계정 권한과 파서에 의존하고, 연결 테스트에서 쓰기 권한이 있으면 경고한다(계획, P1-12c, 사람의 결정 Q6 「경고만 (권장)」, P107-4). P1-11 의 Provider 도 쓰기를 막지 않는다(`setReadOnly` 는 아무것도 하지 않는다). 방식은 늘 롤백하는 트랜잭션이다(P1-12 의 사람의 결정 Q2, 2026-12-08, 적용은 P1-12c, P111-2). Oracle 은 풀의 readOnly 가 쓰기를 막지 않으므로 P1-12b 가 모든 Oracle 조회를 autoCommit 을 끈 `SET TRANSACTION READ ONLY` 안에서 돌린다(P1-10 의 사람의 결정 Q3, P110-1).
- **스트리밍과 행 제한:** 조회는 스트리밍 한 경로만 쓴다. 행 수 제한은 SQL 재작성 대신 `Statement.setMaxRows(maxRows + 1)` 로 건다(초과 여부를 알 수 있다). 사용자 SQL 을 감싸는 재작성은 SQL Server 의 ORDER BY 제약에서 깨진다. 페이지네이션은 API 별 선택 기능으로 DB 별 구문을 적용한다([ADR-005](ADR/ADR-005-streaming-single-path.md)).
- **드라이버와 모듈:** 드라이버 의존은 `provider-{mssql,oracle,mariadb,postgresql}` 모듈에만 둔다(ArchUnit R6, [ARCHITECTURE.md](ARCHITECTURE.md)). P1-07 에서 `provider-mariadb`(Connector/J 3.5.11)와 `provider-postgresql`(pgjdbc 42.7.14)이, P1-10 (a2b6c39 (2026-12-07))에서 `provider-oracle`(ojdbc17 23.26.3.0.0)이, P1-11 (720bb64 (2026-12-08))에서 `provider-mssql`(mssql-jdbc 13.4.0.jre11)이 생겼다. ArchUnit R6 에 mssql-jdbc 의 최상위 패키지 `microsoft.sql..`·`mssql..` 을 더했다(`com.microsoft.sqlserver..` 는 있었다).
- **통합 테스트:** 업무 DB 통합 테스트는 실제 컨테이너(Testcontainers 2.0.5)를 쓴다. P1-06 에서 뺐고 P1-07 에서 다시 더했다. `integration.sh` 의 Docker 사전 점검이 그래서 필요하다. 다른 서버 버전은 미검증이다(P107-8).
