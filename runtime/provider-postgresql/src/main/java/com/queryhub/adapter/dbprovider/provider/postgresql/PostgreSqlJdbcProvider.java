package com.queryhub.adapter.dbprovider.provider.postgresql;

import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.JdbcUrls;
import com.queryhub.adapter.dbprovider.ReadOnlyMode;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ValueKind;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.postgresql.core.Parser;

/**
 * PostgreSQL Provider (pgjdbc 42.7.14).
 *
 * <p>고정 속성 (pgjdbc 의 제한 시간 단위는 초):
 *
 * <ul>
 *   <li>{@code connectTimeout}, {@code socketTimeout}: 설정의 접속 제한 시간(올림한 초). 응답하지 않는 서버에서 드라이버의 읽기도
 *       이 시간에 끝난다 (pgjdbc 의 접속 스레드도 그때 끝난다). 풀 연결도 이 속성으로 로그인하고, 로그인 뒤에 공통 코드가 {@code
 *       setNetworkTimeout} 으로 읽기 제한을 {@link
 *       com.queryhub.adapter.dbprovider.QueryTimeouts#POOL_READ_TIMEOUT}(330 초, P1-12a, 사람의 결정
 *       Q7)으로 늘린다 (pgjdbc 는 {@code Socket.setSoTimeout} 을 바꾼다). 업무 조회는 {@code
 *       Statement.setQueryTimeout} 으로 끊는다.
 *   <li>{@code loginTimeout}: 접속 제한 시간 + {@link JdbcDatabaseProvider#DEADLINE_MARGIN} + 1 초. pgjdbc
 *       는 이 시간이 지나면 원인 없는 08001 을 던져서 연결 불가와 구별되지 않는다. 그래서 공통 제한 시간(접속 제한 시간 + 여유)이 먼저 TIMEOUT 으로
 *       답하고, 이 값은 pgjdbc 자신의 접속 스레드를 끝내는 마지막 경계로만 둔다.
 *   <li>{@code readOnlyMode=always}: 풀(readOnly=true)의 연결은 자동 커밋에서도 {@code SET SESSION
 *       CHARACTERISTICS AS TRANSACTION READ ONLY} 가 되어 쓰기가 거부된다 (pgjdbc 기본값 transaction 은 자동 커밋에서
 *       읽기 전용을 걸지 않는다).
 *   <li>{@code sslcert=""}, {@code sslkey=""} (P1-08a): 클라이언트 인증서와 키 파일을 쓰지 않는다. 이 값이 없으면 pgjdbc 의
 *       {@code LibPQFactory} 는 disable 밖의 모든 sslmode 에서 실행 계정의 {@code
 *       ~/.postgresql/postgresql.crt}, {@code postgresql.pk8} (Windows 는 {@code
 *       %APPDATA%\postgresql}) 로 키 관리자를 만들어, 인증서를 요청하는 서버에 그 인증서를 보낸다. 빈 문자열이면 파일 없는 키 관리자가 되어 어떤
 *       sslmode 에서도 그 파일을 읽지 않는다 (옵션 이름 sslcert, sslkey 는 고정 속성이라 대소문자와 상관없이 거부된다). {@code
 *       sslrootcert} 는 바꾸지 않는다: 빈 값이면 verify-ca, verify-full 이 그 경로를 열다가 실패한다. 그래서 두 모드는 여전히 {@code
 *       ~/.postgresql/root.crt} 를 읽는다 (BACKLOG P107-6).
 *   <li>{@code requireAuth} (P1-09 F15, 사람의 결정 Q4 「검증 없는 TLS에서만 평문 차단」): 서버가 요구하는 인증 방식을 드라이버가 받기
 *       전에 거른다. 서버를 검증하지 않는 TLS 모드(verify-ca 미만: disable, allow, prefer, require, 옵션이 없을 때의 기본값
 *       prefer)에서는 {@link #REQUIRE_AUTH_UNVERIFIED} 로 평문 비밀번호({@code password})와 GSS/SSPI 를 막고,
 *       verify-ca, verify-full 에서는 {@link #REQUIRE_AUTH_VERIFIED} 로 GSS/SSPI 만 막는다. scram-sha-256,
 *       md5, 인증 없음(none)은 어느 모드에서도 막지 않는다. pgjdbc 42.7.14 의 동작 ({@code
 *       AuthMethod.parseRequireAuth}, {@code ConnectionFactoryImpl.doAuthentication}): 값은 쉼표로 나눈 방식
 *       이름(앞뒤 공백 무시, 대소문자 구분)이고 {@code !} 를 붙인 방식만 막는다(붙이지 않은 방식과 섞을 수 없다). 서버의 인증 요청(R 메시지)을 받으면
 *       비밀번호를 보내기 전에 {@code checkAuth} 가 막힌 방식을 SQLState 08004 로 거부하므로 비밀번호는 연결에 실리지 않는다. 옵션 이름
 *       requireAuth 는 고정 속성이라 대소문자와 상관없이 거부된다.
 * </ul>
 *
 * <p>비밀번호는 언제나 속성으로 가므로 pgjdbc 는 .pgpass 를 읽지 않는다. {@code service}(pg_service.conf) 를 포함해 TLS
 * 모드({@code sslmode}) 밖의 옵션은 이름을 밝혀 거부된다. {@code sslmode} 의 값은 {@link #SSL_MODES} 중 하나와 정확히 같아야 한다
 * (pgjdbc 는 대소문자를 무시하지만 여기서는 구분한다).
 *
 * <p>TLS 모드 순서 ({@link #TLS_MODE_ORDER}, P1-08b F11): disable, allow, prefer, require, verify-ca,
 * verify-full 이 약한 것부터 강한 것 순서이고, 옵션이 없을 때 pgjdbc 는 prefer 를 쓴다 ({@code SslMode.of}: {@code ssl}
 * 속성이 없으면 PREFER, {@code ssl} 은 허용 옵션도 고정 속성도 아니다). 허용 값 {@link #SSL_MODES} 는 이 목록에서 만든다.
 */
