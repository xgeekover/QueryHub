package com.queryhub.adapter.dbprovider.provider.mssql;

import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.ReadOnlyMode;
import com.queryhub.adapter.dbprovider.StandardFailureClassifier;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.InvalidConnectionSettingsException.ProviderFieldRule;
import com.queryhub.domain.connection.TlsModeOrder;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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
 * readOnly=true 는 쓰기를 막지 않는다. 연결 초기화 훅은 두지 않는다. 방식은 P1-12c 가 만든다 (사람의 결정 Q2 「늘 롤백하는 트랜잭션 (권장)」,
 * BACKLOG P111-2).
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

  private static final int MAX_CAUSE_DEPTH = 16;

  private static final long MILLIS_PER_SECOND = 1000L;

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

  /**
   * 조회 경로 (P1-12b): SQL Server 는 늘 되돌리는 트랜잭션(AR-8 Q2)이 들어오는 P1-12c 까지 조회하지 않는다. 조회 유스케이스가 복호화 전에
   * 거부하고, 실행기도 연결을 빌리지 않고 거부한다.
   */
  @Override
  public ReadOnlyMode readOnlyMode() {
    return ReadOnlyMode.NOT_AVAILABLE;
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
