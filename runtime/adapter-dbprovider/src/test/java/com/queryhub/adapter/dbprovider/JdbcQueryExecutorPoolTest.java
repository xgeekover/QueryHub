package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.queryhub.adapter.dbprovider.FakeDriver.FakeConnection;
import com.queryhub.adapter.dbprovider.JdbcQueryExecutorTest.Recorder;
import com.queryhub.adapter.dbprovider.PooledConnectionSanitizingTest.TraceCapture;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * P1-12b AC6 (BACKLOG P112A-8)와 AC8 (BACKLOG P112A-3, 사람의 결정 B3 「조회당 INFO 한 줄 (권장)」): 실제 {@link
 * HikariConnectionPools} 풀(HikariCP 7.0.2, {@link SanitizingJdbcProxy})에서 실행기를 돌린다.
 *
 * <ul>
 *   <li>가짜 PreparedStatement 가 java.sql.SQLTimeoutException 을 던지면 정리된 예외에는 클래스가 남지 않지만 분류(TIMEOUT)가
 *       남아 실행기가 TIMEOUT 으로 알린다.
 *   <li>com.queryhub 와 com.zaxxer.hikari 를 TRACE 로 연 로그에서: 실패한 조회는 실행기의 INFO 한 줄(분류, SQLState, 오류
 *       코드)이고, Statement 계열의 호출 실패 줄은 DEBUG, Connection 의 호출 실패 줄은 WARN 이다. SQL 의 감시 문구와 드라이버 메시지의
 *       감시 문구는 어느 줄에도 없다.
 *   <li>AC19 (F13, 사람의 결정 B4 「둘 다 적용 (권장)」): 조회가 아닌 문장(NOT_A_QUERY)을 실행한 연결은 풀에서 나가고 물리 연결이 닫힌다.
 *       maxPoolSize 1 의 다음 빌리기는 새 물리 연결이다. 내보내기는 SQL 과 드라이버 글을 로그에 남기지 않는다.
 *   <li>C2-R1 (Queen 의 정함, 사람의 결정 B5 의 목표): 성공한 조회만 같은 물리 연결을 다시 쓴다. 실패한 SELECT 도 그 연결을 내보내고 다음 조회는
 *       새 물리 연결에서 돈다 (cycle 2 까지 이 시험은 실패한 SELECT 가 연결을 지킨다고 보았다).
 *   <li>AC20 (F14, 사람의 결정 B5 「사후 감지+기록 (권장)」): 첫 결과 집합 다음에 결과가 더 있는 호출(MULTIPLE_STATEMENTS)도 연결을
 *       풀에서 내보낸다. 소비자는 아무것도 받지 않는다.
 *   <li>P2-05 AC19: SQL 을 검사한 DB 종류와 풀의 종류가 다르면 연결을 빌리지 않는다. 열린 풀이 없을 때와 같은 실패(CONNECTION_FAILED)다.
 * </ul>
 */
class JdbcQueryExecutorPoolTest {

  private static final String SQL_SENTINEL = "SENTINEL-sql-7c21";
  private static final String SQL = "SELECT '" + SQL_SENTINEL + "' FROM t";
  private static final String DRIVER_SENTINEL = SanitizingJdbcProxyTest.SENTINEL;
  private static final ConnectionId ID = new ConnectionId("query-pool");

  private final FakeDriver driver = new FakeDriver();
  private final FakeProviderSpi spi = new FakeProviderSpi(driver);
  private final HikariConnectionPools pools =
      new HikariConnectionPools(List.of(spi), Duration.ZERO);
  private final JdbcQueryExecutor executor = new JdbcQueryExecutor(pools, List.of(spi));

  @AfterEach
  void closeAll() {
    driver.callFailure = null;
    driver.preparedReturnsResultSet = true;
    driver.preparedNextUpdateCount = -1;
    pools.closeAll();
  }

  private void open() {
    ConnectionSettings settings =
        new ConnectionSettings(
            DatabaseType.POSTGRESQL,
            "db.example.com",
            5432,
            "app",
            "app_user",
            Duration.ofSeconds(1),
            1,
            Map.of());
    assertThat(pools.ensureOpen(ID, 1, settings, JdbcDatabaseProviderTest.password())).isTrue();
  }