public final class PostgreSqlJdbcProvider implements JdbcProviderSpi {

  /** 조회 경로가 문자열로 읽는 PostgreSQL 형식 (P1-12b F7): uuid, json, jsonb, interval, inet, cidr. */
  static final Set<String> TEXT_TYPE_NAMES =
      Set.of("uuid", "json", "jsonb", "interval", "inet", "cidr");

  static final String URL_PREFIX = "jdbc:postgresql:";

  /**
   * pgjdbc 42.7.14 SslMode 의 값 (소문자 그대로), 약한 것부터 강한 것 순서. 기본값은 옵션이 없을 때 pgjdbc 가 쓰는 prefer. 허용 값의
   * 유일한 출처다.
   */
  static final TlsModeOrder TLS_MODE_ORDER =
      new TlsModeOrder(
          "sslmode",
          List.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full"),
          "prefer");

  /** sslmode 의 허용 값: {@link #TLS_MODE_ORDER} 의 값 목록 그대로. */
  static final Set<String> SSL_MODES = Set.copyOf(TLS_MODE_ORDER.values());

  static final Map<String, Set<String>> ALLOWED_OPTIONS =
      Map.of(TLS_MODE_ORDER.optionName(), SSL_MODES);

  /** 서버 인증서와 (verify-full 은) 호스트 이름까지 검증하는 sslmode. 나머지 값과 기본값 prefer 는 서버를 검증하지 않는다. */
  static final Set<String> SERVER_VERIFYING_SSL_MODES = Set.of("verify-ca", "verify-full");

  /** verify-ca 미만의 requireAuth (Q4): 평문 비밀번호와 GSS, SSPI 를 막는다. */
  static final String REQUIRE_AUTH_UNVERIFIED = "!password,!gss,!sspi";

  /** verify-ca, verify-full 의 requireAuth (Q4): GSS 와 SSPI 만 막는다. */
  static final String REQUIRE_AUTH_VERIFIED = "!gss,!sspi";

  /** loginTimeout 이 공통 제한 시간보다 늦게 오도록 더하는 시간 (여유 위에 1 초). */
  static final Duration LOGIN_TIMEOUT_MARGIN =
      JdbcDatabaseProvider.DEADLINE_MARGIN.plus(Duration.ofSeconds(1));

