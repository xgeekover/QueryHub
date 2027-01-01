# QueryHub 메타데이터 ERD

Metadata 저장소의 테이블과 파일 배치를 적는다. P1-06 부터 저장소는 두 모드 모두 내장 SQLite 다([ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md). P1-05 까지는 MariaDB, [ADR-009](ADR/ADR-009-mariadb-metadata-db.md) 대체됨). 구현된 테이블은 `app_setting`(V1)과 P1-08b(1b04434 (2026-12-06))의 `database_connection`·`database_connection_option`(V2), P2-06b (b6cd4f6 (2026-12-26))의 `sql_definition`·`sql_definition_version`·`sql_parameter`(V3)다. P1-09(caf7a72 (2026-12-07))의 관리 API 연결 리소스가 `database_connection` 과 `database_connection_option` 을 읽고 쓴다([API_SPECIFICATION.md](API_SPECIFICATION.md) 「연결 리소스」). 나머지는 명세 5절과 설계 §4 의 초안이며 **계획**이다. 메타데이터 접근 방식은 [ADR-007](ADR/ADR-007-spring-jdbc-metadata.md), 드라이버와 연결 설정은 [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md), 데이터 디렉터리와 백업은 [DEPLOYMENT.md](DEPLOYMENT.md)에 있다.

## 저장소 파일 배치 (구현됨, P1-06)

데이터 디렉터리는 `QUERYHUB_DATA_DIR`(설정 `queryhub.data-dir`)이다. desktop 은 셸이 `<앱 로컬 데이터 디렉터리>/data` 를 넘긴다.

```
<data-dir>/                 0700, 런타임을 실행한 사용자 소유
├─ queryhub.db              SQLite DB 파일. 0600. 없으면 런타임이 CREATE_NEW 로 먼저 만든다
├─ queryhub.db-wal          WAL 파일 (SQLite 가 만든다. queryhub.db 의 권한을 따라 0600)
├─ queryhub.db-shm          WAL 의 공유 메모리 파일 (같다)
├─ queryhub.lock            런타임 하나만 쓰게 하는 배타 잠금 파일. 0600. 지우지 않는다
└─ native/                  sqlite-jdbc 가 네이티브 라이브러리를 푸는 곳. 0700 (QUERYHUB_SQLITE_NATIVE_DIR 로 옮길 수 있다)
```

- 파일 규칙(심볼릭 링크 거부, 소유자, 그룹·기타 비트 없음, 느슨한 권한은 고치지 않고 `chmod` 안내)은 [DEPLOYMENT.md](DEPLOYMENT.md) 「데이터 디렉터리」에 있다. Windows 는 권한을 확인하지 않는다(미검증, PLAT-1).
- 연결 설정: `journal_mode=WAL`, `synchronous=FULL`, `foreign_keys=ON`, `secure_delete=ON`(지운 값의 자리를 0 으로 덮는다), `temp_store=MEMORY`(지우는 글을 임시 파일에 쓰지 않는다), `busy_timeout=5000`, `transaction_mode=IMMEDIATE`. 기동할 때 모든 풀 연결에서 확인한다([DATABASE_SUPPORT.md](DATABASE_SUPPORT.md)).

## 구현된 테이블

### app_setting (구현됨, P0-B. SQLite DDL 은 P1-06)

원본: `runtime/adapter-metadata/src/main/resources/db/migration/V1__create_app_setting.sql`. 저장소: `runtime/adapter-metadata/src/main/java/com/queryhub/adapter/metadata/setting/JdbcAppSettingRepository.java` (포트 `AppSettingRepository`).

```sql
CREATE TABLE app_setting (
    setting_key   TEXT NOT NULL COLLATE BINARY
                  CHECK (length(setting_key) BETWEEN 1 AND 100),
    setting_value TEXT NOT NULL,
    created_at    TEXT NOT NULL
                  CHECK (created_at GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9][0-9][0-9][0-9][0-9]Z'),
    updated_at    TEXT NOT NULL
                  CHECK (updated_at GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9][0-9][0-9][0-9][0-9]Z'),
    CONSTRAINT pk_app_setting PRIMARY KEY (setting_key)
) STRICT;
```

