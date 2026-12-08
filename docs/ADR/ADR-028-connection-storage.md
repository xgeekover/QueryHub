# ADR-028 연결 정보 저장: V2 테이블, 접속 대상에 묶은 비밀번호, 새 비밀번호 없는 수정의 정책, 짧은 쓰기 트랜잭션

- 상태: 제안
- 날짜: 2026-11-28
- 구현: 구현됨 (P1-08b, 1b04434 (2026-12-06)). HTTP API 는 P1-09 다([ADR-029](ADR-029-connection-admin-api.md), caf7a72 (2026-12-07)). 실행해 본 곳은 macOS arm64 로컬(내장 SQLite, sqlite-jdbc 3.53.4.0 의 Mac/aarch64 네이티브, 로컬 컨테이너 mariadb:12.3·postgres:16-alpine)과 P1-08b 코드(공개 저장소의 9b65886)의 CI 실행 47635943964 다: `gates (ubuntu-24.04)` 의 build, test(runtime 단위 1537), lint, integration 58 이 모두 통과했다. Windows 작업은 desktop 만 돌므로 Windows 의 저장소는 미검증이다(PLAT-1)

## 맥락

- Phase 1 의 둘째 줄기는 업무 DB 연결 정보를 Metadata 저장소에 저장하는 것이다(명세 5절 DatabaseConnection, 설계 §4). P1-07 은 설정 형식(`ConnectionSettings`), 연결 시험, 풀만 만들었고 저장하지 않았다([ADR-027](ADR-027-database-provider.md)). 저장소는 내장 SQLite 다([ADR-026](ADR-026-sqlite-embedded-metadata-store.md)).
- 비밀번호는 마스터 키의 AES-256-GCM 으로 암호화한다([ADR-006](ADR-006-password-aes-gcm-api-key-hmac.md), 형식은 [ADR-024](ADR-024-secret-cipher-format-and-rotation.md)). ADR-024 의 AAD 는 목적과 레코드 id 를 묶는다. id 만 묶으면 저장소 파일을 고칠 수 있는 사람이 같은 행의 호스트를 바꿔 비밀번호를 다른 서버로 보내게 할 수 있다(BACKLOG P104-3).
- 사용자가 접속 대상을 바꾸면서 비밀번호를 다시 주지 않으면, 저장된 비밀번호를 새 대상으로 보낼지 정해야 한다. 사람의 결정 Q1(2026-11-24, 아래 「근거」)이 그 정책이다.
- 키 교체 도구(이전 키 입력, 일괄 재암호화)는 사람의 결정 Q2(2026-11-24)로 나중이다(P104-4).

## 결정

