package com.queryhub.adapter.dbprovider.provider.postgresql;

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
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.PGProperty;
import org.postgresql.core.AuthMethod;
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
            entry("sslkey", ""),
            entry("requireAuth", "!password,!gss,!sspi"));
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

  /**
   * P1-12a AC6 (F8 amended, BACKLOG P107-5, 사람의 결정 Q7 「30초·상한 300초 (권장)」): 풀 연결은 접속 제한 시간(2 초, 7 초,
   * 120 초)과 모든 TLS 모드에서 접속 테스트와 같은 URL 과 속성으로 로그인한다. socketTimeout 은 접속 제한 시간이라 응답 없는 서버에서 로그인이 그
   * 시간에 끝난다. 330 초 읽기 제한은 속성 어디에도 없고, 로그인 바로 뒤 공통 코드가 드라이버 연결에 setNetworkTimeout(330000) 으로 준다 (그
   * 연결의 첫 호출, HikariCP 의 호출보다 먼저). pgjdbc 의 속성 해석({@code PGProperty})도 socketTimeout 을 접속 제한
   * 시간(초)으로 읽는다.
   */
  @ParameterizedTest
  @ValueSource(ints = {2, 7, 120})
  void aPoolConnectionLogsInWithTheConnectionTestPropertiesThenGetsThePoolReadTimeout(int seconds)
      throws Exception {
    String connectSeconds = Integer.toString(seconds);
    for (String mode :
        new String[] {null, "disable", "allow", "prefer", "require", "verify-ca", "verify-full"}) {
      Map<String, String> options = mode == null ? Map.of() : Map.of("sslmode", mode);
      ConnectionSettings given = settings("db", Duration.ofSeconds(seconds), options);
      Captured connectionTest = capture(given);
      PoolLogin pool = poolLogin(given);

      assertThat(pool.captured()).as("%s", mode).isEqualTo(connectionTest);
      assertThat(pool.calls().get(0)).as("%s", mode).isEqualTo("setNetworkTimeout=330000");
      assertThat(connectionTest.properties())
          .containsEntry("socketTimeout", connectSeconds)
          .containsEntry("connectTimeout", connectSeconds)
          .containsEntry("loginTimeout", Integer.toString(seconds + 3))
          .doesNotContainValue("330");
      assertThat(PGProperty.SOCKET_TIMEOUT.getInt(connectionTest.properties())).isEqualTo(seconds);
    }
    assertThat(PGProperty.SOCKET_TIMEOUT.getName()).isEqualTo("socketTimeout");
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT.toMillis()).isEqualTo(330_000L);
    // P1-12a AC10: 이 Provider 는 생성자의 모양 검사를 통과한다.
    assertThat(new JdbcDatabaseProvider(provider).type()).isEqualTo(DatabaseType.POSTGRESQL);
    new HikariConnectionPools(List.of(provider)).closeAll();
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
        "sslMode",
        "requireAuth",
        "requireauth",
        "REQUIREAUTH",
        "RequireAuth"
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

  /**
   * P1-09 AC18 (Q4 c): requireAuth 는 실제 TLS 모드를 따른다. verify-ca 미만(옵션이 없을 때의 prefer 포함)은 평문 비밀번호와
   * GSS/SSPI 를 막고, verify-ca, verify-full 은 GSS/SSPI 만 막는다. 공통 코드가 드라이버에 주는 속성도 같고, pgjdbc 42.7.14
   * 가 그 값을 읽은 결과(허용되는 방식 집합)도 고정한다.
   */
  @ParameterizedTest
  @CsvSource(
      nullValues = "ABSENT",
      value = {
        "ABSENT, '!password,!gss,!sspi'",
        "disable, '!password,!gss,!sspi'",
        "allow, '!password,!gss,!sspi'",
        "prefer, '!password,!gss,!sspi'",
        "require, '!password,!gss,!sspi'",
        "verify-ca, '!gss,!sspi'",
        "verify-full, '!gss,!sspi'"
      })
  void requireAuthFollowsTheTlsMode(String sslmode, String expected) throws Exception {
    Map<String, String> options = sslmode == null ? Map.of() : Map.of("sslmode", sslmode);

    assertThat(provider.fixedProperties(settings("db", options)))
        .as("%s", sslmode)
        .containsEntry("requireAuth", expected);
    Captured captured = capture(onPort(closedLocalPort(), options));
    assertThat(captured.properties().getProperty("requireAuth")).isEqualTo(expected);

    EnumSet<AuthMethod> allowed =
        AuthMethod.parseRequireAuth(PGProperty.REQUIRE_AUTH.getOrDefault(captured.properties()));
    boolean verifying = sslmode != null && sslmode.startsWith("verify-");
    if (verifying) {
      assertThat(allowed)
          .containsExactlyInAnyOrder(
              AuthMethod.NONE, AuthMethod.PASSWORD, AuthMethod.MD5, AuthMethod.SCRAM_SHA_256);
    } else {
      assertThat(allowed)
          .containsExactlyInAnyOrder(AuthMethod.NONE, AuthMethod.MD5, AuthMethod.SCRAM_SHA_256);
    }
    assertThat(allowed).doesNotContain(AuthMethod.GSS, AuthMethod.SSPI);
    assertThat(EnumSet.allOf(AuthMethod.class))
        .as("pgjdbc 의 인증 방식이 늘면 이 규칙을 다시 본다")
        .containsExactlyInAnyOrder(
            AuthMethod.NONE,
            AuthMethod.PASSWORD,
            AuthMethod.MD5,
            AuthMethod.GSS,
            AuthMethod.SSPI,
            AuthMethod.SCRAM_SHA_256);
  }

  /** 허용 값이 아닌 sslmode 에서도 fixedProperties 는 던지지 않고 좁은 값을 준다 (거부는 공통 코드가 옵션 이름으로 한다). */
  @ParameterizedTest
  @ValueSource(strings = {"VERIFY-FULL", "verify_ca", "Verify-ca", ""})
  void requireAuthForAnUnknownTlsModeValueIsTheNarrowOne(String value) {
    assertThat(provider.fixedProperties(settings("db", Map.of("sslmode", value))))
        .containsEntry("requireAuth", PostgreSqlJdbcProvider.REQUIRE_AUTH_UNVERIFIED);
  }

  /**
   * P1-09 AC18: 평문 비밀번호를 요구하는 가짜 서버(로컬 소켓, AuthenticationCleartextPassword)에 서버를 검증하지 않는 모드로 접속하면
   * 드라이버는 비밀번호 바이트를 보내지 않고 실패한다. 서버는 SSLRequest 에 'N' 으로 답하고, 시작 메시지에 평문 요청을 보낸 뒤 클라이언트가 보낸 바이트를 모두
   * 남긴다.
   */
  @ParameterizedTest
  @ValueSource(strings = {"ABSENT", "disable", "allow", "prefer"})
  void cleartextPasswordRequestIsRefusedBeforeThePasswordIsSent(String sslmode) throws Exception {
    String secret = "qh-ac18-" + UUID.randomUUID();
    Map<String, String> options = sslmode.equals("ABSENT") ? Map.of() : Map.of("sslmode", sslmode);
    ConnectionTestResult result;
    CleartextPasswordServer server = new CleartextPasswordServer();
    try (server) {
      result =
          new JdbcDatabaseProvider(provider)
              .testConnection(
                  onPort(server.port(), options), ConnectionPassword.of(secret.toCharArray()));
    }

    assertThat(result.succeeded()).isFalse();
    assertThat(result.failureKind()).as("%s", result).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(result.toString()).doesNotContain(secret);
    assertThat(server.authenticationRequests()).as("평문 요청까지 갔다").isPositive();
    assertThat(server.startupUsers()).allMatch("reader"::equals);
    assertThat(server.messagesAfterTheRequest())
        .as("요청 뒤에 클라이언트가 보낸 메시지 형식 (p 는 PasswordMessage)")
        .noneMatch(type -> type == 'p');
    assertNoSecretIn(server.received(), secret);
  }

  /**
   * AC18 대조: requireAuth 없이 드라이버를 그대로 쓰면 같은 가짜 서버가 PasswordMessage 와 그 안의 비밀번호 바이트를 받는다. 위 시험의 검사가
   * 비밀번호를 볼 수 있다는 것을 보인다.
   */
  @Test
  void withoutRequireAuthTheDriverSendsTheCleartextPassword() throws Exception {
    String secret = "qh-ac18-control-" + UUID.randomUUID();
    CleartextPasswordServer server = new CleartextPasswordServer();
    try (server) {
      Properties properties = new Properties();
      properties.setProperty("user", "reader");
      properties.setProperty("password", secret);
      properties.setProperty("sslmode", "disable");
      properties.setProperty("connectTimeout", "5");
      properties.setProperty("socketTimeout", "5");
      assertThatThrownBy(
              () ->
                  new org.postgresql.Driver()
                      .connect(
                          "jdbc:postgresql://127.0.0.1:" + server.port() + "/app_db", properties))
          .isInstanceOf(SQLException.class);
    }

    assertThat(server.authenticationRequests()).isEqualTo(1);
    assertThat(server.messagesAfterTheRequest()).containsExactly((int) 'p');
    assertThat(contains(server.received(), secret.getBytes(StandardCharsets.UTF_8))).isTrue();
  }

  private static void assertNoSecretIn(byte[] received, String secret) {
    assertThat(received.length).as("가짜 서버가 시작 메시지를 받았다").isPositive();
    assertThat(contains(received, secret.getBytes(StandardCharsets.UTF_8)))
        .as("가짜 서버가 받은 바이트 (16진수 %s)", HexFormat.of().formatHex(received))
        .isFalse();
  }

  private static boolean contains(byte[] haystack, byte[] needle) {
    outer:
    for (int i = 0; i + needle.length <= haystack.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          continue outer;
        }
      }
      return true;
    }
    return false;
  }

  /**
   * PostgreSQL 프로토콜 3 의 처음만 흉내 내는 로컬 서버. 연결마다 SSLRequest/GSSENCRequest 에 'N' 으로 답하고, 시작 메시지를 받으면
   * AuthenticationCleartextPassword (R, 길이 8, 코드 3)를 보낸 뒤 클라이언트의 다음 메시지 하나(또는 연결 끝)까지 읽고 끊는다. 받은
   * 바이트는 모두 남긴다.
   */
  private static final class CleartextPasswordServer implements AutoCloseable {
    private static final int SSL_REQUEST = 80877103;
    private static final int GSSENC_REQUEST = 80877104;

    private final ServerSocket socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();
    private final List<String> startupUsers = new CopyOnWriteArrayList<>();
    private final List<Integer> messagesAfterTheRequest = new CopyOnWriteArrayList<>();
    private volatile int authenticationRequests;
    private final Thread acceptor = new Thread(this::serve, "fake-pg-cleartext");

    CleartextPasswordServer() throws IOException {
      acceptor.setDaemon(true);
      acceptor.start();
    }

    int port() {
      return socket.getLocalPort();
    }

    int authenticationRequests() {
      return authenticationRequests;
    }

    List<String> startupUsers() {
      return startupUsers;
    }

    List<Integer> messagesAfterTheRequest() {
      return messagesAfterTheRequest;
    }

    byte[] received() {
      synchronized (received) {
        return received.toByteArray();
      }
    }

    private void serve() {
      while (!socket.isClosed()) {
        try (Socket client = socket.accept()) {
          client.setSoTimeout(5_000);
          handle(client);
        } catch (IOException endOfConnectionOrServer) {
          // 다음 연결을 기다리거나, 서버가 닫혔으면 끝난다.
        }
      }
    }

    private void handle(Socket client) throws IOException {
      DataInputStream in = new DataInputStream(new Recording(client.getInputStream()));
      OutputStream out = client.getOutputStream();
      while (true) {
        int length = in.readInt();
        int code = in.readInt();
        if (length == 8 && (code == SSL_REQUEST || code == GSSENC_REQUEST)) {
          out.write('N');
          out.flush();
          continue;
        }
        byte[] parameters = new byte[length - 8];
        in.readFully(parameters);
        startupUsers.add(startupParameter(parameters, "user"));
        break;
      }
      out.write(new byte[] {'R', 0, 0, 0, 8, 0, 0, 0, 3});
      out.flush();
      authenticationRequests++;
      try {
        int type = in.read();
        if (type < 0) {
          return;
        }
        messagesAfterTheRequest.add(type);
        int length = in.readInt();
        in.readFully(new byte[Math.max(0, length - 4)]);
      } catch (EOFException | SocketTimeoutException ended) {
        // 클라이언트가 끊었거나 더 보내지 않았다.
      }
    }

    private static String startupParameter(byte[] parameters, String name) {
      String[] parts = new String(parameters, StandardCharsets.UTF_8).split("\0");
      for (int i = 0; i + 1 < parts.length; i += 2) {
        if (parts[i].equals(name)) {
          return parts[i + 1];
        }
      }
      return null;
    }

    @Override
    public void close() throws IOException {
      socket.close();
      try {
        acceptor.join(10_000);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("가짜 서버 스레드를 기다리다 끊겼다", interrupted);
      }
      assertThat(acceptor.isAlive()).as("가짜 서버 스레드가 끝났다").isFalse();
    }

    /** 읽은 바이트를 모두 received 에 남기는 입력. */
    private final class Recording extends FilterInputStream {
      Recording(InputStream in) {
        super(in);
      }

      @Override
      public int read() throws IOException {
        int value = super.read();
        if (value >= 0) {
          synchronized (received) {
            received.write(value);
          }
        }
        return value;
      }

      @Override
      public int read(byte[] buffer, int offset, int length) throws IOException {
        int count = super.read(buffer, offset, length);
        if (count > 0) {
          synchronized (received) {
            received.write(buffer, offset, count);
          }
        }
        return count;
      }
    }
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

  /** P1-12b T5: 조회마다 읽기 전용 트랜잭션 (SQLState 로 분류하므로 오류 코드 없음), 형식 이름 훅. */
  @Test
  void theQueryPathSpi() {
    PostgreSqlJdbcProvider spi = new PostgreSqlJdbcProvider();
    assertThat(spi.readOnlyMode())
        .isEqualTo(com.queryhub.adapter.dbprovider.ReadOnlyMode.READ_ONLY_TRANSACTION);
    // P1-12b F13 (사람의 결정 B4), P2-05 (사람의 결정 「조회마다 고정」): 조회마다 세션을 되돌리는 문장.
    assertThat(spi.sessionResetStatements())
        .containsExactly("SET standard_conforming_strings = on");
    assertThatThrownBy(() -> spi.sessionResetStatements().add("x"))
        .isInstanceOf(UnsupportedOperationException.class);
    // P1-12b F14 (사람의 결정 B5): 여러 결과는 행 전에 (SPI 기본). 실패한 조회의 내보내기는 실행기의 규칙이다 (C2-R1).
    assertThat(spi.moreResultsCheck())
        .isEqualTo(com.queryhub.adapter.dbprovider.MoreResultsCheck.BEFORE_ROWS);
    assertThat(spi.queryTimeoutVendorCodes()).isEmpty();
    assertThat(spi.readOnlyViolationVendorCodes()).isEmpty();
    for (String name : new String[] {"uuid", "json", "jsonb", "interval", "inet", "cidr"}) {
      assertThat(spi.valueKind(java.sql.Types.OTHER, name, 0, 0))
          .as(name)
          .contains(com.queryhub.domain.query.ValueKind.TEXT);
    }
    assertThat(spi.valueKind(java.sql.Types.TIME, "timetz", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TIME_TZ);
    assertThat(spi.valueKind(java.sql.Types.TIMESTAMP, "timestamptz", 0, 0))
        .contains(com.queryhub.domain.query.ValueKind.TIMESTAMP_TZ);
    assertThat(spi.valueKind(java.sql.Types.BIT, "bool", 1, 0))
        .contains(com.queryhub.domain.query.ValueKind.BOOL);
    assertThat(spi.valueKind(java.sql.Types.ARRAY, "_int4", 0, 0)).isEmpty();
    assertThat(spi.valueKind(java.sql.Types.OTHER, "UUID", 0, 0)).as("대소문자 구분").isEmpty();
  }

  /**
   * P1-12c AC13: 쓰기 권한 확인 쿼리는 Provider 의 고정 상수다. 설정 값(호스트, 포트, 데이터베이스, 사용자, 옵션)이 들어가지 않고, 문장
   * 하나(세미콜론 없음)의 SELECT 다.
   */
  @Test
  void theWritePrivilegeQueryIsAFixedConstantWithoutSettingsValues() {
    PostgreSqlJdbcProvider provider = new PostgreSqlJdbcProvider();
    ConnectionSettings marker =
        new ConnectionSettings(
            DatabaseType.POSTGRESQL,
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
        .isSameAs(PostgreSqlJdbcProvider.WRITE_PRIVILEGE_QUERY)
        .isSameAs(new PostgreSqlJdbcProvider().writePrivilegeQuery())
        .startsWith("SELECT ")
        .endsWith("AS write_privileges")
        .doesNotContain(";")
        .doesNotContain(marker.host(), "4567", marker.databaseName(), marker.username());
    assertThat(query)
        .contains(
            "rolsuper",
            "rolcreaterole",
            "rolcreatedb",
            "has_database_privilege(current_database(), 'CREATE')",
            "has_schema_privilege(n.oid, 'CREATE')",
            "has_table_privilege(c.oid, 'INSERT, UPDATE, DELETE, TRUNCATE, TRIGGER')",
            "has_any_column_privilege(c.oid, 'INSERT, UPDATE')",
            "'pg_catalog', 'information_schema', 'pg_toast'");
    // C1: TEMP(임시 표)와 EXECUTE, USAGE 는 세지 않는다. 서버 프로그램·파일 역할은 'USAGE' 가 아닌 'MEMBER' 로 보므로 이 줄은
    // cycle 2 에도 그대로다 (A-R1, 아래).
    assertThat(query).doesNotContain("'TEMP'", "'TEMPORARY'", "EXECUTE", "USAGE");
  }

  /**
   * P1-12c cycle 2 (A-R1, Queen 의 C1 범위): 서버 프로그램 실행(pg_execute_server_program)과 서버 파일 쓰기
   * (pg_write_server_files) 역할의 멤버십을 'MEMBER' 로 센다 (상속하는 멤버와 SET ROLE 로만 쓸 수 있는 멤버 모두). 'USAGE' 나
   * 'SET' 로 보지 않고, 읽기인 pg_read_server_files 는 세지 않는다.
   */
  @Test
  void theWritePrivilegeQueryCountsServerProgramAndServerFileRoleMembership() {
    String query = new PostgreSqlJdbcProvider().writePrivilegeQuery();

    assertThat(query)
        .contains(
            "+ CASE WHEN pg_has_role(current_user, 'pg_execute_server_program', 'MEMBER')"
                + " THEN 1 ELSE 0 END",
            "+ CASE WHEN pg_has_role(current_user, 'pg_write_server_files', 'MEMBER')"
                + " THEN 1 ELSE 0 END")
        .doesNotContain("'USAGE'", "'SET'", "pg_read_server_files");
  }
}
