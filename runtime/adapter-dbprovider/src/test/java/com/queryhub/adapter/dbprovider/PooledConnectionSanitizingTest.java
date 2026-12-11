package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

/**
 * P1-12a AC8 (BACKLOG P107-R3): 실제 {@link HikariConnectionPools} 풀(HikariCP 7.0.2)에서 드라이버의
 * Connection, Statement, DatabaseMetaData 가 감시 문구를 담은 SQLException(SQLState 08S01, 오류 코드 4711, 원인,
 * 덧붙은 예외, 다음 예외)을 던질 때: 빌리기(연결 준비의 setReadOnly, getAutoCommit, getTransactionIsolation,
 * get/setNetworkTimeout, isValid, 빌릴 때의 확인), 문장 실패, rollback 이 필요한 닫기, closeAll 의 abort 와 close.
 * com.zaxxer.hikari 와 com.queryhub 를 TRACE 로 연 로그 어디에도, 호출한 쪽이 받은 예외(메시지, 원인, 덧붙은 예외, 다음 예외) 어디에도
 * 감시 문구가 없다. 호출한 쪽은 분류, SQLState, 오류 코드를 받는다.
 */
class PooledConnectionSanitizingTest {

  private static final String SENTINEL = SanitizingJdbcProxyTest.SENTINEL;

  private final FakeDriver driver = new FakeDriver();
  private final HikariConnectionPools pools =
      new HikariConnectionPools(List.of(new FakeProviderSpi(driver)), Duration.ZERO);
  private final TraceCapture capture = new TraceCapture();

  @AfterEach
  void closeAll() {
    try {
      driver.callFailure = null;
      pools.closeAll();
    } finally {
      capture.close();
    }
  }

  private static ConnectionSettings settings() {
    return new ConnectionSettings(
        DatabaseType.POSTGRESQL,
        "db.example.com",
        5432,
        "app",
        "app_user",
        Duration.ofSeconds(1),
        2,
        Map.of());
  }

  private ConnectionId open(String id) {
    ConnectionId connectionId = new ConnectionId(id);
    pools.open(connectionId, settings(), JdbcDatabaseProviderTest.password());
    return connectionId;
  }

  /** 이 인터페이스의 이 메서드들만 감시 문구의 드라이버 예외를 던진다. */
  private void failOn(Class<?> type, String... methods) {
    Set<String> names = Set.of(methods);
    driver.callFailure =
        (called, method) ->
            called == type && names.contains(method)
                ? SanitizingJdbcProxyTest.driverFailure()
                : null;
  }

  /** 호출한 쪽이 받은 예외: 감시 문구가 어디에도 없고, 사슬 안의 정리된 예외가 분류, SQLState, 오류 코드를 준다. */
  static void assertSanitizedForTheCaller(Throwable thrown) {
    assertThat(SanitizingJdbcProxyTest.describe(thrown)).doesNotContain(SENTINEL);
    DriverCallFailedException clean = findSanitized(thrown);
    assertThat((Throwable) clean).as("사슬 안의 정리된 예외: %s", thrown).isNotNull();
    assertThat(clean.kind()).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(clean.getSQLState()).isEqualTo("08S01");
    assertThat(clean.getErrorCode()).isEqualTo(SanitizingJdbcProxyTest.VENDOR_CODE);
  }