1. **스키마 V2.** `V2__create_database_connection.sql` 이 `database_connection` 과 `database_connection_option` 을 더한다. 두 테이블 모두 STRICT 이고 모든 TEXT 열은 `COLLATE BINARY` 다. 원시 `jdbc_url` 과 질의 제한 시간 열은 없고(P107-1, 질의는 Phase 2), 시드 행도 없다. 열과 CHECK 는 [ERD.md](../ERD.md) 「database_connection」에 있다. F1 의 글보다 더한 검사가 셋 있다: 두 시각 열의 `julianday(x) IS NOT NULL`(13월, 32일, 25시를 거부한다), `connection_id` 의 바이트 길이·ASCII 검사(`length(x) = length(CAST(x AS BLOB))`, NUL 과 ASCII 밖의 글자를 거부한다), `encrypted_password` 의 느슨한 `qh<n>.<kid>.<본문>` 모양 검사(`GLOB 'qh[1-9]*.?*.?*'` 와 `[A-Za-z0-9._-]` 만. 평문, 빈 값, `qh1.k1.`, `qh0…` 를 거부한다). 이름의 유일성은 `name_key`(아래 3)의 UNIQUE 이고, 옵션 행은 `ON DELETE CASCADE` 로 지워진다(`foreign_keys=ON`).
2. **비밀번호를 접속 대상에 묶는다 (AAD 묶기 버전 b1).** 목적은 `database_connection.password`, 레코드 id 는 `<connection_id>:b1:<SHA-256(binding) 의 소문자 hex>` 다(`ConnectionSecretContexts`, 많아야 132 바이트). binding 은 `str(type.name()) || str(host) || u32(port) || str(databaseName) || str(username) || u32(n) || n × (str(옵션 이름) || str(옵션 값))` 이고 옵션은 이름의 `String.compareTo` 순서다. `str(s)` 는 UTF-8 바이트 수(u32) 뒤에 엄격한 UTF-8 바이트(짝 없는 서로게이트는 `?` 로 바꾸지 않고 거부), `u32` 는 4 바이트 big-endian 이다. 호스트는 설정 값 그대로(IPv6 의 대괄호 없음, 대소문자 그대로)다. 묶는 필드: 종류, 호스트, 포트, 데이터베이스 이름, 사용자, 모든 옵션의 이름·값과 옵션이 있는지. 묶지 않는 필드: 이름, 접속 제한 시간, 풀 크기, 사용 여부. 그래서 저장소에서 행의 묶인 필드를 바꾸거나 암호문을 다른 행으로 옮기면 복호화가 `AUTHENTICATION_FAILED` 로 실패한다(`PASSWORD_DAMAGED`). 두 known-answer 시험(`ConnectionSecretContextsTest`)이 Python 으로 따로 계산한 값을 고정한다. 암호문 자체는 ADR-024 의 형식 v1 그대로다.
3. **입력 검증 (쓰기 전, 저장소와 암호 호출 전).** 카탈로그(`ConnectionCatalog`)는 검증하지 않은 값 `ConnectionInput(name, type, host, port, databaseName, username, connectTimeout, maxPoolSize, options, enabled)` 을 받는다(P1-09 의 웹 계층이 그대로 옮길 모양이다. `toString` 은 옵션 이름만 보인다). 순서: `ConnectionName` 과 `ConnectionSettings` 생성, 지원하는 종류인지, Provider 의 `checkSettings`(옵션 이름과 값의 허용 목록, ADR-027 결정 3). 접속 이름은 NFC 로 정규화한 뒤 1–100 코드 포인트이고 제어 문자, 서식 문자(Cf), 짝 없는 서로게이트, 앞뒤 공백(`isWhitespace` 와 `isSpaceChar`, 그래서 U+00A0·U+202F·U+3000 도)을 거부한다. 대소문자는 그대로 둔다. 유일성의 키 `name_key` 는 `Locale.ROOT` 로 소문자로 바꾼 뒤 다시 NFC 로 정규화한 값이다. 사용자와 옵션 값의 짝 없는 서로게이트도 도메인(`ConnectionSettings`)이 거부한다(호스트와 데이터베이스 이름은 원래 규칙이 막는다). 비밀번호도 짝 없는 서로게이트를 거부한다(`ConnectionPassword`).
4. **새 비밀번호 없이 고칠 때의 정책 (사람의 결정 Q1).** `PasswordRebindPolicy.decide(stored, requested, tlsModeOrder)` 는 앞의 조건이 이기는 순서로 셋 중 하나다.
   - `PASSWORD_REQUIRED`: 종류, 호스트, 포트, 사용자 가운데 하나가 다르다(호스트는 문자열 그대로 비교한다. 대소문자나 IPv6 표기만 달라도 다르다, P108-3). 또는 종류가 같고 TLS 모드가 약해졌다(아래 표의 순번이 작아졌다). 옵션을 지우면 드라이버 기본값으로 옮긴 것으로 보고, 옵션을 더하면 기본값과 비교한다.
   - `REENCRYPT`: 그 밖의 묶인 필드가 다르다(데이터베이스 이름, TLS 가 아닌 옵션, 같거나 강한 TLS 모드. 옵션이 없던 것을 명시한 기본값으로 바꾼 것도 여기다). 옛 문맥으로 복호화하고 새 문맥으로 암호화한다.
   - `KEEP`: 묶인 필드가 하나도 다르지 않다. 저장 값을 바이트 그대로 둔다(복호화하지 않으므로 다른 키로 암호화한 값도 그대로 남는다).
   - 새 비밀번호가 있으면 정책을 쓰지 않고 새 문맥으로 암호화한다.

   TLS 모드의 순서는 Provider 가 `JdbcProviderSpi.tlsModeOrder()`(`Optional<TlsModeOrder>`)로 정하고 포트 `DatabaseProvider.tlsModeOrder()` 로 보인다([ADR-027](ADR-027-database-provider.md) 결정 3). 약한 것부터:

   | DB | 옵션 | 순서 (약함 → 강함) | 옵션이 없을 때 (드라이버 기본값) | 드라이버 근거 (단위 시험) |
   |---|---|---|---|---|
   | PostgreSQL | `sslmode` | disable < allow < prefer < require < verify-ca < verify-full | prefer | pgjdbc 42.7.14: 공통 코드가 만든 속성으로 `SslMode.of` 가 옵션 없이 `PREFER`, 목록의 값은 같은 이름의 드라이버 모드이고 순번이 목록 순서대로 커지며 드라이버의 모드 목록과 정확히 같다(`PostgreSqlJdbcProviderTest.theOrderIsPinnedToTheDriverSslModeAndItsDefault`) |
   | MariaDB | `sslMode` | disable < trust < verify-ca < verify-full | disable | Connector/J 3.5.11: 드라이버의 `Configuration.parse` 가 옵션 없이 `DISABLE`, 목록의 값은 같은 이름의 드라이버 모드다. 드라이버의 `ALLOW` 는 일부러 목록에 없다(P108A-R5. P1-09 의 사람의 결정 Q5 로 계속 뺀다, [ADR-029](ADR-029-connection-admin-api.md) 결정 11. `MariaDbJdbcProviderTest.theOrderIsPinnedToTheDriverConfigurationParser`) |

   허용 값 집합은 그 순서에서 나온다(`Set.copyOf(order.values())`). `JdbcDatabaseProvider` 의 두 생성자가 순서를 한 번 검사하고, 순서가 없거나(null), 순서가 잘못 만들어졌거나, 허용 값과 다르면 `IllegalStateException`(메시지는 DB 종류만)이라 앱이 시작하지 않는다. 비교는 대소문자까지 정확히 같아야 한다.
