-- V3: 저장하는 SQL 정의 sql_definition, 저장할 때마다 하나씩 느는 버전 sql_definition_version, 버전의 파라미터 sql_parameter
-- (P2-06b, ADR-039).
--
-- 저장은 트랜잭션 하나이고 순서가 정해져 있다.
--   1. 만들 때만: sql_definition 에 current_version 0 인 행을 넣는다. 0 은 공개한 버전이 아직 없다는 뜻이다.
--   2. sql_definition_version 에 다음 버전(current_version + 1)의 행을 넣는다.
--   3. sql_parameter 에 그 버전의 파라미터를 넣는다.
--   4. 공개한다: sql_definition 의 current_version 을 1 늘리고 sql_code 와 connection_id 를 그 버전의 것으로 쓴다.
-- 트리거가 지키는 것은 런타임이 아닌 도구가 써도 같다. foreign_keys, defer_foreign_keys, recursive_triggers 가 무엇이든 그렇다. 다만 트리거를
-- 끄지도(SQLite 는 연결마다 끌 수 있다) 지우지도 않았을 때만 그렇다.
--   - 공개한 버전과 그 파라미터는 바뀌지 않고, 정의를 지울 때만 없어진다.
--   - 쓰이는 연결의 DB 종류는 정의의 지금 버전에 적힌 종류와 같다.
--   - 쓰이는 연결은 DELETE 로 지워지지 않는다. 연결의 ID 는 바뀌지 않는다.
-- SQL 을 그 종류로 정말 검사했는지는 데이터베이스가 알지 못한다. 그것은 런타임의 저장 유스케이스가 지킨다.
-- 외래 키가 지키는 것은 SQLite 가 그 검사를 할 때만 맞다. 외래 키는 연결마다 켜야 하고(런타임 연결은 foreign_keys=ON), 켜 두어도
-- PRAGMA defer_foreign_keys 를 켰다가 커밋 전에 끄면 미뤄 둔 검사가 버려진다. 검사를 끄지도 버리지도 않으면:
--   - 한 번도 공개하지 않은 정의는 커밋되지 않는다.
--   - OR REPLACE 가 쓰이는 연결을 없애지 못한다.
--   - 가리키는 행이 없는 행은 남지 않는다.
--   - 정의를 지우면 버전과 파라미터도 지워진다(이것은 foreign_keys=ON 이면 된다).
--
-- 세 테이블은 STRICT 이고(V1 과 같다) WITHOUT ROWID 다. 숨은 rowid 를 직접 적은 INSERT OR REPLACE 는 rowid 가 같은 다른 행을
-- 지우는데, 그때 DELETE 트리거는 돌지 않는다(recursive_triggers 의 기본값은 꺼짐). rowid 가 없으면 그 길도 없다.
-- 문자열 열은 COLLATE BINARY 다(V2 와 같다). ID, 시각, 0/1 열의 CHECK 도 V2 와 같은 식이다.
--
-- CHECK 에는 정해진 상한(사람의 결정 R8), 형식의 목록, 저장 형식만 있고, 모두 이름이 있다. 뒤의 마이그레이션이 이름으로 빼고 다시 넣을 수 있다.
-- 나중에 넓힐 수 있는 규칙은 여기에 없고 런타임이 쓰기 전과 읽은 뒤에 검사한다: 설명 1,000 자, 기본값과 허용 값 4,096 자, 코드의 둘째 글자부터
-- 쓸 수 있는 글자, 정의 하나의 기본값과 규칙의 글을 더한 65,536 자. 이름, 파라미터 이름, 필수·목록·기본값의 관계도 런타임이 검사한다.