| 컬럼 | 타입 | NULL | 비고 |
|---|---|---|---|
| `setting_key` | `TEXT COLLATE BINARY`, 1-100 자(코드 포인트, SQLite `length()`) | NOT NULL | 기본 키 `pk_app_setting`. 바이트 비교라 대소문자와 뒤쪽 공백을 구분한다(`'k'`, `'k '`, `'K'` 는 서로 다른 키). SQLite 에는 PAD SPACE 정렬이 없다. P0-B 의 `utf8mb4_nopad_bin` 과 같은 뜻이다 |
| `setting_value` | `TEXT` | NOT NULL | 빈 문자열을 저장할 수 있다 |
| `created_at` | `TEXT`, UTC 고정 폭 `uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'` | NOT NULL | 예: `2026-01-02T03:04:05.123456Z`. GLOB 검사가 형식을 지킨다 |
| `updated_at` | `TEXT`, 같은 형식 | NOT NULL | 같다 |

- STRICT 테이블이다. 열 형식을 강제하므로 TEXT 열에 정수나 BLOB 이 들어가지 않는다(SQLite 3.37 이상, 번들된 SQLite 는 3.53.x).
- 시각: 저장소 구현이 `Clock.instant()` 를 UTC 의 위 형식 문자열로 바꿔 `String` 으로 바인딩한다. 드라이버의 날짜 변환(sqlite-jdbc 의 기본은 정수로 저장한다)과 JVM 시간대에 기대지 않는다. 시험은 JVM 과 `Clock` 을 Asia/Seoul 에 두고 저장된 값이 정확히 UTC 문자열인지 본다. 고정 폭이므로 문자열 순서가 시각 순서와 같다.
- 쓰기: `INSERT … ON CONFLICT (setting_key) DO UPDATE SET setting_value = excluded.setting_value, updated_at = excluded.updated_at`. 두 번째 쓰기는 `created_at` 을 그대로 두고 값과 `updated_at` 만 바꾼다. 키 길이(1-100 코드 포인트)는 SQL 전에 저장소 구현이 검사한다(101 자는 `IllegalArgumentException`).
- 시드 행은 넣지 않는다. 설정 키의 의미는 그 기능을 구현하는 Phase 가 정한다(설계 §4: API 서비스 스위치, 기본 제한값, 이력 보존 기간 — 계획).
- 남은 문제: `setting_value` 에 저장소 계약의 길이 한도가 없다. SQLite 는 TEXT 를 자르지 않는다(P0-B 의 MariaDB TEXT 65,535 바이트 잘림은 없어졌다). 한도는 처음 값을 쓰는 기능이 정한다([BACKLOG.md](BACKLOG.md) P0B-R3).

### database_connection, database_connection_option (구현됨, P1-08b, 1b04434 (2026-12-06))

원본: `runtime/adapter-metadata/src/main/resources/db/migration/V2__create_database_connection.sql`. 저장소: `runtime/adapter-metadata/src/main/java/com/queryhub/adapter/metadata/connection/JdbcConnectionRepository.java` (포트 `ConnectionRepository`). 결정은 [ADR-028](ADR/ADR-028-connection-storage.md).