5. **트랜잭션 규칙.** 읽기(`find`, `findAll`)는 자동 커밋 문장 하나다. 쓰기(`insert`, `update`, `delete`)는 짧은 명시 트랜잭션 하나이고, 이름 검사(자기 행은 뺀다)와 버전 검사가 그 안에 든다. 트랜잭션 안에서 암호화·복호화, 업무 DB 입출력, 풀 닫기를 하지 않는다. 카탈로그는 `find`(자동 커밋) 뒤에 버전을 먼저 비교하고(암호 전에 `VERSION_CONFLICT`), 저장소가 트랜잭션 안에서 다시 확인한다. `BEGIN IMMEDIATE` 가 `busy_timeout`(5 초) 안에 쓰기 잠금을 얻지 못하면 BUSY 다. 실패한 쓰기는 아무것도 남기지 않는다.
   - **sqlite-jdbc 의 BEGIN 실패 (P1-08b 에서 찾았다).** sqlite-jdbc 3.53.4.0 의 `setAutoCommit(false)` 는 자기 자동 커밋 표시를 false 로 바꾼 뒤 `begin immediate;` 를 실행하고, BEGIN 이 실패해도 표시를 되돌리지 않는다. HikariCP 7.0.2 는 위임 호출이 돌아온 뒤에만 상태를 적고, Spring 7.0.10 의 `doBegin` 은 실패 때 연결을 돌려줄 뿐이다. 그래서 Spring 의 보통 `JdbcTransactionManager` 에서는 BEGIN 의 BUSY 뒤에 풀 연결이 자동 커밋 꺼짐으로 남고, 그 연결의 다음 「트랜잭션」은 BEGIN 없이 문장마다 커밋되며 커밋·롤백이 SQLite 코드 1(no transaction is active)로 실패한다(실제 저장소에서 재현했다: 시험 트리거로 중단한 insert 의 행이 남았고, 크기 4 의 풀에서 BUSY 뒤의 update 가 BUSY 가 아니라 FAILED 였다).
   - **대응.** `JdbcConnectionRepository.transactionManager(pool)` 이 BEGIN 을 지키는 `JdbcTransactionManager` 를 만든다. 그 DataSource(`BeginGuardDataSource`, Spring 의 `DelegatingDataSource` 이고 `InfrastructureProxy`)는 연결을 JDK 프록시로 감싸 `setAutoCommit(false)` 가 실패하면 `setAutoCommit(true)` 로 드라이버 표시를 되돌리고(그 호출의 오류는 억눌린 예외로 붙인다) 원래 예외를 다시 던진다. `InfrastructureProxy` 라서 트랜잭션의 연결은 풀 자체의 키로 묶이고, 풀 위의 `JdbcClient` 가 그 트랜잭션에 들어간다.
   - **앱의 트랜잭션 관리자는 그 하나뿐이다.** `ConnectionCatalogConfiguration` 이 `transactionManager` 빈으로 그것을 두고 Boot 의 `TransactionManagerCustomizers` 를 Boot 처럼 적용한다. Boot 의 `DataSourceTransactionManagerAutoConfiguration` 은 `@ConditionalOnMissingBean(TransactionManager)` 로 물러나고, Boot 의 `TransactionTemplate` 과 `@Transactional` 도 이 관리자를 쓴다(Boot 4.1.2 의 javap 와 `ConnectionCatalogConfigurationTest` 로 확인). **지키는 DataSource 를 다시 감싸지 않는다.** 감싼 것을 또 감싸면 트랜잭션의 연결이 안쪽 감싸개의 키로 묶여 `JdbcClient` 가 트랜잭션에 들어가지 못하고, 다른 연결로 쓰다가 자기 트랜잭션의 `BEGIN IMMEDIATE` 에 막혀 모든 쓰기가 BUSY 가 된다(돌연변이 시험 M2b 에서 20 건 가운데 18 건 실패). 새 트랜잭션 코드는 이 빈을 쓴다(P108-6).