-- SQL 정의. 내용은 지금 버전의 행에 있고, 여기에는 찾거나 막는 데 쓰는 것만 있다.
--   - definition_id: SqlDefinitionId 의 규칙 [A-Za-z0-9][A-Za-z0-9_-]{0,63} 과 같다.
--   - sql_code: 지금 버전의 코드. 영문자로 시작하는 ASCII 64 자까지다. 대소문자만 다른 코드는 하나만 둔다(uq_sql_definition_code).
--     NOCASE 는 ASCII 의 대소문자만 같게 보므로 ASCII 밖의 글자를 막는다.
--   - connection_id: 지금 버전의 연결. 정의가 가리키는 연결이 쓰이는 연결이다.
--   - current_version: 지금 버전. 지금 버전의 행을 가리키는 외래 키는 커밋할 때 검사한다. 버전 0 인 행은 없으므로 공개하지 않은 새 정의는
--     그 검사에서 걸린다(검사하지 않는 때는 맨 위에 적었다).
--   - 고친 시각은 지금 버전의 saved_at 이다. 여기에 또 두지 않는다.
CREATE TABLE sql_definition (
    definition_id   TEXT NOT NULL COLLATE BINARY,
    sql_code        TEXT NOT NULL COLLATE BINARY,
    connection_id   TEXT NOT NULL COLLATE BINARY,
    current_version INTEGER NOT NULL,
    created_at      TEXT NOT NULL,
    CONSTRAINT pk_sql_definition PRIMARY KEY (definition_id),
    CONSTRAINT fk_sql_definition_connection FOREIGN KEY (connection_id)
        REFERENCES database_connection (connection_id) ON DELETE RESTRICT,
    CONSTRAINT fk_sql_definition_current_version FOREIGN KEY (definition_id, current_version)
        REFERENCES sql_definition_version (definition_id, version) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_sql_definition_definition_id
        CHECK (length(CAST(definition_id AS BLOB)) BETWEEN 1 AND 64
               AND length(definition_id) = length(CAST(definition_id AS BLOB))
               AND definition_id GLOB '[A-Za-z0-9]*'
               AND definition_id NOT GLOB '*[^A-Za-z0-9_-]*'),
    CONSTRAINT ck_sql_definition_sql_code
        CHECK (length(CAST(sql_code AS BLOB)) BETWEEN 1 AND 64
               AND length(sql_code) = length(CAST(sql_code AS BLOB))
               AND sql_code GLOB '[A-Za-z]*'),
    CONSTRAINT ck_sql_definition_created_at
        CHECK (created_at GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9][0-9][0-9][0-9][0-9]Z'
               AND julianday(created_at) IS NOT NULL)
) STRICT, WITHOUT ROWID;

CREATE UNIQUE INDEX uq_sql_definition_code ON sql_definition (sql_code COLLATE NOCASE);

-- 연결을 넣거나 지우거나 종류를 바꿀 때마다 그 연결을 쓰는 정의를 찾는다(외래 키와 database_connection 의 트리거).
CREATE INDEX ix_sql_definition_connection ON sql_definition (connection_id);

-- 저장 한 번의 내용 전체. 공개한 행은 바뀌지 않는다.
--   - version: 1 부터 빈틈 없이 늘어난다.
--   - sql_code, connection_id: 그때의 값이다. 공개할 때 sql_definition 의 값과 같아야 하므로 형식은 거기서만 검사한다. 지난 버전의
--     연결은 글로만 남고 외래 키가 없다. 쓰이는 연결인지는 지금 버전만으로 정한다.
--   - database_type: SQL 을 검사한 DB 종류로 적은 값. 런타임은 검사한 뒤에만 쓴다. V2 와 같은 목록이다.
--   - parameter_count: 파라미터의 수. 공개할 때 sql_parameter 의 행이 모두 있는지 이 수로 본다.
--   - saved_at: 저장한 시각.
--   - sql_content: SQL 원문. 길이는 length() 의 글자(코드 포인트) 수다. 런타임은 같은 상한을 UTF-16 문자로 세므로 더 엄격하고,
--     length() 가 세지 못하는 NUL 뒤의 글은 런타임이 NUL 과 함께 거부한다. 긴 글이라 맨 뒤에 둔다: 앞의 열만 읽을 때 지나지 않는다.
CREATE TABLE sql_definition_version (
    definition_id   TEXT NOT NULL COLLATE BINARY,
    version         INTEGER NOT NULL,
    sql_code        TEXT NOT NULL COLLATE BINARY,
    sql_name        TEXT NOT NULL COLLATE BINARY,
    description     TEXT COLLATE BINARY,
    connection_id   TEXT NOT NULL COLLATE BINARY,
    database_type   TEXT NOT NULL COLLATE BINARY,
    enabled         INTEGER NOT NULL,
    parameter_count INTEGER NOT NULL,
    saved_at        TEXT NOT NULL,
    sql_content     TEXT NOT NULL COLLATE BINARY,
    CONSTRAINT pk_sql_definition_version PRIMARY KEY (definition_id, version),
    CONSTRAINT fk_sql_definition_version_definition FOREIGN KEY (definition_id)
        REFERENCES sql_definition (definition_id) ON DELETE CASCADE,
    CONSTRAINT ck_sql_definition_version_version
        CHECK (version >= 1),
    CONSTRAINT ck_sql_definition_version_database_type
        CHECK (database_type IN ('POSTGRESQL', 'MARIADB', 'ORACLE', 'MSSQL')),
    CONSTRAINT ck_sql_definition_version_enabled
        CHECK (enabled IN (0, 1)),
    CONSTRAINT ck_sql_definition_version_parameter_count
        CHECK (parameter_count BETWEEN 0 AND 100),
    CONSTRAINT ck_sql_definition_version_saved_at
        CHECK (saved_at GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9].[0-9][0-9][0-9][0-9][0-9][0-9]Z'
               AND julianday(saved_at) IS NOT NULL),
    CONSTRAINT ck_sql_definition_version_sql_content
        CHECK (length(sql_content) BETWEEN 1 AND 100000)
) STRICT, WITHOUT ROWID;