  /**
   * 사용자 스키마 (P1-12c): pg_catalog, information_schema, pg_toast 와 임시 스키마(pg_temp_N,
   * pg_toast_temp_N)가 아닌 스키마. 시스템 스키마는 슈퍼유저만 쓸 수 있고(슈퍼유저는 따로 센다), 임시 스키마의 CREATE 는 TEMP 권한이며 다른 세션의
   * 임시 표는 그 세션의 것이다 (사람의 결정 C1 이 임시 표 권한을 뺐다). pg_catalog 를 빼야 하는 관찰 (postgres:16-alpine, P1-12c 통합
   * 시험): 뷰 pg_catalog.pg_settings 는 PUBLIC 에 UPDATE 가 있어서 (SET 을 UPDATE 로 하는 길) 빼지 않으면 모든 계정이 경고를
   * 받는다.
   */
  static final String USER_SCHEMA =
      "n.nspname NOT IN ('pg_catalog', 'information_schema', 'pg_toast')"
          + " AND n.nspname NOT LIKE 'pg\\_temp\\_%' AND n.nspname NOT LIKE 'pg\\_toast\\_temp\\_%'";

  /**
   * 쓰기 권한 확인 쿼리 (P1-12c F16, 사람의 결정 C1 「데이터·스키마 변경 (권장)」, cycle 2 의 Queen 의 C1 범위). 여섯 값을 더한 정수 하나:
   *
   * <ul>
   *   <li>로그인한 역할의 속성 rolsuper, rolcreaterole, rolcreatedb 가운데 하나라도 있으면 1 (슈퍼유저와 관리 역할, CREATE
   *       DATABASE). 이 속성은 상속되지 않는다.
   *   <li>지금 데이터베이스의 CREATE (스키마를 만든다)가 있으면 1. TEMP 와 CONNECT 는 세지 않는다.
   *   <li>CREATE 가 있는 사용자 스키마({@link #USER_SCHEMA})의 수. 가진 스키마도 들어간다. PostgreSQL 14 까지는 PUBLIC 이
   *       public 스키마의 CREATE 를 가지므로 그 기본 설정의 모든 계정이 여기서 센다 (15 부터는 없다).
   *   <li>사용자 스키마의 표, 분할 표, 뷰, 외부 표 가운데 INSERT, UPDATE, DELETE, TRUNCATE, TRIGGER 나 열의 INSERT,
   *       UPDATE 가 있는 것이 하나라도 있으면 1 ({@code has_table_privilege}, {@code has_any_column_privilege}:
   *       직접 받은 권한, 상속하는 역할의 권한, PUBLIC, 가진 표, pg_write_all_data 를 모두 본다). 처음 하나에서 멈춘다.
   *   <li>미리 정의된 역할 pg_execute_server_program 의 멤버이면 1, pg_write_server_files 의 멤버이면 1 (P1-12c
   *       cycle 2, A-R1: Queen 이 C1 을 "실제로 읽기 전용이 아닌 계정" 으로 읽어 더했다). 읽기 전용 트랜잭션은 COPY FROM 만 막으므로
   *       {@code COPY ... TO PROGRAM} (서버의 OS 명령)과 {@code COPY ... TO '<파일>'} (서버 파일 쓰기)은 조회 경로의 틀
   *       안에서도 실행된다 (postgres:16-alpine 관찰: 읽기 전용 트랜잭션에서 둘 다 갱신 수 1 로 끝나고 파일이 생겼다).
   * </ul>
   *
   * <p>두 역할은 {@code pg_has_role(..., 'MEMBER')} 로 본다 (USAGE 가 아니다). 관찰 (postgres:16-alpine):
   * INHERIT 으로 받으면 MEMBER, USAGE, SET 이 모두 참이다. {@code WITH INHERIT FALSE} 로 받으면 USAGE 는 거짓이라 COPY
   * 가 바로는 42501 로 거부되지만 SET 은 참이라 {@code SET ROLE} 다음에는 쓸 수 있다 (조회 경로는 한 호출 안의 여러 문장을 실행한 뒤에야
   * 거부한다). MEMBER 는 이 둘을 모두 덮는다. 둘 다 거짓(INHERIT FALSE, SET FALSE)인 멤버도 MEMBER 는 참이라 경고하지만 드물고 더 안전한
   * 쪽이다. 슈퍼유저는 모든 역할의 MEMBER 다 (rolsuper 로도 센다).
   *
   * <p>세지 않는 것: SELECT, REFERENCES, 시퀀스의 USAGE·UPDATE, 함수의 EXECUTE (C1), TEMP, 기본 권한(ALTER DEFAULT
   * PRIVILEGES, 앞으로 만들 객체에만 걸린다), NOINHERIT 이나 SET ROLE 로만 쓸 수 있는 역할의 표·스키마 권한,
   * pg_read_server_files (읽기다).
   */
  static final String WRITE_PRIVILEGE_QUERY =
      "SELECT (SELECT CASE WHEN r.rolsuper OR r.rolcreaterole OR r.rolcreatedb THEN 1 ELSE 0 END"
          + " FROM pg_catalog.pg_roles r WHERE r.rolname = current_user)"
          + " + CASE WHEN has_database_privilege(current_database(), 'CREATE') THEN 1 ELSE 0 END"
          + " + (SELECT count(*) FROM pg_catalog.pg_namespace n WHERE "
          + USER_SCHEMA
          + " AND has_schema_privilege(n.oid, 'CREATE'))"
          + " + CASE WHEN EXISTS (SELECT 1 FROM pg_catalog.pg_class c"
          + " JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace"
          + " WHERE c.relkind IN ('r', 'p', 'v', 'f') AND "
          + USER_SCHEMA
          + " AND (has_table_privilege(c.oid, 'INSERT, UPDATE, DELETE, TRUNCATE, TRIGGER')"
          + " OR has_any_column_privilege(c.oid, 'INSERT, UPDATE'))) THEN 1 ELSE 0 END"
          + " + CASE WHEN pg_has_role(current_user, 'pg_execute_server_program', 'MEMBER')"
          + " THEN 1 ELSE 0 END"
          + " + CASE WHEN pg_has_role(current_user, 'pg_write_server_files', 'MEMBER')"
          + " THEN 1 ELSE 0 END"
          + " AS write_privileges";