6. **풀 닫기.** `update` 와 `delete` 는 저장소 쓰기가 돌아온 뒤에만 `ConnectionPools.close(id)` 를 부른다. 닫기가 실패해도 저장은 그대로이고, `System.Logger` 의 WARNING 한 줄(「업무 DB 풀을 닫지 못했다. 저장은 그대로다: id=<id>, exception=<클래스 이름>」, 메시지와 예외 객체 없음)만 남는다. 쓰기가 실패하면 닫지 않는다.
7. **다시 읽기.** 저장된 행은 쓸 때와 같은 규칙으로 다시 검사한다: 종류 이름, `ConnectionName`, `ConnectionSettings`, `name_key` 가 이름의 키와 같은지, 지원하는 종류인지, `checkSettings`. 어기면 `STORED_CONNECTION_INVALID` 이고 필드 이름(`name`, `type`, `options` 등)만 붙는다. `list` 는 그런 행을 값 없이 id 만으로 표시하고 나머지 행은 보인다. `delete` 는 다시 읽지 않으므로 규칙을 어긴 행도 지울 수 있다. 저장소 어댑터는 값을 고치지 않고 저장된 그대로 돌려준다(행 자체를 만들 수 없을 때만 FAILED: 읽지 못하는 시각, 버전 < 1, id 규칙 밖. CHECK 를 끈 저장소에서만 생긴다).
   - **행 하나가 전체를 실패시킨다 (P1-08b 리뷰 RA2, 받아들임).** 어댑터가 행 값으로 만들 수 없는 행(`connection_id`, `row_version`, `created_at`, `updated_at` 이 STRICT·CHECK 를 우회해 쓰인 행. 예: `PRAGMA ignore_check_constraints` 나 `writable_schema`)이 하나라도 있으면 그 행만 표시하지 않고 `find`·`findAll` 전체가 FAILED 다. 그래서 `list()`, 목록 API(500 `STORE_FAILED`, ADR-029), 기동 때의 키 보고(결정 9 의 「만들지 못했다」 WARN, 기동은 계속)도 전체가 실패하고, 운영자는 `delete` 에 필요한 id 를 API 로 볼 수 없다. id 만 있는 자리 표시 항목은 P1-12 로 미뤘고, P1-12 의 사람의 결정 Q8(2026-12-08)이 Phase 6 연결 화면으로 옮겼다(P108-8). 고치는 법(sqlite3): 런타임을 멈추고 저장소를 백업한다([DEPLOYMENT.md](../DEPLOYMENT.md) 「백업·복구」 방법 2). `sqlite3 "<데이터 디렉터리>/queryhub.db" "PRAGMA integrity_check"` 가 `CHECK constraint failed in database_connection` 을 보이면 `SELECT rowid, connection_id, row_version, created_at, updated_at FROM database_connection` 으로 규칙(id `[A-Za-z0-9][A-Za-z0-9_-]{0,63}`, 버전 1 이상, 시각 `uuuu-MM-ddTHH:mm:ss.SSSSSSZ`, 전체 CHECK 는 `V2__create_database_connection.sql`)을 어긴 행을 찾아 `UPDATE … WHERE rowid = <n>` 으로 고치거나 `sqlite3 "<db>" "PRAGMA foreign_keys=ON; DELETE FROM database_connection WHERE rowid = <n>"` 으로 지운다(sqlite3 의 `foreign_keys` 기본값은 꺼짐이라 켜야 옵션 행도 함께 지워진다). 그 뒤 `PRAGMA integrity_check` 가 `ok` 인지 보고 런타임을 시작한다. 이 명령들은 V2 스키마로 만든 시험용 파일과 sqlite3 3.54.0 으로만 해 보았다(P1-09, 실제 런타임의 저장소에서는 하지 않았다).
