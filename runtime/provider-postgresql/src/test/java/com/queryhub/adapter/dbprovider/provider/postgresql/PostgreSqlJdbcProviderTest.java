package com.queryhub.adapter.dbprovider.provider.postgresql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.TlsModeOrder;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.jdbc.SslMode;

/** P1-07 AC17: PostgreSQL Provider 의 URL, 고정 속성, 옵션 허용 목록, 오류 분류. 네트워크는 닫힌 로컬 포트만 쓴다. */
class PostgreSqlJdbcProviderTest {

  private static final String PASSWORD = "unit-throwaway-3b8e";

  private final PostgreSqlJdbcProvider provider = new PostgreSqlJdbcProvider();

  private static ConnectionSettings settings(
      String host, Duration timeout, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.POSTGRESQL, host, 5432, "app_db", "reader", timeout, 2, options);
  }

  private static ConnectionSettings settings(String host, Map<String, String> options) {
    return settings(host, Duration.ofSeconds(5), options);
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
        .isEqualTo("jdbc:postgresql://db.example.org:5432/app_db");
    assertThat(provider.jdbcUrl(settings("198.51.100.7", Map.of())))
        .isEqualTo("jdbc:postgresql://198.51.100.7:5432/app_db");
    assertThat(provider.jdbcUrl(settings("fe80::1", Map.of())))
        .isEqualTo("jdbc:postgresql://[fe80::1]:5432/app_db");
    assertThat(provider.jdbcUrl(settings("db", Map.of("sslmode", "require"))))
        .isEqualTo("jdbc:postgresql://db:5432/app_db");
    assertThat(provider.driver()).isInstanceOf(org.postgresql.Driver.class);
    assertThat(provider.type()).isEqualTo(DatabaseType.POSTGRESQL);
    assertThat(provider.validationQuery()).isEqualTo("SELECT 1");
  }

  @Test
  void fixedPropertiesSetTimeoutsInSecondsAndReadOnlyModeAlways() {
    assertThat(provider.fixedProperties(settings("db", Map.of())))
        .containsExactly(
            entry("connectTimeout", "5"),
            entry("socketTimeout", "5"),
            entry("loginTimeout", "8"),
            entry("readOnlyMode", "always"),
            entry("sslcert", ""),
            entry("sslkey", ""));
    // 초 단위 올림: 1.2 초는 2 초다.
    assertThat(provider.fixedProperties(settings("db", Duration.ofMillis(1200), Map.of())))
        .containsEntry("connectTimeout", "2")
        .containsEntry("socketTimeout", "2")
        .containsEntry("loginTimeout", "5");
    // loginTimeout 은 공통 제한 시간(접속 제한 시간 + 여유)보다 늦다.
    assertThat(Duration.ofSeconds(8))
        .isGreaterThan(Duration.ofSeconds(5).plus(JdbcDatabaseProvider.DEADLINE_MARGIN));
    assertThat(provider.allowedOptions()).containsOnlyKeys("sslmode");
    assertThat(provider.allowedOptions().get("sslmode"))
        .containsExactlyInAnyOrder(
            "disable", "allow", "prefer", "require", "verify-ca", "verify-full");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "socketFactory",
        "socketFactoryArg",
        "sslfactory",
        "sslFactory",
        "loggerFile",
        "loggerLevel",
        "authenticationPluginClassName",
        "service",
        "allowLocalInfile",
        "credentialType",
        "sessionVariables",
        "sslpassword",
        "sslcert",
        "SSLCERT",
        "sslkey",
        "SslKey",
        "sslrootcert",
        "options",
        "readOnlyMode",
        "READONLYMODE",
        "loginTimeout",
        "socketTimeout",
        "connectTimeout",
        "password",
        "USER",
        "sslMode"
      })
  void optionsOutsideTheAllowListAreRefusedByNameBeforeAnyConnection(String option)
      throws IOException {
    // 닫힌 로컬 포트: 허용 목록 검사가 망가져도 시험이 실제 서비스에 접속하지 않는다.
    int closedPort = closedLocalPort();
    String value = "option-value-marker-31";
    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider)
            .testConnection(onPort(closedPort, Map.of(option, value)), password());

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.message()).contains(option).doesNotContain(value);

    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("p1");
      assertThatThrownBy(
              () -> pools.open(id, onPort(closedPort, Map.of(option, value)), password()))
          .isInstanceOf(InvalidConnectionSettingsException.class)
          .hasMessageContaining(option)
          .hasMessageNotContaining(value);
      assertThat(pools.isOpen(id)).isFalse();
    }
  }

  /** P1-08a A-AC3: sslmode 의 허용 값은 모두 받는다 (닫힌 로컬 포트라 연결 불가). 풀은 열 때 접속하지 않는다. */
  @ParameterizedTest
  @ValueSource(strings = {"disable", "allow", "prefer", "require", "verify-ca", "verify-full"})
  void everyAllowedTlsModeValueIsAccepted(String value) throws IOException {
    int closedPort = closedLocalPort();
    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider)
            .testConnection(onPort(closedPort, Map.of("sslmode", value)), password());

    assertThat(result.failureKind()).as(value).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("p-accepted");
      pools.open(id, onPort(closedPort, Map.of("sslmode", value)), password());
      assertThat(pools.isOpen(id)).isTrue();
    }
  }

  /**
   * P1-08a A-AC3: 허용 값이 아닌 sslmode (오타, 대소문자 변형, 드라이버가 받아 주는 별칭)은 옵션 이름만 밝혀 거부된다. 결과와 예외의 메시지는 고정
   * 문구 그대로라서 값이 없다.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "requir",
        "REQUIRE",
        "Prefer",
        "Disable",
        "VERIFY-FULL",
        "verify_full",
        "require ",
        ""
      })
  void otherTlsModeValuesAreRefusedByOptionNameOnly(String value) throws IOException {
    int closedPort = closedLocalPort();
    String expected = ConnectionFailureKind.OPTION_REJECTED.message("sslmode");
    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider)
            .testConnection(onPort(closedPort, Map.of("sslmode", value)), password());

    assertThat(result.failureKind()).as(value).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.rejectedOption()).isEqualTo("sslmode");
    assertThat(result.message()).isEqualTo(expected);
    assertThat(result.productName()).isNull();
    assertThat(result.productVersion()).isNull();

    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(provider))) {
      ConnectionId id = new ConnectionId("p-refused");
      assertThatThrownBy(
              () -> pools.open(id, onPort(closedPort, Map.of("sslmode", value)), password()))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              refused -> {
                assertThat(refused.getMessage()).isEqualTo(expected);
                assertThat(refused.rejectedOption()).isEqualTo("sslmode");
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
            DatabaseType.POSTGRESQL,
            "127.0.0.1",
            closedPort,
            "app_db",
            "reader",
            Duration.ofSeconds(3),
            1,
            Map.of("sslmode", "disable"));

    ConnectionTestResult result =
        new JdbcDatabaseProvider(provider).testConnection(closed, password());

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(result.toString()).doesNotContain(PASSWORD);
  }

  @Test
  void classificationUsesTheStandardSqlStates() {
    assertThat(provider.classify(new SQLException("database does not exist", "3D000")))
        .isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
    assertThat(provider.classify(new SQLException("password authentication failed", "28P01")))
        .isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(
            provider.classify(
                new SQLException("refused", "08001", new java.net.ConnectException())))
        .isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(
            provider.classify(
                new SQLException("timed out", "08001", new java.net.SocketTimeoutException())))
        .isEqualTo(ConnectionFailureKind.TIMEOUT);
  }

  /**
   * P1-08b AC9 (a): TLS 모드 순서는 sslmode, disable 부터 verify-full 까지, 기본값 prefer. 허용 값은 같은 목록에서 나온다.
   */
  @Test
  void tlsModeOrderIsSslmodeFromDisableToVerifyFullWithDefaultPrefer() {
    TlsModeOrder order = provider.tlsModeOrder().orElseThrow();

    assertThat(order.optionName()).isEqualTo("sslmode");
    assertThat(order.values())
        .containsExactly("disable", "allow", "prefer", "require", "verify-ca", "verify-full");
    assertThat(order.defaultValue()).isEqualTo("prefer");
    assertThat(Set.copyOf(order.values())).isEqualTo(provider.allowedOptions().get("sslmode"));
    assertThat(PostgreSqlJdbcProvider.SSL_MODES)
        .isSameAs(
            provider.allowedOptions().get(PostgreSqlJdbcProvider.TLS_MODE_ORDER.optionName()));
    // 공통 코드의 생성자 검사를 통과하고, 포트는 같은 순서를 준다.
    assertThat(new JdbcDatabaseProvider(provider).tlsModeOrder()).contains(order);
  }

  /**
   * P1-08b AC9 (a) 드라이버 고정 (pgjdbc 42.7.14): 옵션 없는 설정에서 공통 코드가 만든 속성으로 {@code SslMode.of} 는 PREFER
   * (순서의 기본값)이고, 목록의 값은 같은 이름의 드라이버 모드가 되며 그 순번(ordinal)은 목록 순서대로 커진다. 드라이버의 모드는 목록과 정확히 같다.
   */
  @Test
  void theOrderIsPinnedToTheDriverSslModeAndItsDefault() throws Exception {
    TlsModeOrder order = provider.tlsModeOrder().orElseThrow();

    Captured none = capture(onPort(closedLocalPort(), Map.of()));
    assertThat(none.properties()).doesNotContainKeys("ssl", "sslmode");
    assertThat(SslMode.of(none.properties())).isEqualTo(SslMode.PREFER);
    assertThat(SslMode.of(none.properties()).value).isEqualTo(order.defaultValue());

    int previous = -1;
    for (String value : order.values()) {
      Captured given = capture(onPort(closedLocalPort(), Map.of("sslmode", value)));
      SslMode mode = SslMode.of(given.properties());
      assertThat(mode.value).as(value).isEqualTo(value);
      assertThat(mode.ordinal()).as(value).isGreaterThan(previous);
      previous = mode.ordinal();
    }
    assertThat(Arrays.stream(SslMode.values()).map(mode -> mode.value))
        .containsExactlyElementsOf(order.values());
  }

  /**
   * P1-08b AC6 (포트): checkSettings 는 접속하지 않고 허용 값이 아닌 sslmode(PREFER 등)와 목록 밖의 옵션을 옵션 이름만 밝혀 거부한다.
   */
  @Test
  void checkSettingsRefusesOtherValuesByOptionNameWithoutConnecting() {
    JdbcDatabaseProvider port = new JdbcDatabaseProvider(provider);
    port.checkSettings(settings("db", Map.of()));
    for (String value : provider.tlsModeOrder().orElseThrow().values()) {
      port.checkSettings(settings("db", Map.of("sslmode", value)));
    }
    for (Map<String, String> refused :
        List.of(
            Map.of("sslmode", "PREFER"),
            Map.of("sslmode", "verify_full"),
            Map.of("sslMode", "require"),
            Map.of("ssl", "true"))) {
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

  /** 공통 코드(JdbcDatabaseProvider, ConnectionProperties)가 드라이버에 주는 URL 과 속성. */
  private record Captured(String url, Properties properties) {}

  /** connect 가 받은 URL 과 속성의 사본을 남기고 접속하지 않는 Driver. */
  private static final class CapturingDriver implements Driver {
    private volatile Captured captured;

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
      Properties copy = new Properties();
      copy.putAll(info);
      captured = new Captured(url, copy);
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

  /** 이 Provider 그대로, 드라이버만 CapturingDriver 로 바꾼 SPI 로 접속 테스트를 돌려 드라이버가 받을 값을 잡는다. */
  private Captured capture(ConnectionSettings settings) {
    CapturingDriver capturing = new CapturingDriver();
    JdbcProviderSpi spi =
        new JdbcProviderSpi() {
          @Override
          public DatabaseType type() {
            return provider.type();
          }

          @Override
          public Driver driver() {
            return capturing;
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
        };
    ConnectionTestResult result =
        new JdbcDatabaseProvider(spi).testConnection(settings, password());
    assertThat(result.succeeded()).isFalse();
    assertThat(capturing.captured).as("드라이버의 connect 가 불렸다").isNotNull();
    return capturing.captured;
  }
}