  /**
   * 조회마다 역슬래시 규칙을 고정하는 문장 (P2-05, 사람의 결정 2026-12-23 「조회마다 고정 (권장)」). SQL 검사기는 {@code '...'} 안의
   * 역슬래시를 보통 글자로 읽는다(서버의 기본값). 서버, 데이터베이스, 역할의 설정이 {@code off} 이면 서버는 {@code \'} 를 문자열 안의 따옴표로 읽어,
   * 검사기가 문자열로 본 자리를 코드로 실행할 수 있다.
   *
   * <p>조회 끝의 rollback 이 이 SET 을 되돌리므로 조회마다 다시 보낸다. pgjdbc 는 서버가 알리는 이 값(ParameterStatus)으로 업무 SQL 을
   * 나누므로 {@code prepareStatement} 앞에 보내야 한다 (틀의 문장은 늘 그 앞이다).
   */
  static final String STANDARD_CONFORMING_STRINGS_ON = "SET standard_conforming_strings = on";

  private final Driver driver = new org.postgresql.Driver();

  @Override
  public DatabaseType type() {
    return DatabaseType.POSTGRESQL;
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
    long seconds = ceilSeconds(settings.connectTimeout());
    Map<String, String> properties = new LinkedHashMap<>();
    properties.put("connectTimeout", Long.toString(seconds));
    properties.put("socketTimeout", Long.toString(seconds));
    properties.put("loginTimeout", Long.toString(seconds + ceilSeconds(LOGIN_TIMEOUT_MARGIN)));
    properties.put("readOnlyMode", "always");
    properties.put("sslcert", "");
    properties.put("sslkey", "");
    properties.put("requireAuth", requireAuth(settings));
    return Collections.unmodifiableMap(properties);
  }