8. **오류 종류.** 카탈로그는 `ConnectionCatalogException` 만 던지고 원인(cause)을 붙이지 않는다. 메시지는 고정 한국어이고 이름이 붙는 종류는 「 필드: <이름>」이나 「 옵션: <이름>」만 더한다. P1-08b 의 ErrorCode 는 임시였고(저장소와 저장된 값의 문제는 `INTERNAL_ERROR`, 중복과 충돌은 `INVALID_PARAMETER`), P1-09 가 아래의 최종 매핑과 HTTP 상태를 정했다(`ConnectionCatalogException.Kind`, [ADR-029](ADR-029-connection-admin-api.md) 결정 4). `INTERNAL_ERROR` 로 가는 종류는 없다(`ConnectionCatalogExceptionTest.noKindIsAnInternalError`). 응답의 메시지는 종류의 고정 메시지다.

   | 종류 | ErrorCode | HTTP | 생기는 곳 |
   |---|---|---|---|
   | `NOT_FOUND` | NOT_FOUND | 404 | 없는 id |
   | `NAME_TAKEN` | NAME_TAKEN | 409 | 이름 키 중복(대소문자 무시) |
   | `VERSION_CONFLICT` | VERSION_CONFLICT | 409 | 기대한 버전과 다름 |
   | `INVALID_SETTINGS`(필드), `OPTION_REJECTED`(옵션), `UNSUPPORTED_DATABASE_TYPE` | INVALID_PARAMETER | 400 | 입력 검증(결정 3) |
   | `PASSWORD_REQUIRED` | PASSWORD_REQUIRED | 400 | 결정 4 |
   | `INVALID_PASSWORD` | INVALID_PARAMETER | 400 | 암호의 `PLAINTEXT_TOO_LONG`·`INVALID_PLAINTEXT` |
   | `STORE_BUSY` | STORE_BUSY | 503 | 저장소의 BUSY |
   | `STORE_FAILED` | STORE_FAILED | 500 | 그 밖의 저장소 실패(Queen 결정, P1-08b) |
   | `STORED_CONNECTION_INVALID`(필드) | STORED_CONNECTION_INVALID | 409 | 결정 7 |
   | `PASSWORD_KEY_UNKNOWN` | PASSWORD_KEY_UNKNOWN | 409 | 암호의 `UNKNOWN_KEY` |
   | `PASSWORD_DAMAGED` | PASSWORD_DAMAGED | 409 | 암호의 `AUTHENTICATION_FAILED`·`MALFORMED`·`UNSUPPORTED_VERSION` |

   저장소 포트(`ConnectionRepository`)는 `ConnectionStoreException`(NOT_FOUND, NAME_TAKEN, VERSION_CONFLICT, BUSY, FAILED, 원인 없음)만 던지고, 카탈로그가 1:1 로(BUSY → STORE_BUSY, FAILED → STORE_FAILED) 바꾼다. 저장소는 SQLite 결과 코드 5 가 원인 사슬에 있으면 BUSY 로 본다(BEGIN 의 `CannotCreateTransactionException` 포함). 매핑은 switch 식이라 새 상수가 생기면 컴파일이 깨진다. 이름을 거부하는 도메인 예외는 `InvalidConnectionSettingsException` 의 필드 `name` 이다.