-- 버전 하나의 파라미터.
--   - position: 보이는 순서. 1 부터 빈틈 없이 이어진다(공개할 때 검사한다).
--   - parameter_name: 대소문자를 구분한다. 한 버전에서 같은 이름은 한 번만 쓴다.
--   - data_type: ParameterDataType 의 이름.
--   - default_value: 없으면 NULL. validation_rule: 규칙의 키를 담은 JSON 객체, 없으면 NULL. json_type 은 JSON 이 아닌 글에서 SQL
--     오류를 내므로 json_valid 를 먼저 본다.
CREATE TABLE sql_parameter (
    definition_id   TEXT NOT NULL COLLATE BINARY,
    version         INTEGER NOT NULL,
    position        INTEGER NOT NULL,
    parameter_name  TEXT NOT NULL COLLATE BINARY,
    data_type       TEXT NOT NULL COLLATE BINARY,
    required        INTEGER NOT NULL,
    multiple        INTEGER NOT NULL,
    default_value   TEXT COLLATE BINARY,
    description     TEXT COLLATE BINARY,
    validation_rule TEXT COLLATE BINARY,
    CONSTRAINT pk_sql_parameter PRIMARY KEY (definition_id, version, position),
    CONSTRAINT uq_sql_parameter_name UNIQUE (definition_id, version, parameter_name),
    CONSTRAINT fk_sql_parameter_version FOREIGN KEY (definition_id, version)
        REFERENCES sql_definition_version (definition_id, version) ON DELETE CASCADE,
    CONSTRAINT ck_sql_parameter_position
        CHECK (position >= 1),
    CONSTRAINT ck_sql_parameter_data_type
        CHECK (data_type IN ('STRING', 'INTEGER', 'LONG', 'DECIMAL', 'BOOLEAN', 'DATE', 'TIME', 'DATETIME', 'TIMESTAMP')),
    CONSTRAINT ck_sql_parameter_required
        CHECK (required IN (0, 1)),
    CONSTRAINT ck_sql_parameter_multiple
        CHECK (multiple IN (0, 1)),
    CONSTRAINT ck_sql_parameter_validation_rule
        CHECK (validation_rule IS NULL
               OR (json_valid(validation_rule) AND json_type(validation_rule) = 'object'))
) STRICT, WITHOUT ROWID;

-- 트리거의 메시지는 고정된 글이고 값을 담지 않는다. NEW 와 OLD 는 IS NOT 으로 견준다: <> 는 NULL 이 있으면 참이 되지 않는다.

