package com.queryhub.adapter.dbprovider.provider.mssql;

import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.MoreResultsCheck;
import com.queryhub.adapter.dbprovider.ReadOnlyMode;
import com.queryhub.adapter.dbprovider.StandardFailureClassifier;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.InvalidConnectionSettingsException.ProviderFieldRule;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ValueKind;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * SQL Server Provider (Microsoft JDBC Driver for SQL Server, mssql-jdbc 13.4.0.jre11). 드라이버 사실은
 * P1-11 run A 의 바이트코드 조사(javap)와 127.0.0.1 가짜 서버 관찰로 확인했다
 * (runtime/reports/&lt;task&gt;/mssql-jdbc-findings.md).
 *
 * <p>URL ({@link #jdbcUrl}): 사용자 데이터가 없는 상수 {@code jdbc:sqlserver://} 다. 드라이버는 이 접두어만 있는 URL 을 받고
 * ({@code acceptsURL}, {@code connect}), 연결 속성이 URL 값보다 우선한다 (findings §2). 접속 대상은 고정 속성 {@code
 * serverName}(호스트 그대로, IPv6 리터럴은 괄호 없이), {@code portNumber}, {@code databaseName} 으로만 간다. 드라이버의 URL
 * 해석은 {@code [::1]:1433} 을 잘못 나누므로 IPv6 를 URL 에 넣지 않는다. 호스트와 데이터베이스 이름의 공통 필드 규칙이 세미콜론, 등호, 중괄호,
 * 역슬래시를 막으므로 이름 있는 인스턴스(SQL Browser UDP 1434)나 덧붙인 속성은 만들 수 없다.
 *
 * <p>TLS 모드 (사람의 결정 (b), 순서는 P1-12a 의 사람의 결정 Q3 「trust &lt; disable로 변경 (권장)」(2026-12-08)): 옵션
 * {@code sslMode} 하나, 순서 trust &lt; disable &lt; verify-full &lt; strict, 옵션이 없으면 verify-full (드라이버
 * 기본값 encrypt=true, trustServerCertificate=false 와 같다). 드라이버에 넘기지 않고 고정 속성 {@code encrypt}, {@code
 * trustServerCertificate} 로 바꾼다 ({@link #TLS_BY_MODE}):
 *
 * <ul>
 *   <li>disable: encrypt=false, trustServerCertificate=false (Q-A2 「드라이버 기본값(검증)」). 그런데 고정 속성
 *       authentication=SqlPassword 때문에 드라이버는 encrypt 값과 상관없이 PRELOGIN 에서 암호화를 요구한다 ({@code
 *       SQLServerConnection.prelogin} 이 NotSpecified 가 아닌 인증 값에서 ENCRYPT_ON 을 보낸다, findings §0.1).
 *       그래서 TLS 를 지원하지 않는다고 답하는 서버(또는 중간자)에는 LOGIN7 전에 접속을 포기하고, 비밀번호가 평문 TDS 로 나가지 않는다 (사람의 결정
 *       Q-A1 「SqlPassword 유지」). 가짜 TDS 서버 시험({@code SqlServerWireTest})이 관찰해 고정한 동작: 클라이언트 PRELOGIN
 *       은 verify-full 과 같이 ENCRYPTION=ON 을 보낸다. 서버가 ON 이나 REQ 로 답하면 LOGIN7 전에 TLS ClientHello 를
 *       보내고, 고르는 신뢰 관리자는 verify-full 과 같은 검증하는 쪽이다 (드라이버 로그 「validate server certificate」). 서버가
 *       NOT_SUP 이나 OFF 로 답하면 LOGIN7 전에 접속을 포기하고 결과는 UNREACHABLE 이다. 세션 전체가 암호화되는지와 호스트 이름 검사는 관찰하지
 *       못했다(가짜 서버는 TLS 핸드셰이크를 끝내지 않는다). 둘 다 javap 근거뿐이다 (findings §0.1, §2: 협상된 ON/REQ 는 세션 전체 암호화,
 *       검증 경로는 {@code HostNameOverrideX509TrustManager}).
 *   <li>trust: encrypt=true, trustServerCertificate=true. 세션 전체가 TLS 지만 서버 인증서를 검증하지 않는다 ({@code
 *       PermissiveX509TrustManager}).
 *   <li>verify-full: encrypt=true, trustServerCertificate=false. JDK 기본 신뢰 저장소와 호스트 이름(serverName)
 *       검사.
 *   <li>strict: encrypt=strict, trustServerCertificate=false. TDS 8.0: TDS 바이트보다 TLS 가 먼저이고 인증서를 늘
 *       검증한다. SQL Server 2022 이상이나 Azure SQL 에서만 된다.
 * </ul>
 *
 * <p>순서 (BACKLOG P111-1, 사람의 결정 Q3 「trust &lt; disable로 변경 (권장)」, 2026-12-08): P1-11 의 순서는 disable
 * &lt; trust 였는데, 실제 보호는 trust(인증서를 확인하지 않는 신뢰 관리자)가 disable(암호화를 요구하고 확인하는 신뢰 관리자를 고른다. 신뢰 관리자 선택은
 * 관찰, 인증서 거부 자체는 javap 추론, P111-5)보다 약해질 수 있다. 그래서 P1-12a 부터 trust 가 가장 약하다: 저장된 연결을 새 비밀번호 없이
 * disable 에서 trust 로 바꾸면 PASSWORD_REQUIRED 이고, trust 에서 disable 로 바꾸면 다시 암호화한다. 저장된 연결은 그대로다 (옮기기
 * 없음: 순서는 고칠 때의 비교에만 쓰인다).
 *
 * <p>고정 속성 ({@link #fixedProperties}). 이름은 모두 드라이버 enum({@code SQLServerDriverStringProperty},
 * {@code …IntProperty}, {@code …BooleanProperty})의 상수 {@code toString()} 값이고 단위 시험이 리플렉션으로 확인한다:
 * serverName, portNumber, databaseName (검사된 필드), loginTimeout (접속 제한 시간을 올림한 초, 1-120),
 * socketTimeout (접속 제한 시간의 밀리초. 풀 연결도 이 값으로 로그인하고, 로그인 뒤에 공통 코드가 {@code setNetworkTimeout} 으로 읽기
 * 제한을 {@link com.queryhub.adapter.dbprovider.QueryTimeouts#POOL_READ_TIMEOUT}(330 초, P1-12a, 사람의 결정
 * Q7)으로 늘린다. mssql-jdbc 는 {@code TDSChannel} 의 {@code Socket.setSoTimeout} 을 바꾼다), encrypt,
 * trustServerCertificate (TLS 모드), integratedSecurity=false,
 * authenticationScheme=NativeAuthentication (Windows, Kerberos, NTLM 인증 없음),
 * authentication=SqlPassword (Entra ID, 관리 ID 같은 네트워크 인증 흐름 없음), columnEncryptionSetting=Disabled
 * (Always Encrypted 키 저장소와 enclave URL 없음), applicationIntent=ReadWrite (읽기 전용 라우팅 없음),
 * multiSubnetFailover=false, connectRetryCount=0 (드라이버 기본값 1. 로그인을 다시 보내는 조용한 재접속 없음, findings §9),
 * applicationName=QueryHub.
 *
 * <p>막지 못한 것 (findings §7, §8, BACKLOG P111-n): 서버가 보내는 라우팅 ENVCHANGE 로 로그인이 다른 호스트로 옮겨질 수 있고, 이를
 * 끄는 속성은 없다. {@code ConfigurableRetryLogic} 은 접속마다 드라이버 jar 옆의 {@code mssql-jdbc.properties} 를 찾는다
 * (재시도 규칙). 읽기 전용 (findings §6): {@code SQLServerConnection.setReadOnly} 는 아무것도 하지 않으므로 풀의
 * readOnly=true 는 쓰기를 막지 않는다. 연결 초기화 훅은 두지 않는다. 조회 경로의 방식은 아래의 늘 되돌리는 트랜잭션이다 (P1-12c, 사람의 결정 Q2 「늘
 * 롤백하는 트랜잭션 (권장)」, BACKLOG P111-2).
 *
 * <p>조회 경로 (P1-12c F8-F14, 검증하지 않음: 실제 SQL Server 시험이 없고 단위 시험의 호출 순서와 javap 뿐이다, AR-3 「Oracle만,
 * MSSQL은 테스트 생략」): {@link #readOnlyMode()} 는 {@link ReadOnlyMode#ROLLBACK_ONLY_TRANSACTION} 이다. SQL
 * Server 에는 {@code SET TRANSACTION READ ONLY} 가 없다. 실행기는 {@code setAutoCommit(false)} (mssql-jdbc 가
 * {@code set implicit_transactions on} 을 보낸다), {@code rollback()} (열린 트랜잭션이 있으면 ROLLBACK TRAN), 세션
 * 되돌리기 {@link #NOCOUNT_OFF} ({@link #sessionResetStatements()}, 사람의 결정 C2 「기록 + NOCOUNT 되돌리기
 * (권장)」), 조회, 끝의 {@code rollback()} 순서로 부르고 {@code commit()} 과 {@code setAutoCommit(true)}
 * (mssql-jdbc 는 열린 트랜잭션이 있으면 COMMIT TRAN 을 보낸다)는 부르지 않는다. 쓰기는 서버가 실행한 뒤 되돌려진다. 여러 결과는 행 뒤에 본다
 * ({@link #moreResultsCheck()}): {@code SQLServerStatement.getMoreResults(int)} 는
 * KEEP_CURRENT_RESULT(2)에 늘 지원하지 않는다고 던진다 (javap, 오프셋 33-43). 그 확인은 갱신 수를 알리지 않는 문장(SET NOCOUNT ON
 * 아래의 문장, SET, USE, COMMIT, BEGIN TRAN)을 보지 못한다: mssql-jdbc 의 {@code
 * SQLServerStatement$1NextResult.onDone} 은 DML/DDL 이 아닌 DONE 과 갱신 수 없는 DML/DDL DONE 을 건너뛴다 (javap,
 * 사람의 결정 C2 의 남는 위험). 형식 훅({@link #valueKind}, {@link #KIND_BY_TYPE_CODE}, {@link
 * #KIND_BY_TYPE_NAME}): datetime, smalldatetime 은 TIMESTAMP, datetimeoffset 은 TIMESTAMP_TZ, money,
 * smallmoney 는 DECIMAL, uniqueidentifier 는 TEXT, sql_variant, geometry, geography, json, vector 는
 * UNSUPPORTED (사람의 결정 B1 의 자리 표시). 나머지는 공통 표다 (datetime2 TIMESTAMP, xml 과 nvarchar(max) 의
 * LONGNVARCHAR TEXT, rowversion BINARY, udt VARBINARY). 조회 제한 시간은 SQLState HY008 이고 공통 분류기가 본다 (오류
 * 코드 표는 비어 있다).
 *
 * <p>옵션 허용 목록은 {@code sslMode} 하나이고 값은 {@link #TLS_MODE_ORDER} 의 값과 정확히(대소문자 구분) 같아야 한다. 나머지
 * 이름(encrypt, trustServerCertificate, hostNameInCertificate, trustStore, trustManagerClass,
 * socketFactoryClass, accessToken, authentication, integratedSecurity, failoverPartner,
 * instanceName 등)은 이름만 밝혀 거부된다.
 *
 * <p>사용자 이름 ({@link #checkFields}, 사람의 결정 (c)): 드라이버는 user 를 LOGIN7 에 그대로 싣고 해석하지 않는다 (findings
 * §5). Windows 인증을 쓰지 않으므로 역슬래시가 든 이름(DOMAIN&#92;user)만 {@link
 * ProviderFieldRule#NO_WINDOWS_DOMAIN_USERNAME} 으로 거부한다 (값을 밝히지 않는다). user@domain 은 받는다.
 *
 * <p>오류 분류 ({@link #classify}): 원인 사슬(최대 16 단계, 순환 방지)의 SQLException {@code getErrorCode()} 를 바깥부터
 * 보고 ({@link #KIND_BY_ERROR_CODE}), 표에 없으면 표준 분류로 넘긴다. 메시지는 보지 않는다. 드라이버 쪽 실패(닫힌 포트, 읽기 제한 시간, TLS
 * 실패)는 SQLState 08S01, 코드 0 이라 표준 분류가 원인 예외와 SQLState 로 정한다 (findings §9).
 */
public final class SqlServerJdbcProvider implements JdbcProviderSpi {

  /** 사용자 데이터가 없는 URL. 접속 대상은 고정 속성으로 간다. */
  static final String URL = "jdbc:sqlserver://";

  static final String SERVER_NAME = "serverName";
  static final String PORT_NUMBER = "portNumber";
  static final String DATABASE_NAME = "databaseName";
  static final String LOGIN_TIMEOUT = "loginTimeout";
  static final String SOCKET_TIMEOUT = "socketTimeout";
  static final String ENCRYPT = "encrypt";
  static final String TRUST_SERVER_CERTIFICATE = "trustServerCertificate";
  static final String INTEGRATED_SECURITY = "integratedSecurity";
  static final String AUTHENTICATION_SCHEME = "authenticationScheme";
  static final String AUTHENTICATION = "authentication";
  static final String COLUMN_ENCRYPTION_SETTING = "columnEncryptionSetting";
  static final String APPLICATION_INTENT = "applicationIntent";
  static final String MULTI_SUBNET_FAILOVER = "multiSubnetFailover";
  static final String CONNECT_RETRY_COUNT = "connectRetryCount";
  static final String APPLICATION_NAME = "applicationName";

  /** {@code applicationName} 의 고정 값. DBA 가 세션 목록에서 본다. */
  static final String APPLICATION_NAME_VALUE = "QueryHub";

  /**
   * TLS 모드 순서, 약한 것부터 강한 것 순서: trust &lt; disable &lt; verify-full &lt; strict (사람의 결정 (b) 의 값과
   * 기본값, 순서는 P1-12a 의 사람의 결정 Q3 「trust &lt; disable로 변경 (권장)」, 2026-12-08, BACKLOG P111-1). 기본값
   * verify-full 은 드라이버 기본값이다. 허용 값의 유일한 출처다.
   */
  static final TlsModeOrder TLS_MODE_ORDER =
      new TlsModeOrder(
          "sslMode", List.of("trust", "disable", "verify-full", "strict"), "verify-full");

  /** sslMode 의 허용 값: {@link #TLS_MODE_ORDER} 의 값 목록 그대로. */
  static final Set<String> SSL_MODES = Set.copyOf(TLS_MODE_ORDER.values());

  static final Map<String, Set<String>> ALLOWED_OPTIONS =
      Map.of(TLS_MODE_ORDER.optionName(), SSL_MODES);

  /** 드라이버에 넘기지 않고 이 Provider 가 해석하는 옵션: sslMode. */
  static final Set<String> INTERPRETED_OPTIONS = Set.of(TLS_MODE_ORDER.optionName());

  /**
   * TLS 모드별 드라이버 속성 값 (encrypt, trustServerCertificate). 키는 {@link #TLS_MODE_ORDER} 의 값과 같다 (단위
   * 시험).
   */
  record TlsProperties(String encrypt, String trustServerCertificate) {}

  static final Map<String, TlsProperties> TLS_BY_MODE =
      Map.of(
          "disable", new TlsProperties("false", "false"),
          "trust", new TlsProperties("true", "true"),
          "verify-full", new TlsProperties("true", "false"),
          "strict", new TlsProperties("strict", "false"));

  /** 18456: 로그인 실패 (사용자 이름이나 비밀번호가 틀렸거나 로그인이 없다). */
  static final int LOGIN_FAILED = 18456;

  /** 4060: 로그인이 요청한 데이터베이스를 열 수 없다 (없거나 접근 권한이 없다). */
  static final int CANNOT_OPEN_DATABASE = 4060;

  /** 18470: 로그인이 비활성화되었다. */
  static final int LOGIN_DISABLED = 18470;

  /** 18486: 로그인이 잠겼다. */
  static final int LOGIN_LOCKED = 18486;

  /** 18487: 비밀번호가 만료되었다. */
  static final int PASSWORD_EXPIRED = 18487;

  /** 18488: 비밀번호를 바꿔야 한다. */
  static final int PASSWORD_MUST_CHANGE = 18488;

  /**
   * 오류 코드 표. 비활성, 잠김, 만료, 변경 필요는 새 실패 종류 없이 CONNECTION_FAILED 다 (Oracle P110-5 와 같다. 더 분명한 종류는
   * BACKLOG).
   */
  static final Map<Integer, ConnectionFailureKind> KIND_BY_ERROR_CODE =
      Map.of(
          LOGIN_FAILED, ConnectionFailureKind.AUTHENTICATION_FAILED,
          CANNOT_OPEN_DATABASE, ConnectionFailureKind.DATABASE_NOT_FOUND,
          LOGIN_DISABLED, ConnectionFailureKind.CONNECTION_FAILED,
          LOGIN_LOCKED, ConnectionFailureKind.CONNECTION_FAILED,
          PASSWORD_EXPIRED, ConnectionFailureKind.CONNECTION_FAILED,
          PASSWORD_MUST_CHANGE, ConnectionFailureKind.CONNECTION_FAILED);

  /**
   * 조회마다 세션에 다시 거는 문장 (P1-12c F14, 사람의 결정 C2 「기록 + NOCOUNT 되돌리기 (권장)」, 2026-12-09): 앞의 조회가 남긴
   * {@code SET NOCOUNT ON} 이 다음 조회의 여러 결과 확인을 가리지 않게 한다. 같은 호출 안의 NOCOUNT ON 은 남는 위험이다.
   */
  static final String NOCOUNT_OFF = "SET NOCOUNT OFF";

  // getColumnType 이 알리는 SQL Server 고유 형식 번호 (microsoft.sql.Types 의 상수와 같은 값, mssql-jdbc 13.4.0
  // javap. 단위 시험이
  // 리플렉션으로 같은지 확인한다).

  /** datetimeoffset. */
  static final int DATETIMEOFFSET = -155;

  /** datetime. */
  static final int DATETIME = -151;

  /** smalldatetime. */
  static final int SMALLDATETIME = -150;

  /** money. */
  static final int MONEY = -148;

  /** smallmoney. */
  static final int SMALLMONEY = -146;

  /** uniqueidentifier. */
  static final int GUID = -145;

  /** sql_variant. */
  static final int SQL_VARIANT = -156;

  /** geometry. */
  static final int GEOMETRY = -157;

  /** geography. */
  static final int GEOGRAPHY = -158;

  /** json (SQL Server 2025, Azure SQL). */
  static final int JSON = -159;

  /** vector (SQL Server 2025, Azure SQL). */
  static final int VECTOR = -160;

  /** 형식 훅의 번호 표 (P1-12c F11). 표에 없는 번호는 {@link #KIND_BY_TYPE_NAME} 을 본다. */
  static final Map<Integer, ValueKind> KIND_BY_TYPE_CODE =
      Map.ofEntries(
          Map.entry(DATETIME, ValueKind.TIMESTAMP),
          Map.entry(SMALLDATETIME, ValueKind.TIMESTAMP),
          Map.entry(DATETIMEOFFSET, ValueKind.TIMESTAMP_TZ),
          Map.entry(MONEY, ValueKind.DECIMAL),
          Map.entry(SMALLMONEY, ValueKind.DECIMAL),
          Map.entry(GUID, ValueKind.TEXT),
          Map.entry(SQL_VARIANT, ValueKind.UNSUPPORTED),
          Map.entry(GEOMETRY, ValueKind.UNSUPPORTED),
          Map.entry(GEOGRAPHY, ValueKind.UNSUPPORTED),
          Map.entry(JSON, ValueKind.UNSUPPORTED),
          Map.entry(VECTOR, ValueKind.UNSUPPORTED));

  /**
   * 형식 훅의 이름 표 (P1-12c F11, 소문자): 드라이버가 같은 형식을 다른 번호(예: 표준 번호)로 알릴 때를 위한 대비. 번호 표와 같은 형식, 같은 종류다.
   */
  static final Map<String, ValueKind> KIND_BY_TYPE_NAME =
      Map.ofEntries(
          Map.entry("datetime", ValueKind.TIMESTAMP),
          Map.entry("smalldatetime", ValueKind.TIMESTAMP),
          Map.entry("datetimeoffset", ValueKind.TIMESTAMP_TZ),
          Map.entry("money", ValueKind.DECIMAL),
          Map.entry("smallmoney", ValueKind.DECIMAL),
          Map.entry("uniqueidentifier", ValueKind.TEXT),
          Map.entry("sql_variant", ValueKind.UNSUPPORTED),
          Map.entry("geometry", ValueKind.UNSUPPORTED),
          Map.entry("geography", ValueKind.UNSUPPORTED),
          Map.entry("json", ValueKind.UNSUPPORTED),
          Map.entry("vector", ValueKind.UNSUPPORTED));

  private static final int MAX_CAUSE_DEPTH = 16;

  /**
   * 드라이버가 고쳐 쓰는 모양: 어디에든 있는 <code>&#123;limit</code> (주석과 따옴표 식별자 안도)와, 공백 뒤의 <code>&#123;</code> 로
   * 시작하는 글 (<code>&#123;call …&#125;</code>). 공백은 드라이버의 정규식과 같은 {@code \\s} 다.
   */
  private static final Pattern DRIVER_ESCAPE =
      Pattern.compile("\\{\\s*limit|\\A\\s*\\{", Pattern.CASE_INSENSITIVE);

  private static final long MILLIS_PER_SECOND = 1000L;

  /**
   * 쓰기 권한으로 세는 권한 이름 (P1-12c F16, 사람의 결정 C1 「데이터·스키마 변경 (권장)」): INSERT, UPDATE, DELETE, ALTER,
   * CONTROL, TAKE OWNERSHIP 과 이름이 CREATE, ALTER ANY 로 시작하는 권한. SELECT, EXECUTE (C1), CONNECT, VIEW
   * 계열, REFERENCES 는 세지 않는다.
   */
  static final String WRITE_PERMISSION =
      "(permission_name IN ('INSERT', 'UPDATE', 'DELETE', 'ALTER', 'CONTROL', 'TAKE OWNERSHIP')"
          + " OR permission_name LIKE 'CREATE %' OR permission_name LIKE 'ALTER ANY %')";

  /**
   * 쓰기 권한 확인 쿼리 (P1-12c F16. 검증하지 않음: 실제 SQL Server 시험이 없고 이 글과 Provider 연결의 단위 시험뿐이다, AR-3
   * 「Oracle만, MSSQL은 테스트 생략」). 더한 정수 하나: 서버 역할 sysadmin, dbcreator, securityadmin 과 데이터베이스 역할
   * db_owner, db_datawriter, db_ddladmin 의 멤버십({@code IS_SRVROLEMEMBER}, {@code IS_ROLEMEMBER},
   * NULL 은 0), 지금 데이터베이스에서 이 계정이 실제로 가진 권한({@code fn_my_permissions(NULL, 'DATABASE')}) 가운데 {@link
   * #WRITE_PERMISSION}, 스키마의 INSERT, UPDATE, DELETE, ALTER, CONTROL ({@code HAS_PERMS_BY_NAME}),
   * 그리고 사용자 표나 뷰({@code sys.objects} U, V, is_ms_shipped = 0) 가운데 INSERT, UPDATE, DELETE, ALTER 가
   * 있는 것이 하나라도 있으면 1.
   */
  static final String WRITE_PRIVILEGE_QUERY =
      "SELECT ISNULL(IS_SRVROLEMEMBER('sysadmin'), 0)"
          + " + ISNULL(IS_SRVROLEMEMBER('dbcreator'), 0)"
          + " + ISNULL(IS_SRVROLEMEMBER('securityadmin'), 0)"
          + " + ISNULL(IS_ROLEMEMBER('db_owner'), 0)"
          + " + ISNULL(IS_ROLEMEMBER('db_datawriter'), 0)"
          + " + ISNULL(IS_ROLEMEMBER('db_ddladmin'), 0)"
          + " + (SELECT COUNT(*) FROM fn_my_permissions(NULL, 'DATABASE') WHERE "
          + WRITE_PERMISSION
          + ") + (SELECT COUNT(*) FROM sys.schemas s"
          + " WHERE HAS_PERMS_BY_NAME(QUOTENAME(s.name), 'SCHEMA', 'INSERT') = 1"
          + " OR HAS_PERMS_BY_NAME(QUOTENAME(s.name), 'SCHEMA', 'UPDATE') = 1"
          + " OR HAS_PERMS_BY_NAME(QUOTENAME(s.name), 'SCHEMA', 'DELETE') = 1"
          + " OR HAS_PERMS_BY_NAME(QUOTENAME(s.name), 'SCHEMA', 'ALTER') = 1"
          + " OR HAS_PERMS_BY_NAME(QUOTENAME(s.name), 'SCHEMA', 'CONTROL') = 1)"
          + " + CASE WHEN EXISTS (SELECT 1 FROM sys.objects o"
          + " WHERE o.type IN ('U', 'V') AND o.is_ms_shipped = 0"
          + " AND (HAS_PERMS_BY_NAME(QUOTENAME(SCHEMA_NAME(o.schema_id)) + '.' + QUOTENAME(o.name),"
          + " 'OBJECT', 'INSERT') = 1"
          + " OR HAS_PERMS_BY_NAME(QUOTENAME(SCHEMA_NAME(o.schema_id)) + '.' + QUOTENAME(o.name),"
          + " 'OBJECT', 'UPDATE') = 1"
          + " OR HAS_PERMS_BY_NAME(QUOTENAME(SCHEMA_NAME(o.schema_id)) + '.' + QUOTENAME(o.name),"
          + " 'OBJECT', 'DELETE') = 1"
          + " OR HAS_PERMS_BY_NAME(QUOTENAME(SCHEMA_NAME(o.schema_id)) + '.' + QUOTENAME(o.name),"
          + " 'OBJECT', 'ALTER') = 1)) THEN 1 ELSE 0 END AS write_privileges";

  private final Driver driver = new com.microsoft.sqlserver.jdbc.SQLServerDriver();

  @Override
  public DatabaseType type() {
    return DatabaseType.MSSQL;
  }

  @Override
  public Driver driver() {
    return driver;
  }

  /** 늘 {@link #URL}. 접속 대상은 {@link #fixedProperties} 의 serverName, portNumber, databaseName 이다. */
  @Override
  public String jdbcUrl(ConnectionSettings settings) {
    return URL;
  }

  @Override
  public Map<String, String> fixedProperties(ConnectionSettings settings) {
    long timeoutMillis = settings.connectTimeout().toMillis();
    long loginTimeoutSeconds = (timeoutMillis + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND;
    TlsProperties tls = TLS_BY_MODE.get(tlsMode(settings));
    Map<String, String> properties = new LinkedHashMap<>();
    properties.put(SERVER_NAME, settings.host());
    properties.put(PORT_NUMBER, Integer.toString(settings.port()));
    properties.put(DATABASE_NAME, settings.databaseName());
    properties.put(LOGIN_TIMEOUT, Long.toString(loginTimeoutSeconds));
    properties.put(SOCKET_TIMEOUT, Long.toString(timeoutMillis));
    properties.put(ENCRYPT, tls.encrypt());
    properties.put(TRUST_SERVER_CERTIFICATE, tls.trustServerCertificate());
    properties.put(INTEGRATED_SECURITY, "false");
    properties.put(AUTHENTICATION_SCHEME, "NativeAuthentication");
    properties.put(AUTHENTICATION, "SqlPassword");
    properties.put(COLUMN_ENCRYPTION_SETTING, "Disabled");
    properties.put(APPLICATION_INTENT, "ReadWrite");
    properties.put(MULTI_SUBNET_FAILOVER, "false");
    properties.put(CONNECT_RETRY_COUNT, "0");
    properties.put(APPLICATION_NAME, APPLICATION_NAME_VALUE);
    return Collections.unmodifiableMap(properties);
  }

  /**
   * 설정의 실제 TLS 모드 (옵션이 없으면 기본값 verify-full). 허용 값이 아닌 sslMode 는 공통 코드가 드라이버를 부르기 전에 옵션 이름으로 거부하지만,
   * 고정 속성은 그보다 먼저 만들어지므로 여기서는 던지지 않고 기본값으로 둔다.
   */
  private static String tlsMode(ConnectionSettings settings) {
    String mode = settings.options().get(TLS_MODE_ORDER.optionName());
    return mode != null && TLS_BY_MODE.containsKey(mode) ? mode : TLS_MODE_ORDER.defaultValue();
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
  public Set<String> interpretedOptions() {
    return INTERPRETED_OPTIONS;
  }

  /**
   * 사용자 이름에 역슬래시가 있으면 거부한다 (사람의 결정 (c)): Windows 도메인 형식 DOMAIN&#92;user 는 지원하지 않는다. user@domain 은
   * 받는다.
   *
   * @throws InvalidConnectionSettingsException {@link ProviderFieldRule#NO_WINDOWS_DOMAIN_USERNAME}
   *     (필드 username, 고정 메시지)
   */
  @Override
  public void checkFields(ConnectionSettings settings) {
    if (settings.username().indexOf('\\') >= 0) {
      throw InvalidConnectionSettingsException.providerRule(
          ProviderFieldRule.NO_WINDOWS_DOMAIN_USERNAME);
    }
  }

  /** 모든 SQL Server 에서 되는 확인 쿼리. */
  @Override
  public String validationQuery() {
    return "SELECT 1";
  }

  /** {@link #WRITE_PRIVILEGE_QUERY} (P1-12c F16, 검증하지 않음). */
  @Override
  public String writePrivilegeQuery() {
    return WRITE_PRIVILEGE_QUERY;
  }

  /**
   * 조회 경로 (P1-12c F8, F9, AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」): 자동 커밋을 끈 조회마다의 트랜잭션, 끝은 언제나 되돌리기. {@code SET
   * TRANSACTION READ ONLY} 는 보내지 않는다 (클래스 설명).
   */
  @Override
  public ReadOnlyMode readOnlyMode() {
    return ReadOnlyMode.ROLLBACK_ONLY_TRANSACTION;
  }

  /** {@link #NOCOUNT_OFF} 하나 (P1-12c F14, 사람의 결정 C2). */
  @Override
  public List<String> sessionResetStatements() {
    return List.of(NOCOUNT_OFF);
  }

  /**
   * 여러 결과는 행 뒤에 본다 (P1-12c F9): mssql-jdbc 13.4.0 의 {@code getMoreResults(KEEP_CURRENT_RESULT)} 는 늘
   * 지원하지 않는다고 던지므로 행 전의 확인은 모든 조회를 실패시킨다 (javap {@code SQLServerStatement.getMoreResults(int)}).
   */
  @Override
  public MoreResultsCheck moreResultsCheck() {
    return MoreResultsCheck.AFTER_ROWS;
  }

  /**
   * 형식 훅 (P1-12c F11): 번호가 {@link #KIND_BY_TYPE_CODE} 에 있으면 그 값, 없으면 소문자로 바꾼 형식 이름이 {@link
   * #KIND_BY_TYPE_NAME} 에 있으면 그 값, 둘 다 없으면 빈 값(공통 표).
   */
  @Override
  public Optional<ValueKind> valueKind(int jdbcType, String typeName, int precision, int scale) {
    ValueKind byCode = KIND_BY_TYPE_CODE.get(jdbcType);
    if (byCode != null) {
      return Optional.of(byCode);
    }
    return Optional.ofNullable(KIND_BY_TYPE_NAME.get(typeName.toLowerCase(Locale.ROOT)));
  }

  /**
   * mssql-jdbc 13.4.0 의 {@code nativeSQL} 은 받은 글을 그대로 돌려주므로 그 답만으로는 아무것도 알 수 없다 (javap). 드라이버의
   * {@code JDBCSyntaxTranslator.translate} 가 글을 고치는 두 모양({@link #DRIVER_ESCAPE})을 여기서 따로 본다. 그 클래스는
   * 공개되지 않아 부르지 않는다: 시험({@code SqlServerDriverTextDifferentialTest})이 실제 번역기와 견준다.
   */
  @Override
  public boolean driverKeepsText(String sql, String nativeSql) {
    return sql.equals(nativeSql) && !DRIVER_ESCAPE.matcher(sql).find();
  }

  /**
   * 오류 코드 먼저 ({@link #KIND_BY_ERROR_CODE}, 원인 사슬의 SQLException 을 바깥부터): 18456 은
   * AUTHENTICATION_FAILED, 4060 은 DATABASE_NOT_FOUND, 18470, 18486, 18487, 18488 은
   * CONNECTION_FAILED. 나머지는 표준 분류다 (드라이버 쪽 실패는 SQLState 08S01 과 원인 예외: 닫힌 포트 UNREACHABLE,
   * SocketTimeoutException TIMEOUT, SSLException TLS_FAILED).
   */
  @Override
  public ConnectionFailureKind classify(SQLException failure) {
    if (failure == null) {
      return StandardFailureClassifier.classify(null);
    }
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Throwable current = failure;
    for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH && seen.add(current); depth++) {
      if (current instanceof SQLException sql) {
        ConnectionFailureKind kind = KIND_BY_ERROR_CODE.get(sql.getErrorCode());
        if (kind != null) {
          return kind;
        }
      }
      current = current.getCause();
    }
    return StandardFailureClassifier.classify(failure);
  }
}