9. **기동 때의 키 보고 (Q2 의 「행 하나마다 오류, 기동 때 개수」).** `StoredPasswordKeyReport` 가 싱글턴을 모두 만든 뒤(저장소 기동 검사와 Flyway 다음), 포트를 열기 전에 한 줄을 남긴다. 복호화하지 않고 `needsReencryption` 만 쓴다. 모두 지금 키면 INFO 「저장된 접속 비밀번호의 키 보고: 전체 N, 현재 마스터 키 N, 다른 키 0 {}, 읽지 못함 0」, 아니면 WARN 으로 같은 글 뒤에 「 - 다른 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다」(다른 키는 kid 별 개수). 보고를 만들지 못하면 WARN 「저장된 접속 비밀번호의 키 보고를 만들지 못했다 (기동은 계속한다): <종류>」(다른 예외는 클래스 이름만)이고 **기동은 실패하지 않는다.** 줄에는 개수와 kid 만 있다. kid 는 `needsReencryption` 이 받아들인 값의 ADR-024 머리(`qh1.<kid>.`)에서 읽는다(포트에 kid 메서드가 없다, P108-7). 행을 열 때 키를 모르면 그 행만 `PASSWORD_KEY_UNKNOWN` 이다.
10. **로그 경로.** application 과 adapter-metadata 는 `System.Logger` 를 쓴다(SLF4J 의존을 더하지 않았다). 앱에서 그 줄은 JUL 로, Boot 의 `SLF4JBridgeHandler`(jul-to-slf4j 2.0.20, spring-boot-starter-logging)로, Logback 으로 간다. 단위 시험 JVM 에서 카탈로그의 WARNING 이 Logback 의 WARN 한 줄로 한 번 나오고 JUL 루트 처리기가 `SLF4JBridgeHandler` 하나뿐인 것을 확인했다. 실행 JAR 자식 프로세스의 `System.Logger` 줄은 따로 확인하지 않았다. 저장소 로그는 원인 사슬의 클래스 이름과 SQLite 코드만 적는다.
11. **앱 배선.** `ConnectionCatalogConfiguration` 은 컴포넌트 스캔이 아니라 자동 구성이다(`AutoConfiguration.imports` 에 한 줄): `@AutoConfiguration(after = MetadataDatabaseAutoConfiguration, before = {DataSourceTransactionManagerAutoConfiguration, TransactionAutoConfiguration})` 과 `@ConditionalOnBean(OpenedMetadataStore)`. 저장소를 빼는 시험 문맥(`WithoutMetadataDatabase`, `@QueryHubWebTest`)에서는 아무 빈도 더하지 않는다. 빈은 지키는 트랜잭션 관리자, 저장소(`JdbcConnectionRepository`, Boot 의 `JdbcClient`, 같은 Hikari DataSource, UTC `Clock`), 카탈로그(기존 `SecretCipher`, `TestConnectionUseCase`, `HikariConnectionPools`), 키 보고다.

## 검토한 대안

- **AAD 에 id 만 묶는다(ADR-024 그대로).** 저장소 파일을 고쳐 호스트를 바꾸면 저장된 비밀번호가 다른 서버로 간다(P104-3). 대상 필드를 함께 묶었다.
- **새 비밀번호 없는 수정은 대상이 바뀌면 늘 거부.** 데이터베이스 이름만 바꾸거나 TLS 를 강하게 바꿀 때도 비밀번호를 다시 받게 된다. 사람은 Q1 에서 계획안(종류·호스트·포트·사용자)에 TLS 약화를 더한 것을 골랐다.
- **Boot 의 자동 구성 트랜잭션 관리자 그대로.** 결정 5 의 결함으로 BUSY 한 번 뒤에 쓰기가 원자적이지 않게 된다.
- **키 보고에서 SecretCipher 에 kid 메서드를 더한다.** 더 깔끔하지만 P1-04 의 포트와 구현을 바꾼다. 나중 태스크로 남겼다(P108-7).

## 결과

