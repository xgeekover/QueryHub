package com.queryhub.adapter.dbprovider.provider.oracle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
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
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.SQLRecoverableException;
import java.time.Duration;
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
import javax.net.ssl.SSLHandshakeException;
import oracle.jdbc.OracleConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P1-10 AC5-AC9: Oracle Provider 의 URL, 옵션 허용 목록, TLS 모드 순서, 모드별 고정 속성, 드라이버 상수 확인, 사용자 이름 규칙, 오류
 * 분류. 네트워크는 닫힌 로컬 포트만 쓴다 (실제 Oracle 은 통합 시험 run C).
 */
class OracleJdbcProviderTest {

  private static final String PASSWORD = "unit-throwaway-5e17";

  private final OracleJdbcProvider provider = new OracleJdbcProvider();

  private static ConnectionSettings settings(
      String host, String username, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.ORACLE, host, 1521, "FREEPDB1", username, Duration.ofSeconds(7), 3, options);
  }

  private static ConnectionSettings settings(String host, Map<String, String> options) {
    return settings(host, "qh_reader", options);
  }

  private static ConnectionSettings onPort(int port, String username, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.ORACLE,
        "127.0.0.1",
        port,
        "FREEPDB1",
        username,
        Duration.ofSeconds(3),
        1,
        options);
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

  // ---- AC5: URL ----

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource(
      nullValues = "ABSENT",
      value = {
        "ABSENT, db.example.org, jdbc:oracle:thin:@//db.example.org:1521/FREEPDB1",
        "disable, db.example.org, jdbc:oracle:thin:@//db.example.org:1521/FREEPDB1",
        "verify-ca, db.example.org, jdbc:oracle:thin:@tcps://db.example.org:1521/FREEPDB1",
        "verify-full, db.example.org, jdbc:oracle:thin:@tcps://db.example.org:1521/FREEPDB1",
        "ABSENT, 192.0.2.10, jdbc:oracle:thin:@//192.0.2.10:1521/FREEPDB1",
        "ABSENT, 2001:db8::1, jdbc:oracle:thin:@//[2001:db8::1]:1521/FREEPDB1",
        "disable, 2001:db8::1, jdbc:oracle:thin:@//[2001:db8::1]:1521/FREEPDB1",
        "verify-ca, 2001:db8::1, jdbc:oracle:thin:@tcps://[2001:db8::1]:1521/FREEPDB1",
        "verify-full, 2001:db8::1, jdbc:oracle:thin:@tcps://[2001:db8::1]:1521/FREEPDB1",
        "verify-full, [::1], jdbc:oracle:thin:@tcps://[::1]:1521/FREEPDB1"
      })
  void urlsArePinnedPerTlsModeIncludingIpv6(String mode, String host, String expected) {
    assertThat(provider.jdbcUrl(settings(host, sslMode(mode)))).isEqualTo(expected);
  }

  @Test
  void theServiceNameIsTheDatabaseNameAndTheBasicsArePinned() {
    ConnectionSettings dotted =
        new ConnectionSettings(
            DatabaseType.ORACLE,
            "db",
            2484,
            "orclpdb1.example.com",
            "qh_reader",
            Duration.ofSeconds(5),
            1,
            Map.of("sslMode", "verify-full"));

    assertThat(provider.jdbcUrl(dotted))
        .isEqualTo("jdbc:oracle:thin:@tcps://db:2484/orclpdb1.example.com");
    assertThat(provider.type()).isEqualTo(DatabaseType.ORACLE);
    assertThat(provider.driver()).isInstanceOf(oracle.jdbc.OracleDriver.class);
    assertThat(provider.validationQuery()).isEqualTo("SELECT 1 FROM DUAL");
  }

  /** 허용 값이 아닌 sslMode 에서도 URL 과 고정 속성은 던지지 않고 일반 TCP 쪽이다 (거부는 공통 코드가 옵션 이름으로 한다). */
  @ParameterizedTest
  @ValueSource(strings = {"VERIFY-FULL", "verify_ca", "Verify-ca", "tcps", ""})
  void anUnknownTlsModeValueNeverSelectsTcps(String value) {
    ConnectionSettings given = settings("db", Map.of("sslMode", value));

    assertThat(provider.jdbcUrl(given)).isEqualTo("jdbc:oracle:thin:@//db:1521/FREEPDB1");
    assertThat(provider.fixedProperties(given))
        .doesNotContainKeys("oracle.net.ssl_server_dn_match", "oracle.net.ssl_allow_weak_dn_match");
  }

  // ---- AC7: 고정 속성 ----

  @Test
  void fixedPropertiesWithoutTlsModeOrDisableArePinnedLiterally() {
    for (Map<String, String> options : List.of(Map.<String, String>of(), sslMode("disable"))) {
      assertThat(provider.fixedProperties(settings("db", options)))
          .as("%s", options)
          .containsExactly(
              entry("oracle.net.CONNECT_TIMEOUT", "7000"),
              entry("oracle.jdbc.ReadTimeout", "7000"),
              entry("oracle.jdbc.fanEnabled", "false"),
              entry("oracle.jdbc.config.file", ""),
              entry("oracle.jdbc.diagnostic.enableDiagnoseFirstFailure", "false"),
              entry("oracle.jdbc.allowedLogonVersion", "12"));
    }
  }

  @Test
  void fixedPropertiesForVerifyCaArePinnedLiterally() {
    assertThat(provider.fixedProperties(settings("db", sslMode("verify-ca"))))
        .containsExactly(
            entry("oracle.net.CONNECT_TIMEOUT", "7000"),
            entry("oracle.jdbc.ReadTimeout", "7000"),
            entry("oracle.jdbc.fanEnabled", "false"),
            entry("oracle.jdbc.config.file", ""),
            entry("oracle.jdbc.diagnostic.enableDiagnoseFirstFailure", "false"),
            entry("oracle.jdbc.allowedLogonVersion", "12"),
            entry("oracle.net.ssl_server_dn_match", "false"),
            entry("oracle.net.ssl_allow_weak_dn_match", "false"));
  }

  @Test
  void fixedPropertiesForVerifyFullArePinnedLiterally() {
    assertThat(provider.fixedProperties(settings("db", sslMode("verify-full"))))
        .containsExactly(
            entry("oracle.net.CONNECT_TIMEOUT", "7000"),
            entry("oracle.jdbc.ReadTimeout", "7000"),
            entry("oracle.jdbc.fanEnabled", "false"),
            entry("oracle.jdbc.config.file", ""),
            entry("oracle.jdbc.diagnostic.enableDiagnoseFirstFailure", "false"),
            entry("oracle.jdbc.allowedLogonVersion", "12"),
            entry("oracle.net.ssl_server_dn_match", "true"),
            entry("oracle.net.ssl_allow_weak_dn_match", "false"));
  }

  /** 고정 속성 이름마다 그 이름을 값으로 가진 oracle.jdbc.OracleConnection 상수. */
  private static final Map<String, String> CONSTANT_BY_FIXED_NAME =
      Map.of(
          "oracle.net.CONNECT_TIMEOUT", "CONNECTION_PROPERTY_THIN_NET_CONNECT_TIMEOUT",
          "oracle.jdbc.ReadTimeout", "CONNECTION_PROPERTY_THIN_READ_TIMEOUT",
          "oracle.jdbc.fanEnabled", "CONNECTION_PROPERTY_FAN_ENABLED",
          "oracle.jdbc.config.file", "CONNECTION_PROPERTY_CONFIG_FILE",
          "oracle.jdbc.diagnostic.enableDiagnoseFirstFailure",
              "CONNECTION_PROPERTY_ENABLE_DIAGNOSE_FIRST_FAILURE",
          "oracle.jdbc.allowedLogonVersion", "CONNECTION_PROPERTY_ALLOWED_LOGON_VERSION",
          "oracle.net.ssl_server_dn_match", "CONNECTION_PROPERTY_THIN_SSL_SERVER_DN_MATCH",
          "oracle.net.ssl_allow_weak_dn_match", "CONNECTION_PROPERTY_THIN_SSL_ALLOW_WEAK_DN_MATCH");

  /**
   * AC7: 모든 모드의 고정 속성 이름은 내려받은 드라이버의 {@code OracleConnection.CONNECTION_PROPERTY_*} 상수 값과 같다
   * (리플렉션). 드라이버가 이름을 바꾸거나 상수를 지우면 이 시험이 실패한다. 공통 코드의 user, password 도 드라이버 상수와 같다.
   */
  @Test
  void everyFixedPropertyNameIsAnOracleConnectionConstantOfTheDriver() throws Exception {
    Set<String> fixedNames = new HashSet<>();
    for (String mode : new String[] {null, "disable", "verify-ca", "verify-full"}) {
      fixedNames.addAll(provider.fixedProperties(settings("db", sslMode(mode))).keySet());
    }
    assertThat(fixedNames).isEqualTo(CONSTANT_BY_FIXED_NAME.keySet());

    for (Map.Entry<String, String> expected : CONSTANT_BY_FIXED_NAME.entrySet()) {
      assertThat(constant(expected.getValue()))
          .as(expected.getValue())
          .isEqualTo(expected.getKey());
    }
    assertThat(constant("CONNECTION_PROPERTY_TNS_ADMIN")).isEqualTo(TNS_ADMIN);
    assertThat(constant("CONNECTION_PROPERTY_USER_NAME")).isEqualTo("user");
    assertThat(constant("CONNECTION_PROPERTY_PASSWORD")).isEqualTo("password");
    // 고정 값의 근거가 된 드라이버 기본값 (바뀌면 고정 값을 다시 검토한다).
    assertThat(constant("CONNECTION_PROPERTY_FAN_ENABLED_DEFAULT")).isEqualTo("true");
    assertThat(constant("CONNECTION_PROPERTY_ENABLE_DIAGNOSE_FIRST_FAILURE_DEFAULT"))
        .isEqualTo("true");
    assertThat(constant("CONNECTION_PROPERTY_ALLOWED_LOGON_VERSION_DEFAULT")).isEqualTo("8");
  }

  private static String constant(String name) throws ReflectiveOperationException {
    Field field = OracleConnection.class.getField(name);
    assertThat(Modifier.isStatic(field.getModifiers()) && Modifier.isFinal(field.getModifiers()))
        .as("%s 는 static final 이다", name)
        .isTrue();
    assertThat(field.getType()).isEqualTo(String.class);
    return (String) field.get(null);
  }

  /**
   * P1-12a AC6 (F8 amended, BACKLOG P107-5, 사람의 결정 Q7 「30초·상한 300초 (권장)」): 풀 연결은 접속 제한 시간(2 초, 7 초,
   * 120 초)과 모든 TLS 모드에서 접속 테스트와 같은 URL 과 속성으로 로그인한다. oracle.jdbc.ReadTimeout 은 접속 제한 시간이라 응답 없는
   * 서버에서 로그인이 그 시간에 끝난다. 330 초 읽기 제한은 속성 어디에도 없고, 로그인 바로 뒤 공통 코드가 드라이버 연결에
   * setNetworkTimeout(330000) 으로 준다 (그 연결의 첫 호출, HikariCP 의 호출보다 먼저). ojdbc17 은 로그인의 NS 협상도
   * ReadTimeout 으로 기다린다 (P1-12a 에서 관찰, PoolLoginSilentServerIntegrationTest).
   */
  @ParameterizedTest
  @ValueSource(ints = {2, 7, 120})
  void aPoolConnectionLogsInWithTheConnectionTestPropertiesThenGetsThePoolReadTimeout(int seconds)
      throws Exception {
    String connectMillis = Long.toString(seconds * 1000L);
    for (String mode : new String[] {null, "disable", "verify-ca", "verify-full"}) {
      ConnectionSettings given = withTimeout(seconds, sslMode(mode));
      Captured connectionTest = capture(given);
      PoolLogin pool = poolLogin(given);

      assertThat(pool.captured()).as("%s", mode).isEqualTo(connectionTest);
      assertThat(pool.calls().get(0)).as("%s", mode).isEqualTo("setNetworkTimeout=330000");
      assertThat(connectionTest.properties())
          .containsEntry("oracle.jdbc.ReadTimeout", connectMillis)
          .containsEntry("oracle.net.CONNECT_TIMEOUT", connectMillis)
          .doesNotContainValue("330000");
    }
    assertThat(constant("CONNECTION_PROPERTY_THIN_READ_TIMEOUT"))
        .isEqualTo("oracle.jdbc.ReadTimeout");
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT.toMillis()).isEqualTo(330_000L);
    // P1-12a AC10: 이 Provider 는 생성자의 모양 검사를 통과한다.
    assertThat(new JdbcDatabaseProvider(provider).type()).isEqualTo(DatabaseType.ORACLE);
    new HikariConnectionPools(List.of(provider)).closeAll();
  }

  private static ConnectionSettings withTimeout(int seconds, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.ORACLE,
        "db",
        1521,
        "FREEPDB1",
        "qh_reader",
        Duration.ofSeconds(seconds),
        3,
        options);
  }

  private static final String TNS_ADMIN = "oracle.net.tns_admin";

  /**
   * 드라이버 고정 (run B 에서 찾음): 빈 oracle.net.tns_admin 은 일반 TCP URL 을 접속 전에 17869 로 거부한다 ({@code
   * NameResolverFactory.getNameResolver}). 그래서 고정 속성이 아니다.
   */
  @Test
  void anEmptyTnsAdminBreaksThePlainUrlSoItIsNotAFixedProperty() throws IOException {
    int closedPort = closedLocalPort();
    for (String mode : new String[] {null, "disable", "verify-ca", "verify-full"}) {
      assertThat(provider.fixedProperties(settings("db", sslMode(mode))))
          .doesNotContainKey(TNS_ADMIN);
    }
    Properties info = new Properties();
    info.setProperty("user", "qh_reader");
    info.setProperty("password", PASSWORD);
    info.setProperty(TNS_ADMIN, "");

    assertThatThrownBy(
            () ->
                provider
                    .driver()
                    .connect("jdbc:oracle:thin:@//127.0.0.1:" + closedPort + "/FREEPDB1", info))
        .isInstanceOfSatisfying(
            SQLException.class, refused -> assertThat(refused.getErrorCode()).isEqualTo(17869));
  }

  /**
   * AC7 (Queen 결정 1 의 목적): 운영자의 {@code -Doracle.net.tns_admin} 이 가리키는 디렉터리의 ojdbc.properties 는 고정
   * 속성 oracle.jdbc.config.file="" 때문에 읽히지 않는다. 대조: 그 값이 없으면 같은 파일의 잘못된 값이 드라이버 오류 17190 을 낸다. 함정은
   * 접속 전에 드러나는 잘못된 loginTimeout 이다 (닫힌 로컬 포트).
   */
  @Test
  void theEmptyConfigFileKeepsTheDriverFromReadingOjdbcPropertiesInTnsAdmin(@TempDir Path dir)
      throws IOException {
    Files.writeString(dir.resolve("ojdbc.properties"), "oracle.jdbc.loginTimeout=trap-value\n");
    int closedPort = closedLocalPort();
    String previous = System.getProperty(TNS_ADMIN);
    System.setProperty(TNS_ADMIN, dir.toString());
    try {
      Properties plain = new Properties();
      plain.setProperty("user", "qh_reader");
      plain.setProperty("password", PASSWORD);
      plain.setProperty("oracle.net.CONNECT_TIMEOUT", "3000");
      assertThatThrownBy(
              () ->
                  provider
                      .driver()
                      .connect("jdbc:oracle:thin:@//127.0.0.1:" + closedPort + "/FREEPDB1", plain))
          .as("대조: config.file 이 없으면 함정 파일이 읽힌다")
          .isInstanceOfSatisfying(
              SQLException.class, read -> assertThat(read.getErrorCode()).isEqualTo(17190));

      for (String mode : new String[] {null, "disable", "verify-ca", "verify-full"}) {
        ConnectionTestResult result =
            new JdbcDatabaseProvider(provider)
                .testConnection(onPort(closedPort, "qh_reader", sslMode(mode)), password());
        assertThat(result.failureKind())
            .as("%s", mode)
            .isEqualTo(ConnectionFailureKind.UNREACHABLE);
      }
    } finally {
      if (previous == null) {
        System.clearProperty(TNS_ADMIN);
      } else {
        System.setProperty(TNS_ADMIN, previous);
      }
    }
  }

  // ---- AC6: 옵션 허용 목록과 TLS 모드 순서 ----

  @Test
  void allowedOptionsTlsModeOrderAndInterpretedOptionsArePinned() {
    assertThat(provider.allowedOptions())
        .isEqualTo(Map.of("sslMode", Set.of("disable", "verify-ca", "verify-full")));
    TlsModeOrder order = provider.tlsModeOrder().orElseThrow();
    assertThat(order.optionName()).isEqualTo("sslMode");
    assertThat(order.values()).containsExactly("disable", "verify-ca", "verify-full");
    assertThat(order.defaultValue()).isEqualTo("disable");
    assertThat(OracleJdbcProvider.SSL_MODES)
        .isSameAs(provider.allowedOptions().get(order.optionName()))
        .isEqualTo(Set.copyOf(order.values()));
    assertThat(provider.interpretedOptions()).isEqualTo(Set.of("sslMode"));
    assertThat(new JdbcDatabaseProvider(provider).tlsModeOrder()).contains(order);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "oracle.net.tns_admin",
        "TNS_ADMIN",
        "oracle.net.wallet_location",
        "internal_logon",
        "oracle.net.authentication_services",
        "oracle.jdbc.accessToken",
        "javax.net.ssl.trustStore",
        "oracle.net.encryption_client",
        "oracle.jdbc.proxyClientName",
        "oracle.net.ssl_server_cert_dn",
        "oracle.jdbc.passwordAuthentication",
        "oracle.jdbc.configurationProviders",
        "oracle.net.allow_weak_crypto",
        // 고정 속성 이름과 그 대소문자 변형
        "oracle.jdbc.config.file",
        "ORACLE.NET.TNS_ADMIN",
        "Oracle.Net.Tns_Admin",
        "oracle.net.connect_timeout",
        "oracle.jdbc.readtimeout",
        "ORACLE.JDBC.FANENABLED",
        "oracle.jdbc.allowedlogonversion",
        "oracle.jdbc.diagnostic.enablediagnosefirstfailure",
        "oracle.net.SSL_SERVER_DN_MATCH",
        "oracle.net.ssl_allow_weak_dn_match",
        "user",
        "Password",
        // TLS 모드 옵션 이름의 대소문자 변형
        "sslmode",
        "SSLMODE",
        "SslMode"
      })
  void optionsOutsideTheAllowListAreRefusedByNameBeforeAnyConnection(String option)
      throws IOException {
    // 닫힌 로컬 포트: 허용 목록 검사가 망가져도 시험이 실제 서비스에 접속하지 않는다.
    int closedPort = closedLocalPort();
    String value = "option-value-marker-31";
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
      ConnectionId id = new ConnectionId("o1");
      assertThatThrownBy(() -> pools.open(id, given, password()))
          .isInstanceOf(InvalidConnectionSettingsException.class)
          .hasMessage(expected);
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  /** 허용 값이 아닌 sslMode (대소문자 변형, 다른 DB 의 값, 별칭, 공백)는 옵션 이름만 밝혀 거부된다. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "Disable",
        "DISABLE",
        "VERIFY-CA",
        "Verify-Full",
        "verify_ca",
        "verify_full",
        "verify-full ",
        " disable",
        "",
        "require",
        "trust",
        "allow",
        "prefer",
        "tcps",
        "true",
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

    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("o-refused");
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
   * 허용 값과 옵션이 없는 설정은 받는다. 실제 드라이버로 닫힌 로컬 포트에 접속하면 UNREACHABLE 이다 (TCPS 도 TLS 전에 접속이 거부된다). 풀은 열 때
   * 접속하지 않는다.
   */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      nullValues = "ABSENT",
      value = {"ABSENT", "disable", "verify-ca", "verify-full"})
  void everyAllowedTlsModeIsAcceptedAndAClosedPortIsUnreachable(String mode) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, "qh_reader", sslMode(mode));
    new JdbcDatabaseProvider(provider).checkSettings(given);

    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider).testConnection(given, password());

    assertThat(result.failureKind()).as("%s", mode).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(result.toString()).doesNotContain(PASSWORD);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("o-accepted");
      pools.open(id, given, password());
      assertThat(pools.isOpen(id)).isTrue();
    }
  }

  /**
   * AC6 (공통 코드 수준): 드라이버가 받는 속성은 고정 속성과 user, password 뿐이다. 이 Provider 가 해석하는 sslMode 는 어떤 대소문자로도
   * 드라이버에 가지 않고, URL 과 TCPS 고정 속성으로만 드러난다.
   */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      nullValues = "ABSENT",
      value = {
        "ABSENT, jdbc:oracle:thin:@//127.0.0.1:%d/FREEPDB1",
        "disable, jdbc:oracle:thin:@//127.0.0.1:%d/FREEPDB1",
        "verify-ca, jdbc:oracle:thin:@tcps://127.0.0.1:%d/FREEPDB1",
        "verify-full, jdbc:oracle:thin:@tcps://127.0.0.1:%d/FREEPDB1"
      })
  void theTlsModeOptionNeverReachesTheDriverProperties(String mode, String urlFormat)
      throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, "qh_reader", sslMode(mode));

    Captured captured = capture(given);

    assertThat(captured.url()).isEqualTo(String.format(Locale.ROOT, urlFormat, closedPort));
    Set<String> expectedNames = new HashSet<>(provider.fixedProperties(given).keySet());
    expectedNames.add("user");
    expectedNames.add("password");
    assertThat(captured.properties().stringPropertyNames()).isEqualTo(expectedNames);
    assertThat(captured.properties().stringPropertyNames())
        .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains("sslmode"));
    assertThat(captured.properties().getProperty(TNS_ADMIN)).isNull();
    assertThat(captured.properties().getProperty("oracle.jdbc.config.file")).isEmpty();
    assertThat(captured.properties().getProperty("user")).isEqualTo("qh_reader");
  }

  // ---- AC8: 사용자 이름 (Q4 A) ----

  private static void assertUsernameRefusal(
      InvalidConnectionSettingsException refused, String username) {
    assertThat(refused.field()).isEqualTo("username");
    assertThat(refused.getMessage())
        .isEqualTo(ProviderFieldRule.UNQUOTED_IDENTIFIER_USERNAME.message())
        .doesNotContain(username);
    assertThat(refused.rejectedOption()).isNull();
    assertThat(refused.getCause()).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "sys as sysdba",
        "SYS AS SYSDBA",
        "qh_reader as sysoper",
        "a[b]",
        "qh_reader[app_owner]",
        "scott/tiger",
        "\"Quoted\"",
        "\"qh_reader\"",
        "u@x",
        "a b",
        "1abc",
        "_abc",
        "$abc",
        "a-b",
        "a.b",
        "rëader",
        "Ａbc"
      })
  void usernamesThatAreNotUnquotedIdentifiersAreRefusedOnEveryPath(String username)
      throws IOException {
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
      ConnectionId id = new ConnectionId("o-user");
      assertThatThrownBy(() -> pools.open(id, given, password()))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class, e -> assertUsernameRefusal(e, username));
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  @ParameterizedTest
  @MethodSource("acceptedUsernames")
  void unquotedIdentifiersAreAcceptedOnEveryPath(String username) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionSettings given = onPort(closedPort, username, Map.of());
    JdbcDatabaseProvider port = new JdbcDatabaseProvider(provider);

    port.checkSettings(given);
    assertThat(port.testConnection(given, password()).failureKind())
        .as(username)
        .isEqualTo(ConnectionFailureKind.UNREACHABLE);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("o-user-ok");
      pools.open(id, given, password());
      assertThat(pools.isOpen(id)).isTrue();
    }
  }

  static Stream<String> acceptedUsernames() {
    return Stream.of("qh_reader", "C##APP", "APP$1", "a", "Q#1", "A" + "b".repeat(127));
  }

  // ---- AC9: 오류 분류 ----

  @ParameterizedTest(name = "ORA-{0} ({1}) -> {2}")
  @CsvSource(
      nullValues = "NULL",
      value = {
        "1017, NULL, AUTHENTICATION_FAILED",
        "1017, 72000, AUTHENTICATION_FAILED",
        "1005, NULL, AUTHENTICATION_FAILED",
        "12514, NULL, DATABASE_NOT_FOUND",
        "12514, 08006, DATABASE_NOT_FOUND",
        "12541, NULL, UNREACHABLE",
        "12543, NULL, UNREACHABLE",
        "12545, NULL, UNREACHABLE",
        "12170, NULL, TIMEOUT",
        "12170, 08006, TIMEOUT",
        "12535, NULL, TIMEOUT",
        "28000, NULL, CONNECTION_FAILED",
        "28000, 28000, CONNECTION_FAILED",
        "28001, NULL, CONNECTION_FAILED",
        "28001, 28000, CONNECTION_FAILED",
        "1045, NULL, CONNECTION_FAILED",
        "1045, 28000, CONNECTION_FAILED",
        // 표에 없는 코드: 표준 분류
        "17002, NULL, CONNECTION_FAILED",
        "17002, 08006, UNREACHABLE",
        "942, 42000, CONNECTION_FAILED",
        "0, 08001, UNREACHABLE",
        "0, 28000, AUTHENTICATION_FAILED"
      })
  void theErrorCodeTableDecidesFirstThenTheStandardClassifier(
      int code, String sqlState, ConnectionFailureKind expected) {
    SQLException direct = new SQLException("driver message", sqlState, code);
    SQLException wrapped = new SQLException("outer", null, 0, direct);

    assertThat(provider.classify(direct)).isEqualTo(expected);
    if (sqlState == null && code != 17002) {
      assertThat(provider.classify(wrapped)).as("감싼 예외").isEqualTo(expected);
    }
  }

  @Test
  void theTableBeatsAMisleadingExceptionType() {
    // 표준 분류라면 AUTHENTICATION_FAILED 인 예외 종류도 표의 CONNECTION_FAILED 가 이긴다.
    assertThat(
            provider.classify(new SQLInvalidAuthorizationSpecException("locked", "28000", 28000)))
        .isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
    assertThat(provider.classify(null)).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
  }

  static Stream<Arguments> causeChains() {
    return Stream.of(
        chain("17002 + ConnectException", io(new ConnectException("refused")), UNREACHABLE),
        chain("17002 + NoRouteToHostException", io(new NoRouteToHostException("x")), UNREACHABLE),
        chain("17002 + UnknownHostException", io(new UnknownHostException("x")), UNREACHABLE),
        chain(
            "17002 + IOException(ConnectException)",
            io(new IOException("net", new ConnectException("refused"))),
            UNREACHABLE),
        chain("17002 + SSLHandshakeException", io(new SSLHandshakeException("cert")), TLS_FAILED),
        chain("17002 + SSLException(ConnectException)", io(tlsOverConnect()), TLS_FAILED),
        chain(
            "0 + SSLHandshakeException",
            new SQLRecoverableException("x", "08006", 0, new SSLHandshakeException("cert")),
            TLS_FAILED),
        chain(
            "17002 + SocketTimeoutException",
            io(new SocketTimeoutException("read timed out")),
            ConnectionFailureKind.TIMEOUT),
        chain(
            "17002 + IOException without a connect cause",
            new SQLException("x", null, 17002, new IOException("reset")),
            ConnectionFailureKind.CONNECTION_FAILED));
  }

  private static final ConnectionFailureKind UNREACHABLE = ConnectionFailureKind.UNREACHABLE;
  private static final ConnectionFailureKind TLS_FAILED = ConnectionFailureKind.TLS_FAILED;

  private static Arguments chain(
      String label, SQLException failure, ConnectionFailureKind expected) {
    return Arguments.of(label, failure, expected);
  }

  private static SSLHandshakeException tlsOverConnect() {
    SSLHandshakeException tls = new SSLHandshakeException("cert");
    tls.initCause(new ConnectException("refused"));
    return tls;
  }

  private static SQLException io(Throwable cause) {
    return new SQLRecoverableException("IO Error", null, 17002, cause);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("causeChains")
  void causeChainsAreClassified(
      String label, SQLException failure, ConnectionFailureKind expected) {
    assertThat(provider.classify(failure)).as(label).isEqualTo(expected);
  }

  /** 16 단계까지의 코드는 보고 그 너머는 보지 않는다 (MariaDbJdbcProvider, StandardFailureClassifier 와 같다). */
  @Test
  void theCauseWalkIsBoundedAtSixteen() {
    assertThat(provider.classify(chainWithCodeAt(15, 1017)))
        .isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(provider.classify(chainWithCodeAt(16, 1017)))
        .isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
  }

  /** 위치 index(0 이 바깥)의 SQLException 만 code 를 가진 사슬. 나머지는 코드 0, SQLState 없음. */
  private static SQLException chainWithCodeAt(int index, int code) {
    SQLException inner = new SQLException("inner", null, code);
    SQLException current = inner;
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
    SQLException service = new SQLException("d", null, 12514);
    outer.initCause(service);
    service.initCause(outer);
    assertThat(provider.classify(outer)).isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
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

  /** P1-12b T5: 조회마다 읽기 전용 트랜잭션, 오류 코드 1013 과 1456, OracleTypes 번호와 형식 이름 훅. */
  @Test
  void theQueryPathSpi() {
    OracleJdbcProvider spi = new OracleJdbcProvider();
    assertThat(spi.readOnlyMode())
        .isEqualTo(com.queryhub.adapter.dbprovider.ReadOnlyMode.READ_ONLY_TRANSACTION);
    // P1-12b F13 (사람의 결정 B4): 조회마다 세션을 되돌리는 문장.
    assertThat(spi.sessionResetStatements()).isEmpty();
    // P1-12b F14: SPI 의 기본 (여러 결과는 행 전에). 실패한 조회의 내보내기는 실행기의 규칙이다 (C2-R1).
    assertThat(spi.moreResultsCheck())
        .isEqualTo(com.queryhub.adapter.dbprovider.MoreResultsCheck.BEFORE_ROWS);
    assertThat(spi.queryTimeoutVendorCodes()).containsExactly(1013);
    assertThat(spi.readOnlyViolationVendorCodes()).containsExactly(1456);
    assertThat(spi.valueKind(java.sql.Types.TIMESTAMP, "DATE", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TIMESTAMP);
    assertThat(spi.valueKind(java.sql.Types.DATE, "DATE", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TIMESTAMP);
    assertThat(spi.valueKind(-101, "TIMESTAMP WITH TIME ZONE", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TIMESTAMP_TZ);
    assertThat(spi.valueKind(-102, "TIMESTAMP WITH LOCAL TIME ZONE", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TIMESTAMP);
    assertThat(spi.valueKind(-103, "INTERVALYM", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TEXT);
    assertThat(spi.valueKind(-104, "INTERVALDS", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TEXT);
    assertThat(spi.valueKind(100, "BINARY_FLOAT", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.DOUBLE);
    assertThat(spi.valueKind(101, "BINARY_DOUBLE", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.DOUBLE);
    assertThat(spi.valueKind(java.sql.Types.FLOAT, "FLOAT", 126, 0))
        .contains(com.queryhub.domain.query.ValueKind.DECIMAL);
    assertThat(spi.valueKind(java.sql.Types.ROWID, "UROWID", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TEXT);
    for (int unsupported : new int[] {-13, 2016, -105, 2007}) {
      assertThat(spi.valueKind(unsupported, "X", 0, 0))
          .as("%d", unsupported)
          .contains(com.queryhub.domain.query.ValueKind.UNSUPPORTED);
    }
    assertThat(spi.valueKind(java.sql.Types.NUMERIC, "NUMBER", 10, 0)).isEmpty();
  }

  /**
   * P1-12c AC13: 쓰기 권한 확인 쿼리는 Provider 의 고정 상수다. 설정 값(호스트, 포트, 데이터베이스, 사용자, 옵션)이 들어가지 않고, 문장
   * 하나(세미콜론 없음)의 SELECT 다.
   */
  @Test
  void theWritePrivilegeQueryIsAFixedConstantWithoutSettingsValues() {
    OracleJdbcProvider provider = new OracleJdbcProvider();
    ConnectionSettings marker =
        new ConnectionSettings(
            DatabaseType.ORACLE,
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
        .isSameAs(OracleJdbcProvider.WRITE_PRIVILEGE_QUERY)
        .isSameAs(new OracleJdbcProvider().writePrivilegeQuery())
        .startsWith("SELECT ")
        .endsWith("AS write_privileges FROM DUAL")
        .doesNotContain(";")
        .doesNotContain(marker.host(), "4567", marker.databaseName(), marker.username());
    assertThat(query)
        .contains(
            "session_privs",
            "user_tab_privs WHERE grantee = USER",
            "user_col_privs",
            "role_tab_privs",
            "user_tables WHERE temporary = 'N'",
            "NOT IN ('CREATE SESSION', 'ALTER SESSION')");
    // C1: EXECUTE 와 SELECT/READ 는 세지 않는다.
    assertThat(query).doesNotContain("EXECUTE", "'SELECT'", "'READ'");
  }

  /**
   * P1-12c cycle 2 (A-R2): 받았지만 켜지 않은 역할의 시스템 권한도 센다. ROLE_SYS_PRIVS 에 세션의 시스템 권한과 같은 거름 ({@link
   * OracleJdbcProvider#WRITE_SYSTEM_PRIVILEGE})을 걸고, 역할 이름으로 거르지 않는다 (뷰가 안긴 역할까지 보여 준다, 관찰).
   */
  @Test
  void theWritePrivilegeQueryAlsoCountsSystemPrivilegesOfRolesThatAreNotEnabled() {
    String query = new OracleJdbcProvider().writePrivilegeQuery();

    assertThat(query)
        .contains(
            "(SELECT COUNT(*) FROM session_privs WHERE "
                + OracleJdbcProvider.WRITE_SYSTEM_PRIVILEGE
                + ")",
            "(SELECT COUNT(*) FROM role_sys_privs WHERE "
                + OracleJdbcProvider.WRITE_SYSTEM_PRIVILEGE
                + ")")
        .doesNotContain("user_role_privs", "session_roles");
  }
}
