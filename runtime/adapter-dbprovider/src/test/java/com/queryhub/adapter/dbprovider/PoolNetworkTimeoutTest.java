package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.dbprovider.DriverConnectDataSource.Purpose;
import com.queryhub.adapter.dbprovider.FakeDriver.FakeConnection;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * P1-12a AC5 (F8 amended, BACKLOG P107-5, 사람의 결정 Q7): 풀 연결은 접속 테스트와 같은 속성으로 로그인하고, {@link
 * java.sql.Driver#connect} 가 성공한 바로 뒤 HikariCP 가 연결을 보기 전에 드라이버 연결에 {@code setNetworkTimeout(실행기,
 * 330000)} 이 꼭 한 번 불린다. Hikari 는 그 값을 getNetworkTimeout 으로 읽고 연결 준비 뒤에 그 값으로 되돌린다. 그 호출이 실패하면 연결이
 * 닫히고 빌리는 쪽은 정리된 실패(분류, SQLState, 오류 코드)를 받으며, 로그와 예외 사슬에 감시 문구가 없고, 읽기 제한이 짧은 연결은 풀에 들어가지 않는다.
 */
class PoolNetworkTimeoutTest {

  private static final String SENTINEL = SanitizingJdbcProxyTest.SENTINEL;
  private static final String RAISED = "setNetworkTimeout=330000";

  private final FakeDriver driver = new FakeDriver();
  private final FakeProviderSpi spi = new FakeProviderSpi(driver);
  private final HikariConnectionPools pools =
      new HikariConnectionPools(List.of(spi), Duration.ZERO);
  private final PooledConnectionSanitizingTest.TraceCapture capture =
      new PooledConnectionSanitizingTest.TraceCapture();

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

  private DriverConnectDataSource source(Purpose purpose) {
    return DriverConnectDataSource.create(
        spi, settings(), JdbcDatabaseProviderTest.password(), purpose);
  }

  @Test
  void thePoolReadTimeoutIs330SecondsInMilliseconds() {
    assertThat(DriverConnectDataSource.POOL_NETWORK_TIMEOUT_MILLIS)
        .isEqualTo(330_000)
        .isEqualTo(QueryTimeouts.POOL_READ_TIMEOUT.toMillis());
  }

  /**
   * DataSource 만: 풀용은 로그인 뒤 드라이버 연결에 setNetworkTimeout(330000) 하나만 부르고 다른 호출은 하지 않는다 (실행기는 null 이
   * 아니다: ojdbc17 은 null 을 거부한다). 접속 테스트용은 아무것도 부르지 않는다. 둘 다 같은 속성으로 로그인한다.
   */
  @Test
  void thePoolPurposeRaisesTheReadTimeoutExactlyOnceRightAfterLogin() throws SQLException {
    try (DriverConnectDataSource pool = source(Purpose.POOL);
        DriverConnectDataSource test = source(Purpose.CONNECTION_TEST)) {
      Connection pooled = pool.getConnection();
      Connection tested = test.getConnection();

      FakeConnection pooledDriver = driver.connections.get(0);
      FakeConnection testedDriver = driver.connections.get(1);
      assertThat(pooledDriver.calls).containsExactly(RAISED);
      assertThat(pooledDriver.networkTimeout).isEqualTo(330_000);
      assertThat(pooledDriver.networkTimeoutExecutors).hasSize(1).doesNotContainNull();
      assertThat(testedDriver.calls).isEmpty();
      assertThat(testedDriver.networkTimeout).as("접속 테스트 연결의 읽기 제한 = 접속 제한 시간").isEqualTo(1000);
      assertThat(driver.seenProperties.get(0)).isEqualTo(driver.seenProperties.get(1));

      // 풀용 연결은 감싸여 있고, get/setNetworkTimeout 을 그대로 드라이버에 넘긴다 (Hikari 가 쓰는 길).
      assertThat(pooled).isNotSameAs(pooledDriver.proxy);
      assertThat(pooled.getNetworkTimeout()).isEqualTo(330_000);
      assertThat(tested).isSameAs(testedDriver.proxy);
      pooled.close();
      tested.close();
    }
  }

  /**
   * Hikari 를 거쳐: 각 풀 연결의 첫 호출이 이 setNetworkTimeout(330000) 이고, Hikari 의 첫 호출(getNetworkTimeout)이
   * 330000 을 본다. Hikari 는 연결 준비 동안 validationTimeout 으로 바꿨다가 330000 으로 되돌린다. 두 번째 연결도 같다.
   */
  @Test
  void hikariSeesTheRaisedTimeoutAndRestoresItOnEveryConnection() throws SQLException {
    ConnectionId id = new ConnectionId("raised");
    pools.open(id, settings(), JdbcDatabaseProviderTest.password());

    try (Connection first = pools.getConnection(id);
        Connection second = pools.getConnection(id)) {
      assertThat(first.getNetworkTimeout()).isEqualTo(330_000);
      assertThat(second.getNetworkTimeout()).isEqualTo(330_000);
    }

    assertThat(driver.connections).hasSize(2);
    FakeConnection firstDriver = driver.connections.get(0);
    // 한 번 찍은 사본으로 본다 (Hikari 의 스레드가 같은 목록에 더할 수 있다).
    assertThat(List.copyOf(firstDriver.calls).subList(0, 2))
        .as("우리 호출, 그다음 Hikari 의 첫 호출")
        .containsExactly(RAISED, "getNetworkTimeout=330000");
    for (FakeConnection connection : driver.connections) {
      List<String> calls = List.copyOf(connection.calls);
      assertThat(calls.get(0)).isEqualTo(RAISED);
      assertThat(calls.subList(1, calls.size()))
          .as("Hikari 의 연결 준비: validationTimeout 으로 바꿨다가 되돌린다")
          .contains("setNetworkTimeout=1000", RAISED);
      assertThat(connection.networkTimeout).isEqualTo(330_000);
    }
    assertThat(capture.text()).doesNotContain(SENTINEL);
  }

