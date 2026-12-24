package com.queryhub.adapter.dbprovider.provider.mariadb;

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
import com.queryhub.domain.connection.TlsModeOrder;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLSyntaxErrorException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.Configuration;
import org.mariadb.jdbc.NonRegisteringDriver;
import org.mariadb.jdbc.export.SslMode;
import org.mariadb.jdbc.plugin.AuthenticationPluginFactory;
import org.mariadb.jdbc.plugin.authentication.AuthenticationPluginLoader;

/** P1-07 AC17: MariaDB Provider 의 URL, 고정 속성, 옵션 허용 목록, 오류 분류. 네트워크는 닫힌 로컬 포트만 쓴다. */
class MariaDbJdbcProviderTest {

  private static final String PASSWORD = "unit-throwaway-9c41";

  private final MariaDbJdbcProvider provider = new MariaDbJdbcProvider();

  private static ConnectionSettings settings(String host, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.MARIADB, host, 3306, "app_db", "reader", Duration.ofSeconds(7), 3, options);
  }

  private static int closedLocalPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static ConnectionSettings onPort(int port, Map<String, String> options) {
    ConnectionSettings base = settings("127.0.0.1", options);
    return new ConnectionSettings(
        base.type(),
        base.host(),
        port,
        base.databaseName(),
        base.username(),
        base.connectTimeout(),
        base.maxPoolSize(),
        base.options());
  }

  private static ConnectionPassword password() {
    return ConnectionPassword.of(PASSWORD.toCharArray());
  }

  @Test
  void urlsAreBuiltFromTheFieldsOnly() {
    assertThat(provider.jdbcUrl(settings("db.example.org", Map.of())))
        .isEqualTo("jdbc:mariadb://db.example.org:3306/app_db");
    assertThat(provider.jdbcUrl(settings("192.0.2.10", Map.of())))
        .isEqualTo("jdbc:mariadb://192.0.2.10:3306/app_db");
    assertThat(provider.jdbcUrl(settings("2001:db8::1", Map.of())))
        .isEqualTo("jdbc:mariadb://[2001:db8::1]:3306/app_db");
    assertThat(provider.jdbcUrl(settings("[::1]", Map.of())))
        .isEqualTo("jdbc:mariadb://[::1]:3306/app_db");
    // 옵션은 URL 에 붙지 않는다 (속성으로 간다).
    assertThat(provider.jdbcUrl(settings("db", Map.of("sslMode", "verify-full"))))
        .isEqualTo("jdbc:mariadb://db:3306/app_db");
    assertThat(provider.driver()).isInstanceOf(org.mariadb.jdbc.Driver.class);
    assertThat(provider.type()).isEqualTo(DatabaseType.MARIADB);
    assertThat(provider.validationQuery()).isEqualTo("SELECT 1");
  }

  @Test
  void fixedPropertiesSetTimeoutsLocalInfileOffAndServerSideReadOnly() {
    assertThat(provider.fixedProperties(settings("db", Map.of())))
        .containsExactly(
            entry("connectTimeout", "7000"),
            entry("socketTimeout", "7000"),
            entry("allowMultiQueries", "false"),
            entry("allowLocalInfile", "false"),
            entry("readOnlyPropagatesToServer", "true"),
            entry("permitRedirect", "false"),
            entry("restrictedAuth", "mysql_native_password,client_ed25519,parsec"));
    assertThat(provider.allowedOptions()).containsOnlyKeys("sslMode");
    assertThat(provider.allowedOptions().get("sslMode"))
        .containsExactlyInAnyOrder("disable", "trust", "verify-ca", "verify-full");
  }

  /**
   * P1-12a AC6 (F8 amended, BACKLOG P107-5, 사람의 결정 Q7 「30초·상한 300초 (권장)」): 풀 연결은 접속 제한 시간(2 초, 7 초,
   * 120 초)과 모든 TLS 모드에서 접속 테스트와 같은 URL 과 속성으로 로그인한다. socketTimeout 은 접속 제한 시간이라 응답 없는 서버에서 로그인이 그
   * 시간에 끝난다. 330 초 읽기 제한은 속성 어디에도 없고, 로그인 바로 뒤 공통 코드가 드라이버 연결에 setNetworkTimeout(330000) 으로 준다 (그
   * 연결의 첫 호출, HikariCP 의 호출보다 먼저). 드라이버의 설정 해석기({@code Configuration.parse})도 socketTimeout 을 접속 제한
   * 시간으로 읽는다.
   */
  @ParameterizedTest
  @ValueSource(ints = {2, 7, 120})
  void aPoolConnectionLogsInWithTheConnectionTestPropertiesThenGetsThePoolReadTimeout(int seconds)
      throws Exception {
    String connectMillis = Long.toString(seconds * 1000L);
    for (String mode : new String[] {null, "disable", "trust", "verify-ca", "verify-full"}) {
      Map<String, String> options = mode == null ? Map.of() : Map.of("sslMode", mode);
      ConnectionSettings given = withTimeout(seconds, options);
      Captured connectionTest = capture(given);
      PoolLogin pool = poolLogin(given);

      assertThat(pool.captured()).as("%s", mode).isEqualTo(connectionTest);
      assertThat(pool.calls().get(0)).as("%s", mode).isEqualTo("setNetworkTimeout=330000");
      assertThat(connectionTest.properties())
          .containsEntry("socketTimeout", connectMillis)
          .containsEntry("connectTimeout", connectMillis)
          .doesNotContainValue("330000");

      Properties driverProperties = new Properties();
      driverProperties.putAll(provider.fixedProperties(given));
      Configuration parsed = Configuration.parse(provider.jdbcUrl(given), driverProperties);
      assertThat(parsed.socketTimeout()).isEqualTo(seconds * 1000);
      assertThat(parsed.connectTimeout()).isEqualTo(seconds * 1000);
    }
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT.toMillis()).isEqualTo(330_000L);
    // P1-12a AC10: 이 Provider 는 생성자의 모양 검사를 통과한다.
    assertThat(new JdbcDatabaseProvider(provider).type()).isEqualTo(DatabaseType.MARIADB);
    new HikariConnectionPools(List.of(provider)).closeAll();
  }

  private static ConnectionSettings withTimeout(int seconds, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.MARIADB,
        "db",
        3306,
        "app_db",
        "reader",
        Duration.ofSeconds(seconds),
        3,
        options);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "allowLocalInfile",
        "allowMultiQueries",
        "credentialType",
        "sessionVariables",
        "socketFactory",
        "sslfactory",
        "loggerFile",
        "authenticationPluginClassName",
        "service",
        "ALLOWLOCALINFILE",
        "connectTimeout",
        "socketTimeout",
        "readOnlyPropagatesToServer",
        "permitRedirect",
        "user",
        "Password",
        "sslmode",
        "restrictedAuth",
        "restrictedauth",
        "RESTRICTEDAUTH",
        "RestrictedAuth"
      })
  void optionsOutsideTheAllowListAreRefusedByNameBeforeAnyConnection(String option)
      throws IOException {
    // 닫힌 로컬 포트: 허용 목록 검사가 망가져도 시험이 실제 서비스에 접속하지 않는다.
    int closedPort = closedLocalPort();
    String value = "option-value-marker-77";
    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider)
            .testConnection(onPort(closedPort, Map.of(option, value)), password());

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.message()).contains(option).doesNotContain(value);

    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m1");
      assertThatThrownBy(
              () -> pools.open(id, onPort(closedPort, Map.of(option, value)), password()))
          .isInstanceOf(InvalidConnectionSettingsException.class)
          .hasMessageContaining(option)
          .hasMessageNotContaining(value);
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  /** P1-08a A-AC3: sslMode 의 허용 값은 모두 받는다 (닫힌 로컬 포트라 연결 불가). 풀은 열 때 접속하지 않는다. */
  @ParameterizedTest
  @ValueSource(strings = {"disable", "trust", "verify-ca", "verify-full"})
  void everyAllowedTlsModeValueIsAccepted(String value) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider)
            .testConnection(onPort(closedPort, Map.of("sslMode", value)), password());

    assertThat(result.failureKind()).as(value).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m-accepted");
      pools.open(id, onPort(closedPort, Map.of("sslMode", value)), password());
      assertThat(pools.isOpen(id)).isTrue();
    }
  }

  /**
   * P1-08a A-AC3: 허용 값이 아닌 sslMode (오타, 대소문자 변형, 드라이버가 받아 주는 별칭)은 옵션 이름만 밝혀 거부된다. 결과와 예외의 메시지는 고정
   * 문구 그대로라서 값이 없다.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "allow",
        "REQUIRED",
        "VERIFY_IDENTITY",
        "0",
        "true",
        "Trust",
        "DISABLED",
        "false",
        "1",
        "VERIFY_CA",
        "Disable",
        "verify_full",
        "verify-full ",
        ""
      })
  void otherTlsModeValuesAreRefusedByOptionNameOnly(String value) throws IOException {
    int closedPort = closedLocalPort();
    String expected = ConnectionFailureKind.OPTION_REJECTED.message("sslMode");
    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider)
            .testConnection(onPort(closedPort, Map.of("sslMode", value)), password());

    assertThat(result.failureKind()).as(value).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.rejectedOption()).isEqualTo("sslMode");
    assertThat(result.message()).isEqualTo(expected);
    assertThat(result.productName()).isNull();
    assertThat(result.productVersion()).isNull();

    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("m-refused");
      assertThatThrownBy(
              () -> pools.open(id, onPort(closedPort, Map.of("sslMode", value)), password()))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              refused -> {
                assertThat(refused.getMessage()).isEqualTo(expected);
                assertThat(refused.rejectedOption()).isEqualTo("sslMode");
              });
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  @Test
  void theTlsModeOptionIsAcceptedAndAClosedPortIsUnreachable() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }
    ConnectionSettings closed =
        new ConnectionSettings(
            DatabaseType.MARIADB,
            "127.0.0.1",
            closedPort,
            "app_db",
            "reader",
            Duration.ofSeconds(3),
            1,
            Map.of("sslMode", "disable"));

    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider).testConnection(closed, password());

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(result.toString()).doesNotContain(PASSWORD);
  }

  @Test
  void unknownDatabaseErrorIsDatabaseNotFoundAlsoWhenWrapped() {
    SQLException unknown = new SQLSyntaxErrorException("Unknown database 'x'", "42000", 1049);
    SQLException wrapped =
        new SQLNonTransientConnectionException("Could not connect", "08000", 0, unknown);

    assertThat(provider.classify(unknown)).isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
    assertThat(provider.classify(wrapped)).isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
    // 권한 없는 사용자: 없는 데이터베이스도 1044 (Access denied ... to database).
    assertThat(provider.classify(new SQLSyntaxErrorException("Access denied", "42000", 1044)))
        .isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
    // 같은 SQLState 의 다른 오류는 데이터베이스 없음이 아니다.
    assertThat(provider.classify(new SQLSyntaxErrorException("syntax", "42000", 1064)))
        .isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
    assertThat(
            provider.classify(
                new SQLInvalidAuthorizationSpecException("Access denied", "28000", 1045)))
        .isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(provider.classify(null)).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
  }

  /**
   * P1-08b AC9 (b): TLS 모드 순서는 sslMode, disable, trust, verify-ca, verify-full, 기본값 disable. allow
   * 는 없다.
   */
  @Test
  void tlsModeOrderIsSslModeFromDisableToVerifyFullWithDefaultDisable() {
    TlsModeOrder order = provider.tlsModeOrder().orElseThrow();

    assertThat(order.optionName()).isEqualTo("sslMode");
    assertThat(order.values()).containsExactly("disable", "trust", "verify-ca", "verify-full");
    assertThat(order.values()).doesNotContain("allow");
    assertThat(order.defaultValue()).isEqualTo("disable");
    assertThat(Set.copyOf(order.values())).isEqualTo(provider.allowedOptions().get("sslMode"));
    assertThat(provider.allowedOptions().get("sslMode")).doesNotContain("allow");
    assertThat(MariaDbJdbcProvider.SSL_MODES)
        .isSameAs(provider.allowedOptions().get(MariaDbJdbcProvider.TLS_MODE_ORDER.optionName()));
    assertThat(new JdbcDatabaseProvider(provider).tlsModeOrder()).contains(order);
  }

  /**
   * P1-08b AC9 (b) 드라이버 고정 (Connector/J 3.5.11): 공통 코드가 드라이버에 주는 URL 과 속성을 드라이버 자신의 설정 해석기({@code
   * Configuration.parse})로 읽으면, 옵션이 없을 때 DISABLE (순서의 기본값)이고 목록의 값은 같은 이름의 드라이버 모드가 된다. 드라이버의 ALLOW
   * 는 일부러 목록에 없다.
   */
  @Test
  void theOrderIsPinnedToTheDriverConfigurationParser() throws Exception {
    TlsModeOrder order = provider.tlsModeOrder().orElseThrow();

    Captured none = capture(onPort(closedLocalPort(), Map.of()));
    assertThat(Configuration.parse(none.url(), none.properties()).sslMode())
        .isEqualTo(SslMode.DISABLE);
    assertThat(order.defaultValue()).isEqualTo(driverName(SslMode.DISABLE));

    for (String value : order.values()) {
      Captured given = capture(onPort(closedLocalPort(), Map.of("sslMode", value)));
      SslMode mode = Configuration.parse(given.url(), given.properties()).sslMode();
      assertThat(driverName(mode)).as(value).isEqualTo(value);
    }
    assertThat(Arrays.stream(SslMode.values()).map(MariaDbJdbcProviderTest::driverName))
        .containsExactlyInAnyOrder("disable", "trust", "verify-ca", "verify-full", "allow");
  }

  /** 드라이버 모드 이름의 소문자, _ 를 - 로 (VERIFY_CA → verify-ca). */
  private static String driverName(SslMode mode) {
    return mode.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /** P1-08b AC6 (포트): checkSettings 는 접속하지 않고 allow 와 별칭, 대소문자 변형, 목록 밖의 옵션을 옵션 이름만 밝혀 거부한다. */
  @Test
  void checkSettingsRefusesAllowAndAliasesByOptionNameWithoutConnecting() {
    JdbcDatabaseProvider port = new JdbcDatabaseProvider(provider);
    port.checkSettings(settings("db", Map.of()));
    for (String value : provider.tlsModeOrder().orElseThrow().values()) {
      port.checkSettings(settings("db", Map.of("sslMode", value)));
    }
    for (Map<String, String> refused :
        List.of(
            Map.of("sslMode", "allow"),
            Map.of("sslMode", "VERIFY_IDENTITY"),
            Map.of("sslMode", "Trust"),
            Map.of("sslmode", "trust"),
            Map.of("credentialType", "ENV"))) {
      String name = refused.keySet().iterator().next();
      assertThatThrownBy(() -> port.checkSettings(settings("db", refused)))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              failure -> {
                assertThat(failure.rejectedOption()).isEqualTo(name);
                assertThat(failure.getMessage())
                    .isEqualTo(ConnectionFailureKind.OPTION_REJECTED.message(name));
              });
    }
  }

  /** Connector/J 3.5.11 의 인증 플러그인 일곱 개. */
  private static final Set<String> DRIVER_AUTH_PLUGINS =
      Set.of(
          "mysql_native_password",
          "client_ed25519",
          "caching_sha2_password",
          "parsec",
          "mysql_clear_password",
          "dialog",
          "auth_gssapi_client");

  /**
   * P1-09 AC18 (Q4 c), cycle 2 RA1: restrictedAuth 는 실제 TLS 모드를 따른다. verify-ca 미만(옵션이 없을 때의 disable
   * 포함)은 평문 계열, caching_sha2_password(trust 에서 전체 인증이면 평문을 보낸다), GSSAPI 를 빼고, verify-ca,
   * verify-full 은 GSSAPI 만 뺀다. 공통 코드가 드라이버에 주는 속성도 같고, 드라이버의 설정 해석({@code Configuration.parse})과
   * 플러그인 선택({@code AuthenticationPluginLoader.get}: 첫 인사와 인증 전환 요청이 응답 전에 거치는 검사)이 그 목록을 그대로 따른다.
   * 막힌 플러그인은 SQLState 08004, 오류 코드 1251 이다.
   */
  @ParameterizedTest
  @CsvSource(
      nullValues = "ABSENT",
      value = {
        "ABSENT, 'mysql_native_password,client_ed25519,parsec'",
        "disable, 'mysql_native_password,client_ed25519,parsec'",
        "trust, 'mysql_native_password,client_ed25519,parsec'",
        "verify-ca, 'mysql_native_password,client_ed25519,parsec,caching_sha2_password,"
            + "mysql_clear_password,dialog'",
        "verify-full, 'mysql_native_password,client_ed25519,parsec,caching_sha2_password,"
            + "mysql_clear_password,dialog'"
      })
  void restrictedAuthFollowsTheTlsMode(String sslMode, String expected) throws Exception {
    Map<String, String> options = sslMode == null ? Map.of() : Map.of("sslMode", sslMode);

    assertThat(provider.fixedProperties(settings("db", options)))
        .as("%s", sslMode)
        .containsEntry("restrictedAuth", expected);
    Captured captured = capture(onPort(closedLocalPort(), options));
    assertThat(captured.properties().getProperty("restrictedAuth")).isEqualTo(expected);
    Configuration configuration = Configuration.parse(captured.url(), captured.properties());
    assertThat(configuration.restrictedAuth()).isEqualTo(expected);

    boolean verifying = sslMode != null && sslMode.startsWith("verify-");
    Set<String> allowed =
        verifying
            ? Set.of(
                "mysql_native_password",
                "client_ed25519",
                "caching_sha2_password",
                "parsec",
                "mysql_clear_password",
                "dialog")
            : Set.of("mysql_native_password", "client_ed25519", "parsec");
    for (String plugin : DRIVER_AUTH_PLUGINS) {
      if (allowed.contains(plugin)) {
        assertThat(AuthenticationPluginLoader.get(plugin, configuration).type())
            .as("%s 에서 %s", sslMode, plugin)
            .isEqualTo(plugin);
      } else {
        assertThatThrownBy(() -> AuthenticationPluginLoader.get(plugin, configuration))
            .as("%s 에서 %s", sslMode, plugin)
            .isInstanceOfSatisfying(
                SQLException.class,
                refused -> {
                  assertThat(refused.getSQLState()).isEqualTo("08004");
                  assertThat(refused.getErrorCode()).isEqualTo(1251);
                  assertThat(refused.getMessage()).contains("restrictedAuth");
                });
      }
    }
  }

  /** 드라이버의 플러그인이 바뀌면(드라이버를 올리면) 허용 목록을 다시 검토한다. */
  @Test
  void theDriverShipsExactlyTheReviewedAuthenticationPlugins() {
    Set<String> shipped = new HashSet<>();
    for (AuthenticationPluginFactory factory :
        ServiceLoader.load(
            AuthenticationPluginFactory.class, NonRegisteringDriver.class.getClassLoader())) {
      shipped.add(factory.type());
    }
    assertThat(shipped).isEqualTo(DRIVER_AUTH_PLUGINS);
  }

  /** 허용 값이 아닌 sslMode 에서도 fixedProperties 는 던지지 않고 좁은 목록을 준다 (거부는 공통 코드가 옵션 이름으로 한다). */
  @ParameterizedTest
  @ValueSource(strings = {"VERIFY_CA", "VERIFY_IDENTITY", "Verify-full", "allow", ""})
  void restrictedAuthForAnUnknownTlsModeValueIsTheNarrowOne(String value) {
    assertThat(provider.fixedProperties(settings("db", Map.of("sslMode", value))))
        .containsEntry("restrictedAuth", MariaDbJdbcProvider.RESTRICTED_AUTH_UNVERIFIED);
  }

  /** 공통 코드(JdbcDatabaseProvider, ConnectionProperties)가 드라이버에 주는 URL 과 속성. */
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

  /** 이 Provider 그대로, 드라이버만 CapturingDriver 로 바꾼 SPI 로 접속 테스트를 돌려 드라이버가 받을 값을 잡는다. */
  private Captured capture(ConnectionSettings settings) {
    CapturingDriver capturing = new CapturingDriver();
    JdbcProviderSpi spi = withDriver(capturing);
    ConnectionTestResult result =
        new JdbcDatabaseProvider(spi).testConnection(settings, password());
    assertThat(result.succeeded()).isFalse();
    assertThat(capturing.captured).as("드라이버의 connect 가 불렸다").isNotNull();
    return capturing.captured;
  }

  /** P1-12b T5: 조회마다 읽기 전용 트랜잭션, 제한 시간 오류 코드 1969, BIGINT UNSIGNED 와 공간 형식의 훅. */
  @Test
  void theQueryPathSpi() {
    MariaDbJdbcProvider spi = new MariaDbJdbcProvider();
    assertThat(spi.readOnlyMode())
        .isEqualTo(com.queryhub.adapter.dbprovider.ReadOnlyMode.READ_ONLY_TRANSACTION);
    // P1-12b F13 (사람의 결정 B4), P2-05 (사람의 결정 「조회마다 고정」): 조회마다 세션을 되돌리는 문장과 그 순서.
    assertThat(spi.sessionResetStatements())
        .containsExactly(
            "SET SESSION TRANSACTION READ ONLY",
            "SET SESSION sql_mode = TRIM(BOTH ',' FROM"
                + " REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE("
                + "CONCAT(',', @@SESSION.sql_mode, ','),"
                + " ',ANSI_QUOTES,', ','),"
                + " ',NO_BACKSLASH_ESCAPES,', ','),"
                + " ',ANSI,', ','),"
                + " ',ORACLE,', ','),"
                + " ',MSSQL,', ','),"
                + " ',DB2,', ','),"
                + " ',MAXDB,', ','),"
                + " ',POSTGRESQL,', ','))");
    assertThatThrownBy(() -> spi.sessionResetStatements().add("x"))
        .isInstanceOf(UnsupportedOperationException.class);
    // P1-12b F14 (사람의 결정 B5, Queen 결정): 여러 결과는 행 뒤에. 실패한 조회의 내보내기는 실행기의 규칙이다 (C2-R1).
    assertThat(spi.moreResultsCheck())
        .isEqualTo(com.queryhub.adapter.dbprovider.MoreResultsCheck.AFTER_ROWS);
    assertThat(spi.queryTimeoutVendorCodes()).containsExactly(1969);
    assertThat(spi.readOnlyViolationVendorCodes()).isEmpty();
    assertThat(spi.valueKind(java.sql.Types.BIGINT, "BIGINT UNSIGNED", 20, 0))
        .contains(com.queryhub.domain.query.ValueKind.DECIMAL);
    assertThat(spi.valueKind(java.sql.Types.BINARY, "geometry", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.UNSUPPORTED);
    assertThat(spi.valueKind(java.sql.Types.BIGINT, "BIGINT", 19, 0)).isEmpty();
    assertThat(spi.valueKind(java.sql.Types.VARCHAR, "VARCHAR", 10, 0)).isEmpty();
  }

  /**
   * P2-05: 따옴표 모드의 고정이 만드는 sql_mode 값. 문장의 글에서 바꾸기({@code ',이름,'} 을 {@code ','} 로)를 차례로 읽어 서버와 같은
   * 순서로 적용한다. 처음 값들은 mariadb:12.3 이 {@code SET sql_mode} 뒤에 돌려준 {@code @@sql_mode} 의 글이다. 서버에서의 결과는
   * 통합 시험이 본다.
   */
  @ParameterizedTest(name = "[{0}] -> [{1}]")
  @CsvSource(
      delimiter = '|',
      emptyValue = "",
      value = {
        "'' | ''",
        "ANSI_QUOTES | ''",
        "NO_BACKSLASH_ESCAPES | ''",
        "ANSI_QUOTES,NO_BACKSLASH_ESCAPES | ''",
        "ANSI_QUOTES,STRICT_TRANS_TABLES | STRICT_TRANS_TABLES",
        "ANSI_QUOTES,STRICT_TRANS_TABLES,NO_ZERO_DATE | STRICT_TRANS_TABLES,NO_ZERO_DATE",
        "REAL_AS_FLOAT,ANSI_QUOTES | REAL_AS_FLOAT",
        "NO_BACKSLASH_ESCAPES,NO_ENGINE_SUBSTITUTION | NO_ENGINE_SUBSTITUTION",
        "NO_AUTO_VALUE_ON_ZERO,NO_BACKSLASH_ESCAPES,STRICT_TRANS_TABLES"
            + " | NO_AUTO_VALUE_ON_ZERO,STRICT_TRANS_TABLES",
        "REAL_AS_FLOAT,PIPES_AS_CONCAT,ANSI_QUOTES,IGNORE_SPACE,ANSI"
            + " | REAL_AS_FLOAT,PIPES_AS_CONCAT,IGNORE_SPACE",
        "PIPES_AS_CONCAT,ANSI_QUOTES,IGNORE_SPACE,ORACLE,NO_KEY_OPTIONS,NO_TABLE_OPTIONS,"
            + "NO_FIELD_OPTIONS,NO_AUTO_CREATE_USER,SIMULTANEOUS_ASSIGNMENT"
            + " | PIPES_AS_CONCAT,IGNORE_SPACE,NO_KEY_OPTIONS,NO_TABLE_OPTIONS,"
            + "NO_FIELD_OPTIONS,NO_AUTO_CREATE_USER,SIMULTANEOUS_ASSIGNMENT",
        "ANSI_QUOTES,POSTGRESQL,ORACLE,MSSQL,DB2,MAXDB,ANSI,NO_BACKSLASH_ESCAPES | ''",
        "STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION"
            + " | STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,"
            + "NO_ENGINE_SUBSTITUTION"
      })
  void theQuoteModePinRemovesOnlyTheQuoteModes(String before, String after) {
    java.util.regex.Matcher replacement =
        java.util.regex.Pattern.compile(", '(,[A-Z0-9_]+,)', ','\\)")
            .matcher(MariaDbJdbcProvider.QUOTE_MODE_PIN);
    String modes = "," + before + ",";
    int replacements = 0;
    while (replacement.find()) {
      modes = modes.replace(replacement.group(1), ",");
      replacements++;
    }
    assertThat(replacements).isEqualTo(MariaDbJdbcProvider.QUOTE_SQL_MODES.size());
    assertThat(modes.replaceAll("^,+|,+$", "")).isEqualTo(after);
  }

  /** P2-05: 고정 문장은 바꾸기 전의 어느 sql_mode 에서도 같은 뜻으로 읽히는 글만 쓴다. */
  @Test
  void theQuoteModePinReadsTheSameUnderEverySqlMode() {
    assertThat(MariaDbJdbcProvider.QUOTE_MODE_PIN)
        .as("ANSI_QUOTES, NO_BACKSLASH_ESCAPES, PIPES_AS_CONCAT, EMPTY_STRING_IS_NULL")
        .doesNotContain("\"", "\\", "||", "''", ";", "?");
  }

  /**
   * P1-12c AC13: 쓰기 권한 확인 쿼리는 Provider 의 고정 상수다. 설정 값(호스트, 포트, 데이터베이스, 사용자, 옵션)이 들어가지 않고, 문장
   * 하나(세미콜론 없음)의 SELECT 다.
   */
  @Test
  void theWritePrivilegeQueryIsAFixedConstantWithoutSettingsValues() {
    MariaDbJdbcProvider provider = new MariaDbJdbcProvider();
    ConnectionSettings marker =
        new ConnectionSettings(
            DatabaseType.MARIADB,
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
        .isSameAs(MariaDbJdbcProvider.WRITE_PRIVILEGE_QUERY)
        .isSameAs(new MariaDbJdbcProvider().writePrivilegeQuery())
        .startsWith("SELECT ")
        .endsWith("AS n) d")
        .doesNotContain(";")
        .doesNotContain(marker.host(), "4567", marker.databaseName(), marker.username());
    assertThat(query)
        .contains(
            "information_schema.USER_PRIVILEGES",
            "information_schema.SCHEMA_PRIVILEGES",
            "information_schema.TABLE_PRIVILEGES",
            "information_schema.COLUMN_PRIVILEGES",
            "CURRENT_USER()",
            "information_schema.APPLICABLE_ROLES",
            // 역할의 권한 행은 보이지 않는다 (관찰): 직접 쓰기 권한이 없고 쓸 수 있는 역할(켜지 않은 역할 포함, cycle 2 의 B-R1)이
            // 있으면 -1 (PRIVILEGE_CHECK_FAILED).
            "WHEN EXISTS (SELECT 1 FROM information_schema.APPLICABLE_ROLES WHERE ROLE_NAME IS NOT NULL)"
                + " THEN -1 ELSE 0 END AS write_privileges");
    // B-R1: 켜진 역할만 보는 ENABLED_ROLES 는 더 쓰지 않는다.
    assertThat(query).doesNotContain("ENABLED_ROLES");
    // cycle 2 (A-R1, Queen 의 C1 범위): 서버 파일 쓰기(FILE)를 센다.
    assertThat(MariaDbJdbcProvider.WRITE_PRIVILEGE_TYPES).contains("FILE");
    assertThat(query).contains("'FILE'");
    for (String type : MariaDbJdbcProvider.WRITE_PRIVILEGE_TYPES) {
      assertThat(query).contains("'" + type + "'");
    }
    // C1: EXECUTE 와 임시 표 권한은 세지 않는다. SELECT 도 아니다.
    assertThat(query)
        .doesNotContain("'EXECUTE'", "'CREATE TEMPORARY TABLES'", "'SELECT'", "'USAGE'");
  }
}