-- 새 정의는 공개 전(0)으로만 시작한다. ID 나 코드가 이미 있으면 거부한다: 기본 키와 고유 인덱스만으로는 INSERT OR REPLACE 가 이미 있는
-- 정의를 이력과 함께 지운다.
CREATE TRIGGER tr_sql_definition_insert BEFORE INSERT ON sql_definition
WHEN NEW.current_version IS NOT 0
  OR EXISTS (SELECT 1 FROM sql_definition d
             WHERE d.definition_id = NEW.definition_id
                OR d.sql_code = NEW.sql_code COLLATE NOCASE)
BEGIN
    SELECT RAISE(ABORT, 'sql_definition: insert refused, the id or code is taken or current_version is not 0');
END;

-- 정의의 UPDATE 는 다음 버전의 공개뿐이다. 그 버전의 행이 있고, 코드와 연결이 같고, 파라미터가 1 부터 parameter_count 까지 모두 있어야 한다.
-- 버전에 적힌 DB 종류는 연결의 종류와 같아야 한다. 트리거는 적힌 종류만 견주고 SQL 은 보지 않는다. 런타임은 그 종류로 검사한 SQL 만 쓰므로,
-- 런타임이 공개한 SQL 은 그것을 실행할 DB 종류로 검사한 것이다. 공개한 뒤에는 database_connection 의 트리거가 두 종류를 같게 지킨다.
-- 코드가 다른 정의의 것이면 거부한다(UPDATE OR REPLACE 가 그 정의를 지우지 못하게).
CREATE TRIGGER tr_sql_definition_update BEFORE UPDATE ON sql_definition
WHEN NEW.definition_id IS NOT OLD.definition_id
  OR NEW.created_at IS NOT OLD.created_at
  OR NEW.current_version IS NOT OLD.current_version + 1
  OR EXISTS (SELECT 1 FROM sql_definition d
             WHERE d.definition_id <> OLD.definition_id
               AND d.sql_code = NEW.sql_code COLLATE NOCASE)
  OR NOT EXISTS (SELECT 1 FROM sql_definition_version v
                 WHERE v.definition_id = NEW.definition_id
                   AND v.version = NEW.current_version
                   AND v.sql_code = NEW.sql_code
                   AND v.connection_id = NEW.connection_id
                   AND v.database_type = (SELECT c.database_type FROM database_connection c
                                          WHERE c.connection_id = NEW.connection_id)
                   AND v.parameter_count = (SELECT COUNT(*) FROM sql_parameter p
                                            WHERE p.definition_id = v.definition_id AND p.version = v.version)
                   AND v.parameter_count = (SELECT COALESCE(MAX(p.position), 0) FROM sql_parameter p
                                            WHERE p.definition_id = v.definition_id AND p.version = v.version))
BEGIN
    SELECT RAISE(ABORT, 'sql_definition: update refused, only publishing the complete next version is allowed');
END;

-- 버전과 파라미터는 아직 공개하지 않은 다음 버전에만 넣는다. 그래서 공개한 버전에 INSERT OR REPLACE 나 늦은 파라미터가 닿지 않는다.
CREATE TRIGGER tr_sql_definition_version_insert BEFORE INSERT ON sql_definition_version
WHEN NOT EXISTS (SELECT 1 FROM sql_definition d
                 WHERE d.definition_id = NEW.definition_id
                   AND d.current_version = NEW.version - 1)
BEGIN
    SELECT RAISE(ABORT, 'sql_definition_version: insert refused, only the next version of a definition is allowed');
END;

CREATE TRIGGER tr_sql_parameter_insert BEFORE INSERT ON sql_parameter
WHEN NOT EXISTS (SELECT 1 FROM sql_definition d
                 WHERE d.definition_id = NEW.definition_id
                   AND d.current_version = NEW.version - 1)
BEGIN
    SELECT RAISE(ABORT, 'sql_parameter: insert refused, only the next version of a definition takes parameters');
END;

CREATE TRIGGER tr_sql_definition_version_update BEFORE UPDATE ON sql_definition_version
BEGIN
    SELECT RAISE(ABORT, 'sql_definition_version: update refused, a version never changes');
END;

CREATE TRIGGER tr_sql_parameter_update BEFORE UPDATE ON sql_parameter
BEGIN
    SELECT RAISE(ABORT, 'sql_parameter: update refused, a version never changes');
