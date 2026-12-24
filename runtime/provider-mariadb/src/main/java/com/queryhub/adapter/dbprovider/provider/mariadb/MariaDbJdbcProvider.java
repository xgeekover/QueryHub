package com.queryhub.adapter.dbprovider.provider.mariadb;

import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.JdbcUrls;
import com.queryhub.adapter.dbprovider.MoreResultsCheck;
import com.queryhub.adapter.dbprovider.ReadOnlyMode;
import com.queryhub.adapter.dbprovider.StandardFailureClassifier;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ValueKind;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * MariaDB Provider (MariaDB Connector/J 3.5.11).
 *
 * <p>고정 속성:
 *
 * <ul>
 *   <li>{@code connectTimeout}, {@code socketTimeout}: 설정의 접속 제한 시간(밀리초). 응답하지 않는 서버에서 드라이버의 읽기도 이
 *       시간에 끝나서 접속 테스트의 작업 스레드가 남지 않는다. 풀 연결도 이 속성으로 로그인하고, 로그인 뒤에 공통 코드가 {@code setNetworkTimeout}
 *       으로 읽기 제한을 {@link com.queryhub.adapter.dbprovider.QueryTimeouts#POOL_READ_TIMEOUT}(330 초,
 *       P1-12a, 사람의 결정 Q7)으로 늘린다 (Connector/J 는 {@code Socket.setSoTimeout} 을 바꾼다). 업무 조회는 {@code
 *       Statement.setQueryTimeout} 으로 끊는다.
 *   <li>{@code allowMultiQueries=false} (P1-12b F14, 사람의 결정 B5): 한 호출에 여러 문장을 보내지 않는다 (서버가 구문 오류
 *       42000/1064 로 거부한다, 통합 시험). 드라이버 기본값이지만 명시해서 고정한다. 그래서 조회 경로의 여러 결과 확인은 행 뒤에 한다 ({@link
 *       #moreResultsCheck()}).
 *   <li>{@code allowLocalInfile=false}: 서버가 LOAD DATA LOCAL INFILE 로 클라이언트 파일을 읽지 못한다
 *       (GHSA-fhx5-2xqw-2cgm).
 *   <li>{@code readOnlyPropagatesToServer=true}: Connector/J 3 은 이 값이 없으면 {@code setReadOnly(true)}
 *       를 서버에 보내지 않는다. 풀(readOnly=true)의 연결은 이 값으로 {@code SET SESSION TRANSACTION READ ONLY} 가 되어
 *       쓰기가 거부된다.
 *   <li>{@code permitRedirect=false}: 서버가 다른 호스트로 연결을 옮기지 못한다 (검사된 호스트에만 접속한다).
 *   <li>{@code restrictedAuth} (P1-09 F15, 사람의 결정 Q4 「검증 없는 TLS에서만 평문 차단」): 드라이버가 쓸 수 있는 인증 플러그인의
 *       허용 목록. 서버를 검증하지 않는 모드(verify-ca 미만: disable, trust, 옵션이 없을 때의 기본값 disable)는 {@link
 *       #RESTRICTED_AUTH_UNVERIFIED} 로 mysql_native_password, client_ed25519, parsec 만 허용한다. 이 셋은
 *       어느 모드에서도 비밀번호를 선로에 싣지 않는다 (Connector/J 3.5.11 바이트코드: native 는 SHA-1 스크램블, client_ed25519 는
 *       서버 난수에 대한 Ed25519 서명, parsec 은 클라이언트 난수 32 바이트와 PBKDF2 로 만든 키의 서명만 쓴다). 평문 계열({@code
 *       mysql_clear_password}, PAM {@code dialog}), {@code caching_sha2_password}, GSSAPI({@code
 *       auth_gssapi_client})는 막힌다. caching_sha2_password 를 막는 까닭: 이 드라이버의 {@code
 *       CachingSha2PasswordPlugin} 은 서버가 전체 인증(0x04)을 요구하면 TLS 연결에서 sslMode 가 trust 일 때 S1010 거부를
 *       건너뛰고 평문 비밀번호를 보낸다. 서버 인증서를 검증하지 않으므로 중간자가 인증 전환(AuthSwitch)으로 이 플러그인을 고르면 비밀번호를 얻는다. TLS 가
 *       없으면(disable) 서버의 RSA 공개 키가 필요한데 {@code allowPublicKeyRetrieval} 이 기본값(꺼짐)이라 S1009 로 끝나서 평문은
 *       나가지 않지만, 검증 없는 모드의 목록을 하나로 두려고 함께 막는다. MariaDB 서버는 caching_sha2_password 를 쓰지 않는다 (MySQL 8
 *       의 기본 플러그인이다). verify-ca, verify-full 은 {@link #RESTRICTED_AUTH_VERIFIED} 로 GSSAPI 만 막는다:
 *       caching_sha2_password 와 평문 계열은 서버를 검증한 TLS 위에서만 허용된다. Connector/J 3.5.11 의 동작 ({@code
 *       AuthenticationPluginLoader.get}, {@code StandardClient.handleAuthentication}, {@code
 *       authenticationHandler}): 값은 쉼표로 나눈 플러그인 이름(공백 없이, 대소문자 구분)이고 목록에 없는 플러그인은 SQLState 08004,
 *       오류 코드 1251 로 거부된다. 첫 인사 패킷의 기본 플러그인은 인증 응답(HandshakeResponse)을 보내기 전에, 인증 전환 요청의 플러그인은 그
 *       플러그인의 응답을 보내기 전에 이 검사를 거치므로 막힌 플러그인에는 아무것도 실리지 않는다 (가짜 서버 시험 {@code
 *       MariaDbAuthenticationWireTest}). 허용 목록이라서 드라이버를 올릴 때 새 플러그인은 검토해서 더하기 전까지 막힌다. 옵션 이름
 *       restrictedAuth 는 고정 속성이라 대소문자와 상관없이 거부된다.
 * </ul>
 *
 * <p>옵션 허용 목록은 TLS 모드({@code sslMode}) 하나다. 나머지(allowLocalInfile, sessionVariables, credentialType,
 * socketFactory 등)는 이름을 밝혀 거부된다. {@code sslMode} 의 값은 {@link #SSL_MODES} 중 하나와 정확히 같아야 한다.
 * Connector/J 3.5.11 이 함께 받는 {@code allow} 와 별칭(DISABLED, 0, false, REQUIRED, VERIFY_CA,
 * VERIFY_IDENTITY, 1, true), 대소문자 변형은 일부러 받지 않는다 (별칭은 드라이버 버전마다 다르다).
 *
 * <p>TLS 모드 순서 ({@link #TLS_MODE_ORDER}, P1-08b F11): disable, trust, verify-ca, verify-full 이 약한
 * 것부터 강한 것 순서이고, 옵션이 없을 때 Connector/J 는 disable 을 쓴다 (credentialType 플러그인이 VERIFY_FULL 을 강제하는 경우는
 * credentialType 이 허용 옵션이 아니라서 생기지 않는다). 허용 값 {@link #SSL_MODES} 는 이 목록에서 만든다.
 *
 * <p>조회 경로 (P1-12b): 조회마다 읽기 전용 트랜잭션({@link ReadOnlyMode#READ_ONLY_TRANSACTION}, ADR-004 결정 2)이고 풀의
 * 세션 읽기 전용(readOnlyPropagatesToServer)이 한 겹 더 있다. 세션 읽기 전용은 조회마다 {@link #SESSION_READ_ONLY} 로 다시 건다
 * ({@link #sessionResetStatements()}, 사람의 결정 B4). 이어서 {@link #QUOTE_MODE_PIN} 이 문자열과 식별자의 경계를 바꾸는
 * {@code sql_mode} 를 세션에서 뺀다 (P2-05, 사람의 결정 「조회마다 고정 (권장)」). 조회 제한 시간의 오류 코드는 {@link
 * #ER_STATEMENT_TIMEOUT}(1969, SQLState 70100 은 공통 분류기가 본다). 형식 훅({@link #valueKind}): BIGINT
 * UNSIGNED 는 long 에 다 들어가지 않으므로 DECIMAL, 공간 형식(GEOMETRY 등)은 UNSUPPORTED. 통합 시험(P1-12b AC9-AC14,
 * mariadb:12.3, Connector/J 3.5.11)이 실제 서버로 확인했다: SELECT SLEEP(5) 는 제한 시간 1 초에 SQLState 70100, 오류
 * 코드 1969 로 끊기고, 읽기 전용 트랜잭션의 쓰기와 DDL 은 SQLState 25006, 오류 코드 1792 다. BIGINT UNSIGNED 는 BIGINT
 * "BIGINT UNSIGNED", POINT 는 VARBINARY "POINT" 로 알린다 (INT UNSIGNED 는 INTEGER 라서 훅이 바꾸지 않는다).
 */
public final class MariaDbJdbcProvider implements JdbcProviderSpi {

  static final String URL_PREFIX = "jdbc:mariadb:";

  /** ER_BAD_DB_ERROR: 모르는 데이터베이스 (SQLState 42000). 전역 권한이 있는 사용자가 받는다. */
  static final int ER_BAD_DB_ERROR = 1049;

  /**
   * ER_DBACCESS_DENIED_ERROR: 이 데이터베이스에 권한이 없다 (SQLState 42000). 권한이 없는 사용자는 없는 데이터베이스에도 이 코드를 받는다
   * (서버가 있는지 없는지 밝히지 않는다).
   */
  static final int ER_DBACCESS_DENIED_ERROR = 1044;

  /**
   * Connector/J 3.5.11 SslMode 의 기본 이름 (allow 제외), 약한 것부터 강한 것 순서. 기본값은 옵션이 없을 때 Connector/J 가 쓰는
   * disable. 허용 값의 유일한 출처다.
   */
  static final TlsModeOrder TLS_MODE_ORDER =
      new TlsModeOrder(
          "sslMode", List.of("disable", "trust", "verify-ca", "verify-full"), "disable");

  /** sslMode 의 허용 값: {@link #TLS_MODE_ORDER} 의 값 목록 그대로. */
  static final Set<String> SSL_MODES = Set.copyOf(TLS_MODE_ORDER.values());

  static final Map<String, Set<String>> ALLOWED_OPTIONS =
      Map.of(TLS_MODE_ORDER.optionName(), SSL_MODES);

  /** 서버 인증서와 (verify-full 은) 호스트 이름까지 검증하는 sslMode. 나머지 값과 기본값 disable 은 서버를 검증하지 않는다. */
  static final Set<String> SERVER_VERIFYING_SSL_MODES = Set.of("verify-ca", "verify-full");

  /**
   * verify-ca 미만(disable, trust, 기본값 disable)의 restrictedAuth (Q4): 어느 모드에서도 비밀번호를 선로에 싣지 않는 플러그인만.
   * Connector/J 3.5.11 의 플러그인 일곱 개 가운데 mysql_clear_password, dialog, caching_sha2_password(trust 에서
   * 전체 인증이면 평문을 보낸다), auth_gssapi_client 를 뺐다.
   */
  static final String RESTRICTED_AUTH_UNVERIFIED = "mysql_native_password,client_ed25519,parsec";

  /**
   * verify-ca, verify-full 의 restrictedAuth (Q4): 서버를 검증한 TLS 위라서 caching_sha2_password 와 평문 계열
   * (mysql_clear_password, dialog)도 허용하고 GSSAPI 만 뺐다.
   */
  static final String RESTRICTED_AUTH_VERIFIED =
      RESTRICTED_AUTH_UNVERIFIED + ",caching_sha2_password,mysql_clear_password,dialog";

  /**
   * 조회마다 세션 읽기 전용을 다시 거는 문장 (P1-12b F13, 사람의 결정 B4 「둘 다 적용 (권장)」). 풀의 readOnly(Connector/J 의
   * readOnlyPropagatesToServer)는 연결을 만들 때 한 번만 서버에 보낸다. 그 뒤 세션이 읽기·쓰기로 바뀌면(조회 경로로 실행한 {@code SET
   * SESSION TRANSACTION READ WRITE} 가 그대로 남았다, P1-12b run B 의 관찰) 조회마다의 읽기 전용 트랜잭션만 남고 DDL 은 암묵
   * 커밋으로 그 트랜잭션을 끝낸다. 이 문장이 그 겹을 조회마다 되살린다.
   */
  static final String SESSION_READ_ONLY = "SET SESSION TRANSACTION READ ONLY";

  /**
   * 문자열과 식별자의 경계를 바꾸는 sql_mode (P2-05). {@code ANSI_QUOTES} 는 {@code "x"} 를 식별자로, {@code
   * NO_BACKSLASH_ESCAPES} 는 역슬래시를 보통 글자로 읽게 한다. 나머지는 {@code ANSI_QUOTES} 를 함께 켜는 묶음 모드다
   * (mariadb:12.3 관찰: 아는 모드 35 개를 하나씩 켜서 이 여섯만 켰다. {@code NO_BACKSLASH_ESCAPES} 를 함께 켜는 묶음은 없었다).
   * 묶음이 남아 있으면 그 값을 다시 넣을 때 서버가 {@code ANSI_QUOTES} 를 되살리므로 함께 뺀다.
   */
  static final List<String> QUOTE_SQL_MODES =
      List.of(
          "ANSI_QUOTES",
          "NO_BACKSLASH_ESCAPES",
          "ANSI",
          "ORACLE",
          "MSSQL",
          "DB2",
          "MAXDB",
          "POSTGRESQL");

  /**
   * 조회마다 세션의 sql_mode 에서 {@link #QUOTE_SQL_MODES} 를 빼는 문장 (P2-05, 사람의 결정 2026-12-23 「조회마다 고정
   * (권장)」). SQL 검사기는 이 모드들이 꺼진 규칙(서버의 기본값)으로 글을 읽는다: 켜져 있으면 검사기가 문자열로 본 자리를 서버가 코드로 실행할 수 있다.
   *
   * <p>다른 모드({@code STRICT_TRANS_TABLES} 등)는 그대로 둔다. 값의 앞뒤에 쉼표를 붙이고 {@code ,이름,} 을 쉼표 하나로 바꾼 뒤 양 끝의
   * 쉼표를 뗀다: 처음·가운데·끝의 모드와 빈 값에서 모두 맞는 값이 되고, 다른 이름의 일부({@code ANSI} 와 {@code ANSI_QUOTES})는 건드리지
   * 않는다. {@code @@sql_mode} 는 모드마다 한 번만 적으므로 한 번씩 바꾸면 된다.
   *
   * <p>이 문장은 바꾸기 전의 모드에서 읽히므로 어느 모드에서도 뜻이 같은 글만 쓴다: 문자열은 {@code '...'} 뿐이고 역슬래시와 {@code ||} 가 없다. 빈
   * 문자열 리터럴도 없다: {@code EMPTY_STRING_IS_NULL} 에서 그 리터럴은 NULL 이라 바꾼 결과도 NULL 이 되고, 서버는 오류 없이 남길 모드까지
   * 모두 지운다 (mariadb:12.3 관찰).
   */
  static final String QUOTE_MODE_PIN = quoteModePinText();

  /** ER_STATEMENT_TIMEOUT: max_statement_time 에 걸려 끊긴 문장 (SQLState 70100). */
  static final int ER_STATEMENT_TIMEOUT = 1969;

  /** 조회 경로가 읽지 않는 공간 형식의 이름 (B1). */
  static final Set<String> SPATIAL_TYPE_NAMES =
      Set.of(
          "GEOMETRY",
          "POINT",
          "LINESTRING",
          "POLYGON",
          "MULTIPOINT",
          "MULTILINESTRING",
          "MULTIPOLYGON",
          "GEOMETRYCOLLECTION");

  /**
   * 쓰기 권한으로 세는 MariaDB 권한 이름 (P1-12c F16, 사람의 결정 C1 「데이터·스키마 변경 (권장)」): DML(INSERT, UPDATE, DELETE,
   * DELETE HISTORY), 스키마 변경(CREATE, DROP, ALTER, INDEX, CREATE VIEW, CREATE ROUTINE, ALTER ROUTINE,
   * TRIGGER, EVENT, CREATE TABLESPACE), 관리(CREATE USER, SUPER), 서버 파일 쓰기(FILE: P1-12c cycle 2,
   * A-R1, Queen 이 C1 을 "실제로 읽기 전용이 아닌 계정" 으로 읽어 더했다. {@code SELECT ... INTO OUTFILE} 은 읽기 전용
   * 트랜잭션에서도 서버에 파일을 쓴다: mariadb:12.3 관찰, secure_file_priv 가 비어 있는 이미지). 세지 않는 것: SELECT, SHOW VIEW,
   * EXECUTE, CREATE TEMPORARY TABLES (C1 이 뺐다), LOCK TABLES, REFERENCES, PROCESS, RELOAD 와 SUPER 에서
   * 나뉜 관리 권한 같은 서버 운영 권한, USAGE.
   */
  static final List<String> WRITE_PRIVILEGE_TYPES =
      List.of(
          "INSERT",
          "UPDATE",
          "DELETE",
          "DELETE HISTORY",
          "CREATE",
          "DROP",
          "ALTER",
          "INDEX",
          "CREATE VIEW",
          "CREATE ROUTINE",
          "ALTER ROUTINE",
          "TRIGGER",
          "EVENT",
          "CREATE TABLESPACE",
          "CREATE USER",
          "SUPER",
          "FILE");

  /**
   * 이 계정의 권한 행 (P1-12c): GRANTEE 가 로그인한 계정({@code CURRENT_USER()})이거나 이 계정이 쓸 수 있는 역할({@code
   * APPLICABLE_ROLES}: 켜진 역할만이 아니라 받았지만 켜지 않은 역할과 그 역할이 받은 역할까지, cycle 2 의 B-R1)이다.
   * information_schema 의 권한 표는 mysql 데이터베이스를 읽을 수 있는 계정(예: 전역 SELECT)에게 모든 계정의 행을 보여 주므로 GRANTEE 로
   * 거른다. GRANTEE 는 {@code 'user'@'host'} (역할은 {@code 'role'@''}) 모양이라 따옴표를 빼고 비교한다.
   */
  static final String GRANTEE_IS_THIS_ACCOUNT =
      "(REPLACE(GRANTEE, '''', '') = REPLACE(CURRENT_USER(), '''', '')"
          + " OR REPLACE(GRANTEE, '''', '') IN"
          + " (SELECT CONCAT(ROLE_NAME, '@') FROM information_schema.APPLICABLE_ROLES))";

  /**
   * 쓰기 권한 확인 쿼리 (P1-12c F16): information_schema 의 USER_PRIVILEGES(전역), SCHEMA_PRIVILEGES(데이터베이스),
   * TABLE_PRIVILEGES(표), COLUMN_PRIVILEGES(열의 INSERT, UPDATE)에서 이 계정의 {@link
   * #WRITE_PRIVILEGE_TYPES} 행 수를 더한 정수 하나. 권한 행은 서버 밖으로 나오지 않는다. 고정 글이다 (사용자 입력 없음).
   *
   * <p>역할 (mariadb:12.3 관찰, P1-12c 통합 시험): 권한 표는 mysql 데이터베이스를 읽지 못하는 계정에게 그 계정({@code
   * 'user'@'host'}) 의 행만 보여 주고, 역할의 행({@code 'role'@''})은 켜져 있어도 보여 주지 않는다. 그래서 역할로만 받은 쓰기 권한은 셀 수
   * 없다. 직접 받은 쓰기 권한이 없고 이 계정이 쓸 수 있는 역할이 하나라도 있으면 -1 을 돌려준다: 공통 코드가 이것을 PRIVILEGE_CHECK_FAILED 로
   * 바꾼다 (확인하지 못했다). cycle 2 (B-R1) 부터 켜진 역할({@code ENABLED_ROLES})이 아니라 {@code APPLICABLE_ROLES} 로
   * 본다: 받았지만 기본 역할이 아닌 역할도 {@code SET ROLE} 한 번이면 쓸 수 있다. 관찰: {@code APPLICABLE_ROLES} 는 받았지만 켜지 않은
   * 역할(IS_DEFAULT 가 NO)과 역할이 받은 역할까지 보여 주고, 역할이 없는 계정에게는 행이 없다 ({@code ENABLED_ROLES} 는 ROLE_NAME 이
   * NULL 인 행 하나였다). PUBLIC 에 준 권한(10.11 부터)도 같은 까닭으로 보이지 않을 것이다 (시험하지 않았다).
   */
  static final String WRITE_PRIVILEGE_QUERY = writePrivilegeQueryText();

  private static final int MAX_CAUSE_DEPTH = 16;

  private final Driver driver = new org.mariadb.jdbc.Driver();

  @Override
  public DatabaseType type() {
    return DatabaseType.MARIADB;
  }

  @Override
  public Driver driver() {
    return driver;
  }

  @Override
  public String jdbcUrl(ConnectionSettings settings) {
    return JdbcUrls.hostPortDatabase(URL_PREFIX, settings);
  }

  @Override
  public Map<String, String> fixedProperties(ConnectionSettings settings) {
    String timeoutMillis = Long.toString(settings.connectTimeout().toMillis());
    Map<String, String> properties = new LinkedHashMap<>();
    properties.put("connectTimeout", timeoutMillis);
    properties.put("socketTimeout", timeoutMillis);
    properties.put("allowMultiQueries", "false");
    properties.put("allowLocalInfile", "false");
    properties.put("readOnlyPropagatesToServer", "true");
    properties.put("permitRedirect", "false");
    properties.put("restrictedAuth", restrictedAuth(settings));
    return Collections.unmodifiableMap(properties);
  }

  /**
   * 설정의 실제 TLS 모드(옵션이 없으면 기본값 disable)에 맞는 restrictedAuth (Q4). 허용 값이 아닌 sslMode 는 공통 코드가 이 속성을 쓰기
   * 전에 옵션 이름으로 거부하지만, 여기서도 서버를 검증하지 않는 쪽(더 좁은 목록)으로 둔다.
   */
  static String restrictedAuth(ConnectionSettings settings) {
    String mode =
        settings.options().getOrDefault(TLS_MODE_ORDER.optionName(), TLS_MODE_ORDER.defaultValue());
    return SERVER_VERIFYING_SSL_MODES.contains(mode)
        ? RESTRICTED_AUTH_VERIFIED
        : RESTRICTED_AUTH_UNVERIFIED;
  }

  @Override
  public Map<String, Set<String>> allowedOptions() {
    return ALLOWED_OPTIONS;
  }

  @Override
  public Optional<TlsModeOrder> tlsModeOrder() {
    return Optional.of(TLS_MODE_ORDER);
  }

  @Override
  public String validationQuery() {
    return "SELECT 1";
  }

  /** {@link #WRITE_PRIVILEGE_QUERY} (P1-12c F16). */
  @Override
  public String writePrivilegeQuery() {
    return WRITE_PRIVILEGE_QUERY;
  }

  private static String writePrivilegeQueryText() {
    String types =
        String.join(", ", WRITE_PRIVILEGE_TYPES.stream().map(t -> "'" + t + "'").toList());
    String where = " WHERE " + GRANTEE_IS_THIS_ACCOUNT + " AND PRIVILEGE_TYPE IN (" + types + ")";
    return "SELECT CASE WHEN d.n > 0 THEN d.n"
        + " WHEN EXISTS (SELECT 1 FROM information_schema.APPLICABLE_ROLES WHERE ROLE_NAME IS NOT NULL)"
        + " THEN -1 ELSE 0 END AS write_privileges"
        + " FROM (SELECT (SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES"
        + where
        + ") + (SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES"
        + where
        + ") + (SELECT COUNT(*) FROM information_schema.TABLE_PRIVILEGES"
        + where
        + ") + (SELECT COUNT(*) FROM information_schema.COLUMN_PRIVILEGES WHERE "
        + GRANTEE_IS_THIS_ACCOUNT
        + " AND PRIVILEGE_TYPE IN ('INSERT', 'UPDATE')) AS n) d";
  }

  /**
   * MariaDB 는 모르는 데이터베이스를 SQLState 42000(구문 오류 분류)으로 알린다: 권한 있는 사용자에게는 1049, 권한 없는 사용자에게는 1044.
   * 1044 는 있는 데이터베이스에 권한이 없을 때도 오지만 서버가 둘을 구별해 주지 않으므로 둘 다 DATABASE_NOT_FOUND(데이터베이스가 없거나 권한이 없다는
   * 고정 메시지)로 둔다. 나머지는 표준 분류다.
   */
  @Override
  public ConnectionFailureKind classify(SQLException failure) {
    if (hasErrorCode(failure, ER_BAD_DB_ERROR) || hasErrorCode(failure, ER_DBACCESS_DENIED_ERROR)) {
      return ConnectionFailureKind.DATABASE_NOT_FOUND;
    }
    return StandardFailureClassifier.classify(failure);
  }

  @Override
  public ReadOnlyMode readOnlyMode() {
    return ReadOnlyMode.READ_ONLY_TRANSACTION;
  }

  @Override
  public Set<Integer> queryTimeoutVendorCodes() {
    return Set.of(ER_STATEMENT_TIMEOUT);
  }

  /**
   * {@link #SESSION_READ_ONLY}, 그다음 {@link #QUOTE_MODE_PIN}. 쓰기를 막는 겹을 먼저 건다. 따옴표 모드의 고정은 업무 SQL 에
   * 가장 가까운 자리에 둔다: 그 뒤에는 공통 코드의 {@code SET TRANSACTION READ ONLY} 만 오고 그것은 sql_mode 를 바꾸지 않는다. 두
   * 문장은 서로의 결과에 기대지 않고, 트랜잭션을 시작하지 않으므로 그 뒤의 {@code SET TRANSACTION READ ONLY} 도 그대로 걸린다. 하나라도 실패하면
   * 조회 실패다. Connector/J 는 역슬래시 규칙을 서버 상태 비트로 따라가므로 업무 SQL 을 준비하기 전에 고정해야 한다 (틀의 문장은 늘 그 앞이다).
   */
  @Override
  public List<String> sessionResetStatements() {
    return List.of(SESSION_READ_ONLY, QUOTE_MODE_PIN);
  }

  private static String quoteModePinText() {
    String modes = "CONCAT(',', @@SESSION.sql_mode, ',')";
    for (String mode : QUOTE_SQL_MODES) {
      modes = "REPLACE(" + modes + ", '," + mode + ",', ',')";
    }
    return "SET SESSION sql_mode = TRIM(BOTH ',' FROM " + modes + ")";
  }

  /**
   * 여러 결과는 행 뒤에 본다 (P1-12b F14, Queen 결정 2026-12-09): Connector/J 3.5.11 은 행 전의 {@code
   * getMoreResults(KEEP_CURRENT_RESULT)} 에서 스트리밍 중인 첫 결과를 드라이버 안에 다 읽어 둔다 ({@code
   * Result.fetchRemaining}, javap). 한 호출에 여러 문장이 오지 않으므로(allowMultiQueries=false) 남는 경우는 결과 집합을
   * 돌려주는 CALL 이고, 그 행 뒤에 MULTIPLE_STATEMENTS 다.
   */
  @Override
  public MoreResultsCheck moreResultsCheck() {
    return MoreResultsCheck.AFTER_ROWS;
  }

  /** BIGINT UNSIGNED 는 DECIMAL, 공간 형식은 UNSUPPORTED. 나머지는 공통 표다. */
  @Override
  public Optional<ValueKind> valueKind(int jdbcType, String typeName, int precision, int scale) {
    String name = typeName.toUpperCase(Locale.ROOT);
    if (jdbcType == Types.BIGINT && name.endsWith("UNSIGNED")) {
      return Optional.of(ValueKind.DECIMAL);
    }
    if (SPATIAL_TYPE_NAMES.contains(name)) {
      return Optional.of(ValueKind.UNSUPPORTED);
    }
    return Optional.empty();
  }

  /** 예외나 원인 사슬(최대 16 단계, 순환 방지)의 SQLException 이 이 오류 코드를 가진다. */
  private static boolean hasErrorCode(SQLException failure, int errorCode) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Throwable current = failure;
    for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH && seen.add(current); depth++) {
      if (current instanceof SQLException sql && sql.getErrorCode() == errorCode) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }
}
