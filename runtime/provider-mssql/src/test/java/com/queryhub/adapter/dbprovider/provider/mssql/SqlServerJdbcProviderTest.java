package com.queryhub.adapter.dbprovider.provider.mssql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.MoreResultsCheck;
import com.queryhub.adapter.dbprovider.QueryTimeouts;
import com.queryhub.adapter.dbprovider.ReadOnlyMode;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.InvalidConnectionSettingsException.ProviderFieldRule;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ValueKind;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.Types;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;
import java.util.stream.Stream;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P1-11 AC4-AC9 (단위 수준): SQL Server Provider 의 URL, 고정 속성, 드라이버의 속성 병합(getPropertyInfo), 드라이버 enum
 * 상수 확인, 옵션 허용 목록, TLS 모드 순서, 사용자 이름 규칙, 오류 분류. 네트워크는 닫힌 127.0.0.1 포트만 쓴다 (실제 SQL Server 없음, 가짜 TDS
 * 서버 시험은 run C).
 *
 * <p>P1-12c AC8: 조회 경로의 값 (늘 되돌리는 트랜잭션, 행 뒤의 여러 결과 확인, SET NOCOUNT OFF), 형식 표, 형식 번호 상수.
 */
class SqlServerJdbcProviderTest {

  private static final String PASSWORD = "unit-throwaway-7c42";

  private static final String URL = "jdbc:sqlserver://";

  private final SqlServerJdbcProvider provider = new SqlServerJdbcProvider();