- 좋아지는 점: 비밀번호는 암호문으로만 저장되고, 행의 대상 필드를 저장소에서 바꾸면 복호화가 실패한다. 접속 대상이 바뀌거나 TLS 가 약해지면 사용자가 비밀번호를 다시 준다. 쓰기는 짧은 트랜잭션 하나이고 BUSY 는 5 초 안팎에 고정 메시지로 끝난다(측정은 ADR-026 「결과」). 업무 DB 시험과 암호는 저장소 트랜잭션 밖에서 돈다.
- 치르는 값:
  - **커밋된 쓰기가 드물게 BUSY 로 보고될 수 있다.** sqlite-jdbc 의 `commit()` 은 `commit;` 바로 뒤에 `begin immediate;` 를 실행하고 Spring 의 자동 커밋 복원이 그 둘째 트랜잭션을 끝낸다. 그 순간 다른 연결이 쓰기 잠금을 잡고 5 초보다 오래 쥐면 데이터는 이미 커밋됐는데도 BUSY 다(창은 마이크로초이고 5 초 넘게 잠금을 쥐는 외부 세션이 필요하다). 고치지 않았다(P108-8).
  - **롤백도 같다 (P1-08b 리뷰 RA1).** sqlite-jdbc 3.53.4.0 의 `rollback()` 도 `rollback;` 바로 뒤에 `begin immediate;` 를 실행한다(javap). 쓰기 트랜잭션 안에서 `NAME_TAKEN`, `VERSION_CONFLICT`, `NOT_FOUND` 를 던져 롤백하는 순간 다른 연결이 쓰기 잠금을 잡고 5 초보다 오래 쥐면 롤백이 SQLITE_BUSY 로 실패하고, Spring 이 원래 예외 대신 롤백 예외를 던진다(ERROR 로그 「Application exception overridden by rollback exception」, 고정 메시지만). 원인 사슬에 SQLITE_BUSY 가 있으므로 BUSY 로 보고되고, HTTP 로는 409·404 대신 503 `STORE_BUSY` 다(ADR-029). 아무것도 쓰이지 않고 풀 연결은 일관된 상태로 돌아간다. 잘못된 보고일 뿐이라 고치지 않았다(P108-8, `JdbcConnectionRepository` 의 Javadoc).
  - 성공한 쓰기마다 쓰기 잠금을 짧게 한 번 더 잡는다(커밋 뒤의 다시 BEGIN). 경합 때 기다림만 늘고, 8 스레드 동시성 시험은 통과했다.
  - 시각 해석은 SMART 이라 저장소에서 직접 고친 `2026-02-30…` 은 GLOB 과 julianday 검사를 지나 2월 28일로 읽힌다. `row_version` 이 `Long.MAX_VALUE` 에서 넘치면 STRICT 가 거부해 FAILED 다(시험하지 않았다, 실제로는 닿지 않는다).
  - 호스트를 문자열로 비교하므로 같은 서버의 다른 표기도 비밀번호를 다시 받는다(P108-3). 행의 되돌리기와 재생은 감지하지 못한다(P108-1).
  - 검증하지 않는 TLS 모드(PostgreSQL 의 verify-ca 아래, MariaDB 의 verify-ca 아래)에서는 네트워크 중간자가 서버인 척 비밀번호를 받을 수 있었다(P108-5). Q1 은 TLS 를 약하게 바꿀 때 비밀번호를 다시 받게 할 뿐 이 노출 자체를 막지 않는다. **P1-09 의 결과 (사람의 결정 Q4, 「검증 없는 TLS에서만 평문 차단 (권장)」):** 검증하지 않는 모드에서는 드라이버가 평문 비밀번호를 보내는 인증(PostgreSQL `password`, MariaDB `mysql_clear_password`·PAM `dialog`·`caching_sha2_password`)을 그 방식에 아무것도 보내기 전에 거부하고, GSS/SSPI 는 모든 모드에서 거부한다(고정 속성 pgjdbc `requireAuth`, Connector/J `restrictedAuth`, 값과 근거는 [ADR-029](ADR-029-connection-admin-api.md) 결정 10). P1-08b 의 「Connector/J 의 PAM dialog 플러그인에는 TLS 검사가 없다」는 틀렸다: Connector/J 3.5.11 은 `mysql_clear_password` 와 `dialog` 를 TLS 나 유닉스 소켓 없이는 이미 거부했다. 또 `caching_sha2_password` 는 trust 에서 전체 인증이면 평문을 보낸다(P1-09 리뷰 RA1, cycle 1 문서의 「S1010 으로 평문을 보내지 않는다」는 틀렸다). 그래서 MariaDB 에서 평문이 나갈 수 있던 곳은 검증 없는 TLS 인 `trust` 였고, P1-09 는 그 모드에서 세 플러그인을 모두 막는다. pgjdbc 는 disable, allow, prefer, require 모두에서 평문 요청에 답했다. 남은 것: verify-ca·verify-full 의 신뢰 출처(`root.crt`, P107-6), 거부가 연결 시험의 `UNREACHABLE` 로 보이는 것(P109-2).
  - 비밀번호의 키를 바꾸면 이전 키 입력이 생길 때까지(P104-4) 비밀번호를 다시 입력해야 한다.