  /**
   * 설정의 실제 TLS 모드(옵션이 없으면 기본값 prefer)에 맞는 requireAuth (Q4). 허용 값이 아닌 sslmode 는 공통 코드가 이 속성을 쓰기 전에
   * 옵션 이름으로 거부하지만, 여기서도 서버를 검증하지 않는 쪽(더 좁은 값)으로 둔다.
   */
  static String requireAuth(ConnectionSettings settings) {
    String mode =
        settings.options().getOrDefault(TLS_MODE_ORDER.optionName(), TLS_MODE_ORDER.defaultValue());
    return SERVER_VERIFYING_SSL_MODES.contains(mode)
        ? REQUIRE_AUTH_VERIFIED
        : REQUIRE_AUTH_UNVERIFIED;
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

  /**
   * 조회 경로 (P1-12b): 조회마다 읽기 전용 트랜잭션 (ADR-004 결정 2). 풀의 세션 읽기 전용(readOnlyMode=always)이 한 겹 더 있다. 조회
   * 제한 시간(57014)과 읽기 전용 위반(25006)은 SQLState 로 공통 분류기가 본다.
   */
  @Override
  public ReadOnlyMode readOnlyMode() {
    return ReadOnlyMode.READ_ONLY_TRANSACTION;
  }

  /** {@link #STANDARD_CONFORMING_STRINGS_ON} 하나 (P2-05). 실패하면 조회 실패다. */
  @Override
  public List<String> sessionResetStatements() {
    return List.of(STANDARD_CONFORMING_STRINGS_ON);
  }

  /**
   * 형식 훅 (P1-12b F7): {@link #TEXT_TYPE_NAMES} 는 TEXT ({@code getString}), timetz 는 TIME_TZ,
   * timestamptz 는 TIMESTAMP_TZ, bool 은 BOOL. 나머지(배열, 복합, 범위, 기하, xml, tsvector 등)는 공통 표가 정한다 (대부분
   * UNSUPPORTED). 통합 시험(P1-12b AC9, postgres:16-alpine)이 실제 서버로 확인했다: boolean 은 BIT "bool", timetz
   * 는 TIME "timetz", timestamptz 는 TIMESTAMP "timestamptz", uuid·json·jsonb·interval·inet·cidr 는
   * OTHER 와 그 이름으로 알리고, pgjdbc 는 {@code getObject(i, OffsetTime.class)} 와 {@code getObject(i,
   * OffsetDateTime.class)} 를 읽는다 (UTC 오프셋). 조회 제한 시간은 SQLState 57014, 읽기 전용 트랜잭션의 쓰기와 DDL 은 25006
   * 이다.
   */
  @Override
  public Optional<ValueKind> valueKind(int jdbcType, String typeName, int precision, int scale) {
    if (TEXT_TYPE_NAMES.contains(typeName)) {
      return Optional.of(ValueKind.TEXT);
    }
    return switch (typeName) {
      case "timetz" -> Optional.of(ValueKind.TIME_TZ);
      case "timestamptz" -> Optional.of(ValueKind.TIMESTAMP_TZ);
      case "bool" -> Optional.of(ValueKind.BOOL);
      default -> Optional.empty();
    };
  }

  /**
   * PgJDBC 42.7.14 의 {@code nativeSQL} 은 자리표에 번호를 붙이고({@code $1}) 문장을 {@code ;} 에서 나눠 빈 문장을 버린 다음
   * 다시 {@code ;} 로 잇는다. 이 둘만 되돌려 견준다. JDBC 이스케이프({@code {fn ...}})의 고쳐 쓰기는 {@code nativeSQL} 에 보이지
   * 않고 {@code prepareStatement} 에서만 일어나므로 드라이버의 공개된 {@code Parser.replaceProcessing} 으로 따로 본다 (표준
   * 문자열 모드는 실행기가 켜 둔다).
   *
   * <p>버린 {@code ;} 를 무시해도 되는 까닭: 드라이버는 나눈 문장을 원문의 순서대로 모두 보내고, 빠지는 것은 아무것도 하지 않는 빈 문장뿐이다. 서버가 실행하는
   * 것은 원문과 같다. 문장이 하나인지는 여기서 정하지 않는다: 검사기가 {@code ;} 가 있는 글을 먼저 거부하고, 검사기 없이 온 여러 문장은 실행기의 여러 결과
   * 확인이 본다 (통합 시험이 그 겹을 고정한다).
   */
  @Override
  public boolean driverKeepsText(String sql, String nativeSql) {
    try {
      if (!sql.equals(Parser.replaceProcessing(sql, true, true))) {
        return false;
      }
    } catch (SQLException unreadableEscape) {
      return false;
    }
    int marker = 1;
    int at = 0;
    int i = 0;
    while (i < sql.length()) {
      char c = sql.charAt(i);
      String numbered = "$" + marker;
      if (at < nativeSql.length() && nativeSql.charAt(at) == c) {
        i++;
        at++;
      } else if (c == '?' && nativeSql.startsWith(numbered, at)) {
        i++;
        at += numbered.length();
        marker++;
      } else if (c == ';') {
        i = sql.substring(i + 1).isBlank() ? sql.length() : i + 1;
      } else {
        return false;
      }
    }
    return at == nativeSql.length();
  }

  private static long ceilSeconds(Duration duration) {
    return Math.max(1, (duration.toMillis() + 999) / 1000);
  }
}