  static DriverCallFailedException findSanitized(Throwable thrown) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    List<Throwable> queue = new ArrayList<>(List.of(thrown));
    while (!queue.isEmpty()) {
      Throwable current = queue.remove(0);
      if (current == null || !seen.add(current)) {
        continue;
      }
      if (current instanceof DriverCallFailedException clean) {
        return clean;
      }
      queue.add(current.getCause());
      if (current instanceof SQLException sql) {
        queue.add(sql.getNextException());
      }
    }
    return null;
  }

  /**
   * 연결 준비(첫 연결의 드라이버 지원 확인 포함)에서 실패하는 호출. 빌리기는 실패하거나(정리된 예외가 원인 사슬에 있다), Hikari 가 그 실패를 넘기면 성공한다
   * (getTransactionIsolation 의 08 SQLState 는 Hikari 가 경고만 남긴다). 어느 쪽이든 감시 문구는 없다.
   */
  @ParameterizedTest
  @ValueSource(strings = {"setReadOnly", "getAutoCommit", "getTransactionIsolation", "isValid"})
  void aFailureWhileThePoolPreparesAConnectionNeverShowsTheDriverText(String method) {
    ConnectionId id = open("prep-" + method.toLowerCase(Locale.ROOT));
    failOn(Connection.class, method);

    Throwable thrown = null;
    try (Connection connection = pools.getConnection(id)) {
      assertThat(connection).isNotNull();
    } catch (SQLException | RuntimeException failure) {
      thrown = failure;
    }

    if (thrown != null) {
      assertSanitizedForTheCaller(thrown);
    }
    assertThat(driver.connects.get()).isPositive();
    String logs = capture.text();
    assertThat(logs).doesNotContain(SENTINEL).contains("call=Connection." + method + ",");
    if (method.equals("setReadOnly")
        || method.equals("getAutoCommit")
        || method.equals("isValid")) {
      assertThat(thrown).as("%s 실패는 연결 준비를 멈춘다", method).isNotNull();
    }
  }

  /**
   * Hikari 의 get/setNetworkTimeout 실패. 풀용 DataSource 가 로그인 직후 부르는 첫 setNetworkTimeout(330 초, P1-12a
   * F8)은 성공시키고 그 뒤 Hikari 의 호출만 실패시킨다 (그 실패는 {@link PoolNetworkTimeoutTest} 가 본다). 빌리기 하나라 연결도 하나다.
   */
  @ParameterizedTest
  @ValueSource(strings = {"getNetworkTimeout", "setNetworkTimeout"})
  void networkTimeoutFailuresAreSanitizedAndTheConnectionStillWorks(String method)
      throws SQLException {
    ConnectionId id = open("net-timeout-" + method.toLowerCase(Locale.ROOT));
    AtomicInteger sets = new AtomicInteger();
    driver.callFailure =
        (called, name) -> {
          if (called != Connection.class || !name.equals(method)) {
            return null;
          }
          boolean ours = name.equals("setNetworkTimeout") && sets.incrementAndGet() == 1;
          return ours ? null : SanitizingJdbcProxyTest.driverFailure();
        };

    try (Connection connection = pools.getConnection(id)) {
      assertThat(connection.isValid(1)).isTrue();
    }

    assertThat(driver.connections).hasSize(1);
    // 한 번 찍은 사본으로 본다 (Hikari 의 스레드가 같은 목록에 더할 수 있다).
    List<String> calls = List.copyOf(driver.connections.get(0).calls);
    assertThat(calls.get(0)).isEqualTo("setNetworkTimeout=330000");
    assertThat(calls.subList(1, calls.size()))
        .as("Hikari 가 부른 %s", method)
        .anyMatch(call -> call.startsWith(method + "="));
    String logs = capture.text();
    assertThat(logs)
        .doesNotContain(SENTINEL)
        .contains("call=Connection." + method + ",")
        .contains("Driver does not support get/set network timeout");
  }

  /** 빌릴 때의 확인(쉬던 연결의 isValid) 실패: Hikari 의 경고에 감시 문구가 없고 새 연결이 나온다. */
  @Test
  void aBorrowTimeValidationFailureIsSanitized() throws Exception {
    ConnectionId id = open("borrow-check");
    try (Connection first = pools.getConnection(id)) {
      assertThat(first.isValid(1)).isTrue();
    }
    // Hikari 는 500 ms 넘게 쉰 연결만 빌릴 때 확인한다 (aliveBypassWindowMs).
    Thread.sleep(700);
    failOn(Connection.class, "isValid");

    try (Connection second = pools.getConnection(id)) {
      assertThat(second).isNotNull();
    } catch (SQLException failure) {
      assertSanitizedForTheCaller(failure);
    }

    String logs = capture.text();
    assertThat(logs)
        .doesNotContain(SENTINEL)
        .contains("call=Connection.isValid,")
        .contains("Failed to validate connection");
  }

  /** 문장 실패: 호출한 쪽은 정리된 예외를 받고, Hikari 는 같은 SQLState 와 오류 코드로 연결을 버린다 (판단이 그대로다). */
  @Test
  void aStatementFailureReachesTheCallerSanitizedAndHikariStillEvicts() throws SQLException {
    ConnectionId id = open("statement");
    try (Connection connection = pools.getConnection(id);
        Statement statement = connection.createStatement()) {
      failOn(Statement.class, "execute");
      assertThatThrownBy(() -> statement.execute("SELECT 1"))
          .satisfies(PooledConnectionSanitizingTest::assertSanitizedForTheCaller)
          .isInstanceOf(DriverCallFailedException.class);
      driver.callFailure = null;
    } catch (SQLException closeFailure) {
      assertSanitizedForTheCaller(closeFailure);
    }

    String logs = capture.text();
    assertThat(logs)
        .doesNotContain(SENTINEL)
        .contains("call=Statement.execute,")
        .contains("marked as broken because of SQLSTATE(08S01), ErrorCode(4711)");
  }

  /** 메타데이터 실패도 같다. */
  @Test
  void aMetaDataFailureReachesTheCallerSanitized() throws SQLException {
    ConnectionId id = open("metadata");
    try (Connection connection = pools.getConnection(id)) {
      DatabaseMetaData metaData = connection.getMetaData();
      failOn(DatabaseMetaData.class, "getDatabaseProductVersion");
      assertThatThrownBy(metaData::getDatabaseProductVersion)
          .isInstanceOf(DriverCallFailedException.class)
          .satisfies(PooledConnectionSanitizingTest::assertSanitizedForTheCaller);
      driver.callFailure = null;
    } catch (SQLException closeFailure) {
      assertSanitizedForTheCaller(closeFailure);
    }
    assertThat(capture.text())
        .doesNotContain(SENTINEL)
        .contains("call=DatabaseMetaData.getDatabaseProductVersion,");
  }

  /** 커밋하지 않은 채 닫으면 Hikari 가 rollback 한다: 그 실패도 정리된 예외로 호출한 쪽에 간다. */
  @Test
  void aFailingRollbackOnCloseIsSanitized() throws SQLException {
    ConnectionId id = open("rollback");
    Connection connection = pools.getConnection(id);
    connection.setAutoCommit(false);
    try (Statement statement = connection.createStatement()) {
      statement.execute("SELECT 1");
    }
    failOn(Connection.class, "rollback");

    assertThatThrownBy(connection::close)
        .isInstanceOf(DriverCallFailedException.class)
        .satisfies(PooledConnectionSanitizingTest::assertSanitizedForTheCaller);

    String logs = capture.text();
    assertThat(logs)
        .doesNotContain(SENTINEL)
        .contains("call=Connection.rollback,")
        .contains("marked as broken because of SQLSTATE(08S01), ErrorCode(4711)");
  }

  /** 빌린 연결이 남은 채 closeAll: Hikari 의 abort 와 닫기가 실패해도 로그에 감시 문구가 없다. */
  @Test
  void closeAllAbortsABorrowedConnectionWithoutTheDriverText() throws SQLException {
    ConnectionId id = open("abort");
    Connection borrowed = pools.getConnection(id);
    failOn(Connection.class, "abort", "close", "setNetworkTimeout");

    pools.closeAll();
    try {
      borrowed.close();
    } catch (SQLException | RuntimeException failure) {
      assertThat(SanitizingJdbcProxyTest.describe(failure)).doesNotContain(SENTINEL);
    }

    String logs = capture.text();
    assertThat(logs)
        .doesNotContain(SENTINEL)
        .contains("call=Connection.abort,")
        .contains("call=Connection.close,");
  }

  /**
   * 대조: 감싸지 않은 접속 경로(접속 테스트용 DataSource)를 같은 설정의 Hikari 풀에 주면 같은 문장 실패의 드라이버 글이 Hikari 의 로그와 호출한 쪽의
   * 예외에 나온다. 위 시험들의 붙잡기가 새는 글을 알아본다는 증거다.
   */
  @Test
  void controlWithoutTheWrapperTheDriverTextReachesHikariAndTheCaller() throws SQLException {
    HikariConfig config = new HikariConfig();
    config.setPoolName(HikariConnectionPools.POOL_NAME_PREFIX + "control");
    config.setMaximumPoolSize(1);
    config.setMinimumIdle(0);
    config.setReadOnly(true);
    config.setInitializationFailTimeout(-1);
    config.setConnectionTimeout(1000);
    config.setValidationTimeout(1000);
    DriverConnectDataSource unwrapped =
        DriverConnectDataSource.create(
            new FakeProviderSpi(driver),
            settings(),
            JdbcDatabaseProviderTest.password(),
            DriverConnectDataSource.Purpose.CONNECTION_TEST);
    config.setDataSource(unwrapped);
    Throwable thrown;
    try (HikariDataSource control = new HikariDataSource(config);
        Connection connection = control.getConnection();
        Statement statement = connection.createStatement()) {
      failOn(Statement.class, "execute");
      thrown =
          org.junit.jupiter.api.Assertions.assertThrows(
              SQLException.class, () -> statement.execute("SELECT 1"));
      driver.callFailure = null;
    } finally {
      unwrapped.close();
    }

    assertThat(SanitizingJdbcProxyTest.describe(thrown)).contains(SENTINEL);
    assertThat(capture.text())
        .contains("marked as broken because of SQLSTATE(08S01), ErrorCode(4711)")
        .contains(SENTINEL);
  }

  /** com.zaxxer.hikari 와 com.queryhub 를 TRACE 로 열고 루트 로거의 모든 로그를 붙잡는다. 인자와 예외 사슬 전체를 글로 돌려준다. */
  static final class TraceCapture implements AutoCloseable {
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final List<Logger> traced =
        List.of(
            (Logger) LoggerFactory.getLogger("com.zaxxer.hikari"),
            (Logger) LoggerFactory.getLogger("com.queryhub"));
    private final List<Level> previous = new ArrayList<>();
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    TraceCapture() {
      for (Logger logger : traced) {
        previous.add(logger.getLevel());
        logger.setLevel(Level.TRACE);
      }
      appender.start();
      root.addAppender(appender);
    }

    String text() {
      List<ILoggingEvent> events;
      synchronized (appender) {
        events = new ArrayList<>(appender.list);
      }
      assertThat(events).as("붙잡은 로그가 있어야 검사가 뜻이 있다").isNotEmpty();
      StringBuilder text = new StringBuilder();
      for (ILoggingEvent event : events) {
        text.append(event.getLevel()).append(' ').append(event.getFormattedMessage()).append('\n');
        Object[] arguments = event.getArgumentArray();
        if (arguments != null) {
          for (Object argument : arguments) {
            text.append("  arg ").append(argument).append('\n');
          }
        }
        appendThrowable(
            event.getThrowableProxy(), text, Collections.newSetFromMap(new IdentityHashMap<>()));
      }
      return text.toString();
    }

    private static void appendThrowable(
        IThrowableProxy proxy, StringBuilder text, Set<IThrowableProxy> seen) {
      if (proxy == null || !seen.add(proxy)) {
        return;
      }
      text.append("  ").append(proxy.getClassName()).append(": ").append(proxy.getMessage());
      text.append('\n');
      appendThrowable(proxy.getCause(), text, seen);
      for (IThrowableProxy suppressed : proxy.getSuppressed()) {
        appendThrowable(suppressed, text, seen);
      }
    }

    @Override
    public void close() {
      root.detachAppender(appender);
      appender.stop();
      for (int i = 0; i < traced.size(); i++) {
        traced.get(i).setLevel(previous.get(i));
      }
    }
  }
}