  /** DataSource 만: setNetworkTimeout 이 SQLException 이면 연결을 닫고 정리된 예외를 던진다. */
  @Test
  void aFailingSetNetworkTimeoutClosesTheConnectionAndThrowsASanitizedFailure() {
    driver.callFailure =
        (type, method) ->
            type == Connection.class && method.equals("setNetworkTimeout")
                ? SanitizingJdbcProxyTest.driverFailure()
                : null;
    try (DriverConnectDataSource pool = source(Purpose.POOL)) {
      assertThatThrownBy(pool::getConnection)
          .isInstanceOfSatisfying(
              DriverCallFailedException.class,
              failure -> {
                assertThat(failure.kind()).isEqualTo(ConnectionFailureKind.UNREACHABLE);
                assertThat(failure.getSQLState()).isEqualTo("08S01");
                assertThat(failure.getErrorCode()).isEqualTo(SanitizingJdbcProxyTest.VENDOR_CODE);
                assertThat(failure.getMessage()).isEqualTo(DriverCallFailedException.MESSAGE);
                assertThat(failure.getCause()).isNull();
                assertThat(SanitizingJdbcProxyTest.describe(failure)).doesNotContain(SENTINEL);
              });
    }
    FakeConnection connection = driver.connections.get(0);
    assertThat(connection.calls).containsExactly(RAISED, "close");
    assertThat(connection.closed).isTrue();
    assertThat(capture.text())
        .doesNotContain(SENTINEL)
        .contains("call=Connection.setNetworkTimeout,")
        .contains("kind=UNREACHABLE, sqlState=08S01, vendorCode=4711");
  }

  /** 드라이버가 RuntimeException 을 던지고 close 마저 실패해도: close 를 부르고, 정리된 CONNECTION_FAILED 만 나간다. */
  @Test
  void aRuntimeFailureAndAFailingCloseStillCloseAndStaySanitized() {
    driver.callFailure =
        (type, method) -> {
          if (type != Connection.class) {
            return null;
          }
          return switch (method) {
            case "setNetworkTimeout" -> new IllegalStateException("runtime " + SENTINEL);
            case "close" -> SanitizingJdbcProxyTest.driverFailure();
            default -> null;
          };
        };
    try (DriverConnectDataSource pool = source(Purpose.POOL)) {
      assertThatThrownBy(pool::getConnection)
          .isInstanceOfSatisfying(
              DriverCallFailedException.class,
              failure -> {
                assertThat(failure.kind()).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
                assertThat(SanitizingJdbcProxyTest.describe(failure)).doesNotContain(SENTINEL);
              });
    }
    assertThat(driver.connections.get(0).calls).containsExactly(RAISED, "close");
    assertThat(capture.text())
        .doesNotContain(SENTINEL)
        .contains("call=Connection.setNetworkTimeout,")
        .contains("call=Connection.close,");
  }

  /**
   * Hikari 를 거쳐: 모든 연결의 setNetworkTimeout 이 실패하면 빌리기는 제한 시간에 실패하고, 사슬에는 정리된 예외(분류, SQLState, 오류
   * 코드)만 있다. 만든 연결은 모두 닫히고 Hikari 는 어느 연결에도 손대지 않았다 (풀에 들어간 연결이 없다). 로그 어디에도 감시 문구가 없다.
   */
  @Test
  void throughThePoolNoConnectionWithAShortTimeoutIsPooled() {
    ConnectionId id = new ConnectionId("not-raised");
    pools.open(id, settings(), JdbcDatabaseProviderTest.password());
    driver.callFailure =
        (type, method) ->
            type == Connection.class && method.equals("setNetworkTimeout")
                ? SanitizingJdbcProxyTest.driverFailure()
                : null;

    assertThatThrownBy(() -> pools.getConnection(id))
        .isInstanceOf(SQLException.class)
        .satisfies(PooledConnectionSanitizingTest::assertSanitizedForTheCaller);
    assertThat(pools.dataSource(id).getHikariPoolMXBean().getTotalConnections()).isZero();

    pools.closeAll();
    assertThat(driver.connections).isNotEmpty();
    for (FakeConnection connection : driver.connections) {
      assertThat(connection.calls).containsExactly(RAISED, "close");
      assertThat(connection.closed).isTrue();
    }
    assertThat(capture.text())
        .doesNotContain(SENTINEL)
        .contains("call=Connection.setNetworkTimeout,");
  }
}
