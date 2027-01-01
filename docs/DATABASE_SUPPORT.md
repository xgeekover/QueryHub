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
jdbc:sqlite:<절대 경로>/queryhub.db?journal_mode=WAL&synchronous=FULL&foreign_keys=true&secure_delete=true&temp_store=MEMORY&busy_timeout=5000&transaction_mode=IMMEDIATE&open_mode=2
```

- 기동할 때 부트스트랩 연결과, Flyway 전과 뒤에 최대 풀 크기만큼 동시에 빌린 풀 연결에서 `PRAGMA journal_mode` = `wal`, `foreign_keys` = 1, `secure_delete` = 1, `temp_store` = 2(MEMORY), `synchronous` = 2(FULL), `busy_timeout` = 5000 을 확인한다. 하나라도 다르면 포트를 열기 전에 기동을 거부한다. P1-12e 부터 `spring.datasource.hikari.connection-init-sql` 은 기동 설정 검사가 이름으로 먼저 거부하고(Hikari 허용 목록, [ADR-034](ADR/ADR-034-startup-configuration-guard.md)), 다른 길로 바뀐 값은 이 확인이 잡는다.
- `spring.datasource.hikari.data-source-properties` 에 `journal_mode`, `synchronous`, `foreign_keys`, `secure_delete`, `temp_store`, `busy_timeout`, `transaction_mode`, `open_mode`(P1-07. sqlite-jdbc 는 연결 속성을 URL 보다 앞세운다)가 있으면(대소문자, `-`, `.` 무시) 이름만으로 거부한다. 메시지는 이 여덟 이름을 `StorePragmas.MANAGED_KEYS` 에서 만들어 든다.
- `secure_delete=true`(P2-06b (b6cd4f6 (2026-12-26)))는 지우거나 바꾼 값의 자리를 0 으로 덮게 한다. 남는 곳은 [SECURITY.md](SECURITY.md) 「SQL 정의의 저장」에 있다.
- `temp_store=MEMORY`(P2-07a (커밋 전))는 SQLite 가 임시로 쓰는 것을 메모리에 두게 한다. 기본값이면 SQL 정의를 지우는 동안 지운 SQL 이 운영체제의 임시 디렉터리에 평문으로 나간다. 대신 지우는 동안 지운 이력만큼 네이티브 메모리를 쓴다([ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 6).
- 데이터 디렉터리 경로에 `?` 가 있으면 거부한다(sqlite-jdbc 는 파일 이름의 `?` 뒤를 URL 옵션으로 읽는다).

### 기동 동작 (구현됨, P1-06)

- P1-12e (4904c35 (2026-12-11))부터 이 모든 것보다 먼저 기동 설정 검사가 돈다: 설정을 모두 읽은 뒤 컨텍스트를 만들기 전에 운영 소스의 `spring.autoconfigure.exclude`, 런타임이 쓰지 않는 접속 설정 여섯 개(`spring.datasource.url`·`username`·`password`, `spring.flyway.url`·`user`·`password`), 허용 목록 밖의 `spring.datasource.hikari.*`, desktop 의 루프백이 아닌 `server.address` 를 거부한다([ADR-034](ADR/ADR-034-startup-configuration-guard.md)). 그때는 데이터 디렉터리, 저장소, 잠금 파일이 만들어지지 않는다.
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

결정은 [ADR-027](ADR/ADR-027-database-provider.md)(승인됨)이다. P1-07 은 연결 시험과 연결마다 읽기 전용 풀까지다. P1-08a 는 P1-07 리뷰 후속(옵션 값의 허용 목록, pgjdbc 의 클라이언트 인증서, 통합 시험의 Ryuk)이다. 연결 정보 저장(`database_connection`, 암호화한 비밀번호)은 P1-08b, 관리 API 는 P1-09, Oracle 은 P1-10 (a2b6c39 (2026-12-07), [ADR-030](ADR/ADR-030-oracle-provider.md)), SQL Server 는 P1-11 (720bb64 (2026-12-08), [ADR-031](ADR/ADR-031-mssql-provider.md))이다. MariaDB·PostgreSQL·Oracle 의 내부 조회 경로(SELECT, 형식 변환, 조회 제한 시간, 최대 행 수, 쓰기 거부)는 P1-12b (48fd558 (2026-12-09), [ADR-032](ADR/ADR-032-read-only-query-path.md), 아래 「조회 경로와 형식 변환」)이다. SQL Server 의 늘 롤백하는 조회 경로와 네 DB 의 쓰기 권한 경고는 P1-12c (78eb16b (2026-12-11), 아래 「조회 경로와 형식 변환」의 「SQL Server」, 「연결 시험의 쓰기 권한 경고」)이고, SQL Server 쪽은 실제 서버로 미검증이다.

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
- 내려받기: 사람의 결정(2026-11-23)에 따라 PostgreSQL 드라이버와 Testcontainers PostgreSQL 모듈만 받았다(repo.maven.apache.org): `postgresql-42.7.14` 의 JAR·POM, `checker-qual-3.55.1` 의 JAR·`.module`·POM, `testcontainers-postgresql-2.0.5` 의 JAR(14,864 바이트)·POM. Connector/J 3.5.11, HikariCP 7.0.2, 나머지 Testcontainers 2.0.5 모듈은 이미 Gradle 캐시에 있었다. 그때는 Gradle 의존성 검증이 없었다(CI-2. P1-12g (e2a4c3f (2026-12-18))부터 있다, [ADR-035](ADR/ADR-035-gradle-dependency-verification.md)).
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
| 읽기 전용 (통합 시험) | 풀 연결의 INSERT 가 SQLState 25006 으로 거부된다. `readOnlyPropagatesToServer` 가 없으면 성공했다. P1-12b (48fd558 (2026-12-09))의 조회 경로는 조회마다 `SET SESSION TRANSACTION READ ONLY` 와 `SET TRANSACTION READ ONLY` 를 더 건다(25006/1792, 아래 「조회 경로와 형식 변환」). 겹친 `SET STATEMENT transaction_read_only=0 FOR <DDL>` 은 그래도 표를 만든다(실행기 수준. P2-05 (57ab428 (2026-12-24))부터 유스케이스가 실행 전에 거부한다, P112B-12 완료). P2-05 부터 조회마다 `sql_mode` 의 따옴표 모드도 뺀다 | 풀 연결의 INSERT 가 25006 으로 거부된다. pgjdbc 기본값 `transaction` 에서는 성공했다. P1-12b (48fd558 (2026-12-09))의 조회 경로는 조회마다 `SET TRANSACTION READ ONLY` 를 더 건다. 여러 문장 안의 COMMIT 뒤의 쓰기는 그래도 커밋된다(실행기 수준. P2-05 (57ab428 (2026-12-24))부터 유스케이스가 실행 전에 거부한다, P112B-11 완료). P2-05 부터 조회마다 `standard_conforming_strings` 도 켠다 | 풀 연결의 INSERT 가 **받아들여진다**(ojdbc17 의 `setReadOnly` 는 클라이언트 표시뿐). autoCommit 을 끄고 `SET TRANSACTION READ ONLY` 하면 INSERT 가 ORA-01456 으로 거부되고, autoCommit 이 켜져 있으면 받아들여진다. P1-12b (48fd558 (2026-12-09))부터 조회 경로가 모든 조회를 autoCommit 을 끈 이 트랜잭션 안에서 돌려 단일 INSERT·UPDATE·DELETE·MERGE 가 72000/1456 으로 거부된다(P1-10 의 사람의 결정 Q3, P110-1 완료). DDL 은 암묵 커밋으로 실행되고 PL/SQL 안의 COMMIT 뒤의 DML 도 커밋된다(실행기 수준. P2-05 (57ab428 (2026-12-24))부터 유스케이스가 실행 전에 거부한다, P112B-1·P112B-10 완료) | 통합 시험 없음. `setReadOnly` 는 아무것도 하지 않는다(javap, `isReadOnly()` 는 언제나 false). `SET TRANSACTION READ ONLY` 가 없다. P1-12b 의 조회 경로는 복호화 전에 거부했고, P1-12c (78eb16b (2026-12-11))부터 늘 롤백하는 트랜잭션으로 조회한다(P1-12 의 사람의 결정 Q2, 2026-12-08, P111-2 완료). 서버가 쓰기를 거부하지 않고 마지막 rollback 이 되돌린다(아래 「조회 경로와 형식 변환」의 「SQL Server」, 미검증) |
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

### 조회 경로와 형식 변환 (구현됨, P1-12b (48fd558 (2026-12-09)), MariaDB·PostgreSQL·Oracle. SQL Server 는 P1-12c (78eb16b (2026-12-11)), 미검증)

결정은 [ADR-032](ADR/ADR-032-read-only-query-path.md)(승인됨)이다. 내부 전용이다(사람의 결정 AR-8 Q1 「내부 전용 (권장)」): HTTP 엔드포인트가 없고 코드와 시험만 `RunReadOnlyQueryUseCase` 를 부른다. P1-12b 는 SQL Server 를 복호화 전에 `UNSUPPORTED_DATABASE_TYPE` 으로 거부했고, P1-12c (78eb16b (2026-12-11))부터 SQL Server 도 조회한다(아래 「SQL Server」, 실제 서버로 미검증).

- **실행 전의 SQL 검사 (P2-05 (57ab428 (2026-12-24))):** 유스케이스가 복호화와 풀보다 먼저 SQL 을 검사하고([ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md)) SELECT 문장 하나가 아니거나 금지 함수를 부르면 `SQL_REJECTED` 로 거부한다. 그래서 이 절의 표에서 INSERT, DDL, CALL, PL/SQL 블록, 여러 문장, `SLEEP`·`pg_sleep`·`BENCHMARK` 의 결과는 검사기를 건너뛴 **실행기 수준**의 관찰이고, 유스케이스로는 DB 에 닿지 않는다. 받는 SELECT 의 결과는 유스케이스로 본 것이다. DB 마다 다른 금지 함수 목록과 서버의 어휘를 대조한 표는 ADR-036 결정 6·11 에 있다. SQL Server 의 시험은 단위 시험만이고, 검사기가 기대는 T-SQL 의 읽기는 SQL Server 2022(16.0.4335.5)에서 한 번 확인했다(되풀이하는 시험은 없다, ADR-036 결정 11). 네 DB 모두 숫자와 뒤의 낱말은 띄어 쓴다: `1.5a`, `1.5AS x`, Oracle 의 `1.5f` 는 `LEXICAL_ERROR` 다. 괄호가 있는 `CURRENT_DATE()`·`CURRENT_TIMESTAMP()` 도 `LEXICAL_ERROR` 이므로 MariaDB 에서는 괄호를 빼거나 `CURDATE()`·`NOW()` 를 쓴다. 이름이 `sel` 인 열은 따옴표로 싸고 파라미터는 다른 이름을 쓴다(`SEL` 은 파서만 `SELECT` 로 읽으므로 `NOT_SELECT` 다). PostgreSQL 은 `x.f` 와 `(식).f` 로도 함수를 부르므로(`postgres:16` 의 관찰) 점 뒤의 이름도 목록과 맞춘다. 그래서 목록에 맞는 이름의 열(`nextval`, `lo_` 로 시작하는 열 등)은 PostgreSQL 에서 한정하지 않고 쓰거나, 열 별칭 목록이나 부분 질의로 이름을 바꿔 쓴다(ADR-036 「결과」의 알려진 잘못된 거부). SQL Server 에서는 T-SQL 의 SELECT 하나에 있는 낱말과 절만 받는다(ADR-036 결정 12, 두 목록은 Microsoft 의 문서에서 왔다): `LIMIT`, `DIV`, `REGEXP`, `::` 같은 다른 DB 의 문법과, 따옴표 없이 이름으로 쓴 T-SQL 예약어는 `NOT_SELECT` 다. 이름이 `interval`, `prior`, `final`, `only` 인 열·별칭·표는 자리에 따라 거부되므로 대괄호로 싼다(`[interval]`). 표에 별칭이 없으면 조인 힌트 앞의 `LEFT`·`RIGHT` 에 `OUTER` 를 붙인다(`LEFT OUTER MERGE JOIN`). `OFFSET … ROWS` 에는 `ORDER BY` 가, `FETCH` 에는 `OFFSET` 이 있어야 한다. Oracle 에서는 이름이 `nextval` 인 표나 속성을 한정해서 쓰면 거부하고, 한 부분이 `dbms_`·`utl_` 로 시작하는 이름은 표나 스키마의 이름이어도 점으로 이어 쓰면 거부한다(`app.dbms_log`, `dbms_app.t`). 실행기는 검사한 DB 종류의 풀에서만 실행한다([ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 12).
- **드라이버가 글을 바꾸지 않는지의 확인 (P2-07a (커밋 전), [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 13):** 실행기는 `prepareStatement` 바로 앞에 `Connection.nativeSQL` 의 답을 보낼 글과 견주고, 드라이버가 글을 바꾸면 보내지 않고 `SQL_REJECTED` 로 끝낸다. 연결이 끊겼거나 닫혀서 생긴 예외는 `CONNECTION_FAILED` 다. 네 드라이버 모두 이 호출로 서버와 통신하지 않는다(javap).

  | DB | 드라이버 | `nativeSQL` 의 답 | 견주는 법 |
  |---|---|---|---|
  | MariaDB | Connector/J 3.5.11 | 이스케이프를 고친 글 | 글자 그대로 |
  | PostgreSQL | pgjdbc 42.7.14 | `$1` 을 넣고 빈 문장의 `;` 를 버린 글. 이스케이프는 고치지 않는다 | 번호와 버린 `;` 를 되돌리고, 이스케이프는 `Parser.replaceProcessing` 으로 본다 |
  | Oracle | ojdbc 23.26.3 | `:1 ` 을 넣고 그 뒤의 공백을 줄인 글, 이스케이프를 고친 글 | 번호와 그 공백을 되돌린다 |
  | SQL Server | mssql-jdbc 13.4.0 | **받은 글 그대로** | Provider 가 `{limit` 과 글 맨 앞의 `{` 를 직접 찾는다 |

  사용자가 쓸 수 없는 글(`{fn …}`, SQL Server 의 `{limit` 이 든 문자열, Oracle 의 `JSON_OBJECT(k : v)` 등)과 피하는 법은 같은 ADR 의 「결과」에 있다.
- **주석과 힌트 (P2-07a (커밋 전), 사람의 결정 Q11 「주석을 빼고 보내기 (권장)」, [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 13):** 주석은 DB 로 보내지 않는다. 드라이버가 주석의 끝을 서버와 다르게 읽어 주석을 코드로 만드는 일이 있었기 때문이다. 보낼 글에서 주석은 같은 길이의 공백이 되고, 주석 안의 줄 바꿈은 남는다. 저장한 SQL 은 그대로다.

  | DB | 남겨서 보내는 힌트 | 거부하는 것 (`LEXICAL_ERROR`) |
  |---|---|---|
  | MariaDB | `SELECT` 바로 뒤의 `/*+ … */` | 내용에 `--`, `/*`, `{`, `}`, 백슬래시, 힌트 안에서 닫히지 않거나 서로 겹친 따옴표(`'`, `"`, `` ` ``)가 있는 힌트. 빼면 다르게 읽히는 주석(`1--/*c*/2`). 글에 `{` 가 있을 때 힌트에 붙여 쓴 `*` 와 `/`(`/*+ … */*` 는 `/*+ … */ *` 로 띄운다). 실행되는 주석 `/*! … */`·`/*M! … */` 은 전처럼 `EXECUTABLE_COMMENT` 다 |
  | PostgreSQL | `SELECT` 바로 뒤와 글의 맨 앞의 `/*+ … */`(확장 `pg_hint_plan` 이 읽는 자리) | 내용에 `--`, `/*`, `{`, `}`, 백슬래시, 힌트 안에서 닫히지 않거나 서로 겹친 따옴표(`'`, `"`, `` ` ``)가 있는 힌트. 빼면 줄 바꿈을 넘어 이어지는 두 문자열 사이의 블록 주석(`'a' /*c*/⏎'b'`. 서버에는 구문 오류인 글이다). `/*/` 로 시작하는 주석은 전처럼 거부한다 |
  | Oracle | `SELECT` 바로 뒤의 `/*+ … */` | 내용에 `--`, `/*`, `{`, `}`, 백슬래시, 힌트 안에서 닫히지 않거나 서로 겹친 따옴표(`'`, `"`, `` ` ``)가 있는 힌트. `SELECT` 바로 뒤의 줄 힌트 `--+`(`/*+ … */` 로 쓴다) |
  | SQL Server | 없다. 힌트는 주석이 아니라 코드(`WITH ( … )`, `OPTION ( … )`)다 | 주석 때문에 새로 거부하는 것은 없다. `/*+ … */` 와 `--+` 도 보통의 주석으로 뺀다 |

  - 「바로 뒤」는 사이에 공백과 다른 주석만 있다는 뜻이다. 서브쿼리와 `WITH` 안의 `SELECT` 도 같다. 다른 자리의 `/*+ … */`(`SELECT DISTINCT /*+ … */`)는 보통의 주석이다. 어느 서버가 어느 힌트를 읽는지는 일반 지식이고 서버로 보지 않았다.
  - 힌트는 쓴 글자 그대로 보내고 QueryHub 는 그 뜻을 보지 않는다([SECURITY.md](SECURITY.md) 「읽기 전용 조회 경로」).
  - 주석이 가지 않으므로 DB 의 로그와, 실행한 문장을 보여 주는 DB 의 뷰에는 주석 자리가 비어 있다. 주석으로 조회를 가려내던 도구는 QueryHub 의 조회를 알아보지 못한다. 네 DB 가 같다.
- **따옴표 모드의 고정 (P2-05 (57ab428 (2026-12-24)), 사람의 결정 「조회마다 고정 (권장)」, ADR-036 결정 7):** PostgreSQL 은 조회마다 `SET standard_conforming_strings = on`, MariaDB 는 세션 `sql_mode` 에서 `ANSI_QUOTES`, `NO_BACKSLASH_ESCAPES`, `ANSI`, `ORACLE`, `MSSQL`, `DB2`, `MAXDB`, `POSTGRESQL` 을 뺀다. 그래서 `ANSI_QUOTES` 를 켠 MariaDB 에서도 조회 경로의 `"x"` 는 문자열이다(열 이름은 백틱으로 쓴다). `sql_mode=ORACLE` 의 문법도 조회 경로에서는 쓸 수 없다(`<시퀀스>.nextval` 도 그렇다: 전역 `sql_mode` 가 `ORACLE` 인 `mariadb:12.3` 에서 유스케이스의 답은 1109 이고 시퀀스는 나아가지 않았다). 다른 모드는 그대로다. Oracle 과 SQL Server 에는 고정이 없다.
- **실행 틀:** 빌림 → `setAutoCommit(false)` → `rollback()` → (MariaDB 만) `SET SESSION TRANSACTION READ ONLY` → (P2-05 부터 MariaDB·PostgreSQL) 따옴표 모드의 고정 → `SET TRANSACTION READ ONLY` → (P2-07a (커밋 전)부터) `nativeSQL(sql)` 과 `driverKeepsText`(드라이버가 글을 바꾸면 `SQL_REJECTED`, [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 13) → `prepareStatement(sql, TYPE_FORWARD_ONLY, CONCUR_READ_ONLY)` → `setQueryTimeout` → `setMaxRows(maxRows + 1)` → `setFetchSize` → `execute()` → `getResultSet()` → (PostgreSQL·Oracle) 여러 결과의 확인 → 행 → (MariaDB) 여러 결과의 확인. 결과 집합이 없으면 NOT_A_QUERY 이고 rollback 뒤 연결을 풀에서 내보낸다(사람의 결정 B4). 둘째 결과(결과 집합이나 갱신 수)가 있으면 `MULTIPLE_STATEMENTS`(고정 메시지 「여러 결과를 돌려주는 호출입니다. 한 번에 조회 하나만 실행할 수 있습니다.」)이고 rollback 뒤 내보낸다(사람의 결정 B5). 3회차부터 모든 DB 에서 성공한 조회(소비자의 멈춤과 잘림 포함)만 rollback 다음 close 로 연결을 풀에 돌려주고, 실행 틀이 시작된 뒤의 실패는 모두 rollback 다음 내보내기다(Queen 의 정함, 리뷰 2회차 C2-R1, B5 의 목표를 구현한다). 빌리기 실패는 아무것도 내보내지 않는다. commit 은 없다. 실행기 자신은 SQL 을 검사하지 않는다([ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 9, 12).
- **한도(사람의 결정 B2 「1천/10만 행, 넘으면 잘림 (권장)」, AR-8 Q7):** 제한 시간 기본 30 초·1–300 초, 최대 행 수 기본 1,000·1–100,000, fetchSize 기본 500·1–5,000, 칸 1,048,576 자·1,048,576 바이트. 넘는 행과 칸은 잘리고 잘림 표시가 남는다(오류가 아니다).
- **형식(사람의 결정 B1 「자리표시, LOB은 읽음 (권장)」):** Provider 의 훅이 먼저, 그다음 `java.sql.Types` 의 공통 표. BOOLEAN·BIT(정밀도 ≤ 1) → BOOL, BIT(2 이상) → BINARY, TINYINT·SMALLINT·INTEGER·BIGINT → INTEGER(`getLong`), DECIMAL·NUMERIC → DECIMAL, REAL·FLOAT·DOUBLE → DOUBLE, CHAR·VARCHAR·LONGVARCHAR·N 변형·ROWID → TEXT(`getString`), CLOB·NCLOB → TEXT(길이를 정한 `getSubString`, `free`), BINARY·VARBINARY·LONGVARBINARY → BINARY(`getBytes`), BLOB → BINARY(길이를 정한 `getBytes`, `free`), DATE·TIME·TIME_WITH_TIMEZONE·TIMESTAMP·TIMESTAMP_WITH_TIMEZONE → `LocalDate`·`LocalTime`·`OffsetTime`·`LocalDateTime`·`OffsetDateTime`(`getObject(i, Class)`). 나머지는 UNSUPPORTED: 값을 읽지 않고 모든 칸이 `Unsupported(형식 이름)` 이다. `getObject(int)` 는 부르지 않는다.

관찰한 형식 (AC9, 통합 시험 `queryPathReadsEveryMappedTypeAndNullsThroughTheRealUseCase`, 표 `qh_types` 의 값 행 하나와 NULL 행 하나). NULL 행은 읽는 열마다 `QueryValue.Null` 이고, UNSUPPORTED 열은 두 행 모두 자리 표시다. 다섯 java.time 형식의 `getObject(i, Class)` 는 세 드라이버 모두 읽었다.

MariaDB (`mariadb:12.3`, Connector/J 3.5.11):

| DB 형식 | 드라이버가 알린 JDBC 번호와 이름 | 값 종류 | 값 행에서 읽은 값 |
|---|---|---|---|
| BOOLEAN | 16 `BOOLEAN` | BOOL | true |
| TINYINT | -6 `TINYINT` | INTEGER | -7 |
| SMALLINT | 5 `SMALLINT` | INTEGER | -300 |
| INT | 4 `INTEGER` | INTEGER | 2147483647 |
| INT UNSIGNED | 4 `INTEGER UNSIGNED` | INTEGER (훅이 바꾸지 않는다) | 4294967295 |
| BIGINT | -5 `BIGINT` | INTEGER | -9223372036854775808 |
| BIGINT UNSIGNED | -5 `BIGINT UNSIGNED` | DECIMAL (훅) | 18446744073709551615 |
| DECIMAL(10,2) | 3 `DECIMAL` | DECIMAL | 12345678.91 |
| FLOAT | 7 `FLOAT` | DOUBLE | 1.5 |
| DOUBLE | 8 `DOUBLE` | DOUBLE | 2.25 |
| CHAR(3) | 1 `CHAR` | TEXT | abc |
| VARCHAR(20) | 12 `VARCHAR` | TEXT | 가나다 |
| TEXT | 12 `TEXT` | TEXT | long text |
| ENUM('a','b') | 1 `CHAR` | TEXT | b |
| SET('x','y') | 1 `CHAR` | TEXT | x,y |
| JSON | -1 `JSON` | TEXT | `{"k": 1}` |
| BINARY(2) | -3 `BINARY` | BINARY | 01 02 |
| VARBINARY(10) | -3 `VARBINARY` | BINARY | 0a 0b 0c |
| BLOB | -3 `BLOB` | BINARY (`getBytes`, Blob 경로가 아니다) | de ad be ef |
| BIT(8) | -7 `BIT` (정밀도 8) | BINARY | a5 |
| DATE | 91 `DATE` | DATE | 2026-12-09 |
| TIME(6) | 92 `TIME` | TIME | 10:11:12.123456 |
| DATETIME(6) | 93 `DATETIME` | TIMESTAMP | 2026-12-09T10:11:12.123456 |
| TIMESTAMP(6) | 93 `TIMESTAMP` | TIMESTAMP | 2026-12-09T10:11:12.123456 (세션 시간대 SYSTEM = UTC, 쓴 글자 그대로) |
| YEAR | 91 `YEAR` | DATE | 2026-01-01 |
| POINT | -3 `POINT` | UNSUPPORTED (훅) | 자리 표시 |

PostgreSQL (`postgres:16-alpine`, pgjdbc 42.7.14):

| DB 형식 | 드라이버가 알린 JDBC 번호와 이름 | 값 종류 | 값 행에서 읽은 값 |
|---|---|---|---|
| boolean | -7 `bool` | BOOL (훅) | true |
| smallint | 5 `int2` | INTEGER | -300 |
| integer | 4 `int4` | INTEGER | 2147483647 |
| bigint | -5 `int8` | INTEGER | -9223372036854775808 |
| numeric(10,2) | 2 `numeric` | DECIMAL | 12345678.91 |
| real | 7 `float4` | DOUBLE | 1.5 |
| double precision | 8 `float8` | DOUBLE | 2.25 |
| char(3) | 1 `bpchar` | TEXT | abc |
| varchar(20) | 12 `varchar` | TEXT | 가나다 |
| text | 12 `text` | TEXT | long text |
| bytea | -2 `bytea` | BINARY | 0a 0b 0c |
| date | 91 `date` | DATE | 2026-12-09 |
| time | 92 `time` | TIME | 10:11:12.123456 |
| timetz | 92 `timetz` | TIME_TZ (훅) | 10:11:12.123456+09:00 |
| timestamp | 93 `timestamp` | TIMESTAMP | 2026-12-09T10:11:12.123456 |
| timestamptz | 93 `timestamptz` | TIMESTAMP_TZ (훅) | 2026-12-09T01:11:12.123456Z (+09 로 넣은 값이 UTC 오프셋으로 온다) |
| uuid, json, jsonb, interval, inet, cidr | 1111 과 각 이름 | TEXT (훅) | 글 그대로. jsonb 는 `{"k": 1}` 로 정규화되고 interval 은 `1 day 02:03:04` |
| integer[] | 2003 `_int4` | UNSUPPORTED | 자리 표시 |
| xml | 2009 `xml` | UNSUPPORTED | 자리 표시 |
| point | 1111 `point` | UNSUPPORTED | 자리 표시 |

Oracle (`gvenzl/oracle-free:23-slim`, 서버 23.26.4, ojdbc17 23.26.3.0.0):

| DB 형식 | 드라이버가 알린 JDBC 번호와 이름 | 값 종류 | 값 행에서 읽은 값 |
|---|---|---|---|
| NUMBER(10,2) | 2 `NUMBER` | DECIMAL | 12345678.91 |
| NUMBER | 2 `NUMBER` (정밀도 0, 소수 자리 수 -127) | DECIMAL | 42 |
| INTEGER | 2 `NUMBER` (정밀도 38) | DECIMAL | 7 |
| FLOAT(10) | 2 `NUMBER` (소수 자리 수 -127) | DECIMAL | 1.5 |
| BINARY_FLOAT | 100 `BINARY_FLOAT` | DOUBLE (훅) | 1.5 |
| BINARY_DOUBLE | 101 `BINARY_DOUBLE` | DOUBLE (훅) | 2.25 |
| BOOLEAN | 16 `BOOLEAN` | BOOL | true |
| CHAR(3) | 1 `CHAR` | TEXT | abc |
| VARCHAR2(20) | 12 `VARCHAR2` | TEXT | 가나다 |
| NCHAR(3) | -15 `NCHAR` | TEXT | abc |
| NVARCHAR2(20) | -9 `NVARCHAR2` | TEXT | 가나다 |
| CLOB | 2005 `CLOB` | TEXT (길이를 정한 Clob 읽기) | clob 가나다 |
| NCLOB | 2011 `NCLOB` | TEXT | nclob 가나다 |
| RAW(10) | -3 `RAW` | BINARY | 0a 0b 0c |
| BLOB | 2004 `BLOB` | BINARY (길이를 정한 Blob 읽기) | de ad be ef |
| DATE | 93 `DATE` | TIMESTAMP (훅) | 2026-12-09T10:11:12 |
| TIMESTAMP | 93 `TIMESTAMP` | TIMESTAMP | 2026-12-09T10:11:12.123456 |
| TIMESTAMP WITH TIME ZONE | -101 `TIMESTAMP WITH TIME ZONE` | TIMESTAMP_TZ (훅) | 2026-12-09T10:11:12.123456+09:00 (오프셋을 지킨다) |
| TIMESTAMP WITH LOCAL TIME ZONE | -102 `TIMESTAMP WITH LOCAL TIME ZONE` | TIMESTAMP (훅) | 세션 시간대(= JVM 기본 시간대)의 `LocalDateTime`. `…10:11:12.123456 +00:00` 로 넣은 값이 이 머신에서 19:11:12.123456 이었다. 시험은 기대값을 `ZoneId.systemDefault()` 로 계산한다 |
| INTERVAL YEAR TO MONTH | -103 `INTERVALYM` | TEXT (훅) | 1-2 |
| INTERVAL DAY TO SECOND | -104 `INTERVALDS` | TEXT (훅) | 3 4:5:6.7 |
| ROWID | -8 `ROWID` | TEXT | AAAR3sAAEAAAACXAAA |
| UROWID | -8 `ROWID` | TEXT | AAAR3sAAEAAAACXAAB |
| JSON | 2016 `JSON` | UNSUPPORTED (훅) | 자리 표시 |
| BFILE | -13 `BFILE` | UNSUPPORTED (훅) | 자리 표시 |

- Oracle 훅의 이름 갈래 「FLOAT」·「UROWID」는 ojdbc17 이 NUMBER·ROWID 로 알려 쓰이지 않는다(대비로 둔다). Oracle 의 JSON 열은 ASSM 표 공간이 필요해 시험 표를 `TABLESPACE USERS` 에 만들었다.

관찰한 실패 코드와 시간 (AC10–AC12, 제한 시간 1 초, 허용 1 초 + 5 초):

| DB | 단일 쓰기 문장(INSERT, UPDATE, DELETE. Oracle 은 MERGE 도) | 제한 시간 |
|---|---|---|
| MariaDB | `READ_ONLY_VIOLATION` 25006/1792 | `SELECT SLEEP(5)` → `TIMEOUT` 70100/1969, 약 1.0 초 |
| PostgreSQL | `READ_ONLY_VIOLATION` 25006/0 | `SELECT pg_sleep(5)` → `TIMEOUT` 57014/0, 약 1.02 초 |
| Oracle | `READ_ONLY_VIOLATION` 72000/1456 | CPU 를 쓰는 SELECT(`all_objects` 의 곱, 최대 3 억 행) → `TIMEOUT` 72000/1013, 약 1.2–1.9 초(run B, B2, 2회차 run 1 의 1.86 초) |

- 관리자가 센 표의 행 수와 내용은 거부 뒤에도 같았다. 같은 읽기 사용자는 풀 밖의 평범한 연결로는 쓸 수 있었다(대조). 이 표는 한 호출에 한 문장일 때다. 한 호출이 쓰기를 커밋하는 길은 아래 「한 호출의 여러 문장」, 「MariaDB 의 겹친 SET STATEMENT」와 CREATE TABLE 표의 Oracle 줄이다.
- 조회마다의 읽기 전용 트랜잭션만으로(리뷰 B-R3, `thePerQueryReadOnlyTransactionAloneRefusesWritesWithoutTheSessionReset`): 세션 되돌리기 문장을 뺀 MariaDB Provider 로 만든 실행기에서 날것의 풀 세션을 읽기·쓰기로 바꿔도 조회 경로의 INSERT 는 `READ_ONLY_VIOLATION` 25006/1792 다. 3회차의 관찰(`[CONNECTION_ID, 세션 읽기 전용]`): 날것 확인 `[103, OFF]` → 세션 되돌리기 없는 조회 경로의 SELECT 성공 뒤 날것 확인 `[103, OFF]`(같은 연결, 세션은 읽기·쓰기 그대로) → 조회 경로의 INSERT 는 `READ_ONLY_VIOLATION` 25006/1792 → 날것 확인 `[104, ON]`(실패한 INSERT 의 연결을 내보내 새 연결이다). 표는 비어 있었다. 2회차에는 INSERT 뒤에도 같은 연결 `[90, OFF]` 였다(실패를 내보내기 전).
- 연결 상태(AC11, maxPoolSize 1): 성공한 조회 뒤, 실패한 조회 뒤, 다음 성공 뒤 모두 다음에 빌린 연결이 `getAutoCommit()` true, `isReadOnly()` true 였다(3회차부터 실패 뒤의 연결은 새 물리 연결이다). 날것의 풀 연결로 세션을 읽기·쓰기로 바꾸면(MariaDB `SET SESSION TRANSACTION READ WRITE`, PostgreSQL `SET SESSION CHARACTERISTICS AS TRANSACTION READ WRITE`) 날것의 INSERT 는 들어가지만 조회 경로의 INSERT 는 여전히 거부된다. Oracle 에서 ORA-01453 은 없었다.
- 제한 시간 뒤(AC12): 같은 풀(maxPoolSize 1)의 `SELECT 1` 이 되고, 읽기 사용자의 세션은 1 개, 런타임을 닫은 뒤 0 개였다.
- Oracle 의 `BEGIN DBMS_SESSION.SLEEP(5); END;` 는 제한 시간 1 초로 끊기지 않았다: 약 5.0 초 뒤 `NOT_A_QUERY` 다(명시적 `cancel()` 과 `oracle.net.disableOob` 로도 같았다, run B 의 임시 관찰. 이 머신은 Docker Desktop, macOS). 시험 `aPlsqlSleepOutcomeUnderTheQueryTimeoutIsObserved`(2회차에서 이름을 바꿨다, 리뷰 B-R4) 는 CI 네트워크에서 다를 수 있어 「5 초 이상의 NOT_A_QUERY」와 「6 초 안의 TIMEOUT 72000/1013」을 모두 받는다(BACKLOG P112B-2).
- MariaDB 가 오류 없이 자른 결과(`serverSideCutsWithoutAnErrorAreObserved`): `max_statement_time` 에 걸린 `SELECT BENCHMARK(100000000, MD5('qh'))` 는 오류 없이 끝나고 실행기의 기한이 `TIMEOUT`(SQLState 없음, 코드 0, 약 1.01 초)으로 바꾼다. 5,000 단계의 재귀 CTE 는 `max_recursive_iterations`(1000)에서 오류 없이 1,001 행으로 멈췄고 잘림으로 표시되지 않는다(P112B-3).

최대 행 수와 fetchSize (AC13, 세 DB): 15 행에 최대 10 → 10 행, 잘림. 10 행에 최대 10 → 잘림 아님. 7,005 행에 최대 7,000·fetchSize 5,000 → 7,000 행이 차례대로, 잘림. 행 원천은 MariaDB 가 100 단계 재귀 CTE 의 곱(`max_recursive_iterations` 를 피한다), PostgreSQL 이 `generate_series`, Oracle 이 `CONNECT BY LEVEL` 이다. 대량 조회의 힙은 재지 않았다(Phase 5).

CREATE TABLE (AC14, 표를 만들 권한이 있는 읽기 사용자, B4 뒤의 최종 결과):

| DB | 풀 세션 그대로 | 조회 경로의 `SET SESSION … READ WRITE` | 그 뒤의 CREATE TABLE | 날것의 읽기·쓰기 세션 뒤의 CREATE TABLE |
|---|---|---|---|---|
| MariaDB | `READ_ONLY_VIOLATION` 25006/1792, 표 없음 | `NOT_A_QUERY`(연결을 내보낸다) | 25006/1792, 표 없음 | 25006/1792, 표 없음 |
| PostgreSQL | 25006/0, 표 없음 | `NOT_A_QUERY` | 25006/0, 표 없음 | 25006/0, 표 없음 |
| Oracle | `NOT_A_QUERY`, **표가 생긴다**(DDL 의 암묵 커밋, P112B-1) | 해당 없음(세션 읽기 전용이 없다) | — | — |

- B4 전의 run B 에서 MariaDB 는 조회 경로의 `SET SESSION TRANSACTION READ WRITE` 가 실행되고 풀 연결에 남아 다음 CREATE TABLE 이 `NOT_A_QUERY` 로 커밋됐다(표가 생겼다). 날것의 읽기·쓰기 세션 뒤도 같았다. 그 관찰이 사람의 결정 B4 「둘 다 적용 (권장)」의 까닭이다.

NOT_A_QUERY 뒤의 연결 (AC19, `aNotAQueryStatementsConnectionIsEvictedAndItsSessionChangeIsGone`, maxPoolSize 1, run B2 의 전체 실행. 번호는 실행마다 다르다):

| DB | 조회 경로의 세션 변경(→ NOT_A_QUERY) | 확인 값 | 앞 | 뒤 | 같은 연결의 날것 대조 |
|---|---|---|---|---|---|
| MariaDB | `USE information_schema` | `CONNECTION_ID()`, `DATABASE()` | 66, qh_it | 67, qh_it (새 연결, 변경이 안 보인다) | 67, information_schema |
| PostgreSQL | `PREPARE qh_marker AS SELECT 1` | `pg_backend_pid()`, `pg_prepared_statements` 의 수 | 124, 0 | 125, 0 | 125, 1 |
| Oracle | `ALTER SESSION SET CURRENT_SCHEMA = system` | SID 와 AUDSID, `CURRENT_SCHEMA` | 209,30064, QH_READER | 209,30065, QH_READER | 209,30065, SYSTEM |

- PostgreSQL 은 준비된 문장이 rollback 뒤에도 남아서 `PREPARE` 를 쓴다(`SET` 은 트랜잭션과 함께 되돌려진다). Oracle 은 SID 를 다시 써서 AUDSID 와 묶어 본다(AUDSID 가 바뀌었다).

한 호출의 여러 문장 (AC20, 사람의 결정 B5 「사후 감지+기록 (권장)」, 개발 2회차 run 1·1b, maxPoolSize 1. 공통 시험 `aCallWithSeveralStatementsHasThePinnedOutcome` 과 DB 별 시험. 번호는 실행마다 다르다):

| DB | 조회 경로의 호출 | 결과 | 연결 | 쓰기 |
|---|---|---|---|---|
| PostgreSQL | `SELECT 1; COMMIT; BEGIN READ WRITE; INSERT INTO probe VALUES (21); COMMIT` | `MULTIPLE_STATEMENTS`(SQLState 없음, 코드 0). 소비자는 열도 행도 받지 않았다 | 내보냄(backend pid 135 → 136) | **커밋됨**(표에 21, P112B-11) |
| PostgreSQL | `SELECT 1; COMMIT; SET search_path TO qh_marker_schema` | `MULTIPLE_STATEMENTS` | 내보냄(pid 141 → 142). 다음 조회의 search_path 는 `"$user", public` 이고, 같은 연결의 날것 대조는 `qh_marker_schema` 였다 | — |
| Oracle | `BEGIN COMMIT; INSERT INTO probe VALUES (21); COMMIT; END;` | `NOT_A_QUERY`(결과 집합이 없다) | 내보냄(SID 209 를 다시 썼고 AUDSID 30074 → 30075) | **커밋됨**(21, P112B-10) |
| MariaDB | `SELECT 1; INSERT INTO probe VALUES (21)` | `QUERY_FAILED` 42000/1064(드라이버의 거부, 고정 속성 `allowMultiQueries=false`) | 3회차부터 내보냄(CONNECTION_ID 85 → 86, 모든 실패와 같다). 2회차에는 내보내지 않았다(77 → 77) | 없음 |
| MariaDB | `CALL qh_two_rows()`(`SQL SECURITY INVOKER`, `SELECT 1 AS n UNION ALL SELECT 2`, 읽기 사용자에게 EXECUTE) | 행 1, 2 가 소비자에게 간 뒤 `MULTIPLE_STATEMENTS`(끝의 OK 패킷, 행 뒤의 확인 `AFTER_ROWS`) | 내보냄(CONNECTION_ID 96 → 97) | —(P112B-14) |

- pgjdbc 42.7.14 의 관찰(실행기와 같은 조건: autoCommit 끔, forward-only, fetchSize 2): `execute()` 가 돌아올 때 모든 문장이 이미 실행됐다. `getMoreResults(KEEP_CURRENT_RESULT)` 는 메모리에 있는 결과 사슬만 넘기고 I/O 가 없으며 현재 결과 집합을 닫지 않는다(javap). `SELECT n FROM generate_series(1,3); SELECT 2; COMMIT` 은 `execute=true`, 둘째 결과 집합 true, 그다음 false, 갱신 수 0 이었고, 첫 결과 집합은 행 1, 2 뒤 34000 으로 실패했다: 같은 호출의 COMMIT 이 fetchSize 의 포털을 닫았다. 실행기는 그 전에 MULTIPLE_STATEMENTS 로 실패한다.
- MariaDB 의 확인이 행 뒤인 까닭: Connector/J 3.5.11 은 `getMoreResults(KEEP_CURRENT_RESULT)` 에 `Result.fetchRemaining()` 으로 답해 첫 결과 전체(최대 maxRows + 1 행)를 첫 행 전에 버퍼에 올린다(javap). 그래서 MariaDB 는 행을 다 준 뒤 `CLOSE_CURRENT_RESULT` 로 확인한다(Queen 의 정함, ADR-005 의 스트리밍). 메모리는 재지 않았다.

PostgreSQL 의 실패한 꼬리 (`aMultiStatementCallWhoseTailFailsIsEvictedAndItsSessionChangeIsGone`, 개발 2회차 run 1b. 3회차부터는 모든 DB 의 「실패하면 내보낸다」 규칙이 덮고 시험은 그대로 통과한다):

| 호출 | 조회 경로 | 같은 풀 연결의 날것 대조(autoCommit 끔, 실행기와 같다) |
|---|---|---|
| `SELECT 1; COMMIT; SET search_path TO qh_marker_schema; SELECT 1/0` | `QUERY_FAILED` 22012/0, 다음 조회는 새 backend, search_path `"$user", public` | 22012, search_path `"$user", public`(COMMIT 뒤의 암묵 트랜잭션을 실패한 `SELECT 1/0` 이 버려 SET 도 되돌려졌다) |
| `SELECT 1; COMMIT; SET search_path TO qh_marker_schema; COMMIT; SELECT 1/0` | `QUERY_FAILED` 22012/0, 다음 조회는 새 backend, search_path `"$user", public` | 22012, search_path **`qh_marker_schema`**(내보내지 않는 연결에는 세션 변경이 남는다) |

- 실패한 조회의 연결을 내보낸 뒤에도 기존 시험(AC11 의 빌림 상태, AC12 의 제한 시간과 그 뒤의 쓸 수 있는 풀, AC14)이 통과했다. 3회차의 제한 시간: PostgreSQL `pg_sleep` 57014 1028 ms, MariaDB `SLEEP` 70100/1969 1009 ms, Oracle CPU 를 쓰는 SELECT 72000/1013 1842 ms, Oracle `DBMS_SESSION.SLEEP` NOT_A_QUERY 5092 ms. 3회차부터는 모든 DB 에서 실패한 조회마다 다음 조회가 새 물리 연결이다(P112B-15).

MariaDB 의 겹친 SET STATEMENT (리뷰 A-R2, 사람의 결정 B6 「남은 위험으로 기록 (권장)」, `aNestedSetStatementForCreateTableHasThePinnedOutcome`, 개발 2회차 run 1):

- `SET STATEMENT transaction_read_only=0 FOR CREATE TABLE qh_ddl_probe (id INT)` 는 `NOT_A_QUERY`(SQLState 없음, 코드 0)이고 **표가 생긴다**(DDL 의 암묵 커밋, P112B-12). 그 한 문장 동안 B4 의 세션 읽기 전용과 조회마다의 `SET TRANSACTION READ ONLY` 가 함께 풀린다.
- `SET STATEMENT transaction_read_only=0 FOR INSERT INTO probe VALUES (32)` 도 거부되지 않고 `NOT_A_QUERY` 다. 실행 틀의 마지막 rollback 이 행을 지워 표는 비어 있었다.

PostgreSQL 의 numeric NaN·±Infinity (리뷰 A-R3, `numericNanAndInfinityFailTheWholeQuery`, 개발 2회차 run 1): `numeric` 의 NaN, Infinity, -Infinity 는 각각 조회 전체가 `QUERY_FAILED` 22003/0 이다(`getBigDecimal` 이 던진다). `[1.5, NaN]` 은 1 행을 소비자에게 준 뒤 22003/0 으로 실패한다(2회차에는 값 읽기의 실패라 내보내지 않았고, 3회차의 규칙부터는 값 읽기 실패도 내보낸다: 단위 시험). 대조: `double precision` 의 NaN 은 `Double(NaN)` 으로 읽힌다. 값의 모델은 바꾸지 않았다(P112B-13).

실패 전의 세션 변경과 실패 뒤의 연결 (Queen 의 정함 C2-R1, 개발 3회차 run 1, maxPoolSize 1, 공통 도우미 `failedSessionChange`. 날것 대조는 실패 뒤 조회와 같은 물리 연결에서 돈다):

| DB | 조회 경로의 호출 | 결과 | 앞 | 뒤 | 같은 연결의 날것 대조 |
|---|---|---|---|---|---|
| Oracle | `BEGIN EXECUTE IMMEDIATE 'ALTER SESSION SET CURRENT_SCHEMA=SYSTEM'; RAISE_APPLICATION_ERROR(-20001,'x'); END;` | `QUERY_FAILED` 72000/20001 | SID,AUDSID 206,30115, `CURRENT_SCHEMA` QH_READER | 206,30116(SID 를 다시 썼고 AUDSID 가 새 세션), QH_READER | 72000/20001, **SYSTEM** |
| MariaDB | `CALL qh_session_then_signal()`(관리자가 만든 `SQL SECURITY INVOKER BEGIN SET SESSION div_precision_increment = 9; SIGNAL SQLSTATE '45000'; END`, 읽기 사용자에게 EXECUTE) | `CONNECTION_FAILED` 45000/1644 | CONNECTION_ID 91, `div_precision_increment` 4 | 92(새 연결), 4 | 45000/1644, **9** |

- 시험: Oracle `aPlsqlBlockThatChangesTheSchemaAndRaisesIsEvictedAndTheChangeIsGone`, MariaDB `aCallThatChangesASessionVariableAndSignalsIsEvictedAndTheChangeIsGone`. 내보내지 않았다면 실패 전의 변경이 다음 조회에 남았다(날것 대조).
- MariaDB 의 분류: Connector/J 3.5.11 의 `ExceptionFactory` 는 아는 목록 밖의 SQLState 분류(여기서는 45)를 `SQLTransientConnectionException` 으로 만들고(분류 switch 의 기본 갈래, javap), 공통 분류기는 그 예외를 UNREACHABLE 로 보아 조회 경로가 `QUERY_FAILED` 대신 `CONNECTION_FAILED` 45000/1644 를 알린다. P1-12b 전부터 있던 동작이고 연결 시험의 분류와 같다. 연결은 내보내므로 닫힌 쪽이다(Queen 의 정함: 기록만 한다, BACKLOG P112B-17).

PostgreSQL 의 문장 뒤 주석 (리뷰 2회차 C2-R4, `aTrailingCommentAfterTheLastSemicolonHasThePinnedOutcome`, 개발 3회차 run 1): `SELECT 1; -- note` 와 `SELECT 1; /* note */` 는 둘 다 `MULTIPLE_STATEMENTS`(SQLState 없음, 코드 0)이고 소비자는 행을 받지 않았으며 다음 조회는 새 backend 였다(내보냄). 리뷰어가 바이트코드를 읽고 짐작한 까닭(pgjdbc 가 마지막 `;` 뒤의 주석을 따로 된 문장으로 보내고 서버의 빈 응답이 갱신 수 0 으로 온다)과 관찰이 맞는다. 편집기에서 붙여 넣은 SQL 이 이렇게 끝나면 실패하지만 닫힌 쪽이다. P1-12b 에서는 실행 전의 SQL 검사를 더하지 않았다(사람의 결정 B5). P2-05 부터 유스케이스가 같은 이유 이름(`MULTIPLE_STATEMENTS`)으로 실행 전에 거부하고, 이 관찰은 실행기 수준의 통합 시험이 고정한다.

- 비밀 값(AC15): 읽기 사용자의 비밀번호와 드라이버 메시지의 표지 글(무작위 `qh_sentinel_…` 표 이름, Oracle 이 대문자로 바꾸므로 대소문자 무시)이 성공, 실패, 제한 시간 조회의 TRACE 로그(`com.queryhub`, `com.zaxxer.hikari`), 결과, `QueryFailedException` 사슬에 없고, 비밀번호는 SQLite 저장소 파일에도 없다.
- 남는 위험: BACKLOG P112B-2–P112B-9, P112B-13–P112B-17, P205-1, P205-2([ADR-032](ADR/ADR-032-read-only-query-path.md) 「결과」). P112B-1, P112B-10–P112B-12, P112C-11, P112C-12 는 P2-05 에서 닫혔다.

서버 프로그램과 서버 파일 (P1-12c (78eb16b (2026-12-11)) 2회차, 리뷰 A-R1, 통합 시험 PostgreSQL `copyToProgramAndToAServerFileRunInsideTheReadOnlyQueryPathThenEndAsNotAQuery`, MariaDB `selectIntoOutfileRunsInsideTheReadOnlyQueryPathThenEndsAsNotAQuery`. 권한을 가진 계정으로 조회 경로를 지난다. 대상은 데이터베이스 컨테이너 안의 /tmp 뿐이고 호스트에는 아무것도 쓰지 않았다):

| DB | 조회 경로의 호출(계정의 권한) | 결과 | 서버 쪽 |
|---|---|---|---|
| PostgreSQL | `COPY (SELECT 1) TO PROGRAM 'cat > /tmp/qh_copy_program_<n>.txt'`(`pg_execute_server_program`) | `NOT_A_QUERY` null/0 | 파일이 생겼다(2 바이트, 관리자가 `pg_stat_file` 로 확인). **프로그램이 돌았다** |
| PostgreSQL | `COPY (SELECT 1) TO '/tmp/qh_copy_file_<n>.txt'`(`pg_write_server_files`) | `NOT_A_QUERY` null/0 | 2 바이트 파일이 생겼다 |
| MariaDB | `SELECT 1 INTO OUTFILE '/tmp/qh_outfile_<n>.txt'`(`FILE`) | `NOT_A_QUERY` null/0 | 2 바이트 파일이 생겼다(`LOAD_FILE` 로 확인) |

- 읽기 전용 트랜잭션은 이 문장들을 거부하지 않는다(PostgreSQL 의 읽기 전용 검사는 COPY FROM 만 덮는다). 결과 집합이 없어 `NOT_A_QUERY` 이고 연결은 내보내지만, 프로그램과 파일 쓰기는 이미 일어났고 rollback 으로 되돌릴 수 없다(BACKLOG P112C-11, P112C-12. P2-05 (57ab428 (2026-12-24))부터 유스케이스가 셋 모두 실행 전에 거부해 파일이 생기지 않는다). 권한이 없는 계정은 42501(PostgreSQL), 42000/1227(MariaDB)로 거부됐다.
- 이 이미지의 MariaDB 는 `@@secure_file_priv` 가 NULL 이라 쓰는 곳에 제한이 없다. 비어 있지 않은 `secure_file_priv` 는 관찰하지 않았다.
- 방어: 읽기 전용 계정, 연결 시험의 쓰기 권한 경고(2회차부터 이 권한의 계정을 알린다, 아래 「연결 시험의 쓰기 권한 경고」), 유스케이스의 SQL 검사기(단일 SELECT 만, P2-05).

SQL Server (P1-12c (78eb16b (2026-12-11)), **미검증**: 실제 서버가 없어 Borrower 이음새의 호출 순서 단위 시험과 mssql-jdbc 13.4.0.jre11·HikariCP 7.0.2 의 javap 만이다. 사람의 결정 AR-3 「Oracle만, MSSQL은 테스트 생략」, BACKLOG P111-5, P112C-5. 결정은 [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 8, 11):

- **틀(사람의 결정 AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」):** `ReadOnlyMode.ROLLBACK_ONLY_TRANSACTION`. 빌림 → `setAutoCommit(false)` → `rollback()` → `SET NOCOUNT OFF` → (P2-07a (커밋 전)부터) `nativeSQL(sql)` 과 `driverKeepsText`(ADR-036 결정 13) → `prepareStatement(sql, TYPE_FORWARD_ONLY, CONCUR_READ_ONLY)` → `setQueryTimeout` → `setMaxRows(maxRows + 1)` → `setFetchSize` → `execute()` → `getResultSet()` → 행 → `getMoreResults(CLOSE_CURRENT_RESULT)` 와 `getUpdateCount()` → `rollback()` → `close()`. `SET TRANSACTION READ ONLY` 는 없다(SQL Server 에 없다). `commit()` 과 `setAutoCommit(true)` 는 부르지 않는다. 실패는 모두 rollback 다음 내보내기다(INSERT 의 NOT_A_QUERY, 행 뒤 둘째 결과의 MULTIPLE_STATEMENTS, `execute()` 실패, `SET NOCOUNT OFF` 실패, 값 읽기, 기한, 소비자 예외, 마지막 rollback 실패).
- **서버는 쓰기를 거부하지 않는다.** 쓰기 문장은 트랜잭션 안에서 실행되고 마지막 rollback 이 되돌린다. 단일 INSERT 는 결과 집합이 없어 NOT_A_QUERY 다(다른 세 DB 는 READ_ONLY_VIOLATION). 되돌리지 못하는 길은 아래 「남는 위험」이다.
- **행 뒤의 확인 `AFTER_ROWS`:** mssql-jdbc 의 `getMoreResults(KEEP_CURRENT_RESULT)` 는 언제나 「지원하지 않음」을 던진다(javap `SQLServerStatement.getMoreResults(int)`, 오프셋 33–43). 행 전의 확인(`BEFORE_ROWS`)이면 모든 조회가 실패한다.
- **`SET NOCOUNT OFF`(P1-12c 의 사람의 결정 C2 「기록 + NOCOUNT 되돌리기 (권장)」):** 조회마다 처음에 보낸다(`sessionResetStatements()`, 왕복 하나). 앞 조회가 성공으로 남긴 `NOCOUNT ON` 이 다음 조회의 행 뒤 확인을 가리지 않게 한다. 같은 호출 안의 `NOCOUNT ON` 은 막지 못한다(P112C-2).
- **제한 시간:** mssql-jdbc 는 조회 제한 시간을 `SQLTimeoutException` 이 아니라 SQLState `HY008`(`STATEMENT_CANCELED`)의 `SQLServerException` 으로 알린다(javap `TDSCommand`, `SQLState`). `QueryFailureClassifier` 가 HY008 을 TIMEOUT 으로 본다(공통 규칙, 08 의 연결 규칙이 먼저다).
- **`SET ROWCOUNT`(javap):** `SQLServerStatement.setMaxRows` 는 값만 두고, 실행 때 `SQLServerConnection.setMaxRows(n)` 이 연결이 기억한 값과 다르면 `SET ROWCOUNT n` 을 따로 보낸다(세션 상태). 성공한 조회 뒤 풀 연결에는 `ROWCOUNT N+1` 이 남는다. 틀에서는 세션 되돌리기 Statement(maxRows 0)가 `SET ROWCOUNT 0`, 조회의 PreparedStatement 가 `SET ROWCOUNT N+1` 을 보내 조회마다 서버 값을 다시 맞춘다(앞 호출이 스스로 바꾼 값도). 잘림은 서버 값과 무관하다. 조회마다 왕복이 최대 둘 는다.
- **Hikari 의 닫기 순서(javap HikariCP 7.0.2 `ProxyConnection.close`):** `closeStatements` → 커밋 상태가 더럽고 autoCommit 이 꺼졌으면 `rollback()` → 그 뒤에만 `resetConnectionState`(autoCommit 을 풀의 기본 true 로). 그 rollback 이 던지면 되돌리기를 건너뛴다. 성공한 조회는 마지막 rollback 과 close 사이에 아무것도 실행하지 않으므로 mssql-jdbc 의 `setAutoCommit(true)`(`IF @@TRANCOUNT > 0 COMMIT TRAN`)가 커밋할 것이 없다. 마지막 rollback 이 실패하면 내보내므로 되돌리기 없이 닫힌다. `SQLServerConnection.close` 는 커밋하지 않는다.
- **`execute()` 가 건너뛰는 DONE(javap `SQLServerStatement$1NextResult.onDone`, `StreamDone.cmdIsDMLOrDDL`):** DML·DDL 이 아닌 문장(SET, USE, COMMIT, BEGIN TRAN), 갱신 수가 없는 DML·DDL(NOCOUNT ON 뒤), RPC 안(DONEINPROC)의 INSERT 갱신 수. UPDATE·DELETE·MERGE 의 수는 보인다. 그래서 `SELECT …; INSERT …` 는 성공이고 마지막 rollback 이 INSERT 를 되돌린다(P112C-2).

SQL Server 의 형식(`SqlServerJdbcProvider.valueKind`, 형식 코드가 먼저, 맞지 않으면 소문자 형식 이름. 코드는 `microsoft.sql.Types` 의 javap 이고 반사 시험이 같은지 확인한다):

| SQL Server 형식 | JDBC 번호 | 값 종류 | 읽는 법 |
|---|---|---|---|
| datetime | -151 | TIMESTAMP | `getObject(i, LocalDateTime.class)` |
| smalldatetime | -150 | TIMESTAMP | `getObject(i, LocalDateTime.class)` |
| datetimeoffset | -155 | TIMESTAMP_TZ | `getObject(i, OffsetDateTime.class)` |
| money | -148 | DECIMAL | `getBigDecimal` |
| smallmoney | -146 | DECIMAL | `getBigDecimal` |
| uniqueidentifier | -145 | TEXT | `getString` |
| sql_variant | -156 | 자리 표시(B1) | 읽지 않는다 |
| geometry | -157 | 자리 표시 | 읽지 않는다 |
| geography | -158 | 자리 표시 | 읽지 않는다 |
| json | -159 | 자리 표시 | 읽지 않는다 |
| vector | -160 | 자리 표시 | 읽지 않는다 |
| 그 밖 | 공통 표 | datetime2 TIMESTAMP, xml·nvarchar(max)(LONGNVARCHAR) TEXT, rowversion BINARY, udt VARBINARY 등 | 공통 표와 같다 |

- 단위 시험 `JdbcValueReaderTest.sqlServerColumnsAreReadOnlyThroughTypedGettersAndSqlVariantIsAPlaceholder` 가 흉내 낸 열(datetime, datetimeoffset, money, uniqueidentifier, sql_variant)을 형식 있는 getter 로만 읽고 자리 표시 열에 `getObject(int)` 를 부르지 않는 것을 확인한다. 실제 서버가 돌려주는 번호와 값은 확인하지 않았다.
- 남는 위험(BACKLOG. P112C-1–P112C-3 은 P2-05 (57ab428 (2026-12-24))부터 유스케이스의 SQL 검사가 실행 전에 거부해 닫혔다, 단위 시험만): 호출 안의 COMMIT·`SET IMPLICIT_TRANSACTIONS OFF` 뒤의 쓰기(P112C-1), 행 뒤 확인이 보지 못하는 문장(P112C-2), 성공한 호출의 세션 변경(P112C-3), 트랜잭션 밖의 부수 효과(`xp_cmdshell`, 연결된 서버, IDENTITY 증가, 시퀀스, P112C-4), 실제 서버로 본 조회 경로 없음(P112C-5).

### 파라미터 값의 한계 (P2-07a (커밋 전). 값의 바인딩은 P2-07b)

SQL 정의의 파라미터에 준 값을 DB 가 그대로 담지 못하면 보내지 않고 `INVALID_PARAMETER`(까닭 `NOT_SUPPORTED_BY_DATABASE`, 파라미터의 이름)로 거부한다. 초의 소수와 수의 자리수는 사람의 결정 Q8 「오류로 알리기 (권장)」(2026-12-27, [REQUIREMENTS.md](REQUIREMENTS.md) AR-20)이고, 해의 범위와 Oracle 의 TIME 은 같은 까닭에서 계획과 Queen 이 정했다. 자세한 규칙은 [ADR-040](ADR/ADR-040-parameter-values-and-binding.md) 결정 5 에 있다. 지금은 검사하는 코드와 단위 시험만 있다: 값을 받는 HTTP 도, 값을 묶어 실행하는 코드도 아직 없다.

| | MariaDB | PostgreSQL | Oracle | SQL Server |
|---|---|---|---|---|
| DECIMAL | 소수점 아래 38 자리까지 | 형식의 상한(65 자리) 안이면 모두 | 앞뒤를 합쳐 38 자리까지 | 앞뒤를 합쳐 38 자리까지 |
| 넘으면 DB 나 드라이버가 하는 일 | 39째 자리부터 말없이 자른다 (해 봄) | — | 41 자리와 65 자리를 반올림한다. 40 자리는 그대로였지만 보장은 38 자리다 (앞은 해 봄, 뒤는 일반 지식) | 일반 지식. 해 보지 않음 |
| 초의 소수 (TIME, DATETIME, TIMESTAMP) | 6 자리까지 | 6 자리까지 | 9 자리까지 | 7 자리까지 |
| 넘으면 DB 나 드라이버가 하는 일 | 7째 자리부터 말없이 자른다 (TIME 과 DATETIME 으로 해 봄) | 드라이버가 올린다: `23:59:59.9999999` 가 `24:00:00` 이 된다 (해 봄) | 9 자리는 그대로 (해 봄). 그보다 긴 글은 형식이 받지 않는다 | 일반 지식. 해 보지 않음 |
| TIME | 받는다 | 받는다 | NULL 까지 거부한다. 날짜 없는 시각의 형식이 없어 드라이버가 `1970-01-01 10:00:00` 같은 값으로 바꾼다 (해 봄) | 받는다 |
| UTC 로 바꾼 TIMESTAMP 의 해 | 1–9999 | 1–9999 (밖의 값이 10000 년이 되는 것을 해 봄) | 1–9999 | 1–9999 |

- 「해 봄」은 2026-12-26 과 27 에 MariaDB 12.3.4, PostgreSQL 16, Oracle 23ai Free 의 임시 컨테이너와 지금의 드라이버로 한 번 본 것이다. 되풀이하는 시험은 P2-07b 가 더한다([BACKLOG.md](BACKLOG.md) P207A-2).
- 거부를 피하는 법: 자리수를 줄여서 보낸다. 끝의 0 은 세지 않으므로 그대로 두어도 된다. Oracle 의 시각은 DATETIME 이나 STRING 파라미터로 받고 SQL 에서 바꾼다(예: `TO_CHAR(c, 'HH24:MI:SS') = :t`. 일반 지식이고 해 보지 않았다).
- 거부하지 않지만 DB 마다 다른 것: Oracle 은 빈 글을 NULL 로 읽는다(해 봄). 그래서 `WHERE c = :p` 에 빈 글을 주면 행이 나오지 않는다. MariaDB 의 TIMESTAMP 는 1970–2106 년의 순간만 담는다(12.3.4 의 `FROM_UNIXTIME` 의 범위로 해 봄).

### 연결 시험의 쓰기 권한 경고 (구현됨, P1-12c (78eb16b (2026-12-11)))

결정은 [ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md)(승인됨)이다. 사람의 결정 AR-8 Q6 「경고만 (권장)」과 P1-12c 의 C1 「데이터·스키마 변경 (권장)」에 따르고, 서버 프로그램·서버 파일의 권한도 센다(리뷰 1회차 A-R1 뒤 Queen 의 정함, 사람의 결정이 아니다). 연결 시험은 검증 쿼리와 메타데이터 뒤 같은 연결에서 Provider 의 고정 쿼리(`writePrivilegeQuery()`)로 쓰기 가능한 권한의 수를 센다(`setQueryTimeout`, `setMaxRows(1)`, 수는 `getBigDecimal(1)` 로 읽고 `signum()` 으로 판정한다. 드라이버가 바꾸는 숫자 글도 센다). 0 보다 크면 `WRITE_PRIVILEGE`, 0 이면 경고 없음, 실패·행 없음·null·드라이버가 바꾸지 못하는 값·음수(「알 수 없음」)·기한이면 `PRIVILEGE_CHECK_FAILED` 이고, 시험은 언제나 SUCCESS 그대로다. 응답은 `data.warnings`([API_SPECIFICATION.md](API_SPECIFICATION.md) 「연결 리소스」의 시험 결과).

관찰한 수 (개발 run B 와 2회차 run 1 의 통합 시험이 찍은 값. 시험: `theWriteCapableReaderGetsTheWritePrivilegeWarning`, `aSelectOnlyAccountGetsASuccessWithoutWarnings`, `anAccountWithWritePrivilegeOnlyThroughARoleHasThePinnedOutcome`, 2회차의 PostgreSQL `anAccountThatCanRunServerProgramsOrWriteServerFilesGetsTheWritePrivilegeWarning`, MariaDB `anAccountWithFileGetsTheWritePrivilegeWarning`·`anAccountWhoseWriteRoleIsGrantedButNotEnabledGetsPrivilegeCheckFailed`, Oracle `anAccountWhoseDdlRoleIsGrantedButNotEnabledGetsTheWritePrivilegeWarning`. 「읽기 사용자」는 기존의 쓰기 가능한 시험 계정이고, 나머지는 시험이 관리자로 만든 계정이다):

| DB | 읽기 사용자 | SELECT 만 있는 계정 | 역할로만 쓰는 계정(INSERT 를 역할로만) | 2회차의 계정 |
|---|---|---|---|---|
| MariaDB 12.3 | 4 → `WRITE_PRIVILEGE`(qh_it 의 스키마 CREATE, probe 의 INSERT·UPDATE·DELETE) | 0 → 경고 없음(전역 `SELECT ON *.*`) | -1 → `PRIVILEGE_CHECK_FAILED` | `qh_file_holder`(SELECT 와 `FILE ON *.*`) 1 → `WRITE_PRIVILEGE`. `qh_role_holder`(SELECT, 쓰기 역할을 받았지만 기본 역할이 아니다) -1 → `PRIVILEGE_CHECK_FAILED` |
| PostgreSQL 16.15 | 2 → `WRITE_PRIVILEGE`(스키마 public 의 CREATE, probe 의 DML) | 0 → 경고 없음(`pg_read_all_data` 의 구성원) | 1 → `WRITE_PRIVILEGE` | `qh_program_runner`(SELECT 와 `pg_execute_server_program`) 1, `qh_file_writer`(SELECT 와 `pg_write_server_files`) 1 → 둘 다 `WRITE_PRIVILEGE`(따로 시험해 각 항이 혼자 경고를 낸다) |
| Oracle 23 Free | 4 → `WRITE_PRIVILEGE`(CREATE TABLE, SYSTEM.PROBE 의 INSERT·UPDATE·DELETE) | 0 → 경고 없음(`SELECT ANY TABLE`) | 1 → `WRITE_PRIVILEGE` | `qh_ddl_holder`(CREATE ANY TABLE 의 역할 `qh_ddl_role`, `DEFAULT ROLE NONE`) 1, `qh_nested_ddl_holder`(그 역할을 가진 `qh_outer_role`, `DEFAULT ROLE NONE`) 1 → 둘 다 `WRITE_PRIVILEGE` |
| SQL Server | 미검증 | 미검증 | 미검증 | 미검증 |

1회차 코드에서는 2회차의 계정이 경고 없이 성공했다: FILE 과 서버 역할의 계정은 0, MariaDB 의 켜지지 않은 역할은 0, Oracle 의 켜지지 않은 역할은 시스템 권한 0(역할 안의 역할은 전체 0)이었다(리뷰 A-R1, A-R2, B-R1).

DB 마다의 쿼리와 관찰한 제외:

- **MariaDB:** `information_schema` 의 USER_, SCHEMA_, TABLE_, COLUMN_PRIVILEGES(열은 INSERT·UPDATE 만)에서 PRIVILEGE_TYPE 이 INSERT, UPDATE, DELETE, DELETE HISTORY, CREATE, DROP, ALTER, INDEX, CREATE VIEW, CREATE ROUTINE, ALTER ROUTINE, TRIGGER, EVENT, CREATE TABLESPACE, CREATE USER, SUPER, 그리고 2회차부터 FILE(`SELECT … INTO OUTFILE` 로 서버 파일을 쓴다, Queen 의 C1 범위) 인 행을 센다. 세지 않는 것: SELECT, SHOW VIEW, EXECUTE, CREATE TEMPORARY TABLES, LOCK TABLES, REFERENCES, PROCESS, RELOAD, SUPER 에서 갈라진 관리 권한, USAGE. **GRANTEE 로 거른다**(로그인한 계정이나 계정이 쓸 수 있는 역할 `'role'@''`, 2회차부터 `APPLICABLE_ROLES`): 전역 SELECT 가 있는 계정은 모든 계정의 행을 본다(USER_PRIVILEGES 86 행, root 의 ALL 포함). 거르지 않으면 거짓 경고다. 역할의 행은 그 역할을 가진 계정에 보이지 않으므로(mysql 데이터베이스를 읽는 계정만 본다) 수가 0 이고 쓸 수 있는 역할이 있으면 -1 을 돌려준다(P112C-6). 1회차는 켜진 역할(`ENABLED_ROLES`)만 봐서 받았지만 기본 역할이 아닌 역할의 계정이 0, 경고 없음이었다(리뷰 B-R1). 2회차의 관찰(mariadb:12.3.3): APPLICABLE_ROLES 는 기본 역할이 아닌 역할을 `[qh_diag_nd@%|qh_diag_role|NO]`, 역할 안의 역할을 두 줄(`[user|outer|NO][qh_diag_outer|qh_diag_role|null]`)로 보이고, 기본 역할은 IS_DEFAULT YES 다. 역할이 없는 계정은 행이 없다(ENABLED_ROLES 는 이름이 NULL 인 한 행이었다). 평범한 계정에 PUBLIC 행은 보이지 않았다.
- **PostgreSQL:** rolsuper·rolcreaterole·rolcreatedb 면 1, `has_database_privilege(current_database(),'CREATE')` 면 1, CREATE 할 수 있는 사용자 스키마의 수, 사용자 스키마의 표·분할 표·뷰·외부 표(relkind r, p, v, f) 가운데 `has_table_privilege(…,'INSERT, UPDATE, DELETE, TRUNCATE, TRIGGER')` 나 `has_any_column_privilege(…,'INSERT, UPDATE')` 가 하나라도 있으면 1. 2회차부터 `pg_has_role(current_user, 'pg_execute_server_program', 'MEMBER')` 와 `pg_has_role(current_user, 'pg_write_server_files', 'MEMBER')` 가 각각 1(Queen 의 C1 범위, `pg_read_server_files` 는 읽기만이라 세지 않는다). 사용자 스키마는 pg_catalog, information_schema, pg_toast, `pg_temp_%`, `pg_toast_temp_%` 를 뺀 것이다. **pg_catalog 를 빼는 까닭:** `pg_catalog.pg_settings` 에 UPDATE 가 PUBLIC 으로 있어 빼지 않으면 모든 계정이 경고를 받는다. TEMP 는 모두가 가지므로 세지 않는다. 세지 않는 것: SELECT, REFERENCES, 시퀀스, EXECUTE, TEMP, 기본 권한, NOINHERIT·`SET ROLE` 로만 닿는 역할의 표 권한(P112C-8). 14 이하는 PUBLIC 의 스키마 public CREATE 때문에 모든 계정이 경고를 받는다(P112C-7). 11 전에는 서버 역할이 없어 `pg_has_role` 이 오류를 내므로 `PRIVILEGE_CHECK_FAILED` 다(관찰하지 않았다).
  - **MEMBER 인 까닭(2회차의 관찰, postgres:16-alpine):**

    | 받은 것 | `pg_has_role` MEMBER / USAGE / SET | 읽기 전용 트랜잭션 안의 COPY |
    |---|---|---|
    | `pg_execute_server_program`(기본 INHERIT) | true / true / true | `COPY TO PROGRAM 'true'` 가 돈다(결과 집합 없음, 갱신 수 1) |
    | 같은 역할 `WITH INHERIT FALSE` | true / false / true | COPY 는 42501 로 거부(먼저 `SET ROLE` 이 필요하다) |
    | `pg_write_server_files WITH INHERIT FALSE, SET FALSE` | true / false / false | 42501 로 거부 |
    | `pg_write_server_files`(기본 INHERIT) | true / true / true | `COPY TO '/tmp/…'` 가 돌고(갱신 수 1) 2 바이트 파일을 쓴다 |

    USAGE 는 INHERIT FALSE 구성원에서 false 지만 그 구성원은 `SET ROLE` 로 역할이 될 수 있고, 조회 경로는 한 호출의 문장을 모두 실행한 뒤에야 거부하므로 한 호출의 `SET ROLE …; COPY …` 도 돌 것이다(**추론**이다: 여러 문장의 호출이 `execute()` 안에서 모두 실행되고 커밋까지 된 BACKLOG P112B-11 의 관찰에 기댄 것이고, `SET ROLE …; COPY …` 의 꼴 자체는 시험하지 않았다). MEMBER 는 두 경우를 덮는다. INHERIT FALSE·SET FALSE 의 드문 구성원도 경고를 받는다(안전한 쪽). 이 역할이 없는 계정은 42501 이었다.
  - **세지 않는 서버 파일의 길(P1-12c 리뷰 2회차의 C2A-R3, P1-12e 에서 적음):** `lo_export`(큰 객체를 서버 파일로 쓴다)와 adminpack 확장의 `pg_file_write` 는 그 함수의 EXECUTE 를 받은 계정이 서버 파일을 쓸 수 있게 하지만, C1 이 EXECUTE 를 세지 않으므로 경고에 들어가지 않는다(BACKLOG P112C-8. 시험하지 않았다. P2-05 부터 조회 경로에서는 `lo_*`·`pg_file_*` 의 호출을 SQL 검사가 거부한다).
- **Oracle:** `session_privs` 의 `CREATE %`·`ALTER %`·`DROP %`(CREATE SESSION, ALTER SESSION 제외), `INSERT|UPDATE|DELETE ANY %`, `GRANT ANY %`, BECOME USER, `user_tab_privs`(grantee = USER, INSERT·UPDATE·DELETE·ALTER·INDEX), `user_col_privs` 의 INSERT·UPDATE, `role_tab_privs` 의 같은 객체 권한, `user_tables` 의 temporary = 'N' 인 표, 그리고 2회차부터 `role_sys_privs` 의 같은 쓰기 시스템 권한(리뷰 A-R2). 2회차의 관찰(`DEFAULT ROLE NONE`): `session_roles` 는 비고, `user_role_privs` 는 그 역할을 DEFAULT_ROLE NO 로 보이며, `role_sys_privs` 는 그 역할의 CREATE ANY TABLE 과 한 단계 아래 역할의 것도 보인다. `role_tab_privs` 도 켜지지 않은 역할의 객체 권한을 보이므로(`QH_DIAG_INS:INSERT:PROBE`) 객체 권한은 1회차에도 셌다. SELECT 만 있는 계정과 읽기 사용자는 `role_sys_privs` 가 0 행이다. `user_role_privs` 로 거르지 않는다(역할 안의 역할을 놓친다). 더 깊은 역할과 PUBLIC 에 준 역할은 관찰하지 않았다(P112C-9). 19c 에 있는 뷰만 쓴다. **PUBLIC 의 객체 권한은 세지 않는다:** 이미지의 PUBLIC 에는 DML 권한이 97 개 있다(SYS 60, SYSTEM 9, XDB 28). 보통 표에 걸린 것은 14 개(모두 XDB 내부)이고 나머지는 임시 표나 뷰다. 세면 모든 계정이 경고를 받는다. 그래서 사이트가 준 `GRANT … TO PUBLIC`, Oracle 23 의 스키마 권한, 표가 아닌 가진 객체는 보지 못한다(P112C-9).
- **SQL Server (미검증, P112C-10):** `IS_SRVROLEMEMBER` 의 sysadmin·dbcreator·securityadmin, `IS_ROLEMEMBER` 의 db_owner·db_datawriter·db_ddladmin(각각 ISNULL), `fn_my_permissions(NULL,'DATABASE')` 의 INSERT·UPDATE·DELETE·ALTER·CONTROL·TAKE OWNERSHIP 과 `CREATE %`·`ALTER ANY %`, INSERT·UPDATE·DELETE·ALTER·CONTROL 의 `HAS_PERMS_BY_NAME` 이 있는 `sys.schemas` 의 수, is_ms_shipped = 0 인 `sys.objects`(U, V) 가운데 INSERT·UPDATE·DELETE·ALTER 가 있으면 1. 글은 `SqlServerJdbcProviderTest.EXPECTED_WRITE_PRIVILEGE_QUERY` 가 고정한다.
- 권한의 이름과 행은 서버 밖으로 나오지 않는다. 응답과 로그에는 코드와 고정 메시지만 있다([SECURITY.md](SECURITY.md)).

### 시험한 이미지와 메모리 (P1-07, P1-10, macOS arm64 로컬)

| 이미지 (arm64, 로컬에 있던 것) | 서버 | 쓰는 시험 | 메모리 |
|---|---|---|---|
| `mariadb:12.3` (103,246,639 바이트) | MariaDB 12.3.3 | `MariaDbProviderIntegrationTest` 34 (P1-12c (78eb16b (2026-12-11)) 개발 2회차 run 1 의 실행. run B 는 31(쓰기 권한 경고 +3), 2회차는 FILE, 켜지지 않은 역할, INTO OUTFILE +3. P1-12b (48fd558 (2026-12-09)) 개발 3회차 run 1 은 28, 2회차 run 1b 는 27, run B2 는 23, P1-12a 는 14, P1-10 은 13, P1-07 은 10) | 약 125 MiB (run D 의 통합 게이트 중 `docker stats`) |
| `postgres:16-alpine` (113,895,262 바이트) | PostgreSQL 16.15 (이미지의 `PG_VERSION`) | `PostgreSqlProviderIntegrationTest` 31 (P1-12c (78eb16b (2026-12-11)) 개발 2회차 run 1 의 실행. run B 는 29(쓰기 권한 경고 +3), 2회차는 서버 역할, COPY +2. P1-12b (48fd558 (2026-12-09)) 개발 3회차 run 1 은 26, 2회차 run 1b 는 25, run B2 는 21, P1-12a 는 13, P1-10 은 12, P1-07 은 9) | 재지 못했다(시험이 짧아 `docker stats` 가 잡기 전에 끝났다) |
| `gvenzl/oracle-free:23-slim` (715,403,505 바이트, 이미지 ID `sha256:48a3d9db7fa7c2a2fdbdf5fff7502c93e807349a2d625718fe61668cc3daa844`, 2026-11-17 생성) | Oracle AI Database 26ai Free Release 23.26.4.0.0 | `OracleProviderIntegrationTest` 32 (P1-12c (78eb16b (2026-12-11)) 개발 2회차 run 1 의 실행. run B 는 31(쓰기 권한 경고 +3), 2회차는 켜지지 않은 DDL 역할 +1. P1-12b (48fd558 (2026-12-09)) 개발 3회차 run 1 은 28(상속 21, Oracle 7), 2회차 run 1b 는 27, run B2 는 26, P1-12a 는 17, P1-10 (a2b6c39 (2026-12-07)) 은 16) | 최고 약 2.15 GiB / 7.75 GiB(첫 실행 2.152 GiB, 마지막 실행 2.087 GiB, `docker stats` 를 약 3 초마다). 기동 17.5 초(첫 실행)와 23.1 초(마지막 실행, Testcontainers 의 「started in」). 클래스 전체 시험 시간 35–41 초 |
| `testcontainers/ryuk:0.14.0` (2,124,447 바이트) | — | Testcontainers 의 정리 컨테이너. P1-08a 부터 통합 시험에서 끈다(8080/tcp 를 모든 인터페이스에 열었다, P107-11) | 약 11.5 MiB (P1-07 run D 의 게이트 때) |

- 세 이미지는 모두 이미 로컬에 있었고 받은 것(`docker pull`)은 없다. P1-10 의 Oracle 이미지도 이미 로컬에 있었고 받지 않았다. 이미지 ID 는 P1-10 의 모든 실행과 P1-10a 의 로컬 실행 앞뒤로 같았고, P1-11 run D 의 로컬 통합 실행(`env -u CI -u GITHUB_ACTIONS`) 앞뒤로도, P1-12a (c1d7884 (2026-12-08)) run C2 의 통합 게이트 앞뒤로도, P1-12b (48fd558 (2026-12-09)) run B·B2, 2회차 run 1·1b, 3회차 run 1 의 통합 실행 앞뒤로도, P1-12c (78eb16b (2026-12-11)) run B 와 2회차 run 1 의 통합 실행 앞뒤로도 세 이미지가 같았다(`mariadb:12.3` sha256:99c125f103f5d081ebbc9ffe064e63daf7f688ac33a5f7f29af2d7260a96debf, `postgres:16-alpine` sha256:cf78e76683b9ca8c5733cbbdce6c9262b45b6767934dd0a95e671f9a0fc20685, Oracle 은 아래 표). Oracle 의 시험 계정은 `FAILED_LOGIN_ATTEMPTS UNLIMITED` 프로필이라 틀린 비밀번호 시험에 잠기지 않는다. CI 의 `gates` 작업(Linux 컨테이너)에서는 `mariadb:12.3`·`postgres:16-alpine` 의 통합 시험이 P1-07 코드 bb0cd8c 의 실행 45194878756 의 2회차(2026-11-23)부터 통과했고, `gvenzl/oracle-free:23-slim` 은 CI 러너가 받아 P1-10a (1b30d29 (2026-12-07)) 코드의 실행 47817723214(2026-12-07 UTC)에서 통합 시험 86 건이 모두 통과했다(클래스별 수와 이미지를 받은 시간은 그 실행의 요약에 없다). P1-11 (720bb64 (2026-12-08)) 코드(공개 저장소의 e69810b)의 실행 47959311733(2026-12-08 UTC)에서도 통합 junit-check `tests=95 executed=95 skipped=0 failures=0` 이 통과했다(142 초). 건너뜀이 0 이라 CI 러너가 세 이미지를 받아 돈 것으로 보지만, 요약에 클래스별 목록과 이미지를 받은 시간이 없어 추론이다.
- **이미지 규칙 (P1-10a (1b30d29 (2026-12-07)), P1-11 (720bb64 (2026-12-08))에서 넓힘):** 로컬(이 머신)에서는 통합 시험 이미지를 받지 않는다. 세 컨테이너 시험(`MariaDbProviderIntegrationTest`, `PostgreSqlProviderIntegrationTest`, `OracleProviderIntegrationTest`)의 끌어오기 정책은 모두 통합 시험 도우미 `ImagePolicies.pullOnlyOnCi()` 다(P1-11 의 사람의 결정 (d)+(e) 「둘 다 적용 (권장)」). 환경 변수 `CI` 와 `GITHUB_ACTIONS` 가 **둘 다** 정확히 `true` 일 때만 Testcontainers 의 기본 정책(로컬에 없는 이미지만 받는다)이고, 그 밖에는 받지 않아 이미지가 없으면 내려받는 대신 시험이 실패한다(Docker 의 `No such image`). GitHub Actions 는 모든 단계에 두 변수를 두고 `.github/workflows/ci.yml` 은 둘 다 덮어쓰지 않으므로 CI 는 매 실행 받는다(Oracle 약 715MB). 전역으로 `CI=true` 만 둔 로컬 셸도 받지 않는다(P1-10a 는 `CI` 하나만 봤고 Oracle 시험에만 썼다). 읽는 환경 변수는 이 둘뿐이다(`ImagePoliciesTest` 19 건). `23-slim` 은 움직이는 태그라 CI 가 받는 이미지는 로컬과 다를 수 있다(P110-6). P1-10 에서는 Oracle 정책이 언제나 「받지 않음」이어서 P1-10 코드의 CI 실행 47789847400 에서 Oracle 시험이 `No such image` 로 실패했고, P1-10a 코드의 실행 47817723214 에서는 통과했고, 같은 규칙의 P1-11 코드도 실행 47959311733 에서 통과했다([TEST_PLAN.md](TEST_PLAN.md) 「CI」). Testcontainers 의 Ryuk 이미지는 이 정책 밖이지만 통합 시험은 `TESTCONTAINERS_RYUK_DISABLED=true`(`runtime/app/build.gradle`)로 Ryuk 를 띄우지 않는다.
- 컨테이너는 시험 클래스마다 하나씩, 차례로 뜬다. run D 의 통합 게이트 전체는 75 초였다. 컨테이너 포트는 127.0.0.1 에만 묶는다(로컬 데몬). P1-08a 부터 Ryuk 없이 돌고, 세션 검사가 세션의 모든 컨테이너가 묶는 주소에만 열리는지 본다. 강제로 죽은 실행이 남긴 컨테이너는 P1-12f (10144eb (2026-12-13))부터 다음 실행의 시작 청소가 지운다(그 전에는 사람이 세션 라벨로 지웠다, [TEST_PLAN.md](TEST_PLAN.md) 「integration.sh」).
- 원격 Docker 데몬 (P1-12f (10144eb (2026-12-13)), 사람의 결정 K3): 같은 시험을 다른 작업과 함께 쓰는 원격 Docker 데몬에서도 돌린다. 컨테이너 포트는 그 LAN 주소의 18000-18999 에 열리고, 컨테이너마다 2 GiB/CPU 2 개 한도다(이름, 라벨, 예산, 청소는 [TEST_PLAN.md](TEST_PLAN.md) 「integration.sh」의 「원격 Docker 데몬」). 원격 데몬의 이미지는 amd64 이고 Id 는 `mariadb:12.3` `sha256:627879448e58`, `postgres:16-alpine` `sha256:38fc304aa5b1`, `gvenzl/oracle-free:23-slim` `sha256:48a3d9db7fa7`(위 표의 로컬 이미지와 같은 Id)다. 위 표의 값은 이 Mac 의 로컬 데몬에서 얻었다([BACKLOG.md](BACKLOG.md) P112F-6). 원격 데몬에서 Oracle 기동은 3 분 48 초였다(P1-12f 개발 1회차).
- 호스트 메모리 16 GB, Docker VM 약 8 GB(`docker stats` 의 한도 7.75 GiB). SQL Server 는 통합 시험이 없다(사람의 결정 2026-11-23 「Oracle만, MSSQL은 테스트 생략」, P1-11 (720bb64 (2026-12-08))): 이 머신에 띄울 arm64 이미지가 없고, CI 전용 시험에 쓸 `testcontainers-mssqlserver` 는 P1-11 의 내려받기 결정 (a) 에서 고르지 않았다. 대신 단위 시험의 가짜 TDS 서버(`SqlServerWireTest`, 127.0.0.1)가 PRELOGIN·TLS 시작·LOGIN7 앞까지와 오류 토큰의 분류를 고정한다([ADR-031](ADR/ADR-031-mssql-provider.md) 결정 9).

### 네 DB 의 비교 (설계 §6)

아래 표의 스트리밍, 페이지네이션, 타입 주의점은 문헌으로만 확인했으며 **미실측**이다. P1-12b (48fd558 (2026-12-09))가 MariaDB·PostgreSQL·Oracle 의 형식 변환, 단일 쓰기 문장의 거부, 한 호출이 쓰기를 커밋하는 길을 실측했다(위 「조회 경로와 형식 변환」). 대량 조회가 힙에 쌓이지 않는지는 아직 재지 않았다. P1-12 와 Phase 2–5 의 통합 테스트에서 DB 마다 「쓰기 시도가 거부되는가」, 「대량 조회가 힙에 쌓이지 않는가」로 실증한다.

| | PostgreSQL | MariaDB | Oracle | SQL Server |
|---|---|---|---|---|
| 드라이버 (라이선스) | pgjdbc 42.7.14 (BSD-2-Clause) | Connector/J 3.5.11 (LGPL-2.1-or-later) | ojdbc17 23.26.3.0.0 (Oracle FUTC, P1-10 (a2b6c39 (2026-12-07))) | mssql-jdbc 13.4.0.jre11 (MIT, P1-11 (720bb64 (2026-12-08))) |
| 스트리밍 조건 | autoCommit off + fetchSize | fetchSize | fetchSize 상향 (기본 10) | 기본 동작(adaptive buffering) |
| 읽기 전용 강제 | 읽기 전용 트랜잭션. P1-07: `readOnlyMode=always` 와 풀 readOnly 로 INSERT 거부를 실측 | 읽기 전용 트랜잭션. P1-07: `readOnlyPropagatesToServer=true` 와 풀 readOnly 로 INSERT 거부를 실측 | `SET TRANSACTION READ ONLY`. P1-10: autoCommit 을 끈 연결에서만 INSERT 를 ORA-01456 으로 거부하는 것을 실측했다. 풀 readOnly 는 INSERT 를 막지 않았다(실측). P1-12b (48fd558 (2026-12-09))부터 조회 경로가 이 트랜잭션을 건다(P110-1 완료. 남는 것은 DDL 의 P112B-1 과 PL/SQL 안의 COMMIT 의 P112B-10) | 트랜잭션 수준 수단 없음. P1-11: `setReadOnly` 는 아무것도 하지 않는다(javap). P1-12c (78eb16b (2026-12-11))부터 조회 경로가 늘 롤백하는 트랜잭션(P1-12 의 사람의 결정 Q2, 2026-12-08, P111-2 완료)으로 쓰기를 되돌린다. 서버의 거부는 아니고 미검증이다(P112C-1–P112C-5) |
| 페이지네이션 | LIMIT/OFFSET | LIMIT/OFFSET | OFFSET…FETCH (12c+) | OFFSET…FETCH, ORDER BY 필수 (2012+) |
| 주요 주의점 | timestamptz, jsonb, 배열 | TINYINT(1) 이 boolean, `Instant` 바인딩이 JVM 시간대를 탄다 | DATE 에 시간 포함, 빈 문자열이 NULL, IN 1,000개 한도(23ai 이전) | 암호화 기본 켜짐, 파라미터 2,100개 한도 |
| arm64 테스트 이미지 | 있음 (`postgres:16-alpine`, 시험함) | 있음 (`mariadb:12.3`, 시험함) | 있음 (`gvenzl/oracle-free:23-slim`, 시험함, 서버 23.26.4) | 없음 — 통합 시험 없음 (사람의 결정 「Oracle만, MSSQL은 테스트 생략」, P1-11). 가짜 TDS 서버의 단위 시험만 |
| 상태 | 연결 시험·읽기 전용 풀 구현됨 (P1-07). 내부 조회 경로 구현됨 (P1-12b (48fd558 (2026-12-09))) | 연결 시험·읽기 전용 풀 구현됨 (P1-07). 내부 조회 경로 구현됨 (P1-12b (48fd558 (2026-12-09))) | 연결 시험·풀 구현됨 (P1-10 (a2b6c39 (2026-12-07))). 내부 조회 경로와 단일 DML 의 거부 구현됨 (P1-12b (48fd558 (2026-12-09)). DDL 의 암묵 커밋 P112B-1 과 PL/SQL 안의 COMMIT P112B-10 은 P2-05 (57ab428 (2026-12-24))부터 SQL 검사가 실행 전에 거부한다) | 연결 시험·풀 구현됨 (P1-11 (720bb64 (2026-12-08))), 통합 시험 없음. 내부 조회 경로(늘 롤백하는 트랜잭션)와 쓰기 권한 경고 구현됨 (P1-12c (78eb16b (2026-12-11))), 실제 서버로 미검증(P112C-5, P112C-10) |

- **읽기 전용:** SELECT 전용 정책은 파서, 읽기 전용 트랜잭션, 읽기 전용 계정 권장의 3중 방어다([ADR-004](ADR/ADR-004-select-only-defense.md)). SQL Server 는 읽기 전용을 트랜잭션으로 강제할 수 없으므로 계정 권한과 파서에 의존한다. P1-11 의 Provider 는 쓰기를 막지 않는다(`setReadOnly` 는 아무것도 하지 않는다). P1-12c (78eb16b (2026-12-11))부터 조회 경로가 늘 롤백하는 트랜잭션으로 쓰기를 되돌린다(P1-12 의 사람의 결정 Q2, 2026-12-08, P111-2 완료, 미검증). 네 DB 모두 연결 시험이 쓰기 권한이 있으면 경고한다(P1-12c (78eb16b (2026-12-11)), 사람의 결정 Q6 「경고만 (권장)」, P107-4 완료, 위 「연결 시험의 쓰기 권한 경고」). Oracle 은 풀의 readOnly 가 쓰기를 막지 않으므로 P1-12b (48fd558 (2026-12-09))부터 조회 경로가 모든 Oracle 조회를 autoCommit 을 끈 `SET TRANSACTION READ ONLY` 안에서 돌리고 끝에 늘 되돌린다(P1-10 의 사람의 결정 Q3, P110-1 완료). MariaDB·PostgreSQL 도 조회마다 같은 트랜잭션이고 세션 읽기 전용은 한 겹 더다. Phase 1 에는 파서가 없으므로 한 호출이 쓰기를 커밋하는 길이 남는다: Oracle 의 DDL(암묵 커밋, P112B-1)과 PL/SQL 안의 COMMIT(P112B-10), PostgreSQL 의 여러 문장(P112B-11), MariaDB 의 겹친 `SET STATEMENT` 의 DDL(P112B-12). MariaDB 의 여러 문장은 드라이버가 거부한다(42000/1064).
- **스트리밍과 행 제한:** 조회는 스트리밍 한 경로만 쓴다. 행 수 제한은 SQL 재작성 대신 `Statement.setMaxRows(maxRows + 1)` 로 건다(초과 여부를 알 수 있다). 사용자 SQL 을 감싸는 재작성은 SQL Server 의 ORDER BY 제약에서 깨진다. 페이지네이션은 API 별 선택 기능으로 DB 별 구문을 적용한다([ADR-005](ADR/ADR-005-streaming-single-path.md)).
- **드라이버와 모듈:** 드라이버 의존은 `provider-{mssql,oracle,mariadb,postgresql}` 모듈에만 둔다(ArchUnit R6, [ARCHITECTURE.md](ARCHITECTURE.md)). P1-07 에서 `provider-mariadb`(Connector/J 3.5.11)와 `provider-postgresql`(pgjdbc 42.7.14)이, P1-10 (a2b6c39 (2026-12-07))에서 `provider-oracle`(ojdbc17 23.26.3.0.0)이, P1-11 (720bb64 (2026-12-08))에서 `provider-mssql`(mssql-jdbc 13.4.0.jre11)이 생겼다. ArchUnit R6 에 mssql-jdbc 의 최상위 패키지 `microsoft.sql..`·`mssql..` 을 더했다(`com.microsoft.sqlserver..` 는 있었다).
- **통합 테스트:** 업무 DB 통합 테스트는 실제 컨테이너(Testcontainers 2.0.5)를 쓴다. P1-06 에서 뺐고 P1-07 에서 다시 더했다. `integration.sh` 의 Docker 사전 점검이 그래서 필요하다. 다른 서버 버전은 미검증이다(P107-8).
