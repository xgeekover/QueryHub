package com.queryhub.adapter.dbprovider.provider.mariadb;

import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.JdbcUrls;
import com.queryhub.adapter.dbprovider.StandardFailureClassifier;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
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