- 확인됨 (P1-09, P108-2): Spring JDBC 의 TRACE 매개변수 로그(`org.springframework.jdbc.core.StatementCreatorUtils`)는 만들기와 고치기마다 저장하는 암호문(`qh1.…`)을 한 번씩 적는다. 평문은 없다(`ConnectionPasswordLeakTest`). 안내는 [SECURITY.md](../SECURITY.md)에 있다.
- 미검증: Windows 실행(PLAT-1), 실제 TLS 서버(P107-6), 실행 JAR 자식 프로세스의 `System.Logger` 경로.
- 남은 문제([BACKLOG](../BACKLOG.md)): P104-4, P108-1, P108-2(확인됨, 안내), P108-4, P108-6–P108-8, P109-2. P108-3(안내)과 P108-5(Q4)는 P1-09 에서 닫혔다.

## 근거

- 사람의 결정 (2026-11-24, P1-08 Planner 질문, T-20261124-054704-a729):
  - Q1(새 비밀번호 없이 비밀번호에 묶인 필드를 고칠 때): 「계획안 + TLS 약화 시 재입력 (권장)」. 선택지의 글: 종류·호스트·포트·사용자가 바뀌거나 TLS 모드가 약해지면(예: verify-full → disable) 비밀번호를 다시 받습니다. DB 이름만 바꾸거나 TLS를 강하게 바꾸면 자동으로 다시 암호화합니다. TLS를 끄면 네트워크 중간자가 서버인 척 평문 비밀번호를 요청할 수 있어서 계획안에 이 한 가지를 더했습니다. 「약함」의 순서(PostgreSQL disable < allow < prefer < require < verify-ca < verify-full, MariaDB disable < trust < verify-ca < verify-full, 옵션을 지우면 드라이버 기본값 pgjdbc prefer, Connector/J disable)는 Queen 의 제안이고 P1-08b 계획에서 확인했다.
  - Q2(키 교체 도구, P104-4): 「나중에 (권장)」. P1-08b 는 다른 kid 의 행을 보고만 하고(행 하나마다 오류, 기동 때 개수), 이전 키 입력과 일괄 재암호화는 Phase 1 을 닫기 전의 나중 태스크(P1-12 또는 작은 P1-08c)에서 한다. P1-12 의 사람의 결정 Q5 「별도 태스크 P1-08c (권장)」(2026-12-08)로 P1-08c 가 한다.
- AAD 의 인코딩, 스키마의 더한 검사, STORE_FAILED, 도메인의 서로게이트 규칙, BEGIN 을 지키는 트랜잭션 관리자와 자동 구성 배선, 키 보고의 줄은 P1-08b(T-20261128-080107-692d)의 계획·개발 중에 Planner, 개발자, Queen 이 정했다. 사용자의 명시적 결정이 아니므로 상태는 제안이다.
- P1-09(T-20261206-190802-7617, 2026-12-06): 결정 8 의 최종 매핑은 Planner 가 제안하고 Queen 이 받아들였다. Q4(인증 제한)와 Q5(MariaDB `allow` 를 계속 뺀다)는 사람의 결정이고 원문은 [ADR-029](ADR-029-connection-admin-api.md) 「근거」에 있다. RA1 과 RA2 는 P1-08b 리뷰의 후속이고 문서로 처리했다.