  private QueryFailedException expectFailure() {
    Throwable thrown =
        catchThrowable(
            () ->
                executor.execute(
                    ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder()));
    assertThat(thrown).isExactlyInstanceOf(QueryFailedException.class);
    assertThat(SanitizingJdbcProxyTest.describe(thrown))
        .doesNotContain(DRIVER_SENTINEL)
        .doesNotContain(SQL_SENTINEL);
    assertThat(thrown.getCause()).isNull();
    return (QueryFailedException) thrown;
  }

  @Test
  void aQueryRunsThroughThePoolInAReadOnlyTransactionAndNeverCommits() throws SQLException {
    open();
    driver.resultRows = 3;
    Recorder recorder = new Recorder();

    QueryResultSummary summary =
        executor.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), recorder);

    assertThat(summary.rowCount()).isEqualTo(3);
    assertThat(recorder.rows.get(2)).containsExactly(new QueryValue.Integer(3));
    FakeConnection connection = driver.connections.get(0);
    assertThat(connection.executed).containsExactly(JdbcQueryExecutor.SET_TRANSACTION_READ_ONLY);
    assertThat(connection.calls).doesNotContain("commit");
    // 한 번 찍은 사본으로 본다: Hikari 의 스레드가 같은 목록에 더하는 동안 subList 는 ConcurrentModificationException 을 던진다.
    List<String> calls = List.copyOf(connection.calls);
    int prepare = calls.indexOf("prepareStatement");
    assertThat(prepare).isPositive();
    assertThat(calls.subList(0, prepare)).contains("setAutoCommit", "rollback", "createStatement");
    assertThat(calls.subList(prepare, calls.size())).contains("rollback");
    assertThat(connection.statementCalls)
        .contains(
            "PreparedStatement.setQueryTimeout",
            "PreparedStatement.setMaxRows",
            "PreparedStatement.setFetchSize",
            "PreparedStatement.execute",
            "ResultSet.close",
            "PreparedStatement.close");
    try (Connection next = pools.getConnection(ID)) {
      assertThat(next.getAutoCommit()).as("풀이 자동 커밋을 되돌렸다").isTrue();
      assertThat(next.isReadOnly()).isTrue();
    }
  }

  /**
   * P2-05 AC19 (review A R3): 조회 A 를 ORACLE 규칙으로 검사한 뒤, 관리자가 그 행을 MARIADB 로 바꾸고 다른 조회가 새 풀을 연다. A 는
   * 새 풀의 연결을 빌리지 않는다: 드라이버는 접속도 문장도 받지 않고, 실패는 풀이 닫혔을 때와 같다. 같은 풀에서 종류가 맞는 조회는 돈다.
   */
  @Test
  void aQueryNeverRunsOnAPoolOfAnotherDatabaseTypeThanTheInspectedOne() {
    FakeDriver oracleDriver = new FakeDriver();
    FakeDriver mariaDriver = new FakeDriver();
    List<FakeProviderSpi> providers =
        List.of(
            new FakeProviderSpi(oracleDriver, DatabaseType.ORACLE, Map.of()),
            new FakeProviderSpi(mariaDriver, DatabaseType.MARIADB, Map.of()));
    try (HikariConnectionPools both = new HikariConnectionPools(providers, Duration.ZERO)) {
      JdbcQueryExecutor onBoth = new JdbcQueryExecutor(both, providers);
      both.ensureOpen(ID, 1, settings(DatabaseType.ORACLE), JdbcDatabaseProviderTest.password());
      both.ensureOpen(ID, 2, settings(DatabaseType.MARIADB), JdbcDatabaseProviderTest.password());
      Recorder refused = new Recorder();

      Throwable mismatch =
          catchThrowable(
              () -> onBoth.execute(ID, DatabaseType.ORACLE, ReadOnlyQuery.of(SQL), refused));

      assertThat(mariaDriver.connects).as("종류가 다른 풀의 접속").hasValue(0);
      assertThat(mariaDriver.connections).isEmpty();
      assertThat(oracleDriver.connects).hasValue(0);
      assertThat(refused.rows).isEmpty();
      assertThat(both.isOpen(ID)).as("다른 조회의 풀은 그대로다").isTrue();

      mariaDriver.resultRows = 1;
      Recorder accepted = new Recorder();
      onBoth.execute(ID, DatabaseType.MARIADB, ReadOnlyQuery.of(SQL), accepted);
      assertThat(accepted.rows).as("대조: 종류가 맞는 조회").hasSize(1);
      assertThat(mariaDriver.connects).hasValue(1);

      both.close(ID);
      Throwable notOpen =
          catchThrowable(
              () ->
                  onBoth.execute(ID, DatabaseType.MARIADB, ReadOnlyQuery.of(SQL), new Recorder()));
      for (Throwable failure : List.of(mismatch, notOpen)) {
        assertThat(failure)
            .isInstanceOfSatisfying(
                QueryFailedException.class,
                query -> assertThat(query.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED))
            .hasNoCause();
        assertThat(failure).hasMessage(notOpen.getMessage());
      }
    }
  }

  private static ConnectionSettings settings(DatabaseType type) {
    return new ConnectionSettings(
        type, "db.example.com", 5432, "app", "app_user", Duration.ofSeconds(1), 1, Map.of());
  }

  /** AC6: SQLTimeoutException 의 클래스는 정리로 사라지지만 분류 TIMEOUT 이 남는다. */
  @Test
  void aSqlTimeoutExceptionFromThePreparedStatementIsReportedAsTimeout() {
    open();
    driver.callFailure =
        (type, method) ->
            type == PreparedStatement.class && method.equals("execute")
                ? new SQLTimeoutException("statement timed out " + DRIVER_SENTINEL)
                : null;

    QueryFailedException failure = expectFailure();

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.TIMEOUT);
    List<String> calls = List.copyOf(driver.connections.get(0).calls);
    assertThat(calls.subList(calls.indexOf("prepareStatement"), calls.size())).contains("rollback");
    assertThat(calls).doesNotContain("commit");
  }

  /** AC8: 실패한 조회는 실행기의 INFO 한 줄. Statement 계열의 호출 실패 줄은 DEBUG. SQL 과 드라이버 글은 어디에도 없다. */
  @Test
  void aFailedQueryLogsOneInfoLineAndTheStatementLineDropsToDebug() {
    open();
    driver.callFailure =
        (type, method) ->
            type == PreparedStatement.class && method.equals("execute")
                ? new SQLException("ORA-00942 near " + DRIVER_SENTINEL, "42000", 942)
                : null;
    List<ILoggingEvent> events;
    String text;
    try (TraceCapture trace = new TraceCapture();
        LogCapture capture = new LogCapture()) {
      QueryFailedException failure = expectFailure();
      assertThat(failure.kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
      events = capture.events();
      text = trace.text();
    }

    assertThat(text).doesNotContain(SQL_SENTINEL).doesNotContain(DRIVER_SENTINEL);
    List<ILoggingEvent> executorLines = linesOf(events, JdbcQueryExecutor.class.getName());
    assertThat(executorLines).hasSize(1);
    ILoggingEvent line = executorLines.get(0);
    assertThat(line.getLevel()).isEqualTo(Level.INFO);
    assertThat(line.getFormattedMessage())
        .contains("type=POSTGRESQL")
        .contains("kind=QUERY_FAILED")
        .contains("sqlState=42000")
        .contains("vendorCode=942")
        .contains("elapsedMs=");
    List<ILoggingEvent> statementLines = withMessage(events, "call=PreparedStatement.execute,");
    assertThat(statementLines).isNotEmpty();
    assertThat(statementLines).allSatisfy(e -> assertThat(e.getLevel()).isEqualTo(Level.DEBUG));
  }

  /** AC8: Connection 의 호출 실패 줄은 WARN 그대로이고 실행기의 줄은 하나다. */
  @Test
  void aConnectionLevelFailureStillLogsAtWarn() {
    open();
    driver.callFailure =
        (type, method) ->
            type == Connection.class && method.equals("setAutoCommit")
                ? SanitizingJdbcProxyTest.driverFailure()
                : null;
    List<ILoggingEvent> events;
    String text;
    try (TraceCapture trace = new TraceCapture();
        LogCapture capture = new LogCapture()) {
      QueryFailedException failure = expectFailure();
      assertThat(failure.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED);
      assertThat(failure.sqlState()).isEqualTo("08S01");
      events = capture.events();
      text = trace.text();
    }

    assertThat(text).doesNotContain(SQL_SENTINEL).doesNotContain(DRIVER_SENTINEL);
    assertThat(linesOf(events, JdbcQueryExecutor.class.getName()))
        .singleElement()
        .satisfies(e -> assertThat(e.getLevel()).isEqualTo(Level.INFO));
    List<ILoggingEvent> connectionLines = withMessage(events, "call=Connection.setAutoCommit,");
    assertThat(connectionLines).isNotEmpty();
    assertThat(connectionLines).allSatisfy(e -> assertThat(e.getLevel()).isEqualTo(Level.WARN));
  }

  /**
   * AC19: NOT_A_QUERY 뒤 그 연결은 풀에서 나가고(물리 연결이 닫힌다) maxPoolSize 1 의 다음 조회는 새 물리 연결에서 돈다. 다음 조회도 처음부터
   * 읽기 전용 틀이다. 실행기의 INFO 한 줄 말고는 내보내기가 남긴 줄에 SQL 과 드라이버 글이 없다.
   */
  @Test
  void aNotAQueryEvictsItsConnectionAndTheNextQueryGetsANewPhysicalConnection() throws Exception {
    open();
    driver.preparedReturnsResultSet = false;
    String text;
    List<ILoggingEvent> events;
    try (TraceCapture trace = new TraceCapture();
        LogCapture capture = new LogCapture()) {
      QueryFailedException failure = expectFailure();
      assertThat(failure.kind()).isEqualTo(QueryFailureKind.NOT_A_QUERY);
      FakeConnection first = driver.connections.get(0);
      assertThat(awaitClosed(first)).as("내보낸 물리 연결이 닫혔다").isTrue();

      driver.preparedReturnsResultSet = true;
      driver.resultRows = 1;
      QueryResultSummary next =
          executor.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder());
      assertThat(next.rowCount()).isEqualTo(1);
      events = capture.events();
      text = trace.text();
    }

    assertThat(driver.connections).as("새 물리 연결").hasSize(2);
    FakeConnection first = driver.connections.get(0);
    FakeConnection second = driver.connections.get(1);
    List<String> firstCalls = List.copyOf(first.calls);
    assertThat(firstCalls.subList(firstCalls.indexOf("prepareStatement"), firstCalls.size()))
        .contains("rollback");
    assertThat(first.calls).doesNotContain("commit");
    assertThat(second.closed.get()).as("새 연결은 풀로 돌아갔다").isFalse();
    assertThat(second.executed).containsExactly(JdbcQueryExecutor.SET_TRANSACTION_READ_ONLY);
    assertThat(text).doesNotContain(SQL_SENTINEL).doesNotContain(DRIVER_SENTINEL);
    assertThat(linesOf(events, JdbcQueryExecutor.class.getName()))
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.getLevel()).isEqualTo(Level.INFO);
              assertThat(e.getFormattedMessage()).contains("kind=NOT_A_QUERY");
            });
  }

  /**
   * AC20: 첫 결과 집합 다음에 갱신 수가 있으면(한 호출에 문장이 더 있었다) MULTIPLE_STATEMENTS 이고 소비자는 열도 행도 받지 않는다. 그 연결은
   * 풀에서 나가고(물리 연결이 닫힌다) maxPoolSize 1 의 다음 조회는 새 물리 연결에서 돈다. 실행기의 INFO 한 줄이 분류를 알린다.
   */
  @Test
  void multipleStatementsEvictTheirConnectionAndTheConsumerGetsNothing() throws Exception {
    open();
    driver.resultRows = 2;
    driver.preparedNextUpdateCount = 0;
    Recorder recorder = new Recorder();
    List<ILoggingEvent> events;
    try (LogCapture capture = new LogCapture()) {
      Throwable thrown =
          catchThrowable(
              () -> executor.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), recorder));
      assertThat(thrown).isExactlyInstanceOf(QueryFailedException.class);
      assertThat(((QueryFailedException) thrown).kind())
          .isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
      assertThat(awaitClosed(driver.connections.get(0))).as("내보낸 물리 연결이 닫혔다").isTrue();

      driver.preparedNextUpdateCount = -1;
      QueryResultSummary next =
          executor.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder());
      assertThat(next.rowCount()).isEqualTo(2);
      events = capture.events();
    }

    assertThat(recorder.columnCalls).isZero();
    assertThat(recorder.rows).isEmpty();
    assertThat(driver.connections).as("새 물리 연결").hasSize(2);
    assertThat(driver.connections.get(0).calls).doesNotContain("commit");
    assertThat(driver.connections.get(1).closed.get()).as("새 연결은 풀로 돌아갔다").isFalse();
    assertThat(linesOf(events, JdbcQueryExecutor.class.getName()))
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.getLevel()).isEqualTo(Level.INFO);
              assertThat(e.getFormattedMessage()).contains("kind=MULTIPLE_STATEMENTS");
            });
  }

  /**
   * C2-R1: 성공한 조회 둘은 같은 물리 연결 하나에서 돈다. 실패한 SELECT(42000) 는 그 연결을 내보내고(물리 연결이 닫힌다) maxPoolSize 1 의
   * 다음 조회는 새 물리 연결에서 돈다. 실행기의 줄은 실패한 조회의 INFO 한 줄뿐이다 (내보내기는 줄을 더하지 않는다).
   */
  @Test
  void successfulQueriesKeepTheirPhysicalConnectionAndAFailedSelectIsEvicted() throws Exception {
    open();
    driver.resultRows = 1;
    List<ILoggingEvent> events;
    try (LogCapture capture = new LogCapture()) {
      executor.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder());
      executor.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder());
      assertThat(driver.connections).as("성공한 두 조회의 물리 연결").hasSize(1);
      assertThat(driver.connections.get(0).closed.get()).isFalse();

      driver.callFailure =
          (type, method) ->
              type == PreparedStatement.class && method.equals("execute")
                  ? new SQLException("ORA-00942 near " + DRIVER_SENTINEL, "42000", 942)
                  : null;
      assertThat(expectFailure().kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
      assertThat(awaitClosed(driver.connections.get(0))).as("내보낸 물리 연결이 닫혔다").isTrue();
      driver.callFailure = null;
      executor.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder());
      events = capture.events();
    }

    assertThat(driver.connections).as("실패 뒤 새 물리 연결").hasSize(2);
    assertThat(driver.connections.get(1).closed.get()).as("새 연결은 풀로 돌아갔다").isFalse();
    assertThat(driver.connections.get(0).calls).doesNotContain("commit");
    assertThat(linesOf(events, JdbcQueryExecutor.class.getName()))
        .singleElement()
        .satisfies(e -> assertThat(e.getFormattedMessage()).contains("kind=QUERY_FAILED"));
  }

  private static boolean awaitClosed(FakeConnection connection) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (!connection.closed.get() && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    return connection.closed.get();
  }

  /** 열린 풀이 없으면 빌리기 실패: CONNECTION_FAILED. */
  @Test
  void withoutAnOpenPoolTheQueryIsAConnectionFailure() {
    QueryFailedException failure = expectFailure();

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED);
    assertThat(driver.connects).hasValue(0);
  }

  private static List<ILoggingEvent> linesOf(List<ILoggingEvent> events, String logger) {
    return events.stream().filter(e -> e.getLoggerName().equals(logger)).toList();
  }

  private static List<ILoggingEvent> withMessage(List<ILoggingEvent> events, String part) {
    return events.stream().filter(e -> e.getFormattedMessage().contains(part)).toList();
  }
}
