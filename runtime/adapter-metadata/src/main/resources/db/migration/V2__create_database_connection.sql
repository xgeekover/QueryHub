-- V2: 업무 DB 접속 정보 database_connection 과 그 접속 옵션 database_connection_option (P1-08b, ADR-028).
--
-- STRICT 테이블이다(V1 과 같다). 열 형식을 SQLite 가 강제한다. 문자열 열은 COLLATE BINARY(바이트 순서, 대소문자 구분)다.
-- CHECK 는 저장 형식만 지킨다. 이름, 호스트, 옵션 같은 값의 도메인 규칙은 런타임이 쓰기 전과 읽은 뒤에 검사한다(읽은 행이 규칙을 어기면
-- 그 행만 STORED_CONNECTION_INVALID 로 표시한다). 그래서 CHECK 를 통과해도 도메인 규칙을 어기는 행이 있을 수 있다.
--   - connection_id: 접속 ID. ConnectionId 의 규칙 [A-Za-z0-9][A-Za-z0-9_-]{0,63} 과 같다. 바이트 길이 검사가 NUL 과
--     ASCII 밖의 문자를 막는다(length() 는 NUL 앞까지만 센다).
--   - connection_name: 화면에 보이는 이름. name_key: 이름 비교 키(NFC, 대소문자 무시). 같은 키는 한 행만 가진다(UNIQUE).
--   - database_type: DatabaseType 의 이름 4 개 중 하나. 이 버전이 접속하지 못하는 종류(ORACLE, MSSQL)도 저장 형식으로는 허용한다.
--   - encrypted_password: SecretCipher 의 저장 형식(qh<버전>.<키 ID>.<본문>, ASCII)만 담는다. 평문 비밀번호 열은 없다.
--   - connect_timeout_millis: 1000-120000 밀리초. max_pool_size: 1-20. enabled: 0 또는 1.
--   - row_version: 1 부터 시작해 고칠 때마다 1 늘어난다(낙관적 잠금).
--   - created_at, updated_at: V1 과 같은 UTC 고정 폭 문자열 uuuu-MM-ddTHH:mm:ss.SSSSSSZ 와 같은 GLOB 검사. julianday 검사가
--     13 월, 25 시 같은 값을 더 막는다.
-- 원시 JDBC URL 열은 두지 않는다(P107-1: URL 은 provider 가 필드로 만든다). 쿼리 제한 시간 열은 P1-12 가 정한다.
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

-- 접속 옵션(이름-값). 옵션 이름은 대소문자를 구분한다(provider 의 허용 목록이 정확한 대소문자로 비교한다).
-- 접속 정보 행을 지우면 옵션 행도 지워진다(ON DELETE CASCADE, 런타임 연결은 foreign_keys=ON).
CREATE TABLE database_connection_option (
    connection_id TEXT NOT NULL COLLATE BINARY,
    option_name   TEXT NOT NULL COLLATE BINARY,
    option_value  TEXT NOT NULL COLLATE BINARY,
    CONSTRAINT pk_database_connection_option PRIMARY KEY (connection_id, option_name),
    CONSTRAINT fk_database_connection_option_connection FOREIGN KEY (connection_id)
        REFERENCES database_connection (connection_id) ON DELETE CASCADE
) STRICT;