```sql
CREATE TABLE database_connection (
    connection_id          TEXT NOT NULL COLLATE BINARY
                           CHECK (length(CAST(connection_id AS BLOB)) BETWEEN 1 AND 64
                                  AND length(connection_id) = length(CAST(connection_id AS BLOB))
                                  AND connection_id GLOB '[A-Za-z0-9]*'
                                  AND connection_id NOT GLOB '*[^A-Za-z0-9_-]*'),
    connection_name        TEXT NOT NULL COLLATE BINARY,
    name_key               TEXT NOT NULL COLLATE BINARY,
    database_type          TEXT NOT NULL COLLATE BINARY
                           CHECK (database_type IN ('POSTGRESQL', 'MARIADB', 'ORACLE', 'MSSQL')),
    host                   TEXT NOT NULL COLLATE BINARY,
    port                   INTEGER NOT NULL
                           CHECK (port BETWEEN 1 AND 65535),
    database_name          TEXT NOT NULL COLLATE BINARY,
    username               TEXT NOT NULL COLLATE BINARY,
    encrypted_password     TEXT NOT NULL COLLATE BINARY
                           CHECK (encrypted_password GLOB 'qh[1-9]*.?*.?*'
                                  AND encrypted_password NOT GLOB '*[^A-Za-z0-9._-]*'),
    connect_timeout_millis INTEGER NOT NULL
                           CHECK (connect_timeout_millis BETWEEN 1000 AND 120000),
    max_pool_size          INTEGER NOT NULL
                           CHECK (max_pool_size BETWEEN 1 AND 20),
    enabled                INTEGER NOT NULL
                           CHECK (enabled IN (0, 1)),
    row_version            INTEGER NOT NULL
                           CHECK (row_version >= 1),
    created_at             TEXT NOT NULL
                           CHECK (created_at GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9][0-9][0-9][0-9][0-9]Z'
                                  AND julianday(created_at) IS NOT NULL),
    updated_at             TEXT NOT NULL
                           CHECK (updated_at GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9][0-9][0-9][0-9][0-9]Z'
                                  AND julianday(updated_at) IS NOT NULL),
    CONSTRAINT pk_database_connection PRIMARY KEY (connection_id),
    CONSTRAINT uq_database_connection_name_key UNIQUE (name_key)
) STRICT;

CREATE TABLE database_connection_option (
    connection_id TEXT NOT NULL COLLATE BINARY,
    option_name   TEXT NOT NULL COLLATE BINARY,
    option_value  TEXT NOT NULL COLLATE BINARY,
    CONSTRAINT pk_database_connection_option PRIMARY KEY (connection_id, option_name),
    CONSTRAINT fk_database_connection_option_connection FOREIGN KEY (connection_id)
        REFERENCES database_connection (connection_id) ON DELETE CASCADE
) STRICT;
```

| 컬럼 | 비고 |
|---|---|
| `connection_id` | 기본 키. `ConnectionId` 규칙(`[A-Za-z0-9][A-Za-z0-9_-]{0,63}`)과 같다. 바이트 길이 1–64 이고 `length(x) = length(CAST(x AS BLOB))` 가 NUL 과 ASCII 밖의 글자를 막는다. 카탈로그가 UUID v4 로 만든다 |
| `connection_name`, `name_key` | 이름은 NFC 로 정규화한 표시 이름(대소문자 그대로), 키는 `Locale.ROOT` 소문자 뒤 NFC 다. 유일성은 `uq_database_connection_name_key` 이고(대소문자를 가리지 않는다), 이름 규칙(1–100 코드 포인트 등)은 도메인이 지킨다. 다시 읽을 때 키가 이름과 맞지 않으면 그 행은 `STORED_CONNECTION_INVALID`(필드 `name`)다 |
| `database_type` | 네 종류의 이름. Provider 가 없는 종류의 행은 다시 읽을 때 규칙 위반이다. P1-11 (720bb64 (2026-12-08))부터 앱에는 Provider 가 없는 종류가 없다(P1-09 까지는 ORACLE 과 MSSQL, P1-10a 까지는 MSSQL 이었다) |
| `host`, `port`, `database_name`, `username` | `ConnectionSettings` 의 값 그대로(호스트는 IPv6 대괄호 없이, 대소문자 그대로) |
| `encrypted_password` | [ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md) 형식 v1 의 암호문. CHECK 는 느슨한 `qh<n>.<kid>.<본문>` 모양(평문, 빈 값, `qh1.k1.`, `qh0…`, 공백을 거부한다)이고 형식 검사는 암호 어댑터가 한다. AAD 는 접속 대상 필드에 묶인다(ADR-028 결정 2) |
| `connect_timeout_millis`, `max_pool_size`, `enabled` | 도메인 한도(1–120 초, 1–20)와 0·1 |
| `row_version` | 1 에서 시작해 쓰기마다 1 씩 는다. 수정과 삭제의 낙관적 잠금이다 |
| `created_at`, `updated_at` | V1 과 바이트까지 같은 GLOB(`MigrationScriptConventionTest` 가 비교한다)에 `julianday(x) IS NOT NULL` 을 더했다(13월, 32일, 25시를 거부한다). 2월 30일 같은 값은 지나가고 SMART 해석으로 2월 28일로 읽힌다(BACKLOG P108-8) |
| `database_connection_option` | 연결마다 옵션 하나에 한 행. 이름은 대소문자를 가린다. `ON DELETE CASCADE` 로 연결과 함께 지워진다(`foreign_keys=ON`) |