  private static ConnectionSettings settings(String host, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.MSSQL, host, 1433, "app", "qh_reader", Duration.ofSeconds(7), 3, options);
  }

  private static ConnectionSettings withTimeout(Duration timeout) {
    return new ConnectionSettings(
        DatabaseType.MSSQL, "db", 1433, "app", "qh_reader", timeout, 1, Map.of());
  }

  private static ConnectionSettings onPort(int port, String username, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.MSSQL, "127.0.0.1", port, "app", username, Duration.ofSeconds(3), 1, options);
  }

  private static int closedLocalPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static ConnectionPassword password() {
    return ConnectionPassword.of(PASSWORD.toCharArray());
  }

  private static Map<String, String> sslMode(String value) {
    return value == null ? Map.of() : Map.of("sslMode", value);
  }

  /** TLS 모드(null 은 옵션 없음)별 encrypt, trustServerCertificate. */
  static Stream<Arguments> tlsModes() {
    return Stream.of(
        Arguments.of(null, "true", "false"),
        Arguments.of("disable", "false", "false"),
        Arguments.of("trust", "true", "true"),
        Arguments.of("verify-full", "true", "false"),
        Arguments.of("strict", "strict", "false"));
  }

  // ---- AC4: URL ----

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource(
      nullValues = "ABSENT",
      value = {
        "ABSENT, db.example.org",
        "disable, db.example.org",
        "trust, 192.0.2.10",
        "verify-full, 2001:db8::1",
        "strict, [2001:db8::1]",
        "ABSENT, ::1"
      })
  void theUrlIsTheBarePrefixForEveryModeAndHost(String mode, String host) {
    assertThat(provider.jdbcUrl(settings(host, sslMode(mode)))).isEqualTo(URL);
  }

  @Test
  void theBasicsArePinnedAndTheDriverAcceptsTheBarePrefix() throws SQLException {
    assertThat(SqlServerJdbcProvider.URL).isEqualTo(URL);
    assertThat(provider.type()).isEqualTo(DatabaseType.MSSQL);
    assertThat(provider.driver()).isInstanceOf(com.microsoft.sqlserver.jdbc.SQLServerDriver.class);
    assertThat(provider.driver().acceptsURL(URL)).isTrue();
    assertThat(provider.validationQuery()).isEqualTo("SELECT 1");
  }

  // ---- AC4: 고정 속성 ----

  @ParameterizedTest(name = "sslMode={0}")
  @MethodSource("tlsModes")
  void fixedPropertiesArePinnedLiterallyPerTlsMode(
      String mode, String encrypt, String trustServerCertificate) {
    assertThat(provider.fixedProperties(settings("db.example.org", sslMode(mode))))
        .containsExactly(
            entry("serverName", "db.example.org"),
            entry("portNumber", "1433"),
            entry("databaseName", "app"),
            entry("loginTimeout", "7"),
            entry("socketTimeout", "7000"),
            entry("encrypt", encrypt),
            entry("trustServerCertificate", trustServerCertificate),
            entry("integratedSecurity", "false"),
            entry("authenticationScheme", "NativeAuthentication"),
            entry("authentication", "SqlPassword"),
            entry("columnEncryptionSetting", "Disabled"),
            entry("applicationIntent", "ReadWrite"),
            entry("multiSubnetFailover", "false"),
            entry("connectRetryCount", "0"),
            entry("applicationName", "QueryHub"));
  }

  @ParameterizedTest(name = "{0} -> serverName {1}")
  @CsvSource({
    "2001:db8::1, 2001:db8::1",
    "[2001:db8::1], 2001:db8::1",
    "::1, ::1",
    "[::1], ::1",
    "192.0.2.10, 192.0.2.10",
    "DB-01.example.org, DB-01.example.org"
  })
  void theServerNameIsTheRawHostWithoutBrackets(String host, String serverName) {
    assertThat(provider.fixedProperties(settings(host, Map.of())))
        .containsEntry("serverName", serverName);
  }

  /** 허용 값이 아닌 sslMode 에서도 고정 속성은 던지지 않고 기본값(verify-full) 쪽이다 (거부는 공통 코드가 옵션 이름으로 한다). */
  @ParameterizedTest
  @ValueSource(strings = {"Disable", "verify_full", "STRICT", "true", ""})
  void anUnknownTlsModeValueUsesTheDefaultMappingWithoutThrowing(String value) {
    assertThat(provider.fixedProperties(settings("db", Map.of("sslMode", value))))
        .containsEntry("encrypt", "true")
        .containsEntry("trustServerCertificate", "false");
  }

  @ParameterizedTest(name = "{0} ms -> loginTimeout {1}")
  @CsvSource({"1000, 1", "1001, 2", "1500, 2", "7000, 7", "119999, 120", "120000, 120"})
  void theLoginTimeoutIsTheCeilingInSecondsAndTheSocketTimeoutTheMillis(
      long millis, String seconds) {
    assertThat(provider.fixedProperties(withTimeout(Duration.ofMillis(millis))))
        .containsEntry("loginTimeout", seconds)
        .containsEntry("socketTimeout", Long.toString(millis));
  }

  /** 접속 제한 시간의 범위(1-120 초)에서 나오는 값이 모두 드라이버가 받는 범위 안이다 ({@code isValidValue}). */
  @Test
  void theTimeoutRangeIsAcceptedByTheDriver() throws Exception {
    Object loginTimeout = driverPropertyConstant("SQLServerDriverIntProperty", "loginTimeout");
    Object socketTimeout = driverPropertyConstant("SQLServerDriverIntProperty", "socketTimeout");
    Method isValid =
        ((Enum<?>) loginTimeout).getDeclaringClass().getDeclaredMethod("isValidValue", int.class);
    isValid.setAccessible(true);

    for (int seconds : new int[] {1, 2, 120}) {
      assertThat((boolean) isValid.invoke(loginTimeout, seconds)).as("%s s", seconds).isTrue();
    }
    for (int millis : new int[] {1000, 1500, 120_000}) {
      assertThat((boolean) isValid.invoke(socketTimeout, millis)).as("%s ms", millis).isTrue();
    }
    assertThat((boolean) isValid.invoke(loginTimeout, -1)).as("대조").isFalse();
  }

  // ---- AC5: 고정 속성 이름은 드라이버 enum 상수 ----

  private static final List<String> PROPERTY_ENUMS =
      List.of(
          "SQLServerDriverStringProperty",
          "SQLServerDriverIntProperty",
          "SQLServerDriverBooleanProperty",
          "SQLServerDriverObjectProperty");

  /** 드라이버 속성 enum 의 상수 toString() 값 (속성 이름) 전부. */
  private static Map<String, Object> driverPropertyNames() throws ClassNotFoundException {
    Map<String, Object> names = new HashMap<>();
    for (String simpleName : PROPERTY_ENUMS) {
      Class<?> type = Class.forName("com.microsoft.sqlserver.jdbc." + simpleName);
      assertThat(type.isEnum()).as(simpleName).isTrue();
      for (Object constant : type.getEnumConstants()) {
        names.put(constant.toString(), constant);
      }
    }
    return names;
  }

  private static Object driverPropertyConstant(String enumName, String propertyName)
      throws ClassNotFoundException {
    Class<?> type = Class.forName("com.microsoft.sqlserver.jdbc." + enumName);
    for (Object constant : type.getEnumConstants()) {
      if (constant.toString().equals(propertyName)) {
        return constant;
      }
    }
    throw new AssertionError(enumName + " 에 " + propertyName + " 이 없다");
  }

  /**
   * AC5: 모든 모드의 고정 속성 이름은 내려받은 드라이버의 속성 enum 상수의 {@code toString()} 과 대소문자까지 같다 (리플렉션). 드라이버가 이름을
   * 바꾸거나 상수를 지우면 이 시험이 실패한다. 공통 코드의 user, password 도 드라이버 상수다.
   */
  @Test
  void everyFixedPropertyNameIsADriverPropertyEnumConstant() throws Exception {
    Map<String, Object> driverNames = driverPropertyNames();
    assertThat(driverNames).as("대조: 드라이버 속성 목록을 읽었다").hasSizeGreaterThan(50);

    Set<String> fixedNames = new HashSet<>();
    for (String mode : new String[] {null, "disable", "trust", "verify-full", "strict"}) {
      fixedNames.addAll(provider.fixedProperties(settings("db", sslMode(mode))).keySet());
    }
    assertThat(fixedNames).hasSize(15);
    for (String name : fixedNames) {
      assertThat(driverNames).as(name).containsKey(name);
    }
    assertThat(driverNames).containsKeys("user", "password");
    assertThat(driverNames).as("대조: 없는 이름").doesNotContainKeys("sslMode", "ServerName");
  }

  /**
   * P1-12a AC6 (F8 amended, BACKLOG P107-5, 사람의 결정 Q7 「30초·상한 300초 (권장)」): 풀 연결은 접속 제한 시간(2 초, 7 초,
   * 120 초)과 모든 TLS 모드에서 접속 테스트와 같은 URL 과 속성으로 로그인한다. socketTimeout 은 접속 제한 시간이라 응답 없는 서버에서 로그인이 그
   * 시간에 끝난다. 330 초 읽기 제한은 속성 어디에도 없고, 로그인 바로 뒤 공통 코드가 드라이버 연결에 setNetworkTimeout(330000) 으로 준다 (그
   * 연결의 첫 호출, HikariCP 의 호출보다 먼저).
   */
  @ParameterizedTest
  @ValueSource(ints = {2, 7, 120})
  void aPoolConnectionLogsInWithTheConnectionTestPropertiesThenGetsThePoolReadTimeout(int seconds)
      throws Exception {
    String connectMillis = Long.toString(seconds * 1000L);
    for (String mode : new String[] {null, "disable", "trust", "verify-full", "strict"}) {
      ConnectionSettings given =
          new ConnectionSettings(
              DatabaseType.MSSQL,
              "db",
              1433,
              "app",
              "qh_reader",
              Duration.ofSeconds(seconds),
              1,
              sslMode(mode));
      Captured connectionTest = capture(given);
      PoolLogin pool = poolLogin(given);

      assertThat(pool.captured()).as("%s", mode).isEqualTo(connectionTest);
      assertThat(pool.calls().get(0)).as("%s", mode).isEqualTo("setNetworkTimeout=330000");
      assertThat(connectionTest.properties())
          .containsEntry("socketTimeout", connectMillis)
          .containsEntry("loginTimeout", Integer.toString(seconds))
          .doesNotContainValue("330000");
    }
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT.toMillis()).isEqualTo(330_000L);
    // P1-12a AC10: 이 Provider 는 생성자의 모양 검사를 통과한다.
    assertThat(new JdbcDatabaseProvider(provider).type()).isEqualTo(DatabaseType.MSSQL);
    new HikariConnectionPools(List.of(provider)).closeAll();
  }

  /** 고정 값의 근거가 된 드라이버 기본값 (바뀌면 고정 값을 다시 검토한다, findings §1). */
  @Test
  void theDriverDefaultsBehindTheFixedValuesArePinned() throws Exception {
    assertThat(defaultOf("SQLServerDriverStringProperty", "encrypt")).isEqualTo("True");
    assertThat(defaultOf("SQLServerDriverBooleanProperty", "trustServerCertificate"))
        .isEqualTo(false);
    assertThat(defaultOf("SQLServerDriverIntProperty", "connectRetryCount")).isEqualTo(1);
    assertThat(defaultOf("SQLServerDriverStringProperty", "authentication"))
        .isEqualTo("NotSpecified");
    assertThat(defaultOf("SQLServerDriverBooleanProperty", "integratedSecurity")).isEqualTo(false);
    assertThat(defaultOf("SQLServerDriverIntProperty", "portNumber")).isEqualTo(1433);
  }

  private static Object defaultOf(String enumName, String propertyName) throws Exception {
    Object constant = driverPropertyConstant(enumName, propertyName);
    Method getter = ((Enum<?>) constant).getDeclaringClass().getDeclaredMethod("getDefaultValue");
    getter.setAccessible(true);
    return getter.invoke(constant);
  }

  /**
   * 열거형 고정 값은 드라이버 자신의 해석기({@code valueOfString})가 받는다. 대조로 없는 값은 거부된다. encrypt 의 세 값도 같다 (sslMode
   * 의 모든 값).
   */
  @ParameterizedTest(name = "{0}.valueOfString({1})")
  @CsvSource({
    "SqlAuthentication, SqlPassword",
    "AuthenticationScheme, NativeAuthentication",
    "ColumnEncryptionSetting, Disabled",
    "ApplicationIntent, ReadWrite",
    "EncryptOption, false",
    "EncryptOption, true",
    "EncryptOption, strict"
  })
  void theDriverParsesEveryEnumeratedFixedValue(String enumName, String value) throws Exception {
    Method parse =
        Class.forName("com.microsoft.sqlserver.jdbc." + enumName)
            .getDeclaredMethod("valueOfString", String.class);
    parse.setAccessible(true);

    assertThat(parse.invoke(null, value).toString()).isEqualToIgnoringCase(value);
    assertThatThrownBy(() -> parse.invoke(null, "bogus-value"))
        .isInstanceOf(InvocationTargetException.class)
        .hasCauseInstanceOf(SQLException.class);
  }

  // ---- AC4: 드라이버의 속성 병합 (getPropertyInfo) ----

  /**
   * 공통 코드가 드라이버에 주는 URL 과 속성 그대로를 실제 드라이버의 {@code getPropertyInfo} 에 넣으면 기대한 값으로 합쳐진다 (연결 속성이 URL
   * 보다 우선하고 IPv6 는 괄호 없이 남는다, findings §2). 비밀번호는 getPropertyInfo 결과에 나오지 않는다.
   */
  @ParameterizedTest(name = "sslMode={0}")
  @MethodSource("tlsModes")
  void theDriverMergesTheTargetAndTlsPropertiesAsExpected(
      String mode, String encrypt, String trustServerCertificate) throws SQLException {
    for (String[] hostAndServer :
        new String[][] {
          {"db.example.org", "db.example.org"},
          {"192.0.2.10", "192.0.2.10"},
          {"2001:db8::1", "2001:db8::1"},
          {"[2001:db8::1]", "2001:db8::1"},
          {"::1", "::1"}
        }) {
      Captured captured = capture(settings(hostAndServer[0], sslMode(mode)));
      Map<String, String> merged = merged(captured);

      assertThat(merged)
          .as("%s %s", mode, hostAndServer[0])
          .containsEntry("serverName", hostAndServer[1])
          .containsEntry("portNumber", "1433")
          .containsEntry("databaseName", "app")
          .containsEntry("encrypt", encrypt)
          .containsEntry("trustServerCertificate", trustServerCertificate)
          .containsEntry("integratedSecurity", "false")
          .containsEntry("authentication", "SqlPassword")
          .containsEntry("loginTimeout", "7")
          .containsEntry("socketTimeout", "7000")
          .containsEntry("connectRetryCount", "0")
          .containsEntry("user", "qh_reader");
      assertThat(merged.values()).doesNotContain(PASSWORD);
    }
  }

  private Map<String, String> merged(Captured captured) throws SQLException {
    Map<String, String> merged = new HashMap<>();
    for (DriverPropertyInfo info :
        provider.driver().getPropertyInfo(captured.url(), captured.properties())) {
      merged.put(info.name, info.value);
    }
    return merged;
  }

  // ---- AC6, AC7: 옵션 허용 목록과 TLS 모드 순서 ----

  @Test
  void allowedOptionsTlsModeOrderAndInterpretedOptionsArePinned() {
    assertThat(provider.allowedOptions())
        .isEqualTo(Map.of("sslMode", Set.of("disable", "trust", "verify-full", "strict")));
    TlsModeOrder order = provider.tlsModeOrder().orElseThrow();
    assertThat(order.optionName()).isEqualTo("sslMode");
    // P1-12a (BACKLOG P111-1, 사람의 결정 Q3 「trust < disable로 변경 (권장)」, 2026-12-08): trust 가 가장 약하다.
    assertThat(order.values()).containsExactly("trust", "disable", "verify-full", "strict");
    assertThat(order.defaultValue()).isEqualTo("verify-full");
    assertThat(SqlServerJdbcProvider.SSL_MODES)
        .isSameAs(provider.allowedOptions().get(order.optionName()))
        .isEqualTo(Set.copyOf(order.values()));
    assertThat(SqlServerJdbcProvider.TLS_BY_MODE.keySet()).isEqualTo(Set.copyOf(order.values()));
    assertThat(provider.interpretedOptions()).isEqualTo(Set.of("sslMode"));
    assertThat(new JdbcDatabaseProvider(provider).tlsModeOrder()).contains(order);
  }

  /**
   * AC7: 비밀번호 재입력 정책(application 의 PasswordRebindPolicy, MSSQL 줄은 PasswordRebindPolicyTest)이 비교하는
   * 세기. 옵션이 없으면 verify-full 과 같다. P1-12a (BACKLOG P111-1, 사람의 결정 Q3 「trust &lt; disable로 변경 (권장)」,
   * 2026-12-08): trust 가 disable 보다 약하다. 그래서 disable -&gt; trust 는 약해지는 쪽(비밀번호를 다시 받는다)이고 trust
   * -&gt; disable 은 강해지는 쪽이다.
   */
  @Test
  void theTlsStrengthFollowsTheDeclaredOrder() {
    TlsModeOrder order = provider.tlsModeOrder().orElseThrow();
    assertThat(order.strengthOf(Map.of())).isEqualTo(order.strengthOf(sslMode("verify-full")));
    assertThat(order.strengthOf(sslMode("disable"))).isLessThan(order.strengthOf(Map.of()));
    assertThat(order.strengthOf(sslMode("trust"))).isLessThan(order.strengthOf(sslMode("disable")));
    assertThat(order.strengthOf(sslMode("strict"))).isGreaterThan(order.strengthOf(Map.of()));
    assertThatThrownBy(() -> order.strengthOf(sslMode("Strict")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** F7 의 이름 전부, 고정 속성 이름, 그 대소문자 변형, user/password 동의어. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "encrypt",
        "trustServerCertificate",
        "hostNameInCertificate",
        "serverCertificate",
        "trustStore",
        "trustStorePassword",
        "trustStoreType",
        "trustManagerClass",
        "trustManagerConstructorArg",
        "socketFactoryClass",
        "socketFactoryConstructorArg",
        "accessToken",
        "accessTokenCallbackClass",
        "authentication",
        "authenticationScheme",
        "integratedSecurity",
        "applicationIntent",
        "failoverPartner",
        "instanceName",
        "serverSpn",
        "realm",
        "domain",
        "jaasConfigurationName",
        "clientCertificate",
        "clientKey",
        "clientKeyPassword",
        "keyStoreAuthentication",
        "keyStoreLocation",
        "keyStoreSecret",
        "keyStorePrincipalId",
        "keyVaultProviderClientId",
        "keyVaultProviderClientKey",
        "enclaveAttestationUrl",
        "enclaveAttestationProtocol",
        "retryExec",
        "retryConn",
        "sslProtocol",
        "fips",
        "iPAddressPreference",
        "TransparentNetworkIPResolution",
        "connectRetryInterval",
        "packetSize",
        "useFmtOnly",
        // 고정 속성 이름과 그 대소문자 변형
        "serverName",
        "SERVERNAME",
        "portNumber",
        "port",
        "databaseName",
        "database",
        "loginTimeout",
        "socketTimeout",
        "connectRetryCount",
        "multiSubnetFailover",
        "columnEncryptionSetting",
        "applicationName",
        "ENCRYPT",
        "Encrypt",
        "TrustServerCertificate",
        "Authentication",
        // user, password 동의어
        "user",
        "USER",
        "userName",
        "password",
        "Password",
        // TLS 모드 옵션 이름의 대소문자 변형과 다른 DB 의 이름
        "sslmode",
        "SSLMODE",
        "SslMode",
        "ssl"
      })
  void optionsOutsideTheAllowListAreRefusedByNameBeforeAnyConnection(String option)
      throws IOException {
    // 닫힌 로컬 포트: 허용 목록 검사가 망가져도 시험이 실제 서비스에 접속하지 않는다.
    int closedPort = closedLocalPort();
    String value = "option-value-marker-47";
    ConnectionSettings given = onPort(closedPort, "qh_reader", Map.of(option, value));
    String expected = ConnectionFailureKind.OPTION_REJECTED.message(option);

    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider).testConnection(given, password());
    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.rejectedOption()).isEqualTo(option);
    assertThat(result.message()).isEqualTo(expected).doesNotContain(value);

    assertThatThrownBy(() -> new JdbcDatabaseProvider(provider).checkSettings(given))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> {
              assertThat(refused.rejectedOption()).isEqualTo(option);
              assertThat(refused.getMessage()).isEqualTo(expected);
            });
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m1");
      assertThatThrownBy(() -> pools.open(id, given, password()))
          .isInstanceOf(InvalidConnectionSettingsException.class)
          .hasMessage(expected);
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  /** 허용 값이 아닌 sslMode (대소문자 변형, 드라이버의 encrypt 별칭, 다른 DB 의 값, 공백)는 옵션 이름만 밝혀 거부된다. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "Disable",
        "DISABLE",
        "Trust",
        "VERIFY-FULL",
        "Verify-Full",
        "verify_full",
        "verify-full ",
        " strict",
        "Strict",
        "STRICT",
        "",
        "true",
        "false",
        "mandatory",
        "optional",
        "yes",
        "no",
        "verify-ca",
        "require",
        "prefer",
        "allow",
        "1"
      })
  void otherTlsModeValuesAreRefusedByOptionNameOnly(String value) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, "qh_reader", Map.of("sslMode", value));
    String expected = ConnectionFailureKind.OPTION_REJECTED.message("sslMode");

    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider).testConnection(given, password());
    assertThat(result.failureKind()).as(value).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.rejectedOption()).isEqualTo("sslMode");
    assertThat(result.message()).isEqualTo(expected);

    assertThatThrownBy(() -> new JdbcDatabaseProvider(provider).checkSettings(given))
        .isInstanceOf(InvalidConnectionSettingsException.class)
        .hasMessage(expected);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m-refused");
      assertThatThrownBy(() -> pools.open(id, given, password()))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              refused -> {
                assertThat(refused.getMessage()).isEqualTo(expected);
                assertThat(refused.rejectedOption()).isEqualTo("sslMode");
              });
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  /**
   * 허용 값과 옵션이 없는 설정은 받는다. 실제 드라이버로 닫힌 127.0.0.1 포트에 접속하면 UNREACHABLE 이다 (드라이버가 모든 고정 값을 받고 TCP 접속에서
   * 실패한다). 풀은 열 때 접속하지 않는다.
   */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      nullValues = "ABSENT",
      value = {"ABSENT", "disable", "trust", "verify-full", "strict"})
  void everyAllowedTlsModeIsAcceptedAndAClosedPortIsUnreachable(String mode) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, "qh_reader", sslMode(mode));
    new JdbcDatabaseProvider(provider).checkSettings(given);

    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider).testConnection(given, password());

    assertThat(result.failureKind()).as("%s", mode).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(result.toString()).doesNotContain(PASSWORD);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m-accepted");
      pools.open(id, given, password());
      assertThat(pools.isOpen(id)).isTrue();
    }
  }

  /**
   * AC6 (공통 코드 수준): 드라이버가 받는 속성은 고정 속성과 user, password 뿐이다. 이 Provider 가 해석하는 sslMode 는 어떤 대소문자로도
   * 드라이버에 가지 않고, encrypt 와 trustServerCertificate 로만 드러난다.
   */
  @ParameterizedTest(name = "sslMode={0}")
  @MethodSource("tlsModes")
  void theTlsModeOptionNeverReachesTheDriverProperties(
      String mode, String encrypt, String trustServerCertificate) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, "qh_reader", sslMode(mode));

    Captured captured = capture(given);

    assertThat(captured.url()).isEqualTo(URL);
    Set<String> expectedNames = new HashSet<>(provider.fixedProperties(given).keySet());
    expectedNames.add("user");
    expectedNames.add("password");
    assertThat(captured.properties().stringPropertyNames()).isEqualTo(expectedNames);
    assertThat(captured.properties().stringPropertyNames())
        .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains("sslmode"));
    assertThat(captured.properties().getProperty("encrypt")).isEqualTo(encrypt);
    assertThat(captured.properties().getProperty("trustServerCertificate"))
        .isEqualTo(trustServerCertificate);
    assertThat(captured.properties().getProperty("serverName")).isEqualTo("127.0.0.1");
    assertThat(captured.properties().getProperty("portNumber"))
        .isEqualTo(Integer.toString(closedPort));
    assertThat(captured.properties().getProperty("user")).isEqualTo("qh_reader");
  }

  // ---- AC8: 사용자 이름 (사람의 결정 (c)) ----

  private static void assertUsernameRefusal(
      InvalidConnectionSettingsException refused, String username) {
    assertThat(refused.field()).isEqualTo("username");
    assertThat(refused.getMessage())
        .isEqualTo(ProviderFieldRule.NO_WINDOWS_DOMAIN_USERNAME.message())
        .doesNotContain(username);
    assertThat(refused.rejectedOption()).isNull();
    assertThat(refused.getCause()).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "DOMAIN\\user",
        "CORP\\qh_reader",
        "corp.example.com\\qh_reader",
        "DOM\\probe@x.example",
        "\\qh_reader",
        "qh_reader\\",
        "a\\b\\c"
      })
  void usernamesWithABackslashAreRefusedOnEveryPath(String username) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, username, sslMode("verify-full"));
    JdbcDatabaseProvider port = new JdbcDatabaseProvider(provider);

    assertThatThrownBy(() -> port.checkSettings(given))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class, e -> assertUsernameRefusal(e, username));
    ConnectionPassword password = password();
    assertThatThrownBy(() -> port.testConnection(given, password))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class, e -> assertUsernameRefusal(e, username));
    assertThat(password.isDestroyed()).isFalse();
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m-user");
      assertThatThrownBy(() -> pools.open(id, given, password()))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class, e -> assertUsernameRefusal(e, username));
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  /** 역슬래시가 없으면 받는다: user@domain, Azure 의 user@server, 공백이 든 SQL 로그인 이름. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "qh_reader",
        "user@domain",
        "qh_reader@corp.example.com",
        "sa",
        "app user",
        "reader/ro",
        "Ä_user"
      })
  void usernamesWithoutABackslashAreAcceptedOnEveryPath(String username) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, username, Map.of());
    JdbcDatabaseProvider port = new JdbcDatabaseProvider(provider);

    port.checkSettings(given);
    assertThat(port.testConnection(given, password()).failureKind())
        .as(username)
        .isEqualTo(ConnectionFailureKind.UNREACHABLE);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m-user-ok");
      pools.open(id, given, password());
      assertThat(pools.isOpen(id)).isTrue();
    }
  }

  // ---- AC9: 오류 분류 ----

  @ParameterizedTest(name = "{0} ({1}) -> {2}")
  @CsvSource(
      nullValues = "NULL",
      value = {
        "18456, S0001, AUTHENTICATION_FAILED",
        "18456, NULL, AUTHENTICATION_FAILED",
        "18456, 08S01, AUTHENTICATION_FAILED",
        "4060, S0001, DATABASE_NOT_FOUND",
        "4060, NULL, DATABASE_NOT_FOUND",
        "4060, 08S01, DATABASE_NOT_FOUND",
        "18470, S0001, CONNECTION_FAILED",
        "18470, 28000, CONNECTION_FAILED",
        "18486, S0001, CONNECTION_FAILED",
        "18486, 08S01, CONNECTION_FAILED",
        "18487, S0001, CONNECTION_FAILED",
        "18487, 28000, CONNECTION_FAILED",
        "18488, S0001, CONNECTION_FAILED",
        "18488, 08S01, CONNECTION_FAILED",
        // 표에 없는 코드: 표준 분류
        "0, 08S01, UNREACHABLE",
        "0, S0001, CONNECTION_FAILED",
        "0, NULL, CONNECTION_FAILED",
        "208, S0002, CONNECTION_FAILED",
        "40613, S0001, CONNECTION_FAILED",
        "18452, 28000, AUTHENTICATION_FAILED",
        "1017, NULL, CONNECTION_FAILED",
        "0, 3D000, DATABASE_NOT_FOUND"
      })
  void theErrorCodeTableDecidesFirstThenTheStandardClassifier(
      int code, String sqlState, ConnectionFailureKind expected) {
    SQLException direct = new SQLException("driver message", sqlState, code);
    SQLException wrapped = new SQLException("outer", null, 0, direct);

    assertThat(provider.classify(direct)).isEqualTo(expected);
    if (SqlServerJdbcProvider.KIND_BY_ERROR_CODE.containsKey(code)) {
      assertThat(provider.classify(wrapped)).as("감싼 예외").isEqualTo(expected);
    }
  }

  @Test
  void theTableIsExactlyTheDecidedCodes() {
    assertThat(SqlServerJdbcProvider.KIND_BY_ERROR_CODE)
        .containsOnly(
            entry(18456, ConnectionFailureKind.AUTHENTICATION_FAILED),
            entry(4060, ConnectionFailureKind.DATABASE_NOT_FOUND),
            entry(18470, ConnectionFailureKind.CONNECTION_FAILED),
            entry(18486, ConnectionFailureKind.CONNECTION_FAILED),
            entry(18487, ConnectionFailureKind.CONNECTION_FAILED),
            entry(18488, ConnectionFailureKind.CONNECTION_FAILED));
  }

  @Test
  void theTableBeatsAMisleadingExceptionTypeAndTheMessageIsNeverRead() {
    // 표준 분류라면 AUTHENTICATION_FAILED 인 예외 종류도 표의 CONNECTION_FAILED 가 이긴다.
    assertThat(
            provider.classify(new SQLInvalidAuthorizationSpecException("locked", "28000", 18486)))
        .isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
    // 메시지로 분류하지 않는다: 로그인 실패 문구만 있고 코드가 없으면 표준 분류다.
    assertThat(provider.classify(new SQLException("Login failed for user 'x'.", "S0001", 0)))
        .isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
    assertThat(provider.classify(null)).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
  }

  /**
   * run A 가 가짜 서버에서 관찰한 드라이버 쪽 실패의 모양 (findings §9: SQLServerException, SQLState 08S01, 코드 0). 같은
   * 모양의 SQLException 으로 고정한다. 실제 드라이버 사슬은 run C 의 가짜 TDS 서버 시험이 고정한다.
   */
  static Stream<Arguments> observedDriverChains() {
    return Stream.of(
        Arguments.of(
            "closed port: 08S01, no cause",
            new SQLException("refused", "08S01", 0),
            ConnectionFailureKind.UNREACHABLE),
        Arguments.of(
            "silent server: 08S01 <- SocketTimeoutException",
            new SQLException("x", "08S01", 0, new SocketTimeoutException("Read timed out")),
            ConnectionFailureKind.TIMEOUT),
        Arguments.of(
            "strict TLS alert: 08S01 <- SSLHandshakeException",
            new SQLException("x", "08S01", 0, new SSLHandshakeException("alert")),
            ConnectionFailureKind.TLS_FAILED),
        Arguments.of(
            "encrypting mode, server NOT_SUP: 08S01, no cause",
            new SQLException("not configured to support SSL", "08S01", 0),
            ConnectionFailureKind.UNREACHABLE),
        Arguments.of(
            "TLS cut after ClientHello: 08S01 <- SSLException <- IOException",
            new SQLException("x", "08S01", 0, new SSLException("x", new IOException("eof"))),
            ConnectionFailureKind.TLS_FAILED),
        Arguments.of(
            "18456 under a TLS cause: the code wins",
            new SQLException("x", "S0001", 18456, new SSLHandshakeException("x")),
            ConnectionFailureKind.AUTHENTICATION_FAILED),
        Arguments.of(
            "nested: 08S01 <- SQLException 4060",
            new SQLException("x", "08S01", 0, new SQLException("y", "S0001", 4060)),
            ConnectionFailureKind.DATABASE_NOT_FOUND),
        Arguments.of(
            "nested through a non-SQL cause: 0 <- RuntimeException <- 18487",
            new SQLException(
                "x", null, 0, new RuntimeException("y", new SQLException("z", "S0001", 18487))),
            ConnectionFailureKind.CONNECTION_FAILED));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("observedDriverChains")
  void driverChainsAreClassified(String label, SQLException failure, ConnectionFailureKind kind) {
    assertThat(provider.classify(failure)).as(label).isEqualTo(kind);
  }

  /** 실제 드라이버가 닫힌 127.0.0.1 포트에서 던지는 예외 (findings §9 의 모양)를 이 분류가 UNREACHABLE 로 본다. */
  @Test
  void theRealDriverFailureOnAClosedPortIsUnreachable() throws IOException {
    int closedPort = closedLocalPort();
    Properties info = new Properties();
    provider.fixedProperties(onPort(closedPort, "qh_reader", Map.of())).forEach(info::setProperty);
    info.setProperty("user", "qh_reader");
    info.setProperty("password", PASSWORD);

    assertThatThrownBy(() -> provider.driver().connect(URL, info))
        .isInstanceOfSatisfying(
            SQLException.class,
            refused -> {
              assertThat(refused.getSQLState()).isEqualTo("08S01");
              assertThat(refused.getErrorCode()).isZero();
              assertThat(provider.classify(refused)).isEqualTo(ConnectionFailureKind.UNREACHABLE);
              assertThat(refused.getMessage()).doesNotContain(PASSWORD);
            });
  }

  /** 16 단계까지의 코드는 보고 그 너머는 보지 않는다 (OracleJdbcProvider, StandardFailureClassifier 와 같다). */
  @Test
  void theCauseWalkIsBoundedAtSixteen() {
    assertThat(provider.classify(chainWithCodeAt(15, 18456)))
        .isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(provider.classify(chainWithCodeAt(16, 18456)))
        .isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
    assertThat(provider.classify(chainWithCodeAt(15, 4060)))
        .isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
    assertThat(provider.classify(chainWithCodeAt(16, 4060)))
        .isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
  }

  /** 위치 index(0 이 바깥)의 SQLException 만 code 를 가진 사슬. 나머지는 코드 0, SQLState 없음. */
  private static SQLException chainWithCodeAt(int index, int code) {
    SQLException current = new SQLException("inner", null, code);
    for (int i = 0; i < index; i++) {
      current = new SQLException("wrap" + i, null, 0, current);
    }
    return current;
  }

  @Test
  void aCyclicCauseChainEndsAndStillFindsACode() {
    SQLException first = new SQLException("a", null, 0);
    SQLException second = new SQLException("b", null, 0);
    first.initCause(second);
    second.initCause(first);
    assertThat(provider.classify(first)).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);

    SQLException outer = new SQLException("c", null, 0);
    SQLException database = new SQLException("d", null, 4060);
    outer.initCause(database);
    database.initCause(outer);
    assertThat(provider.classify(outer)).isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);

    SQLException self = new SQLException("e", "08S01", 0);
    SQLException login = new SQLException("f", null, 18456);
    self.initCause(login);
    login.initCause(self);
    assertThat(provider.classify(self)).isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
  }

  // ---- 도우미: 공통 코드가 드라이버에 주는 URL 과 속성 ----

  private record Captured(String url, Properties properties) {}

  /** connect 가 받은 URL 과 속성의 사본을 남기고 접속하지 않는 Driver. */
  private static final class CapturingDriver implements Driver {
    private volatile Captured captured;

    /** P1-12a: true 이면 접속하지 않고 {@link #answeringConnection} 을 돌려준다 (풀 경로). */
    private final boolean answering;

    /** answering 연결에 불린 메서드 이름 (setNetworkTimeout 은 받은 값과 함께), 부른 순서대로. */
    private final List<String> calls = new CopyOnWriteArrayList<>();

    CapturingDriver() {
      this(false);
    }

    CapturingDriver(boolean answering) {
      this.answering = answering;
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
      Properties copy = new Properties();
      copy.putAll(info);
      captured = new Captured(url, copy);
      if (answering) {
        return answeringConnection(calls);
      }
      throw new SQLException("captured, not connected", "08001");
    }

    @Override
    public boolean acceptsURL(String url) {
      return true;
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
      return new DriverPropertyInfo[0];
    }

    @Override
    public int getMajorVersion() {
      return 1;
    }

    @Override
    public int getMinorVersion() {
      return 0;
    }

    @Override
    public boolean jdbcCompliant() {
      return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
      throw new SQLFeatureNotSupportedException();
    }
  }

  /**
   * P1-12a: 풀 경로용 드라이버 연결. 접속하지 않는다. 부른 메서드를 남기고 HikariCP 가 연결을 준비하고 빌려줄 만큼만 답한다 (읽기 제한은
   * setNetworkTimeout 이 바꾸고 getNetworkTimeout 이 돌려준다).
   */
  private static Connection answeringConnection(List<String> calls) {
    int[] networkTimeout = {0};
    return (Connection)
        Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (self, method, args) -> {
              String name = method.getName();
              if (method.getDeclaringClass() == Object.class) {
                return switch (name) {
                  case "equals" -> self == args[0];
                  case "hashCode" -> System.identityHashCode(self);
                  default -> "AnsweringConnection";
                };
              }
              if (name.equals("setNetworkTimeout")) {
                networkTimeout[0] = (Integer) args[1];
                calls.add(name + "=" + args[1]);
                return null;
              }
              calls.add(name);
              Class<?> type = method.getReturnType();
              return switch (name) {
                case "getNetworkTimeout" -> networkTimeout[0];
                case "isValid", "getAutoCommit" -> true;
                case "getTransactionIsolation" -> Connection.TRANSACTION_READ_COMMITTED;
                default -> defaultValue(type);
              };
            });
  }

  /** answering 연결의 기본 답: 원시형이면 0 이나 false, 아니면 null. */
  private static Object defaultValue(Class<?> type) {
    if (type == boolean.class) {
      return false;
    }
    if (type == int.class) {
      return 0;
    }
    if (type == long.class) {
      return 0L;
    }
    return null;
  }

  /** P1-12a: 풀 경로의 로그인에서 드라이버가 받은 URL 과 속성, 그리고 드라이버 연결에 불린 메서드. */
  private record PoolLogin(Captured captured, List<String> calls) {}

  /**
   * P1-12a: 이 Provider 그대로, 드라이버만 답하는 CapturingDriver 로 바꾼 {@link HikariConnectionPools} 풀에서 연결 하나를
   * 빌리고 돌려준다. 빌린 연결의 읽기 제한은 330 000 밀리초다.
   */
  private PoolLogin poolLogin(ConnectionSettings settings) throws SQLException {
    CapturingDriver answering = new CapturingDriver(true);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(withDriver(answering)))) {
      ConnectionId id = new ConnectionId("pool-login");
      pools.open(id, settings, password());
      try (Connection connection = pools.getConnection(id)) {
        assertThat(connection.getNetworkTimeout()).isEqualTo(330_000);
      }
    }
    assertThat(answering.captured).as("드라이버의 connect 가 불렸다").isNotNull();
    return new PoolLogin(answering.captured, List.copyOf(answering.calls));
  }

  /** 이 Provider 그대로, 드라이버만 바꾼 SPI. */
  private JdbcProviderSpi withDriver(Driver driver) {
    return new JdbcProviderSpi() {
      @Override
      public DatabaseType type() {
        return provider.type();
      }

      @Override
      public Driver driver() {
        return driver;
      }

      @Override
      public String jdbcUrl(ConnectionSettings given) {
        return provider.jdbcUrl(given);
      }

      @Override
      public Map<String, String> fixedProperties(ConnectionSettings given) {
        return provider.fixedProperties(given);
      }

      @Override
      public Map<String, Set<String>> allowedOptions() {
        return provider.allowedOptions();
      }

      @Override
      public Optional<TlsModeOrder> tlsModeOrder() {
        return provider.tlsModeOrder();
      }

      @Override
      public Set<String> interpretedOptions() {
        return provider.interpretedOptions();
      }

      @Override
      public void checkFields(ConnectionSettings given) {
        provider.checkFields(given);
      }

      @Override
      public String validationQuery() {
        return provider.validationQuery();
      }

      @Override
      public String writePrivilegeQuery() {
        return provider.writePrivilegeQuery();
      }

      @Override
      public ReadOnlyMode readOnlyMode() {
        return provider.readOnlyMode();
      }
    };
  }

  /** 이 Provider 그대로(해석하는 옵션과 필드 규칙 포함), 드라이버만 CapturingDriver 로 바꾼 SPI 로 접속 테스트를 돌린다. */
  private Captured capture(ConnectionSettings settings) {
    CapturingDriver capturing = new CapturingDriver();
    JdbcProviderSpi spi = withDriver(capturing);
    ConnectionTestResult result =
        new JdbcDatabaseProvider(spi).testConnection(settings, password());
    assertThat(result.succeeded()).isFalse();
    assertThat(capturing.captured).as("드라이버의 connect 가 불렸다").isNotNull();
    assertThat(capturing.captured.properties().getProperty("password")).isEqualTo(PASSWORD);
    return capturing.captured;
  }

  // ---- P1-12c AC8 (F8, F9, F11, F14): 조회 경로. 검증하지 않음: 실제 SQL Server 없이 값과 표만 고정한다 ----

  /**
   * P1-12c AC8 (P1-12b T5 의 「P1-12c 까지 NOT_AVAILABLE」 시험을 대신한다): 늘 되돌리는 트랜잭션(AR-8 Q2 「늘 롤백하는 트랜잭션
   * (권장)」), 행 뒤의 여러 결과 확인(mssql-jdbc 13.4.0 은 KEEP_CURRENT_RESULT 를 지원하지 않는다), 조회마다 SET NOCOUNT OFF
   * (사람의 결정 C2 「기록 + NOCOUNT 되돌리기 (권장)」). 오류 코드 집합은 비어 있다 (조회 제한 시간은 SQLState HY008 을 공통 분류기가 본다).
   * JdbcQueryExecutorTest 의 SQL Server 시험은 이 세 값을 흉내 낸 가짜 Provider 로 호출 순서를 본다.
   */
  @Test
  void theQueryPathIsTheAlwaysRollbackTransactionWithTheAfterRowsCheckAndNocountOff() {
    assertThat(provider.readOnlyMode()).isEqualTo(ReadOnlyMode.ROLLBACK_ONLY_TRANSACTION);
    assertThat(provider.readOnlyMode()).isNotEqualTo(ReadOnlyMode.NOT_AVAILABLE);
    assertThat(provider.moreResultsCheck()).isEqualTo(MoreResultsCheck.AFTER_ROWS);
    assertThat(provider.sessionResetStatements())
        .containsExactly("SET NOCOUNT OFF")
        .containsExactly(SqlServerJdbcProvider.NOCOUNT_OFF);
    assertThatThrownBy(() -> provider.sessionResetStatements().add("x"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(provider.queryTimeoutVendorCodes()).isEmpty();
    assertThat(provider.readOnlyViolationVendorCodes()).isEmpty();
  }

  /**
   * P1-12c AC8 (F11): 형식 표. 번호로 맞추고(형식 이름이 비어도), 번호가 표에 없으면(여기서는 표준 번호 OTHER, VARBINARY) 소문자로 바꾼 형식
   * 이름으로 맞춘다.
   */
  @ParameterizedTest(name = "{0} {1} -> {2}")
  @CsvSource({
    "-151, datetime, TIMESTAMP",
    "-150, smalldatetime, TIMESTAMP",
    "-155, datetimeoffset, TIMESTAMP_TZ",
    "-148, money, DECIMAL",
    "-146, smallmoney, DECIMAL",
    "-145, uniqueidentifier, TEXT",
    "-156, sql_variant, UNSUPPORTED",
    "-157, geometry, UNSUPPORTED",
    "-158, geography, UNSUPPORTED",
    "-159, json, UNSUPPORTED",
    "-160, vector, UNSUPPORTED"
  })
  void theValueKindTableMatchesByCodeWithATypeNameFallback(
      int code, String typeName, ValueKind kind) {
    assertThat(provider.valueKind(code, typeName, 0, 0)).contains(kind);
    assertThat(provider.valueKind(code, "", 0, 0)).as("번호만").contains(kind);
    assertThat(provider.valueKind(code, "nvarchar", 0, 0)).as("번호가 이름보다 먼저").contains(kind);
    assertThat(provider.valueKind(Types.OTHER, typeName, 0, 0)).as("이름 대비").contains(kind);
    assertThat(provider.valueKind(Types.VARBINARY, typeName.toUpperCase(Locale.ROOT), 0, 0))
        .as("이름 대비, 대소문자 무시")
        .contains(kind);
  }

  /**
   * P1-12c F11: 표에 없는 형식은 빈 값이라 공통 표가 정한다 (datetime2 는 TIMESTAMP, xml 과 nvarchar(max) 는
   * LONGNVARCHAR 의 TEXT, rowversion 은 BINARY, hierarchyid 같은 udt 는 VARBINARY 의 BINARY 등).
   */
  @ParameterizedTest(name = "{0} {1}")
  @CsvSource({
    "93, datetime2",
    "-16, xml",
    "-16, nvarchar",
    "-2, timestamp",
    "-3, hierarchyid",
    "-4, image",
    "91, date",
    "92, time",
    "-7, bit",
    "4, int",
    "-5, bigint",
    "3, decimal",
    "8, float",
    "12, varchar",
    "1111, unknown_type"
  })
  void otherTypesUseTheCommonTable(int code, String typeName) {
    assertThat(provider.valueKind(code, typeName, 0, 0)).isEmpty();
  }

  /**
   * P1-12c AC8: 형식 번호 상수는 드라이버의 microsoft.sql.Types 상수와 같은 이름, 같은 값이다 (리플렉션). 번호 표와 이름 표는 같은 열한
   * 형식이다.
   */
  @Test
  void theTypeCodeConstantsEqualTheDriverTypesConstants() throws Exception {
    Map<String, Integer> codes =
        Map.ofEntries(
            Map.entry("DATETIMEOFFSET", SqlServerJdbcProvider.DATETIMEOFFSET),
            Map.entry("DATETIME", SqlServerJdbcProvider.DATETIME),
            Map.entry("SMALLDATETIME", SqlServerJdbcProvider.SMALLDATETIME),
            Map.entry("MONEY", SqlServerJdbcProvider.MONEY),
            Map.entry("SMALLMONEY", SqlServerJdbcProvider.SMALLMONEY),
            Map.entry("GUID", SqlServerJdbcProvider.GUID),
            Map.entry("SQL_VARIANT", SqlServerJdbcProvider.SQL_VARIANT),
            Map.entry("GEOMETRY", SqlServerJdbcProvider.GEOMETRY),
            Map.entry("GEOGRAPHY", SqlServerJdbcProvider.GEOGRAPHY),
            Map.entry("JSON", SqlServerJdbcProvider.JSON),
            Map.entry("VECTOR", SqlServerJdbcProvider.VECTOR));
    Class<?> driverTypes = Class.forName("microsoft.sql.Types");
    for (Map.Entry<String, Integer> code : codes.entrySet()) {
      assertThat(driverTypes.getField(code.getKey()).getInt(null))
          .as("microsoft.sql.Types.%s", code.getKey())
          .isEqualTo(code.getValue());
    }
    assertThat(SqlServerJdbcProvider.KIND_BY_TYPE_CODE.keySet())
        .containsExactlyInAnyOrderElementsOf(codes.values());
    assertThat(SqlServerJdbcProvider.KIND_BY_TYPE_NAME).hasSameSizeAs(codes);
    assertThat(SqlServerJdbcProvider.KIND_BY_TYPE_NAME.keySet())
        .allMatch(name -> name.equals(name.toLowerCase(Locale.ROOT)));
  }

  /**
   * P1-12c AC13: 쓰기 권한 확인 쿼리는 Provider 의 고정 상수다. 설정 값(호스트, 포트, 데이터베이스, 사용자, 옵션)이 들어가지 않고, 문장
   * 하나(세미콜론 없음)의 SELECT 다.
   */
  @Test
  void theWritePrivilegeQueryIsAFixedConstantWithoutSettingsValues() {
    SqlServerJdbcProvider provider = new SqlServerJdbcProvider();
    ConnectionSettings marker =
        new ConnectionSettings(
            DatabaseType.MSSQL,
            "qh-marker-host.example",
            4567,
            "qhmarkerdb",
            "qhmarkeruser",
            Duration.ofSeconds(5),
            2,
            Map.of());
    provider.checkFields(marker);

    String query = provider.writePrivilegeQuery();

    assertThat(query)
        .isSameAs(SqlServerJdbcProvider.WRITE_PRIVILEGE_QUERY)
        .isSameAs(new SqlServerJdbcProvider().writePrivilegeQuery())
        .startsWith("SELECT ")
        .endsWith("AS write_privileges")
        .doesNotContain(";")
        .doesNotContain(marker.host(), "4567", marker.databaseName(), marker.username());
    // 검증하지 않음 (AR-3 「Oracle만, MSSQL은 테스트 생략」): 실제 SQL Server 에서 돌려 보지 않았다. 이 시험은 글을 고정할 뿐이다.
    assertThat(query).isEqualTo(EXPECTED_WRITE_PRIVILEGE_QUERY);
  }

  /** P1-12c AC13: 고정한 SQL Server 쓰기 권한 확인 쿼리 (검증하지 않음). */
  static final String EXPECTED_WRITE_PRIVILEGE_QUERY =
      "SELECT ISNULL(IS_SRVROLEMEMBER('sysadmin'), 0)"
          + " + ISNULL(IS_SRVROLEMEMBER('dbcreator'), 0)"
          + " + ISNULL(IS_SRVROLEMEMBER('securityadmin'), 0)"
          + " + ISNULL(IS_ROLEMEMBER('db_owner'), 0)"
          + " + ISNULL(IS_ROLEMEMBER('db_datawriter'), 0)"
          + " + ISNULL(IS_ROLEMEMBER('db_ddladmin'), 0)"
          + " + (SELECT COUNT(*) FROM fn_my_permissions(NULL, 'DATABASE') WHERE"
          + " (permission_name IN ('INSERT', 'UPDATE', 'DELETE', 'ALTER', 'CONTROL',"
          + " 'TAKE OWNERSHIP') OR permission_name LIKE 'CREATE %'"
          + " OR permission_name LIKE 'ALTER ANY %'))"
          + " + (SELECT COUNT(*) FROM sys.schemas s"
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

  /** P1-12c: 쓰기 권한 확인 쿼리의 C1 범위 (검증하지 않음): EXECUTE, SELECT 는 세지 않는다. */
  @Test
  void theSqlServerWritePrivilegeQueryCountsNeitherExecuteNorSelect() {
    assertThat(SqlServerJdbcProvider.WRITE_PRIVILEGE_QUERY)
        .doesNotContain("EXECUTE", "'SELECT'")
        .contains("IS_SRVROLEMEMBER('sysadmin')", "IS_ROLEMEMBER('db_datawriter')");
  }
}
