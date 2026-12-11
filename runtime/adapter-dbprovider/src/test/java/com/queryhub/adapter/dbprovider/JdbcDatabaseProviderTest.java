package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import ch.qos.logback.classic.Level;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.ConnectionTestWarning;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.InvalidConnectionSettingsException.ProviderFieldRule;
import com.queryhub.domain.connection.TlsModeOrder;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** AC12: Driver.connect 경로, 옵션 허용 목록, 고정 속성, 비밀번호 없는 결과·예외·로그, 하드 제한 시간. */
class JdbcDatabaseProviderTest {

  static final String SECRET = "s3cr3t-P4ssw0rd";

  static ConnectionSettings settings(String host, Duration timeout, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.POSTGRESQL, host, 5432, "app", "app_user", timeout, 3, options);
  }

  static ConnectionSettings settings(Map<String, String> options) {
    return settings("db.example.com", Duration.ofSeconds(5), options);
  }

  /** provider-postgresql 의 sslmode 허용 값 (이 모듈은 provider 를 보지 않으므로 같은 값을 둔다). */
  static final Set<String> PG_SSL_MODES =
      Set.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full");

  /** provider-mariadb 의 sslMode 허용 값. */
  static final Set<String> MARIADB_SSL_MODES =
      Set.of("disable", "trust", "verify-ca", "verify-full");

  static ConnectionPassword password() {
    return ConnectionPassword.of(SECRET.toCharArray());
  }

  @Test
  void connectsThroughTheProviderDriverWithTheUrlBuiltFromFields() {
    FakeDriver driver = new FakeDriver();
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));
    ConnectionPassword password = password();

    ConnectionTestResult result =
        provider.testConnection(settings(Map.of("sslMode", "require")), password);

    assertThat(result.succeeded()).as(result.message()).isTrue();
    assertThat(result.productName()).isEqualTo("FakeDB");
    assertThat(result.productVersion()).isEqualTo("1.2.3");
    assertThat(provider.type()).isEqualTo(DatabaseType.POSTGRESQL);
    // FakeDriver 는 DriverManager 에 없다: DriverManager 를 썼다면 "No suitable driver" 로 실패했다.
    assertThat(DriverManager.drivers()).noneMatch(FakeDriver.class::isInstance);
    assertThat(driver.connects).hasValue(1);
    assertThat(driver.seenUrls).containsExactly("jdbc:fake://db.example.com:5432/app");
    Properties seen = driver.seenProperties.get(0);
    assertThat(seen)
        .containsEntry("user", "app_user")
        .containsEntry("password", SECRET)
        .containsEntry("sslMode", "require")
        .containsEntry("connectTimeout", "5000")
        .containsEntry("allowLocalInfile", "false")
        .hasSize(5);
    FakeDriver.FakeConnection connection = driver.connections.get(0);
    // P1-12c F17: 확인 쿼리 다음에 같은 연결에서 쓰기 권한 확인 쿼리 (FakeDriver 의 기본 답 0: 경고 없음).
    assertThat(connection.executed)
        .containsExactly("SELECT 1", FakeProviderSpi.WRITE_PRIVILEGE_QUERY);
    assertThat(result.warnings()).isEmpty();
    assertThat(connection.closed).isTrue();
    // 호출한 쪽의 비밀번호는 그대로다 (Provider 는 사본을 쓰고 지운다).
    assertThat(new String(password.copyChars())).isEqualTo(SECRET);
  }

  @Test
  void ipv6HostsAreBracketedInTheUrl() {
    FakeDriver driver = new FakeDriver();
    new JdbcDatabaseProvider(new FakeProviderSpi(driver))
        .testConnection(settings("2001:db8::7", Duration.ofSeconds(2), Map.of()), password());
    assertThat(driver.seenUrls).containsExactly("jdbc:fake://[2001:db8::7]:5432/app");
  }

  @Test
  void unknownOptionIsRefusedByNameWithoutItsValueAndBeforeAnyDriverCall() {
    FakeDriver driver = new FakeDriver();
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));

    ConnectionTestResult result;
    String logs;
    try (LogCapture capture = new LogCapture()) {
      result =
          provider.testConnection(
              settings(Map.of("sslMode", "require", "socketFactory", "evil.Factory-VALUE123")),
              password());
      logs = capture.text();
    }

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.rejectedOption()).isEqualTo("socketFactory");
    assertThat(result.message())
        .isEqualTo("허용되지 않은 접속 옵션입니다: socketFactory")
        .doesNotContain("VALUE123");
    assertThat(result.toString()).doesNotContain("VALUE123");
    assertThat(logs).doesNotContain("VALUE123").doesNotContain(SECRET);
    assertThat(driver.connects).hasValue(0);
  }

  /**
   * P1-08a A-AC3: 허용 값이 아닌 sslmode(오타 requir)는 OPTION_REJECTED 이고 드라이버를 부르지 않는다. 값은 결과, 로그, 풀의 예외
   * 어디에도 없다.
   */
  @Test
  void optionValueOutsideTheAllowedSetIsRefusedByNameBeforeAnyDriverCall() {
    FakeDriver driver = new FakeDriver();
    FakeProviderSpi spi =
        new FakeProviderSpi(driver, DatabaseType.POSTGRESQL, Map.of("sslmode", PG_SSL_MODES));
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(spi);

    ConnectionTestResult result;
    String logs;
    try (LogCapture capture = new LogCapture()) {
      result = provider.testConnection(settings(Map.of("sslmode", "requir")), password());
      logs = capture.text();
      assertThat(capture.events()).as("붙잡은 로그가 있어야 검사가 뜻이 있다").isNotEmpty();
    }

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.rejectedOption()).isEqualTo("sslmode");
    assertThat(result.message()).isEqualTo("허용되지 않은 접속 옵션입니다: sslmode");
    assertThat(result.toString()).doesNotContain("requir");
    assertThat(logs).doesNotContain("requir").doesNotContain(SECRET);
    assertThat(driver.connects).hasValue(0);

    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi))) {
      ConnectionId id = new ConnectionId("value-check");
      assertThatThrownBy(() -> pools.open(id, settings(Map.of("sslmode", "requir")), password()))
          .isInstanceOf(InvalidConnectionSettingsException.class)
          .hasMessage("허용되지 않은 접속 옵션입니다: sslmode");
      assertThat(pools.isOpen(id)).isFalse();
    }
    assertThat(driver.connects).hasValue(0);
  }

  /**
   * P1-08a A-AC3: PostgreSQL 과 MariaDB 의 값 집합에서 받지 않는 값 (오타, 대소문자 변형, 드라이버 별칭). 거부는 옵션 이름만 밝히고 값은
   * 메시지, 결과, 로그에 없다. 값마다 둘레에 표식을 붙여 짧은 값(0, 1)도 검사가 뜻이 있게 한다.
   */
  @ParameterizedTest
  @CsvSource({
    "sslmode, requir",
    "sslmode, REQUIRE",
    "sslmode, Prefer",
    "sslMode, allow",
    "sslMode, REQUIRED",
    "sslMode, VERIFY_IDENTITY",
    "sslMode, 0",
    "sslMode, true",
    "sslMode, Trust"
  })
  void refusedValuesNeverAppearInMessagesResultsOrLogs(String option, String value) {
    FakeDriver driver = new FakeDriver();
    FakeProviderSpi spi =
        new FakeProviderSpi(
            driver,
            DatabaseType.POSTGRESQL,
            Map.of("sslmode", PG_SSL_MODES, "sslMode", MARIADB_SSL_MODES));
    // 거부된 값과 같은 글자가 고정 문구나 로그에 우연히 있어도 걸리지 않도록, 값 자체 대신 표식을 붙인 값도 따로 시험한다.
    for (String given : List.of(value, "VALMARK-" + value + "-VALMARK")) {
      ConnectionTestResult result;
      String logs;
      try (LogCapture capture = new LogCapture()) {
        result =
            new JdbcDatabaseProvider(spi)
                .testConnection(settings(Map.of(option, given)), password());
        logs = capture.text();
      }
      assertThat(result.failureKind()).as(given).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
      assertThat(result.rejectedOption()).isEqualTo(option);
      assertThat(result.message()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED.message(option));
      assertThat(result.toString() + logs).doesNotContain("VALMARK");
      assertThatThrownBy(() -> ConnectionProperties.build(spi, settings(Map.of(option, given))))
          .isInstanceOf(InvalidConnectionSettingsException.class)
          .hasMessage(ConnectionFailureKind.OPTION_REJECTED.message(option));
    }
    assertThat(driver.connects).hasValue(0);
  }

  @Test
  void fixedPropertiesWinAndCannotBeSetThroughOptions() {
    FakeDriver driver = new FakeDriver();
    // 잘못 만든 Provider: 허용 목록에 고정 속성과 user/password 이름이 들어 있다. 그래도 옵션으로 바꿀 수 없다.
    // 값 999999 는 허용 값에 넣어 둔다: 거부는 값이 아니라 겹치는 이름 때문이다.
    Set<String> anyValue = Set.of("999999");
    FakeProviderSpi careless =
        new FakeProviderSpi(
            driver,
            DatabaseType.POSTGRESQL,
            Map.of(
                "sslMode",
                FakeProviderSpi.SSL_MODES,
                "connectTimeout",
                anyValue,
                "ALLOWLOCALINFILE",
                anyValue,
                "password",
                anyValue,
                "User",
                anyValue));
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(careless);

    for (String name : List.of("connectTimeout", "ALLOWLOCALINFILE", "password", "User")) {
      ConnectionTestResult result =
          provider.testConnection(settings(Map.of(name, "999999")), password());
      assertThat(result.failureKind()).as(name).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
      assertThat(result.rejectedOption()).isEqualTo(name);
    }
    assertThat(driver.connects).hasValue(0);

    Properties properties =
        ConnectionProperties.build(careless, settings(Map.of("sslMode", "verify-full")));
    assertThat(properties)
        .containsEntry("connectTimeout", "5000")
        .containsEntry("allowLocalInfile", "false")
        .containsEntry("sslMode", "verify-full")
        .doesNotContainKeys("user", "password");
  }

  @Test
  void driverFailureWithThePasswordInItsMessageLeavesNoTraceOfIt() throws Exception {
    FakeDriver driver = new FakeDriver();
    driver.mode = FakeDriver.Mode.THROW;
    driver.failure =
        () -> {
          SQLException failure =
              new SQLException(
                  "FATAL: password authentication failed (password=" + SECRET + ")",
                  "28P01",
                  1045,
                  new IOException("socket said " + SECRET));
          failure.setNextException(new SQLException("next " + SECRET));
          failure.addSuppressed(new IllegalStateException("suppressed " + SECRET));
          return failure;
        };
    FakeProviderSpi spi = new FakeProviderSpi(driver);

    ConnectionTestResult result;
    String logs;
    SQLException thrown;
    try (LogCapture capture = new LogCapture()) {
      result = new JdbcDatabaseProvider(spi).testConnection(settings(Map.of()), password());
      try (DriverConnectDataSource source =
          DriverConnectDataSource.create(spi, settings(Map.of()), password())) {
        thrown =
            org.junit.jupiter.api.Assertions.assertThrows(
                SQLException.class, source::getConnection);
      }
      logs = capture.text();
    }

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(result.toString()).doesNotContain(SECRET);
    assertThat(result.message()).isEqualTo("사용자 이름 또는 비밀번호가 올바르지 않습니다.");

    assertThat((Throwable) thrown).isInstanceOf(ConnectionFailedException.class);
    assertThat(thrown.getMessage()).isEqualTo(result.message());
    assertThat(thrown.getCause()).isNull();
    assertThat((Throwable) thrown.getNextException()).isNull();
    assertThat(thrown.getSuppressed()).isEmpty();
    assertThat(thrown.getSQLState()).isEqualTo("28P01");
    assertThat(thrown.getErrorCode()).isEqualTo(1045);
    assertThat(thrown.toString()).doesNotContain(SECRET);

    assertThat(logs)
        .contains("kind=AUTHENTICATION_FAILED", "sqlState=28P01", "vendorCode=1045")
        .doesNotContain(SECRET)
        .doesNotContain("FATAL");
  }

  @Test
  void runtimeExceptionsAndNullConnectionsFromTheDriverAreSanitizedToo() {
    FakeDriver driver = new FakeDriver();
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));
    String logs;
    try (LogCapture capture = new LogCapture()) {
      driver.mode = FakeDriver.Mode.THROW_RUNTIME;
      ConnectionTestResult runtime = provider.testConnection(settings(Map.of()), password());
      assertThat(runtime.failureKind()).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
      driver.mode = FakeDriver.Mode.RETURN_NULL;
      ConnectionTestResult nothing = provider.testConnection(settings(Map.of()), password());
      assertThat(nothing.failureKind()).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
      logs = capture.text();
    }
    assertThat(logs).doesNotContain(SECRET).contains("java.lang.IllegalStateException");
  }

  @Test
  void validationQueryFailureIsReportedWithoutDriverTextAndTheConnectionIsClosed() {
    FakeDriver driver = new FakeDriver();
    driver.validationFailure = new SQLException("syntax error near " + SECRET, "42601");
    ConnectionTestResult result;
    String logs;
    try (LogCapture capture = new LogCapture()) {
      result =
          new JdbcDatabaseProvider(new FakeProviderSpi(driver))
              .testConnection(settings(Map.of()), password());
      logs = capture.text();
    }
    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.VALIDATION_FAILED);
    assertThat(driver.connections.get(0).closed).isTrue();
    assertThat(logs).doesNotContain(SECRET);
    // 로그의 분류는 결과와 같다 (접속 실패로 적지 않는다).
    assertThat(logs)
        .contains("업무 DB 확인 쿼리 실패: type=POSTGRESQL, kind=VALIDATION_FAILED, sqlState=42601")
        .doesNotContain("kind=CONNECTION_FAILED")
        .doesNotContain("업무 DB 접속 실패");
  }

  @Test
  void aDriverThatBlocksForeverReturnsTimeoutWithinTheDeadlineAndLeavesNoThread() {
    FakeDriver driver = new FakeDriver();
    driver.mode = FakeDriver.Mode.BLOCK_INTERRUPTIBLY;
    Duration connectTimeout = Duration.ofSeconds(1);
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));

    long start = System.nanoTime();
    ConnectionTestResult result =
        assertTimeoutPreemptively(
            Duration.ofSeconds(20),
            () ->
                provider.testConnection(
                    settings("db.example.com", connectTimeout, Map.of()), password()));
    Duration wall = Duration.ofNanos(System.nanoTime() - start);

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.TIMEOUT);
    assertThat(result.message()).isEqualTo("DB 서버가 제한 시간 안에 응답하지 않았습니다.");
    assertThat(wall)
        .isGreaterThanOrEqualTo(connectTimeout)
        .isLessThan(connectTimeout.plusSeconds(5));
    assertThat(driver.connects).hasValue(1);
    assertThat(awaitNoTestThread(Duration.ofSeconds(5))).as("제한 시간 뒤 남은 테스트 스레드").isEmpty();
  }

  @Test
  void aDriverThatIgnoresInterruptsStillTimesOutAndItsLateConnectionIsClosed() throws Exception {
    FakeDriver driver = new FakeDriver();
    driver.mode = FakeDriver.Mode.BLOCK_IGNORING_INTERRUPTS;
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));

    ConnectionTestResult result =
        assertTimeoutPreemptively(
            Duration.ofSeconds(20),
            () ->
                provider.testConnection(
                    settings("db.example.com", Duration.ofSeconds(1), Map.of()), password()));

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.TIMEOUT);
    assertThat(result.elapsed()).isLessThan(Duration.ofSeconds(6));
    List<Thread> stuck = liveTestThreads();
    assertThat(stuck).isNotEmpty().allMatch(Thread::isDaemon);
    assertThat(driver.interruptIgnored).isTrue();

    driver.release.countDown();
    assertThat(awaitNoTestThread(Duration.ofSeconds(5))).isEmpty();
    assertThat(driver.connections).hasSize(1);
    FakeDriver.FakeConnection late = driver.connections.get(0);
    assertThat(late.closed).as("늦게 생긴 연결은 닫힌다").isTrue();
    assertThat(late.executed).as("늦은 연결로 확인 쿼리를 돌리지 않는다").isEmpty();
  }

  @Test
  void settingsForAnotherTypeAreRefused() {
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(new FakeDriver()));
    ConnectionSettings mariadb =
        new ConnectionSettings(
            DatabaseType.MARIADB, "db", 3306, "app", "u", Duration.ofSeconds(2), 1, Map.of());
    assertThatThrownBy(() -> provider.testConnection(mariadb, password()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // --- P1-08b AC9 (c): TLS 모드 순서와 허용 목록의 일치 (생성자 검사) ---

  private static FakeProviderSpi withOrder(
      Map<String, Set<String>> allowed, Supplier<Optional<TlsModeOrder>> order) {
    return new FakeProviderSpi(new FakeDriver(), DatabaseType.POSTGRESQL, allowed, order);
  }

  private static Supplier<Optional<TlsModeOrder>> order(
      String option, List<String> values, String defaultValue) {
    return () -> Optional.of(new TlsModeOrder(option, values, defaultValue));
  }

  /** 순서가 허용 값과 다른 Provider 는 만들 수 없다: 빠진 값, 더한 값, 대소문자만 다른 값, 다른 옵션 이름. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "missing an allowed value | sslMode | disable,require             | disable",
        "an extra value           | sslMode | disable,require,verify-full,verify-ca | disable",
        "a value in another case  | sslMode | disable,REQUIRE,verify-full | disable",
        "another option name      | sslmode | disable,require,verify-full | disable",
        "an option not allowed    | tlsMode | disable,require,verify-full | disable"
      })
  void anOrderThatDiffersFromTheAllowedValuesIsAProviderBug(
      String why, String option, String values, String defaultValue) {
    FakeProviderSpi spi =
        withOrder(
            Map.of("sslMode", FakeProviderSpi.SSL_MODES),
            order(option, List.of(values.split(",")), defaultValue));

    assertThatThrownBy(() -> new JdbcDatabaseProvider(spi))
        .as(why)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Provider 의 TLS 모드 순서가 그 옵션의 허용 값과 다르다 (POSTGRESQL).");
    assertThat(spi.driver.connects).hasValue(0);
  }

  /**
   * 기본값이 목록 밖인 순서는 TlsModeOrder 가 거부한다. Provider 가 그런 순서를 돌려주려 하면 생성자가 IllegalStateException 으로
   * 멈춘다.
   */
  @Test
  void anOrderWhoseDefaultIsOutsideTheListIsAProviderBug() {
    FakeProviderSpi spi =
        withOrder(
            Map.of("sslMode", FakeProviderSpi.SSL_MODES),
            order("sslMode", List.of("disable", "require", "verify-full"), "verify-ca"));

    assertThatThrownBy(() -> new JdbcDatabaseProvider(spi))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Provider 의 TLS 모드 순서가 올바르지 않다 (POSTGRESQL).")
        .hasCauseInstanceOf(IllegalArgumentException.class);
    // 빈 목록과 겹치는 값도 같다.
    for (Supplier<Optional<TlsModeOrder>> broken :
        List.<Supplier<Optional<TlsModeOrder>>>of(
            order("sslMode", List.of(), "disable"),
            order("sslMode", List.of("disable", "require", "disable"), "disable"))) {
      assertThatThrownBy(
              () ->
                  new JdbcDatabaseProvider(
                      withOrder(Map.of("sslMode", FakeProviderSpi.SSL_MODES), broken)))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void anOrderOverAnOptionWithoutAValueSetOrANullOrderIsAProviderBug() {
    Map<String, Set<String>> nullValues = new HashMap<>();
    nullValues.put("sslMode", null);
    for (Map<String, Set<String>> careless :
        List.<Map<String, Set<String>>>of(Map.of("sslMode", Set.of()), nullValues, Map.of())) {
      assertThatThrownBy(
              () ->
                  new JdbcDatabaseProvider(
                      withOrder(careless, () -> Optional.of(FakeProviderSpi.TLS_MODE_ORDER))))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThatThrownBy(
            () ->
                new JdbcDatabaseProvider(
                    withOrder(Map.of("sslMode", FakeProviderSpi.SSL_MODES), () -> null)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Provider 가 TLS 모드 순서를 정하지 않았다 (POSTGRESQL).");
  }

  /** 같은 값 집합이면 집합의 구현이나 목록 순서와 상관없이 받는다. 포트는 SPI 가 준 순서 그대로를 준다 (생성할 때 한 번 읽는다). */
  @Test
  void aMatchingOrderIsAcceptedAndReportedThroughThePort() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(spi);
    assertThat(provider.tlsModeOrder()).contains(FakeProviderSpi.TLS_MODE_ORDER);

    TlsModeOrder strongestFirst =
        new TlsModeOrder("sslMode", List.of("verify-full", "require", "disable"), "verify-full");
    FakeProviderSpi other =
        withOrder(
            Map.of("sslMode", new LinkedHashSet<>(List.of("require", "disable", "verify-full"))),
            () -> Optional.of(strongestFirst));
    JdbcDatabaseProvider accepted = new JdbcDatabaseProvider(other);
    assertThat(accepted.tlsModeOrder()).contains(strongestFirst);
    assertThat(accepted.tlsModeOrder()).contains(strongestFirst);
    assertThat(other.orderCalls).hasValue(1);
    assertThat(other.driver.connects).hasValue(0);
  }

  /** 빈 순서(TLS 모드 옵션이 없는 Provider)는 허용 목록과 상관없이 받고, 포트도 빈 값을 준다. */
  @Test
  void anEmptyOrderIsAcceptedAndThePortReportsEmpty() {
    for (Map<String, Set<String>> allowed :
        List.<Map<String, Set<String>>>of(
            Map.of(),
            Map.of("sslMode", FakeProviderSpi.SSL_MODES),
            Map.of("tcpKeepAlive", Set.of("true")))) {
      JdbcDatabaseProvider provider = new JdbcDatabaseProvider(withOrder(allowed, Optional::empty));
      assertThat(provider.tlsModeOrder()).isEmpty();
    }
  }

  // --- P1-08b F4, AC6 (포트): checkSettings ---

  @Test
  void checkSettingsAcceptsAllowedOptionsWithoutCallingTheDriver() {
    FakeDriver driver = new FakeDriver();
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));

    provider.checkSettings(settings(Map.of()));
    for (String value : FakeProviderSpi.TLS_MODE_ORDER.values()) {
      provider.checkSettings(settings(Map.of("sslMode", value)));
    }
    assertThat(driver.connects).hasValue(0);
  }

  /** 허용 목록 밖의 옵션, 허용 값이 아닌 값(대소문자 변형 포함), 고정 속성이나 user, password 와 겹치는 이름은 옵션 이름만 밝혀 거부된다. */
  @ParameterizedTest
  @CsvSource({
    "sslMode, REQUIRE",
    "sslMode, Disable",
    "sslMode, allow",
    "sslMode, requir",
    "socketFactory, evil.Factory",
    "sslmode, require",
    "connectTimeout, 1",
    "ALLOWLOCALINFILE, true",
    "password, x",
    "User, x"
  })
  void checkSettingsRefusesByOptionNameOnlyAndNeverCallsTheDriver(String option, String value) {
    FakeDriver driver = new FakeDriver();
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));
    String marked = "VALMARK-" + value;
    for (String given : List.of(value, marked)) {
      String logs;
      try (LogCapture capture = new LogCapture()) {
        assertThatThrownBy(() -> provider.checkSettings(settings(Map.of(option, given))))
            .isInstanceOfSatisfying(
                InvalidConnectionSettingsException.class,
                refused -> {
                  assertThat(refused.rejectedOption()).isEqualTo(option);
                  assertThat(refused.field()).isEqualTo("options");
                  assertThat(refused.getMessage())
                      .isEqualTo(ConnectionFailureKind.OPTION_REJECTED.message(option));
                  assertThat(refused.getCause()).isNull();
                });
        logs = capture.text();
      }
      assertThat(logs).doesNotContain("VALMARK");
    }
    assertThat(driver.connects).hasValue(0);
  }

  @Test
  void checkSettingsRefusesAnotherTypeAndNullAndSurfacesProviderBugs() {
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(new FakeDriver()));
    ConnectionSettings mariadb =
        new ConnectionSettings(
            DatabaseType.MARIADB, "db", 3306, "app", "u", Duration.ofSeconds(2), 1, Map.of());
    assertThatThrownBy(() -> provider.checkSettings(mariadb))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> provider.checkSettings(null)).isInstanceOf(NullPointerException.class);
    // 값 집합이 빈 허용 옵션은 IllegalStateException 이다 (설정 거부로 숨기지 않는다). P1-12a (P108A-R6) 부터는 생성자가 먼저 멈춘다.
    FakeProviderSpi emptyValues =
        new FakeProviderSpi(new FakeDriver(), DatabaseType.POSTGRESQL, Map.of("sslMode", Set.of()));
    assertThatThrownBy(() -> new JdbcDatabaseProvider(emptyValues))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> ConnectionProperties.build(emptyValues, settings(Map.of())))
        .isInstanceOf(IllegalStateException.class);
    // 만든 뒤에 잘못된 모양(허용 옵션에 없는 스스로 해석하는 옵션)도 checkSettings 가 IllegalStateException 으로 드러낸다.
    FakeProviderSpi later = new FakeProviderSpi(new FakeDriver());
    JdbcDatabaseProvider careless = new JdbcDatabaseProvider(later);
    later.interpreted = Set.of("tlsMode");
    assertThatThrownBy(() -> careless.checkSettings(settings(Map.of())))
        .isInstanceOf(IllegalStateException.class);
  }

  // --- P1-10 F4b: Provider 의 필드 규칙은 checkSettings, testConnection, 풀 열기 모두에 걸린다 ---

  private static final Pattern PLAIN_IDENTIFIER = Pattern.compile("[A-Za-z][A-Za-z0-9_$#]{0,127}");

  /** Oracle Provider 의 사용자 이름 규칙과 같은 모양의 시험용 규칙 (규칙 자체는 run B 의 OracleJdbcProviderTest 가 고정한다). */
  static void refuseUnlessPlainIdentifier(ConnectionSettings settings) {
    if (!PLAIN_IDENTIFIER.matcher(settings.username()).matches()) {
      throw InvalidConnectionSettingsException.providerRule(
          ProviderFieldRule.UNQUOTED_IDENTIFIER_USERNAME);
    }
  }

  static ConnectionSettings settingsFor(String username, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.POSTGRESQL,
        "db.example.com",
        5432,
        "app",
        username,
        Duration.ofSeconds(2),
        2,
        options);
  }

  /** 필드 이름과 고정 메시지만 있고, 옵션 이름도 원인도 값(VALMARK 표시)도 없다. */
  static void assertUsernameRefusal(InvalidConnectionSettingsException refused) {
    assertThat(refused.field()).isEqualTo("username");
    assertThat(refused.getMessage())
        .isEqualTo(ProviderFieldRule.UNQUOTED_IDENTIFIER_USERNAME.message());
    assertThat(refused.rejectedOption()).isNull();
    assertThat(refused.getCause()).isNull();
    assertThat(refused.getMessage()).doesNotContain("VALMARK");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "sys as sysdba",
        "VALMARK as sysdba",
        "a[b]",
        "VALMARK[proxy]",
        "scott/tiger",
        "\"Quoted\"",
        "u@x",
        "a b",
        "1abc",
        "VALMARK-x"
      })
  void theProviderFieldRuleRefusesThroughEveryPathWithoutTheValueOrADriverCall(String username)
      throws Exception {
    FakeDriver driver = new FakeDriver();
    FakeProviderSpi spi = new FakeProviderSpi(driver);
    spi.fieldCheck = JdbcDatabaseProviderTest::refuseUnlessPlainIdentifier;
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(spi);
    ConnectionSettings settings = settingsFor(username, Map.of("sslMode", "require"));
    String logs;
    try (LogCapture capture = new LogCapture();
        HikariConnectionPools pools = new HikariConnectionPools(List.of(spi), Duration.ZERO)) {
      assertThatThrownBy(() -> provider.checkSettings(settings))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              JdbcDatabaseProviderTest::assertUsernameRefusal);
      ConnectionPassword password = password();
      assertThatThrownBy(() -> provider.testConnection(settings, password))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              JdbcDatabaseProviderTest::assertUsernameRefusal);
      assertThat(password.isDestroyed()).as("호출한 쪽의 비밀번호는 그대로다").isFalse();
      ConnectionId id = new ConnectionId("f1");
      assertThatThrownBy(() -> pools.open(id, settings, password()))
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              JdbcDatabaseProviderTest::assertUsernameRefusal);
      assertThat(pools.isOpen(id)).isFalse();
      logs = capture.text();
    }
    assertThat(spi.fieldCheckCalls).hasValue(3);
    assertThat(driver.connects).hasValue(0);
    assertThat(logs).doesNotContain("VALMARK").doesNotContain(username);
  }

  @Test
  void theProviderFieldRuleAcceptsPlainIdentifiersOnEveryPath() throws Exception {
    FakeDriver driver = new FakeDriver();
    FakeProviderSpi spi = new FakeProviderSpi(driver);
    spi.fieldCheck = JdbcDatabaseProviderTest::refuseUnlessPlainIdentifier;
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(spi);
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi), Duration.ZERO)) {
      int n = 0;
      for (String username : List.of("qh_reader", "C##APP", "APP$1")) {
        ConnectionSettings settings = settingsFor(username, Map.of());
        provider.checkSettings(settings);
        assertThat(provider.testConnection(settings, password()).succeeded()).as(username).isTrue();
        ConnectionId id = new ConnectionId("ok" + n++);
        pools.open(id, settings, password());
        assertThat(pools.isOpen(id)).isTrue();
      }
    }
    assertThat(driver.connects).as("testConnection 세 번만 접속한다 (풀은 열 때 접속하지 않는다)").hasValue(3);
  }

  // ---- P1-12c F15-F20: 쓰기 권한 경고 (AC12, AC15) ----

  /** P1-12c: 그 드라이버로 접속 테스트 한 번 (접속 제한 시간 5 초, 여유는 기본). */
  private static ConnectionTestResult testWith(FakeDriver driver, Consumer<FakeProviderSpi> setup) {
    FakeProviderSpi spi = new FakeProviderSpi(driver);
    setup.accept(spi);
    return new JdbcDatabaseProvider(spi).testConnection(settings(Map.of()), password());
  }

  /**
   * 0 보다 큰 값: Long(MariaDB, PostgreSQL 의 bigint), Integer, Short, BigDecimal(Oracle 의 NUMBER), 소수,
   * 실수. P1-12c A-R3: 모두 가짜 드라이버의 getBigDecimal 을 거쳐 읽는다. 수로 읽히는 글("2")은 드라이버가 바꿔 주므로 그 수로 센다.
   */
  static List<Object> positiveCounts() {
    return List.of(1L, 7, (short) 1, new BigDecimal("3"), new BigDecimal("0.5"), 2.0d, "2");
  }

  /**
   * AC12: 센 값이 0 보다 크면 성공 + WRITE_PRIVILEGE. 확인은 확인 쿼리와 제품 정보 다음에 같은 연결에서 새 문장으로 돌고, 그 문장에는 확인 쿼리와
   * 같은 제한 시간(5 초)과 setMaxRows(1)이 걸린다. 값은 getBigDecimal(1) 로 읽고 날 getObject 는 부르지 않는다 (P1-12c
   * A-R3). 문장, 결과 집합, 연결은 닫힌다.
   */
  @ParameterizedTest
  @MethodSource("positiveCounts")
  void aCountAboveZeroIsASuccessWithTheWritePrivilegeWarning(Object count) {
    FakeDriver driver = new FakeDriver();
    driver.privilegeCount = count;

    ConnectionTestResult result = testWith(driver, spi -> {});

    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.productName()).isEqualTo("FakeDB");
    assertThat(result.warnings()).containsExactly(ConnectionTestWarning.WRITE_PRIVILEGE);
    FakeDriver.FakeConnection connection = driver.connections.get(0);
    assertThat(connection.executed)
        .containsExactly("SELECT 1", FakeProviderSpi.WRITE_PRIVILEGE_QUERY);
    assertThat(connection.calls)
        .containsSubsequence("createStatement", "getMetaData", "createStatement", "close");
    assertThat(connection.plainStatementCalls)
        .containsExactly(
            "Statement.setQueryTimeout=5",
            "Statement.execute",
            "Statement.close",
            "Statement.setQueryTimeout=5",
            "Statement.setMaxRows=1",
            "Statement.executeQuery",
            "ResultSet.next",
            "ResultSet.getBigDecimal",
            "ResultSet.close",
            "Statement.close");
    assertThat(connection.closed).isTrue();
  }

  /**
   * 0: Long, Integer, BigDecimal(Oracle 의 NUMBER), 소수 자리가 있는 0, 실수 (P1-12c A-R3: getBigDecimal 을
   * 거친다).
   */
  static List<Object> zeroCounts() {
    return List.of(0L, 0, BigDecimal.ZERO, new BigDecimal("0.00"), 0.0d);
  }

  /** AC12: 센 값이 0 이면 경고 없는 성공. 값은 getBigDecimal 로 읽는다. */
  @ParameterizedTest
  @MethodSource("zeroCounts")
  void aCountOfZeroIsASuccessWithoutWarnings(Object count) {
    FakeDriver driver = new FakeDriver();
    driver.privilegeCount = count;

    ConnectionTestResult result = testWith(driver, spi -> {});

    assertThat(result.succeeded()).isTrue();
    assertThat(result.warnings()).isEmpty();
    assertThat(result.message()).isEqualTo("연결에 성공했습니다.");
  }

  /**
   * AC12 의 확인 실패 경우: 이름, DEBUG 줄의 reason (P1-12e C2A-R2: JdbcDatabaseProvider 의 다섯 이유 noQuery,
   * noRow, nullValue, negative, exception), 드라이버 설정, Provider 설정.
   */
  record CheckFailure(
      String name, String reason, Consumer<FakeDriver> driver, Consumer<FakeProviderSpi> spi) {
    @Override
    public String toString() {
      return name;
    }
  }

  static List<CheckFailure> checkFailures() {
    return List.of(
        new CheckFailure(
            "executeQuery 의 SQLException",
            "exception",
            driver ->
                driver.privilegeFailure =
                    new SQLException("permission denied for view secret_grants", "42501", 1142),
            spi -> {}),
        new CheckFailure(
            "executeQuery 의 RuntimeException",
            "exception",
            driver ->
                driver.callFailure =
                    (type, method) ->
                        type == Statement.class && method.equals("executeQuery")
                            ? new IllegalStateException("runtime")
                            : null,
            spi -> {}),
        new CheckFailure(
            "setMaxRows 의 SQLException",
            "exception",
            driver ->
                driver.callFailure =
                    (type, method) ->
                        type == Statement.class && method.equals("setMaxRows")
                            ? new SQLException("not supported", "0A000")
                            : null,
            spi -> {}),
        new CheckFailure("행 없음", "noRow", driver -> driver.privilegeRow = false, spi -> {}),
        new CheckFailure("null 값", "nullValue", driver -> driver.privilegeCount = null, spi -> {}),
        new CheckFailure(
            "수로 바꿀 수 없는 글 (드라이버의 SQLException)",
            "exception",
            driver -> driver.privilegeCount = "many",
            spi -> {}),
        new CheckFailure("음수", "negative", driver -> driver.privilegeCount = -1L, spi -> {}),
        new CheckFailure(
            "NaN (드라이버의 RuntimeException)",
            "exception",
            driver -> driver.privilegeCount = Double.NaN,
            spi -> {}),
        new CheckFailure("null 쿼리", "noQuery", driver -> {}, spi -> spi.writePrivilegeQuery = null),
        new CheckFailure("빈 쿼리", "noQuery", driver -> {}, spi -> spi.writePrivilegeQuery = " "));
  }

  /**
   * AC12: 확인이 SQLException, RuntimeException 으로 실패하거나, 행이 없거나, 값이 NULL 이거나 음수이거나 드라이버가 수로 바꾸지 못하거나
   * (getBigDecimal 의 SQLException, RuntimeException: P1-12c A-R3), 쿼리가 없으면 결과는 그대로 성공(제품 정보 그대로)이고
   * 경고는 PRIVILEGE_CHECK_FAILED 하나다. 연결은 닫힌다.
   *
   * <p>P1-12e (C2A-R2): 같은 결과는 다른 갈래(예: NULL 값이 NPE 가 되어 reason=exception, 작업 스레드의 Error 가 되어 WARN
   * 「작업이 예외로 끝났다」)로도 나온다. 그래서 경우마다 DEBUG 줄 하나가 그 경우의 reason 을 말하고, WARN 줄은 없음을 본다.
   */
  @ParameterizedTest
  @MethodSource("checkFailures")
  void aFailingCheckKeepsTheSuccessAndWarnsThatTheCheckFailed(CheckFailure failure) {
    FakeDriver driver = new FakeDriver();
    failure.driver().accept(driver);

    ConnectionTestResult result;
    List<String> checkLines;
    List<String> warnLines;
    try (LogCapture capture = new LogCapture()) {
      result = testWith(driver, failure.spi());
      checkLines =
          capture.events().stream()
              .filter(event -> event.getLoggerName().equals(JdbcDatabaseProvider.class.getName()))
              .filter(event -> event.getFormattedMessage().startsWith("업무 DB 쓰기 권한 확인 실패:"))
              .map(event -> event.getLevel() + " " + event.getFormattedMessage())
              .toList();
      warnLines =
          capture.events().stream()
              .filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
              .map(event -> event.getFormattedMessage())
              .toList();
    }

    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.failureKind()).isNull();
    assertThat(result.productName()).isEqualTo("FakeDB");
    assertThat(result.productVersion()).isEqualTo("1.2.3");
    assertThat(result.warnings()).containsExactly(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
    assertThat(driver.connections.get(0).closed).isTrue();
    assertThat(checkLines)
        .as("%s: DEBUG 줄의 reason", failure)
        .singleElement()
        .satisfies(
            line ->
                assertThat(line)
                    .startsWith(
                        "DEBUG 업무 DB 쓰기 권한 확인 실패: type=POSTGRESQL, reason="
                            + failure.reason()
                            + ","));
    assertThat(warnLines).as("%s: WARN 「작업이 예외로 끝났다」 줄이 없다", failure).isEmpty();
  }

  /**
   * AC12, F18: 제한 시간(접속 제한 시간 1 초 + 여유 0.3 초)을 넘겨 멈춘 확인은 TIMEOUT 이 아닌 성공 + PRIVILEGE_CHECK_FAILED
   * 다. 인터럽트를 무시하는 확인이라도 호출한 쪽은 제한 시간에 답하고, 확인이 돌아오면 작업 스레드가 끝나고 연결이 닫힌다.
   */
  @Test
  void aCheckThatBlocksPastTheDeadlineIsASuccessWithPrivilegeCheckFailedNotATimeout() {
    FakeDriver driver = new FakeDriver();
    driver.privilegeBlock = new CountDownLatch(1);
    driver.privilegeCount = 5L;
    Duration connectTimeout = Duration.ofSeconds(1);
    JdbcDatabaseProvider provider =
        new JdbcDatabaseProvider(new FakeProviderSpi(driver), Duration.ofMillis(300));

    long start = System.nanoTime();
    ConnectionTestResult result =
        assertTimeoutPreemptively(
            Duration.ofSeconds(20),
            () ->
                provider.testConnection(
                    settings("db.example.com", connectTimeout, Map.of()), password()));
    Duration wall = Duration.ofNanos(System.nanoTime() - start);

    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.failureKind()).isNull();
    assertThat(result.productName()).isEqualTo("FakeDB");
    assertThat(result.warnings()).containsExactly(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
    assertThat(result.elapsed()).isGreaterThanOrEqualTo(connectTimeout);
    assertThat(wall).isGreaterThanOrEqualTo(connectTimeout).isLessThan(Duration.ofSeconds(6));
    long interruptDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!driver.interruptIgnored.get() && System.nanoTime() < interruptDeadline) {
      Thread.onSpinWait();
    }
    assertThat(driver.interruptIgnored).as("제한 시간에 작업 스레드를 인터럽트했다").isTrue();

    driver.privilegeBlock.countDown();
    assertThat(awaitNoTestThread(Duration.ofSeconds(5))).isEmpty();
    assertThat(driver.connections.get(0).closed).isTrue();
  }

  /** F18: 확인 중에 호출한 스레드가 인터럽트되어도 결과는 성공 + PRIVILEGE_CHECK_FAILED 이고 인터럽트 표시는 남는다. */
  @Test
  void anInterruptDuringTheCheckIsASuccessWithPrivilegeCheckFailed() throws Exception {
    FakeDriver driver = new FakeDriver();
    driver.privilegeBlock = new CountDownLatch(1);
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(new FakeProviderSpi(driver));
    AtomicReference<ConnectionTestResult> result = new AtomicReference<>();
    AtomicReference<Boolean> stillInterrupted = new AtomicReference<>();
    Thread caller =
        new Thread(
            () -> {
              result.set(provider.testConnection(settings(Map.of()), password()));
              stillInterrupted.set(Thread.currentThread().isInterrupted());
            });
    caller.start();
    assertThat(driver.privilegeEntered.await(10, TimeUnit.SECONDS)).isTrue();
    caller.interrupt();
    caller.join(10_000);

    assertThat(caller.isAlive()).isFalse();
    assertThat(result.get().succeeded()).as("%s", result.get()).isTrue();
    assertThat(result.get().warnings())
        .containsExactly(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
    assertThat(stillInterrupted.get()).isTrue();
    driver.privilegeBlock.countDown();
    assertThat(awaitNoTestThread(Duration.ofSeconds(5))).isEmpty();
  }

  /**
   * F18: 확인이 Error 로 끝나도(작업이 예외로 끝남) 결과는 확인 전의 성공 + PRIVILEGE_CHECK_FAILED 다. 확인 전의 Error 는 예전처럼
   * CONNECTION_FAILED 다.
   */
  @Test
  void anErrorDuringTheCheckKeepsTheSuccessButAnErrorBeforeItIsStillAFailure() {
    FakeDriver driver = new FakeDriver();
    driver.callFailure =
        (type, method) ->
            type == Statement.class && method.equals("executeQuery")
                ? new AssertionError("error-marker-5e1")
                : null;
    String logs;
    ConnectionTestResult duringCheck;
    try (LogCapture capture = new LogCapture()) {
      duringCheck = testWith(driver, spi -> {});
      logs = capture.text();
    }
    assertThat(duringCheck.succeeded()).as("%s", duringCheck).isTrue();
    assertThat(duringCheck.warnings())
        .containsExactly(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
    assertThat(logs)
        .contains("exception=java.lang.AssertionError")
        .doesNotContain("error-marker-5e1");

    FakeDriver before = new FakeDriver();
    before.callFailure =
        (type, method) ->
            type == DatabaseMetaData.class && method.equals("getDatabaseProductName")
                ? new AssertionError("metadata")
                : null;
    ConnectionTestResult beforeCheck = testWith(before, spi -> {});
    assertThat(beforeCheck.failureKind()).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
    assertThat(beforeCheck.warnings()).isEmpty();
    assertThat(before.connections.get(0).executed).containsExactly("SELECT 1");
  }

  /**
   * AC12: 로그인, 확인 쿼리, 제품 정보 가운데 하나가 실패하면 쓰기 권한 확인은 돌지 않고 실패 결과에는 경고가 없다. 제한 시간 안에 접속하지 못한 TIMEOUT 도
   * 그렇다.
   */
  @Test
  void theCheckIsNotRunAfterAFailedLoginValidationOrMetadata() {
    FakeDriver login = new FakeDriver();
    login.mode = FakeDriver.Mode.THROW;
    login.failure = () -> new SQLException("auth", "28P01", 1045);
    ConnectionTestResult refused = testWith(login, spi -> {});
    assertThat(refused.failureKind()).isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(refused.warnings()).isEmpty();
    assertThat(login.privilegeEntered.getCount()).isEqualTo(1);

    FakeDriver validation = new FakeDriver();
    validation.validationFailure = new SQLException("syntax", "42601");
    ConnectionTestResult invalid = testWith(validation, spi -> {});
    assertThat(invalid.failureKind()).isEqualTo(ConnectionFailureKind.VALIDATION_FAILED);
    assertThat(invalid.warnings()).isEmpty();
    assertThat(validation.connections.get(0).executed).containsExactly("SELECT 1");
    assertThat(validation.connections.get(0).plainStatementCalls)
        .doesNotContain("Statement.executeQuery", "Statement.setMaxRows=1");

    FakeDriver metadata = new FakeDriver();
    metadata.callFailure =
        (type, method) -> type == DatabaseMetaData.class ? new SQLException("meta", "HY000") : null;
    ConnectionTestResult noMetadata = testWith(metadata, spi -> {});
    assertThat(noMetadata.failureKind()).isEqualTo(ConnectionFailureKind.VALIDATION_FAILED);
    assertThat(metadata.connections.get(0).executed).containsExactly("SELECT 1");

    FakeDriver silent = new FakeDriver();
    silent.mode = FakeDriver.Mode.BLOCK_INTERRUPTIBLY;
    ConnectionTestResult timedOut =
        assertTimeoutPreemptively(
            Duration.ofSeconds(20),
            () ->
                new JdbcDatabaseProvider(new FakeProviderSpi(silent), Duration.ofMillis(200))
                    .testConnection(
                        settings("db.example.com", Duration.ofSeconds(1), Map.of()), password()));
    assertThat(timedOut.failureKind()).isEqualTo(ConnectionFailureKind.TIMEOUT);
    assertThat(timedOut.warnings()).isEmpty();
    assertThat(silent.privilegeEntered.getCount()).isEqualTo(1);
    assertThat(awaitNoTestThread(Duration.ofSeconds(5))).isEmpty();
  }

  /**
   * AC15, F20: 접속 테스트의 INFO 줄에는 경고 코드만 있다. 확인이 돌려준 권한 이름(수가 아닌 값: 가짜 드라이버의 getBigDecimal 은 그 값을
   * 메시지에 담은 SQLException 을 던진다)이나 드라이버 메시지의 권한 이름, SQL 은 로그(가장 낮은 수준까지)에도 결과에도 없다. 확인 실패의 DEBUG 줄에는
   * 까닭, SQLState, 오류 코드, 예외 클래스만 있다.
   */
  @Test
  void theLogCarriesOnlyWarningCodesAndNoGrantNameReachesTheLogOrTheResult() {
    String grantText = "GRANT INSERT ON qh_secret_grant_7f3 TO app_user";
    String driverText = "denied: SELECT * FROM qh_hidden_grants_9c1 (" + SECRET + ")";
    FakeDriver writer = new FakeDriver();
    writer.privilegeCount = 2L;
    FakeDriver grantRow = new FakeDriver();
    grantRow.privilegeCount = grantText;
    FakeDriver denied = new FakeDriver();
    denied.privilegeFailure = new SQLException(driverText, "42501", 1142);

    ch.qos.logback.classic.Logger logger =
        (ch.qos.logback.classic.Logger)
            org.slf4j.LoggerFactory.getLogger(JdbcDatabaseProvider.class);
    Level level = logger.getLevel();
    logger.setLevel(Level.TRACE);
    List<ConnectionTestResult> results = new ArrayList<>();
    String logs;
    List<String> infoLines;
    try (LogCapture capture = new LogCapture()) {
      results.add(testWith(writer, spi -> {}));
      results.add(testWith(grantRow, spi -> {}));
      results.add(testWith(denied, spi -> {}));
      logs = capture.text();
      infoLines =
          capture.events().stream()
              .filter(event -> event.getLevel() == Level.INFO)
              .map(event -> event.getFormattedMessage())
              .toList();
    } finally {
      logger.setLevel(level);
    }

    assertThat(results.get(0).warnings()).containsExactly(ConnectionTestWarning.WRITE_PRIVILEGE);
    assertThat(results.get(1).warnings())
        .containsExactly(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
    assertThat(results.get(2).warnings())
        .containsExactly(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
    assertThat(infoLines).hasSize(3);
    assertThat(infoLines.get(0))
        .matches(
            "업무 DB 접속 테스트: type=POSTGRESQL, outcome=SUCCESS, kind=null,"
                + " warnings=\\[WRITE_PRIVILEGE\\], elapsedMs=\\d+");
    assertThat(infoLines.get(1)).contains("warnings=[PRIVILEGE_CHECK_FAILED]");
    assertThat(infoLines.get(2)).contains("warnings=[PRIVILEGE_CHECK_FAILED]");
    assertThat(logs)
        .contains(
            "업무 DB 쓰기 권한 확인 실패: type=POSTGRESQL, reason=exception, sqlState=22018,"
                + " vendorCode=0, exception=java.sql.SQLException")
        .contains(
            "업무 DB 쓰기 권한 확인 실패: type=POSTGRESQL, reason=exception, sqlState=42501,"
                + " vendorCode=1142, exception=java.sql.SQLException");
    for (String hidden :
        List.of(
            "qh_secret_grant_7f3",
            "qh_hidden_grants_9c1",
            "GRANT",
            "denied",
            SECRET,
            FakeProviderSpi.WRITE_PRIVILEGE_QUERY)) {
      assertThat(logs).as("로그").doesNotContain(hidden);
      assertThat(results).as("결과").noneMatch(result -> result.toString().contains(hidden));
      assertThat(results).as("메시지").noneMatch(result -> result.message().contains(hidden));
    }
  }

  static List<Thread> liveTestThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(Thread::isAlive)
        .filter(thread -> thread.getName().startsWith(JdbcDatabaseProvider.THREAD_NAME_PREFIX))
        .toList();
  }

  static List<Thread> awaitNoTestThread(Duration limit) {
    long deadline = System.nanoTime() + limit.toNanos();
    List<Thread> live = liveTestThreads();
    while (!live.isEmpty() && System.nanoTime() < deadline) {
      try {
        Thread.sleep(20);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        break;
      }
      live = liveTestThreads();
    }
    return live;
  }
}