END;

-- 공개한 버전은 직접 지울 수 없다. 정의를 지우면 외래 키가 버전과 파라미터를 지우는데, 그때는 정의의 행이 이미 없어서 막지 않는다.
-- 손으로 넣고 공개하지 않은 다음 버전은 지울 수 있다. 남아 있으면 같은 번호를 쓰는 다음 저장이 모두 실패한다.
CREATE TRIGGER tr_sql_definition_version_delete BEFORE DELETE ON sql_definition_version
WHEN EXISTS (SELECT 1 FROM sql_definition d
             WHERE d.definition_id = OLD.definition_id
               AND d.current_version >= OLD.version)
BEGIN
    SELECT RAISE(ABORT, 'sql_definition_version: delete refused, a published version goes only with its definition');
END;

CREATE TRIGGER tr_sql_parameter_delete BEFORE DELETE ON sql_parameter
WHEN EXISTS (SELECT 1 FROM sql_definition d
             WHERE d.definition_id = OLD.definition_id
               AND d.current_version >= OLD.version)
BEGIN
    SELECT RAISE(ABORT, 'sql_parameter: delete refused, a published version goes only with its definition');
END;

-- 런타임은 SQL 을 연결의 DB 종류로 검사하고 저장한다. 그래서 정의가 쓰는 연결의 종류는 바꾸지 못한다. 다른 값은 바꿀 수 있다.
CREATE TRIGGER tr_database_connection_type BEFORE UPDATE OF database_type ON database_connection
WHEN NEW.database_type IS NOT OLD.database_type
 AND EXISTS (SELECT 1 FROM sql_definition d WHERE d.connection_id = OLD.connection_id)
BEGIN
    SELECT RAISE(ABORT, 'database_connection: type change refused, a sql definition uses this connection');
END;

-- 다른 종류의 행이 쓰이는 ID 를 이어받지도 못한다. 외래 키만으로는 모자란다: PRAGMA defer_foreign_keys=ON 이면 ON DELETE RESTRICT 도
-- 커밋할 때의 검사가 되고, 그 검사는 그 ID 의 행이 있는지만 본다. 지우고 다른 종류로 다시 넣거나 ID 를 옮기면 그대로 커밋된다.
-- 아래의 세 트리거는 외래 키를 미루거나 꺼도 막는다.

-- 연결의 ID 는 바뀌지 않는다. 쓰이지 않는 연결도 그렇다: 잃은 연결의 ID 를 차지할 수 있다.
CREATE TRIGGER tr_database_connection_id BEFORE UPDATE OF connection_id ON database_connection
WHEN NEW.connection_id IS NOT OLD.connection_id
BEGIN
    SELECT RAISE(ABORT, 'database_connection: id change refused, the id of a connection never changes');
END;

CREATE TRIGGER tr_database_connection_delete BEFORE DELETE ON database_connection
WHEN EXISTS (SELECT 1 FROM sql_definition d WHERE d.connection_id = OLD.connection_id)
BEGIN
    SELECT RAISE(ABORT, 'database_connection: delete refused, a sql definition uses this connection');
END;

-- OR REPLACE 가 지우는 행에는 DELETE 트리거가 돌지 않으므로(recursive_triggers 의 기본값은 꺼짐) 넣을 때도 본다. 지금 버전에 적힌 종류와
-- 같으면 넣을 수 있다: 잃은 연결을 되살리는 길이다. 지금 버전의 행이 없는 정의는 견줄 종류가 없어서 막지 않는다. 그 정의의 다음 버전은
-- 공개할 때 종류를 본다.
CREATE TRIGGER tr_database_connection_insert BEFORE INSERT ON database_connection
WHEN EXISTS (SELECT 1 FROM sql_definition d
             JOIN sql_definition_version v
               ON v.definition_id = d.definition_id AND v.version = d.current_version
             WHERE d.connection_id = NEW.connection_id
               AND v.database_type IS NOT NEW.database_type)
BEGIN
    SELECT RAISE(ABORT, 'database_connection: insert refused, a sql definition uses this id with another type');
END;