- 원시 `jdbc_url` 과 질의 제한 시간 열은 없다(P107-1, 질의는 Phase 2). 시드 행도 없다. 명세의 `connectionProperties` 는 `database_connection_option` 이다.
- 읽기는 LEFT JOIN 한 문장이고 목록은 `name_key`, `connection_id` 의 바이트 순서다. 쓰기는 짧은 트랜잭션 하나다(ADR-028 결정 5).
- V3 이 이 테이블에 트리거 넷을 더한다. SQL 정의가 쓰는 연결은 DELETE 로 지울 수 없고(`tr_database_connection_delete`) `database_type` 을 바꿀 수 없다(`tr_database_connection_type`). 정의가 쓰는 ID 에 다른 종류의 행을 넣을 수 없다(`tr_database_connection_insert`). `connection_id` 는 모든 연결에서 바뀌지 않는다(`tr_database_connection_id`). 다른 열은 바꿀 수 있다([ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 3·7).

### sql_definition, sql_definition_version, sql_parameter (구현됨, P2-06b (b6cd4f6 (2026-12-26)))

원본: `runtime/adapter-metadata/src/main/resources/db/migration/V3__create_sql_definition.sql`(규칙마다의 까닭이 주석에 있다). 저장소: `runtime/adapter-metadata/src/main/java/com/queryhub/adapter/metadata/sqldefinition/JdbcSqlDefinitionRepository.java` (포트 `SqlDefinitionRepository`). 결정은 [ADR-039](ADR/ADR-039-sql-definition-storage.md).

```
database_connection 1─N sql_definition 1─N sql_definition_version 1─N sql_parameter
                        (지금 버전) ───────▶ (definition_id, version)
```

세 테이블은 `STRICT` 이고 `WITHOUT ROWID` 다. 문자열 열은 `COLLATE BINARY` 다. 모든 CHECK 는 `ck_<테이블>_<열>` 이라는 이름을 가진다.

`sql_definition` — SQL 정의. 기본 키 `definition_id`.

| 컬럼 | 타입 | NULL | 비고 |
|---|---|---|---|
| `definition_id` | TEXT | NOT NULL | `SqlDefinitionId` 의 규칙(`[A-Za-z0-9][A-Za-z0-9_-]{0,63}`). 유스케이스가 만든다 |
| `sql_code` | TEXT | NOT NULL | 지금 버전의 코드. 영문자로 시작하는 ASCII 64 자까지. 대소문자를 가리지 않고 유일하다(인덱스 `uq_sql_definition_code`, `COLLATE NOCASE`) |
| `connection_id` | TEXT | NOT NULL | 지금 버전의 연결. 외래 키, `ON DELETE RESTRICT`. 인덱스 `ix_sql_definition_connection` |
| `current_version` | INTEGER | NOT NULL | 지금 버전. 그 버전의 행을 가리키는 외래 키를 커밋할 때 검사한다. 0 은 공개 전이고 그 검사에서 걸린다 |
| `created_at` | TEXT | NOT NULL | V2 와 같은 UTC 형식. 바뀌지 않는다 |

`sql_definition_version` — 저장 한 번의 내용. 기본 키 `(definition_id, version)`. 정의를 지우면 함께 지워진다(`ON DELETE CASCADE`).

| 컬럼 | 타입 | NULL | 비고 |
|---|---|---|---|
| `definition_id`, `version` | TEXT, INTEGER | NOT NULL | 버전은 1 부터 빈틈 없이 는다 |
| `sql_code`, `connection_id` | TEXT | NOT NULL | 그때의 값. 공개할 때 정의의 값과 같아야 한다. 지난 버전의 연결은 글로만 남는다(외래 키 없음) |
| `sql_name` | TEXT | NOT NULL | 1–100 자, NFC. 도메인이 지킨다 |
| `description` | TEXT | NULL | 1,000 자까지. 도메인이 지킨다 |
| `database_type` | TEXT | NOT NULL | SQL 을 검사한 DB 종류로 적은 값. 공개할 때 연결의 종류와 같아야 한다. 정말 검사했는지는 저장 유스케이스가 지킨다 |
| `enabled` | INTEGER | NOT NULL | 0 이나 1 |
| `parameter_count` | INTEGER | NOT NULL | 0–100. 공개할 때 파라미터의 행이 모두 있는지 이 수로 본다 |
| `saved_at` | TEXT | NOT NULL | 저장한 시각, `created_at` 과 같은 형식 |
| `sql_content` | TEXT | NOT NULL | SQL 원문, 1–100,000 자(코드 포인트. 도메인은 UTF-16 문자로 세어 더 엄격하다). 긴 글이라 맨 뒤의 열이다 |

`sql_parameter` — 버전 하나의 파라미터. 기본 키 `(definition_id, version, position)`. 버전과 함께 지워진다(`ON DELETE CASCADE`).

| 컬럼 | 타입 | NULL | 비고 |
|---|---|---|---|
| `definition_id`, `version`, `position` | TEXT, INTEGER, INTEGER | NOT NULL | `position` 은 보이는 순서이고 1 부터 빈틈 없이 이어진다 |
| `parameter_name` | TEXT | NOT NULL | 한 버전에서 유일하다(대소문자 구분, `uq_sql_parameter_name`) |
| `data_type` | TEXT | NOT NULL | 데이터 형식 아홉의 이름 |
| `required`, `multiple` | INTEGER | NOT NULL | 0 이나 1. `multiple` 은 목록 파라미터(`IN (:ids)`)다 |
| `default_value`, `description` | TEXT | NULL | 없으면 NULL |
| `validation_rule` | TEXT | NULL | 규칙의 키를 담은 JSON 객체(`{"minLength":1,"maxLength":10}` 꼴). 있는 키만 minLength, maxLength, pattern, min, max, allowedValues 의 순서로 쓴다. 키가 없으면 NULL |

- 저장의 순서: (만들 때만) `current_version` 0 인 정의 → 다음 버전의 행 → 그 파라미터 → `current_version` 을 1 늘려 공개한다. 모두 트랜잭션 하나다.
- 세 테이블의 트리거 여덟이 지키는 것: 새 정의는 버전 0, 없는 ID, 없는 코드로만 넣는다. 정의의 UPDATE 는 다 갖춘 다음 버전의 공개뿐이다. 버전과 파라미터는 공개하지 않은 다음 버전에만 넣고, 고칠 수 없고, 공개한 것은 직접 지울 수 없다. 연결의 트리거 넷은 위 「database_connection」에 있다. 외래 키가 지키는 것이 언제 맞는지는 ADR-039 결정 3 에 있다.
- 읽기는 JOIN 한 문장이다. 목록은 SQL 과 파라미터를 읽지 않고 코드의 순서(대소문자 무시)다.
- 시드 행은 없다.

## ERD 초안 (계획)

설계 §4. 테이블은 그 기능을 구현하는 Phase 가 자기 Flyway 마이그레이션으로 더한다.

```
database_connection 1─N sql_definition 1─N sql_definition_version 1─N sql_parameter   (구현됨, 위)
                            ├─ 1─N sql_execution_history
                            └─ 1─N api_definition 1─N api_parameter_mapping
                                        ├─ N─M api_key (api_key_permission)
                                        └─ 1─N api_execution_history
audit_log, app_setting (독립)
```

### 명세 5절의 엔티티

필드는 명세 원문([REQUIREMENTS.md](REQUIREMENTS.md) 5절) 그대로이고, 설계 §4 가 바꾸는 점을 「설계 변경」에 적는다.

| 엔티티 (테이블) | 명세 필드 | 설계 변경 | 목표 |
|---|---|---|---|
| DatabaseConnection (`database_connection`) | id, connectionName, databaseType, host, port, databaseName, username, encryptedPassword, jdbcUrl, connectionProperties, connectionTimeout, enabled, createdAt, updatedAt | `maxPoolSize`, `queryTimeoutSeconds` 추가. `connectionName` 유니크. 비밀번호는 AES-256-GCM([ADR-006](ADR/ADR-006-password-aes-gcm-api-key-hmac.md)) | 구현됨 (P1-08b, 1b04434 (2026-12-06), 위 「database_connection」. 관리 API 는 P1-09, caf7a72 (2026-12-07), [ADR-029](ADR/ADR-029-connection-admin-api.md)). `connectionProperties` 는 `database_connection_option` 이고 `queryTimeoutSeconds` 는 아직 없다(Phase 2). P1-07 은 저장 없이 설정 형식(`ConnectionSettings`)과 연결 시험·풀만 만들었다. 사용자가 주는 원시 `jdbcUrl` 은 받지 않는다(사람의 결정 Q3, P107-1 완료, [ADR-027](ADR/ADR-027-database-provider.md), [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 8) |
| SqlDefinition (`sql_definition`) | id, sqlCode, sqlName, description, databaseConnectionId, sqlContent, queryType, version, enabled, createdAt, updatedAt | `sqlCode` 유니크(대소문자 무시). `sqlName`, `description`, `sqlContent`, `enabled` 는 버전의 행에 있다. `version` 은 `current_version` 이다. `updatedAt` 은 지금 버전의 `saved_at` 이라 열이 없다. `queryType` 도 열이 없다: 저장하는 SQL 은 SELECT 뿐이라 값이 늘 같다([ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 7) | 구현됨 (P2-06b (b6cd4f6 (2026-12-26)), 위 「sql_definition, sql_definition_version, sql_parameter」). 관리 API 는 계획 (P2-08) |
| SqlParameter (`sql_parameter`) | id, sqlDefinitionId, parameterName, dataType, required, defaultValue, description, validationRule, displayOrder. 타입: STRING, INTEGER, LONG, DECIMAL, BOOLEAN, DATE, TIME, DATETIME, TIMESTAMP | `multiple` 추가 (컬렉션 여부, IN 절). 정의가 아니라 버전에 달린다. `id` 는 열이 없다: 정의, 버전, 순서가 기본 키다. 순서는 `position` 이고 `displayOrder` 는 따로 없다: 파라미터 목록의 순서가 그것이다(ADR-038 결정 7) | 구현됨 (P2-06b (b6cd4f6 (2026-12-26)), 위와 같다) |
| ApiDefinition (`api_definition`) | id, apiCode, apiName, description, endpointPath, httpMethod, sqlDefinitionId, responseType, authenticationType, cacheEnabled, cacheTtlSeconds, maxRows, timeoutSeconds, enabled, version, createdAt, updatedAt | 유니크 `(httpMethod, endpointPath)`, `apiCode` | 계획 (Phase 3) |
| ApiExecutionHistory (`api_execution_history`) | id, apiDefinitionId, requestId, requestedAt, requestedBy, executionTimeMs, resultRowCount, responseFormat, status, errorCode, errorMessage | `apiKeyId`, `httpStatus`, `clientIp`, `sqlVersion` 추가 | 계획 (Phase 4, 7) |
| ApiKey (`api_key`) | id, keyName, keyHash, permissions, expiresAt, enabled, createdAt | `keyPrefix` 추가 (원문 없이 키 식별). `permissions` 는 `api_key_permission` 으로 정규화. 해시는 HMAC-SHA-256 | 계획 (Phase 4) |

### 설계가 더하는 테이블

| 테이블 | 이유 | 목표 |
|---|---|---|
| `sql_definition_version` | SQL 버전·변경 이력 (내용과 파라미터의 불변 스냅샷). 설계의 이름은 `sql_definition_history` 였다. 지금 버전의 내용도 여기에만 있다 | 구현됨 (P2-06b (b6cd4f6 (2026-12-26))) |
| `sql_execution_history` | SQL Repository 의 테스트 실행 이력 (Query History) | 계획 (Phase 2) |
| `api_parameter_mapping` | 요청 필드명과 SQL 변수의 매핑, 출처(query/body) | 계획 (Phase 3) |
| `api_key_permission` | API 별 접근 권한 (명세의 `permissions` 를 정규화) | 계획 (Phase 4) |
| `audit_log` | 설정 변경 감사 (누가·무엇을·언제) | 계획 (Phase 7) |
| `app_setting` | 위 「구현된 테이블」 | 구현됨 (P0-B) |

## 마이그레이션 규칙

- 도구는 Flyway 다. `flyway-core` 12.4.0 이 SQLite 지원을 담고 있어 따로 모듈을 더하지 않는다(P1-06, P0-B 의 `flyway-mysql` 은 뺐다). 위치는 `adapter-metadata` 의 `classpath:db/migration` 이고, 위치를 찾지 못하면 조용히 건너뛰지 않고 실패한다(`runtime/app/src/main/resources/application.yml` 의 `spring.flyway.fail-on-missing-locations: true`). 구현됨 (P0-B).
- 기능 Phase 마다 그 기능의 테이블을 새 마이그레이션(`V<n>__<설명>.sql`)으로 더한다. 적용된 마이그레이션은 고치지 않는다. 마이그레이션 이름과 버전은 테스트가 지킨다(P0-B). P1-06 은 V1 을 SQLite DDL 로 그 자리에서 다시 썼다. 그때 SQLite 저장소는 어디에도 없었으므로 체크섬이 깨질 곳이 없었다. 기록 테이블의 V1 체크섬이 다른 저장소는 포트를 열기 전에 거부된다(Flyway validate).
- 모든 `CREATE TABLE` 은 `STRICT` 다. 트리거로 지키는 테이블은 `WITHOUT ROWID` 도 붙인다(V3, ADR-039 결정 4). MariaDB 전용 문법(`ENGINE`, `CHARSET`·`CHARACTER SET`, `COLLATE utf8mb4…`, `AUTO_INCREMENT`, `ON DUPLICATE KEY`)은 쓰지 않는다. `MigrationScriptConventionTest` 가 지킨다(P1-06).
- 테이블을 새로 만들어 옮기는 마이그레이션은 그 테이블의 트리거를 말없이 없앤다. 트랜잭션 밖에서 `foreign_keys=OFF` 로 하고, 옮기기 전에 그 테이블을 말하는 다른 테이블의 트리거를 지우고(`database_connection` 이면 `tr_sql_definition_update`. 남아 있으면 이름을 바꾸는 문장이 실패한다), 지운 트리거와 인덱스를 모두 다시 만들고, `foreign_key_check` 가 빈 것을 본 뒤 다시 켠다(ADR-039 결정 5). 외래 키를 켠 채로 `database_connection` 을 옮기면 정의가 없는 저장소에서는 `database_connection_option` 의 행이 말없이 모두 지워진다. 업그레이드 시험은 앞뒤의 옵션 행을 견준다. macOS 의 `sqlite3` 가 아니라 드라이버로 해 본다. `SqliteSqlDefinitionSchemaTest` 가 가장 새 마이그레이션 뒤의 트리거를 이름으로 센다. 트리거를 더하거나 빼면 그 목록도 고친다.
- `baseline-on-migrate` 를 켜지 않는다. 새 저장소는 런타임이 만든 빈 파일에서 시작한다.
- 마이그레이션 연결은 검사한 메인 풀로 고정돼 있다([ADR-012](ADR/ADR-012-flyway-connection-pin.md)). SQLite 에는 계정과 DDL 권한이 없다. 데이터 디렉터리에 쓸 수 있으면 된다.
- 키의 정렬 규칙(`COLLATE BINARY`)과 시각 형식(UTC 고정 폭 TEXT)은 V1 처럼 마이그레이션에 직접 적는다.
- 오래된 런타임이 더 새 저장소를 여는 경우(스키마 내리기 감지)는 다루지 않는다(P1-06 범위 밖). Flyway 는 모르는 더 새 버전을 거부하지 않고 WARN 한 줄만 남긴다([DEPLOYMENT.md](DEPLOYMENT.md) 「V3 으로 올리기」).
