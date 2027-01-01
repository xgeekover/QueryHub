package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.application.query.RowConsumer;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.query.ColumnInfo;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.io.IOException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P1-12b AC4 (F4, BACKLOG P110-1), AC5 (F5, F8): 가짜 JDBC 로 실행기의 호출 순서, 언제나 되돌리고 닫기, 커밋 없음, 읽기 전용
 * 실행을 할 수 없는 종류의 거부, 최대 행 수와 잘림, 행 사이의 기한을 본다.
 *
 * <p>P1-12b AC19 (F13, 사람의 결정 B4 「둘 다 적용 (권장)」): Provider 의 세션 되돌리기 문장은 처음의 rollback 뒤, SET
 * TRANSACTION READ ONLY 앞에 실행한다 (없는 Provider 는 아무것도 보내지 않는다). 조회가 아닌 문장(NOT_A_QUERY)은 되돌린 다음 연결을
 * 풀에서 내보내고 닫지 않는다.
 *
 * <p>C2-R1 (Queen 의 정함, 사람의 결정 B5 의 목표를 모든 DB 에): 성공한 조회(멈춤과 잘림 포함)만 되돌린 다음 닫아 풀에 돌려준다. 틀이 시작된 뒤의
 * 실패는 모두 되돌린 다음 내보낸다 (cycle 2 까지 「되돌리고 닫기」를 보던 실패 갈래의 시험이 「되돌리고 내보내기」로 바뀌었다).
 *
 * <p>P1-12b AC20 (F14, 사람의 결정 B5 「사후 감지+기록 (권장)」): execute 와 getResultSet 다음, 소비자에게 열이나 행을 주기 전에 첫
 * 결과 집합을 연 채({@code getMoreResults(KEEP_CURRENT_RESULT)}, 인자 2)로 다음 결과를 본다. 결과 집합이나 갱신 수가 더 있으면 되돌린
 * 다음 연결을 내보내고 MULTIPLE_STATEMENTS 다. 결과가 하나뿐이면 그대로다 (호출 순서 시험 둘에 그 두 호출이 들어갔다: F14 가 AC4 의 순서를 바꾼
 * 곳이다).
 *
 * <p>P1-12c AC1 (C3A-R1): 실패 갈래의 rollback 이 Error 를 던져도 내보내기는 한 번 하고 먼저 난 실패를 던진다. 소비자가 몰래 던진
 * checked 예외도 되돌린 다음 내보내고 그 예외를 바꾸지 않고 던진다. P1-12c A-R4: 실패 갈래의 내보내기와 닫기가 Error 를 던져도 먼저 난 실패와 그
 * INFO 줄이 그대로다.
 *
 * <p>P1-12c AC6, AC7 (F8-F12, AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」, 사람의 결정 C2 「기록 + NOCOUNT 되돌리기 (권장)」): SQL
 * Server 처럼 설정한 가짜 Provider ({@link #sqlServer}: ROLLBACK_ONLY_TRANSACTION, AFTER_ROWS, SET NOCOUNT
 * OFF. 실제 SqlServerJdbcProvider 가 이 세 값을 돌려주는지는 SqlServerJdbcProviderTest 가 고정한다)로 호출 순서와 실패 갈래를
 * 본다. 실제 SQL Server 에서는 확인하지 않았다.
 *
 * <p>모든 시험 끝에 {@link #neverCommits()} 가 commit 과 setAutoCommit(true) 가 한 번도 불리지 않았는지 본다.
 */
class JdbcQueryExecutorTest {

  private static final ConnectionId ID = new ConnectionId("q1");
  private static final String SQL = "SELECT n FROM numbers";
  private static final String SENTINEL = "SENTINEL-drv-5e0d";

  private final FakeJdbc jdbc = new FakeJdbc();
  private final FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());

  /** P1-12c: SQL Server 처럼 설정한 Provider (클래스 설명). */
  private final FakeProviderSpi sqlServer = sqlServerLike();

  private final AtomicLong now = new AtomicLong(1_000_000_000L);
  private final JdbcQueryExecutor executor =
      new JdbcQueryExecutor((id, type) -> jdbc.lease(), List.of(spi, sqlServer), now::get);

  @AfterEach
  void neverCommits() {
    assertThat(jdbc.calls)
        .noneMatch(call -> call.startsWith("Connection.commit"))
        .doesNotContain("Connection.setAutoCommit(true)");
  }

  private static FakeProviderSpi sqlServerLike() {
    FakeProviderSpi provider =
        new FakeProviderSpi(new FakeDriver(), DatabaseType.MSSQL, java.util.Map.of());
    provider.readOnlyMode = ReadOnlyMode.ROLLBACK_ONLY_TRANSACTION;
    provider.moreResults = MoreResultsCheck.AFTER_ROWS;
    provider.sessionResets = List.of("SET NOCOUNT OFF");
    return provider;
  }

  private QueryResultSummary run(ReadOnlyQuery query, Recorder recorder) {
    return executor.execute(ID, DatabaseType.POSTGRESQL, query, recorder);
  }

  private static void assertEndsWithRollbackThenClose(List<String> recorded) {
    List<String> calls = List.copyOf(recorded);
    assertThat(calls).hasSizeGreaterThanOrEqualTo(2);
    assertThat(calls.subList(calls.size() - 2, calls.size()))
        .containsExactly("Connection.rollback()", "Connection.close()");
    assertThat(calls).doesNotContain("Pool.evict()");
  }

  /**
   * 기록된 호출의 마지막 n 개. 한 번 찍은 사본의 subList 다 (다른 스레드가 같은 목록에 더하는 동안 원본의 subList 는
   * ConcurrentModificationException 을 던질 수 있다). 기록이 n 개보다 적으면 원본의 subList 처럼
   * IndexOutOfBoundsException 이다.
   */
  private static List<String> lastCalls(List<String> recorded, int n) {
    List<String> snapshot = List.copyOf(recorded);
    return snapshot.subList(snapshot.size() - n, snapshot.size());
  }

  /** C2-R1: 틀이 시작된 뒤의 실패. 되돌린 다음 내보내고 닫지 않는다 (물리 연결은 풀이 닫는다). */
  private static void assertEndsWithRollbackThenEvict(List<String> recorded) {
    List<String> calls = List.copyOf(recorded);
    assertThat(calls).hasSizeGreaterThanOrEqualTo(2);
    assertThat(calls.subList(calls.size() - 2, calls.size()))
        .containsExactly("Connection.rollback()", "Pool.evict()");
    assertThat(calls).containsOnlyOnce("Pool.evict()").doesNotContain("Connection.close()");
  }

  // ---- AC4: 호출 순서 ----

  @Test
  void theReadOnlyFrameRunsInThisExactOrderAndEndsWithRollbackThenClose() {
    jdbc.results = FakeJdbc.numbers(2);
    Recorder recorder = new Recorder();

    QueryResultSummary summary = run(ReadOnlyQuery.of(SQL), recorder);

    assertThat(jdbc.calls)
        .containsExactly(
            "Connection.setAutoCommit(false)",
            "Connection.rollback()",
            "Connection.createStatement()",
            "Statement.execute(SET TRANSACTION READ ONLY)",
            "Statement.close()",
            "Connection.nativeSQL(" + SQL + ")",
            "Connection.prepareStatement(" + SQL + ",1003,1007)",
            "PreparedStatement.setQueryTimeout(30)",
            "PreparedStatement.setMaxRows(1001)",
            "PreparedStatement.setFetchSize(500)",
            "PreparedStatement.execute()",
            "PreparedStatement.getResultSet()",
            "PreparedStatement.getMoreResults(2)",
            "PreparedStatement.getUpdateCount()",
            "PreparedStatement.close()",
            "Connection.rollback()",
            "Connection.close()");
    assertThat(jdbc.results.calls).contains("close()");
    assertThat(jdbc.borrows).hasValue(1);
    assertThat(summary.rowCount()).isEqualTo(2);
    assertThat(summary.truncated()).isFalse();
    assertThat(recorder.rows)
        .containsExactly(List.of(new QueryValue.Integer(1)), List.of(new QueryValue.Integer(2)));
  }

  @Test
  void theLimitsComeFromTheQuery() {
    ReadOnlyQuery query =
        ReadOnlyQuery.of(SQL)
            .withTimeout(Duration.ofMillis(6_100))
            .withMaxRows(100_000)
            .withFetchSize(5_000);

    run(query, new Recorder());

    assertThat(jdbc.calls)
        .contains(
            "PreparedStatement.setQueryTimeout(7)",
            "PreparedStatement.setMaxRows(100001)",
            "PreparedStatement.setFetchSize(5000)");
  }

  @Test
  void aFailingExecuteRollsBackThenEvictsAndIsClassified() {
    jdbc.failure =
        call ->
            call.equals("PreparedStatement.execute")
                ? new SQLException("driver said " + SENTINEL, "42000", 942)
                : null;

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(failure.sqlState()).isEqualTo("42000");
    assertThat(failure.vendorCode()).isEqualTo(942);
    assertThat(jdbc.calls).contains("PreparedStatement.close()");
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  @Test
  void aConsumerExceptionIsRethrownAfterRollbackThenEvict() {
    jdbc.results = FakeJdbc.numbers(3);
    IllegalStateException bug = new IllegalStateException("consumer bug");
    Recorder recorder = new Recorder();
    recorder.onRow =
        values -> {
          throw bug;
        };

    assertThat(catchThrowable(() -> run(ReadOnlyQuery.of(SQL), recorder))).isSameAs(bug);
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  @Test
  void aConsumerThatThrowsOnTheColumnsAlsoEndsWithRollbackThenEvict() {
    IllegalStateException bug = new IllegalStateException("columns bug");
    Recorder recorder = new Recorder();
    recorder.onColumns =
        () -> {
          throw bug;
        };

    assertThat(catchThrowable(() -> run(ReadOnlyQuery.of(SQL), recorder))).isSameAs(bug);
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  // ---- P1-12c AC1 (C3A-R1): 어떤 실패도 틀을 끝낸다 ----

  /**
   * C3A-R1 (a): 실패 갈래의 rollback 이 Error(AssertionError)를 던져도 연결은 한 번 내보내고(닫지 않는다) 먼저 난 실패를 던진다:
   * execute 의 SQLException (분류한 조회 실패), NOT_A_QUERY, 소비자의 예외 (같은 객체, 덧붙은 예외 없음). 그다음 성공한 조회는 그대로
   * 되돌리고 닫는다.
   */
  @Test
  void aRollbackErrorOnAFailurePathStillEvictsOnceAndTheOriginalFailureIsThrown() {
    for (FakeProviderSpi provider : List.of(spi, sqlServer)) {
      DatabaseType type = provider.type();
      jdbc.calls.clear();
      Function<String, Throwable> secondRollback =
          failOnce("Connection.rollback", 2, new AssertionError("rollback error " + SENTINEL));
      jdbc.failure =
          call ->
              call.equals("PreparedStatement.execute")
                  ? new SQLException("driver said " + SENTINEL, "42000", 942)
                  : secondRollback.apply(call);
      QueryFailedException failed = expectQueryFailure(type, ReadOnlyQuery.of(SQL), new Recorder());
      assertThat(failed.kind()).as("%s: execute", type).isEqualTo(QueryFailureKind.QUERY_FAILED);
      assertThat(failed.sqlState()).isEqualTo("42000");
      assertThat(failed.vendorCode()).isEqualTo(942);
      assertThat(failed.getSuppressed()).isEmpty();
      assertEndsWithRollbackThenEvict(jdbc.calls);

      jdbc.calls.clear();
      jdbc.returnsResultSet = false;
      jdbc.failure =
          failOnce("Connection.rollback", 2, new AssertionError("rollback error " + SENTINEL));
      QueryFailedException notAQuery =
          expectQueryFailure(type, ReadOnlyQuery.of("DELETE FROM t"), new Recorder());
      assertThat(notAQuery.kind())
          .as("%s: NOT_A_QUERY", type)
          .isEqualTo(QueryFailureKind.NOT_A_QUERY);
      assertEndsWithRollbackThenEvict(jdbc.calls);
      jdbc.returnsResultSet = true;

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(2);
      jdbc.failure =
          failOnce("Connection.rollback", 2, new AssertionError("rollback error " + SENTINEL));
      IllegalStateException bug = new IllegalStateException("consumer bug");
      Recorder throwing = new Recorder();
      throwing.onRow =
          values -> {
            throw bug;
          };
      Throwable thrown =
          catchThrowable(() -> executor.execute(ID, type, ReadOnlyQuery.of(SQL), throwing));
      assertThat(thrown).as("%s: 소비자의 예외", type).isSameAs(bug);
      assertThat(bug.getSuppressed()).isEmpty();
      assertEndsWithRollbackThenEvict(jdbc.calls);

      jdbc.calls.clear();
      jdbc.failure = call -> null;
      jdbc.results = FakeJdbc.numbers(1);
      executor.execute(ID, type, ReadOnlyQuery.of(SQL), new Recorder());
      assertEndsWithRollbackThenClose(jdbc.calls);
    }
  }

  /**
   * C3A-R1 (b): 소비자가 몰래 던진 checked 예외(어느 catch 에도 맞지 않던 갈래)도 되돌린 다음 내보내고, 같은 예외 객체가 바꾸지 않고 나온다. 열
   * 목록과 행 두 자리 모두. 그다음 성공한 조회는 그대로 되돌리고 닫는다.
   */
  @Test
  void
      aSneakyThrownCheckedExceptionFromTheConsumerEndsWithRollbackThenEvictAndPropagatesUnchanged() {
    for (FakeProviderSpi provider : List.of(spi, sqlServer)) {
      DatabaseType type = provider.type();
      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(3);
      IOException checked = new IOException("checked " + SENTINEL);
      Recorder onRow = new Recorder();
      onRow.onRow =
          values -> {
            throw sneaky(checked);
          };

      Throwable thrown =
          catchThrowable(() -> executor.execute(ID, type, ReadOnlyQuery.of(SQL), onRow));

      assertThat(thrown).as("%s: 행", type).isSameAs(checked);
      assertThat(checked.getSuppressed()).isEmpty();
      assertThat(checked.getCause()).isNull();
      assertThat(onRow.rows).hasSize(1);
      assertThat(jdbc.calls).containsOnlyOnce("Pool.evict()");
      assertEndsWithRollbackThenEvict(jdbc.calls);

      jdbc.calls.clear();
      IOException onColumnsChecked = new IOException("columns " + SENTINEL);
      Recorder onColumns = new Recorder();
      onColumns.onColumns =
          () -> {
            throw sneaky(onColumnsChecked);
          };
      assertThat(catchThrowable(() -> executor.execute(ID, type, ReadOnlyQuery.of(SQL), onColumns)))
          .as("%s: 열 목록", type)
          .isSameAs(onColumnsChecked);
      assertEndsWithRollbackThenEvict(jdbc.calls);

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(2);
      executor.execute(ID, type, ReadOnlyQuery.of(SQL), new Recorder());
      assertEndsWithRollbackThenClose(jdbc.calls);
    }
  }

  /** 컴파일러가 모르게 checked 예외를 던진다 (소비자 계약을 어긴 코드의 흉내). */
  @SuppressWarnings("unchecked")
  private static <T extends Throwable> RuntimeException sneaky(Throwable failure) throws T {
    throw (T) failure;
  }

  @Test
  void aConsumerThatStopsEarlyEndsWithRollbackThenCloseAndIsNotTruncated() {
    jdbc.results = FakeJdbc.numbers(5);
    Recorder recorder = new Recorder();
    recorder.onRow = values -> RowConsumer.Next.STOP;

    QueryResultSummary summary = run(ReadOnlyQuery.of(SQL), recorder);

    assertThat(summary.rowCount()).isEqualTo(1);
    assertThat(summary.truncated()).isFalse();
    assertThat(recorder.rows).hasSize(1);
    assertEndsWithRollbackThenClose(jdbc.calls);
  }

  @Test
  void aValueReadFailureEndsWithRollbackThenEvict() {
    jdbc.results = FakeJdbc.numbers(2);
    jdbc.results.failure =
        call -> call.equals("getLong") ? new SQLException(SENTINEL, "22003", 1) : null;

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(failure.sqlState()).isEqualTo("22003");
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  /**
   * NOT_A_QUERY: 되돌린 다음 연결을 풀에서 내보낸다 (P1-12b F13). 내보낸 연결은 닫지 않는다 (물리 연결은 풀이 닫는다). 이 끝은 F13 이 AC4 의
   * 「되돌리고 닫기」를 바꾼 곳이다.
   */
  @Test
  void aStatementWithoutAResultSetIsNotAQueryAndIsRolledBackThenEvicted() {
    jdbc.returnsResultSet = false;
    Recorder recorder = new Recorder();

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of("DELETE FROM t"), recorder);

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.NOT_A_QUERY);
    assertThat(failure.sqlState()).isNull();
    assertThat(failure.getSuppressed()).isEmpty();
    assertThat(recorder.columnCalls).isZero();
    assertThat(jdbc.calls).doesNotContain("PreparedStatement.getResultSet()");
    assertThat(jdbc.calls).contains("PreparedStatement.close()");
    assertThat(lastCalls(jdbc.calls, 2)).containsExactly("Connection.rollback()", "Pool.evict()");
    assertThat(jdbc.calls).doesNotContain("Connection.close()");
  }

  /** NOT_A_QUERY 인데 풀이 이미 닫혀 내보내지 못하면 보통처럼 닫는다 (닫힌 풀은 돌려받은 연결을 닫는다). */
  @Test
  void aNotAQueryWhoseConnectionCannotBeEvictedIsClosedNormally() {
    jdbc.returnsResultSet = false;
    jdbc.evictable = false;

    QueryFailedException failure =
        expectQueryFailure(ReadOnlyQuery.of("SET SESSION x = 1"), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.NOT_A_QUERY);
    assertThat(lastCalls(jdbc.calls, 3))
        .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");
  }

  /**
   * C2-R1: 성공한 조회(끝까지, 소비자의 멈춤, 잘림)만 내보내지 않고 되돌린 뒤 닫아 풀에 돌려준다. 실패한 SELECT 는 내보낸다 (cycle 2 까지는 이 시험이
   * 실패한 SELECT 도 닫는다고 보았다: {@code normalQueriesAndFailedSelectsAreNeverEvicted}).
   */
  @Test
  void onlySuccessfulQueriesReturnTheirConnectionAndAFailedSelectIsEvicted() {
    for (MoreResultsCheck check : MoreResultsCheck.values()) {
      spi.moreResults = check;
      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(2);
      run(ReadOnlyQuery.of(SQL), new Recorder());
      assertEndsWithRollbackThenClose(jdbc.calls);

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(3);
      Recorder stopping = new Recorder();
      stopping.onRow = values -> RowConsumer.Next.STOP;
      run(ReadOnlyQuery.of(SQL), stopping);
      assertEndsWithRollbackThenClose(jdbc.calls);

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(5);
      assertThat(run(ReadOnlyQuery.of(SQL).withMaxRows(3), new Recorder()).truncated()).isTrue();
      assertEndsWithRollbackThenClose(jdbc.calls);

      jdbc.calls.clear();
      jdbc.failure =
          call ->
              call.equals("PreparedStatement.execute")
                  ? new SQLException("driver said " + SENTINEL, "42000", 942)
                  : null;
      assertThat(expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder()).kind())
          .as("%s: 실패한 SELECT", check)
          .isEqualTo(QueryFailureKind.QUERY_FAILED);
      assertEndsWithRollbackThenEvict(jdbc.calls);
      jdbc.failure = call -> null;
    }
  }

  // ---- AC20 (F14): 한 호출의 여러 결과 ----

  /**
   * 첫 결과 집합 다음에 결과 집합이 또 있으면: 소비자는 열도 행도 받지 않고, 되돌린 다음 연결을 내보내며(닫지 않는다) MULTIPLE_STATEMENTS 다. 첫 결과
   * 집합은 행을 읽지 않은 채 닫는다.
   */
  @Test
  void aSecondResultSetFailsWithMultipleStatementsBeforeAnyColumnOrRowAndIsEvicted() {
    jdbc.results = FakeJdbc.numbers(3);
    jdbc.moreResultSets = true;
    Recorder recorder = new Recorder();

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), recorder);

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
    assertThat(failure).hasMessage(QueryFailureKind.MULTIPLE_STATEMENTS.message());
    assertThat(failure.sqlState()).isNull();
    assertThat(failure.vendorCode()).isZero();
    assertThat(failure.getSuppressed()).isEmpty();
    assertThat(recorder.columnCalls).as("열 목록을 주지 않았다").isZero();
    assertThat(recorder.rows).as("행을 주지 않았다").isEmpty();
    assertThat(jdbc.results.calls).as("첫 결과 집합에서 행도 메타데이터도 읽지 않았다").containsExactly("close()");
    assertThat(jdbc.calls)
        .containsSubsequence(
            "PreparedStatement.execute()",
            "PreparedStatement.getResultSet()",
            "PreparedStatement.getMoreResults(2)",
            "PreparedStatement.close()");
    assertThat(lastCalls(jdbc.calls, 2)).containsExactly("Connection.rollback()", "Pool.evict()");
    assertThat(jdbc.calls).doesNotContain("Connection.close()");
  }

  /** 첫 결과 집합 다음이 갱신 수(예: COMMIT, SET, INSERT 의 0 이상)여도 같다. */
  @Test
  void anUpdateCountAfterTheResultSetAlsoFailsWithMultipleStatementsAndIsEvicted() {
    for (int count : new int[] {0, 1, java.sql.Statement.SUCCESS_NO_INFO}) {
      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(2);
      jdbc.nextUpdateCount = count;
      Recorder recorder = new Recorder();

      QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), recorder);

      assertThat(failure.kind())
          .as("갱신 수 %d", count)
          .isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
      assertThat(recorder.columnCalls).isZero();
      assertThat(recorder.rows).isEmpty();
      assertThat(jdbc.calls)
          .containsSubsequence(
              "PreparedStatement.getMoreResults(2)", "PreparedStatement.getUpdateCount()");
      assertThat(lastCalls(jdbc.calls, 2)).containsExactly("Connection.rollback()", "Pool.evict()");
    }
  }

  /** 여러 결과인데 풀이 이미 닫혀 내보내지 못하면 NOT_A_QUERY 처럼 보통으로 닫는다. */
  @Test
  void multipleStatementsWhoseConnectionCannotBeEvictedAreClosedNormally() {
    jdbc.nextUpdateCount = 0;
    jdbc.evictable = false;

    assertThat(expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder()).kind())
        .isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
    assertThat(lastCalls(jdbc.calls, 3))
        .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");
  }

  /** 다음 결과를 보는 호출이 실패하면 분류한 조회 실패다: 되돌린 다음 내보낸다 (C2-R1). 소비자는 아무것도 받지 않는다. */
  @Test
  void aFailingMoreResultsCheckIsAClassifiedFailureEndingWithRollbackThenEvict() {
    jdbc.results = FakeJdbc.numbers(2);
    jdbc.failure =
        call ->
            call.equals("PreparedStatement.getMoreResults")
                ? new SQLException("driver said " + SENTINEL, "70100", 1969)
                : null;
    Recorder recorder = new Recorder();

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), recorder);

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(failure.vendorCode()).isEqualTo(1969);
    assertThat(recorder.columnCalls).isZero();
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  /** 결과가 하나뿐이면(getMoreResults false, getUpdateCount -1) 그대로 행을 준다. 결과 확인은 행을 읽기 전에 한 번만 한다. */
  @Test
  void aSingleResultIsUnaffectedAndCheckedOnceBeforeTheRows() {
    jdbc.results = FakeJdbc.numbers(3);
    Recorder recorder = new Recorder();

    QueryResultSummary summary = run(ReadOnlyQuery.of(SQL), recorder);

    assertThat(summary.rowCount()).isEqualTo(3);
    assertThat(recorder.rows).hasSize(3);
    assertThat(jdbc.calls).containsOnlyOnce("PreparedStatement.getMoreResults(2)");
    assertThat(jdbc.calls).containsOnlyOnce("PreparedStatement.getUpdateCount()");
    assertThat(jdbc.results.calls.get(0)).as("결과 확인 뒤에 처음으로 결과 집합을 읽는다").isEqualTo("getMetaData()");
    assertThat(jdbc.calls).doesNotContain("Pool.evict()");
    assertEndsWithRollbackThenClose(jdbc.calls);
  }

  // ---- AC20 (F14, Queen 결정): 행 뒤의 여러 결과 확인 (MariaDB), execute 실패 뒤의 내보내기 (PostgreSQL) ----

  /**
   * {@link MoreResultsCheck#AFTER_ROWS} 인 Provider: 행 전에는 다음 결과를 보지 않고, 행을 다 준 뒤 첫 결과 집합을
   * 닫으며({@code getMoreResults(CLOSE_CURRENT_RESULT)}, 인자 1) 본다. 결과가 하나뿐이면 그대로 성공이다.
   */
  @Test
  void theAfterRowsCheckRunsOnceTheRowsAreStreamedInThisExactOrder() {
    spi.moreResults = MoreResultsCheck.AFTER_ROWS;
    jdbc.results = FakeJdbc.numbers(2);
    Recorder recorder = new Recorder();
    recorder.onRow =
        values -> {
          assertThat(jdbc.calls)
              .noneMatch(call -> call.startsWith("PreparedStatement.getMoreResults"));
          return RowConsumer.Next.CONTINUE;
        };

    QueryResultSummary summary = run(ReadOnlyQuery.of(SQL), recorder);

    assertThat(summary.rowCount()).isEqualTo(2);
    assertThat(recorder.rows).hasSize(2);
    assertThat(jdbc.calls)
        .containsExactly(
            "Connection.setAutoCommit(false)",
            "Connection.rollback()",
            "Connection.createStatement()",
            "Statement.execute(SET TRANSACTION READ ONLY)",
            "Statement.close()",
            "Connection.nativeSQL(" + SQL + ")",
            "Connection.prepareStatement(" + SQL + ",1003,1007)",
            "PreparedStatement.setQueryTimeout(30)",
            "PreparedStatement.setMaxRows(1001)",
            "PreparedStatement.setFetchSize(500)",
            "PreparedStatement.execute()",
            "PreparedStatement.getResultSet()",
            "PreparedStatement.getMoreResults(1)",
            "PreparedStatement.getUpdateCount()",
            "PreparedStatement.close()",
            "Connection.rollback()",
            "Connection.close()");
  }

  /**
   * AFTER_ROWS 에서 행 뒤에 결과가 더 있으면(MariaDB 의 결과 집합을 돌려주는 CALL): 소비자는 행을 이미 받았지만 요약은 돌아오지 않고
   * MULTIPLE_STATEMENTS 이며, 되돌린 다음 연결을 내보낸다. 잘린 결과와 소비자의 멈춤 뒤에도 본다.
   */
  @Test
  void anAfterRowsSecondResultFailsWithMultipleStatementsAfterTheRowsAndIsEvicted() {
    spi.moreResults = MoreResultsCheck.AFTER_ROWS;
    jdbc.nextUpdateCount = 0;
    jdbc.results = FakeJdbc.numbers(2);
    Recorder recorder = new Recorder();

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), recorder);

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
    assertThat(recorder.rows).as("행은 이미 받았다").hasSize(2);
    assertThat(jdbc.calls).doesNotContain("PreparedStatement.getMoreResults(2)");
    assertThat(lastCalls(jdbc.calls, 2)).containsExactly("Connection.rollback()", "Pool.evict()");
    assertThat(jdbc.calls).doesNotContain("Connection.close()");

    jdbc.calls.clear();
    jdbc.results = FakeJdbc.numbers(5);
    assertThat(expectQueryFailure(ReadOnlyQuery.of(SQL).withMaxRows(3), new Recorder()).kind())
        .as("잘린 결과 뒤")
        .isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
    assertThat(jdbc.calls).contains("PreparedStatement.getMoreResults(1)", "Pool.evict()");

    jdbc.calls.clear();
    jdbc.results = FakeJdbc.numbers(5);
    Recorder stopping = new Recorder();
    stopping.onRow = values -> RowConsumer.Next.STOP;
    assertThat(expectQueryFailure(ReadOnlyQuery.of(SQL), stopping).kind())
        .as("소비자의 멈춤 뒤")
        .isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
    assertThat(stopping.rows).hasSize(1);
    assertThat(jdbc.calls).contains("PreparedStatement.getMoreResults(1)", "Pool.evict()");
  }

  // ---- C2-R1 (Queen 의 정함): 모든 DB 에 한 규칙, 실패한 조회는 내보낸다 ----

  /**
   * C2-R1: 빌린 연결에서 틀이 시작된 뒤의 실패는 여러 결과 확인의 때(BEFORE_ROWS: PostgreSQL, Oracle; AFTER_ROWS: MariaDB)와
   * 상관없이 모두 되돌린 다음 내보낸다 (닫지 않는다): 세션 되돌리기, SET TRANSACTION READ ONLY, execute, 여러 결과 확인, 값 읽기, 기한의
   * TIMEOUT, 소비자의 예외, 성공한 조회의 마지막 rollback. 알리는 실패는 먼저 난 것 그대로다. cycle 2 의 PostgreSQL 전용 훅 ({@code
   * evictsAfterExecuteFailure}) 시험을 대신한다.
   */
  @Test
  void everyFailureAfterTheFrameStartedEndsWithRollbackThenEvictForBothCheckTimings() {
    for (MoreResultsCheck check : MoreResultsCheck.values()) {
      spi.moreResults = check;
      List<String> observed = new ArrayList<>();

      spi.sessionResets = List.of("SET SESSION X");
      observed.add(
          "session reset "
              + evictedFailure(
                  failOnce("Statement.execute", 1, new SQLException(SENTINEL, "HY000", 1568)),
                  ReadOnlyQuery.of(SQL),
                  new Recorder()));
      observed.add(
          "set transaction read only "
              + evictedFailure(
                  failOnce("Statement.execute", 2, new SQLException(SENTINEL, "25001", 0)),
                  ReadOnlyQuery.of(SQL),
                  new Recorder()));
      spi.sessionResets = null;
      observed.add(
          "execute "
              + evictedFailure(
                  failOnce("PreparedStatement.execute", 1, new SQLException(SENTINEL, "22012", 0)),
                  ReadOnlyQuery.of(SQL),
                  new Recorder()));
      observed.add(
          "more results check "
              + evictedFailure(
                  failOnce(
                      "PreparedStatement.getMoreResults",
                      1,
                      new SQLException(SENTINEL, "HY000", 5)),
                  ReadOnlyQuery.of(SQL),
                  new Recorder()));
      jdbc.results = FakeJdbc.numbers(2);
      jdbc.results.failure =
          call -> call.equals("getLong") ? new SQLException(SENTINEL, "22003", 1) : null;
      observed.add(
          "value read " + evictedFailure(call -> null, ReadOnlyQuery.of(SQL), new Recorder()));
      Recorder late = new Recorder();
      late.onRow =
          values -> {
            now.addAndGet(Duration.ofSeconds(3).toNanos());
            return RowConsumer.Next.CONTINUE;
          };
      observed.add(
          "deadline "
              + evictedFailure(
                  call -> null, ReadOnlyQuery.of(SQL).withTimeout(Duration.ofSeconds(2)), late));
      observed.add(
          "final rollback "
              + evictedFailure(
                  failOnce("Connection.rollback", 2, new SQLException(SENTINEL, "08006", 0)),
                  ReadOnlyQuery.of(SQL),
                  new Recorder()));
      assertThat(jdbc.calls.stream().filter(call -> call.equals("Connection.rollback()")))
          .as("%s: 실패한 마지막 rollback 뒤에 다시 되돌리지 않는다", check)
          .hasSize(2);

      jdbc.calls.clear();
      jdbc.failure = call -> null;
      jdbc.results = FakeJdbc.numbers(2);
      IllegalStateException bug = new IllegalStateException("consumer bug");
      Recorder throwing = new Recorder();
      throwing.onRow =
          values -> {
            throw bug;
          };
      assertThat(catchThrowable(() -> run(ReadOnlyQuery.of(SQL), throwing))).isSameAs(bug);
      assertEndsWithRollbackThenEvict(jdbc.calls);

      assertThat(observed)
          .as("%s", check)
          .containsExactly(
              "session reset QUERY_FAILED HY000/1568",
              "set transaction read only QUERY_FAILED 25001/0",
              "execute QUERY_FAILED 22012/0",
              "more results check QUERY_FAILED HY000/5",
              "value read QUERY_FAILED 22003/1",
              "deadline TIMEOUT null/0",
              "final rollback CONNECTION_FAILED 08006/0");
    }
  }

  /** C2-R1: 성공한 조회의 마지막 rollback 이 실패했는데 풀이 이미 닫혀 내보내지 못하면 보통처럼 닫는다. 조회 실패는 그대로다. */
  @Test
  void aFailingFinalRollbackWhoseConnectionCannotBeEvictedIsClosedNormally() {
    jdbc.evictable = false;
    jdbc.results = FakeJdbc.numbers(1);
    jdbc.failure = failOnce("Connection.rollback", 2, new SQLException(SENTINEL, "08006", 0));

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED);
    assertThat(lastCalls(jdbc.calls, 3))
        .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");
  }

  /**
   * 이 시험의 실패: calls 를 비우고 지금의 결과 집합으로 실행해 분류와 코드를 돌려준다. 끝은 되돌린 다음 내보내기여야 한다. 끝나면 결과 집합을 행 둘로 되돌린다.
   */
  private String evictedFailure(
      Function<String, Throwable> failure, ReadOnlyQuery query, Recorder recorder) {
    jdbc.calls.clear();
    jdbc.failure = failure;
    try {
      QueryFailedException thrown = expectQueryFailure(query, recorder);
      assertEndsWithRollbackThenEvict(jdbc.calls);
      return thrown.kind() + " " + thrown.sqlState() + "/" + thrown.vendorCode();
    } finally {
      jdbc.results = FakeJdbc.numbers(2);
    }
  }

  /** n 번째 그 호출만 실패한다 (인자 없는 이름, 예: "Connection.rollback"). */
  private static Function<String, Throwable> failOnce(String name, int nth, Throwable failure) {
    AtomicInteger seen = new AtomicInteger();
    return call -> call.equals(name) && seen.incrementAndGet() == nth ? failure : null;
  }

  /** C2-R1: Provider SPI 에 cycle 2 의 PostgreSQL 전용 훅이 남아 있지 않다 (실행기의 규칙이 대신한다). */
  @Test
  void theProviderSpiNoLongerHasAnEvictionHook() {
    assertThat(JdbcProviderSpi.class.getMethods())
        .extracting(java.lang.reflect.Method::getName)
        .doesNotContain("evictsAfterExecuteFailure");
  }

  // ---- AC19 (F13): 세션 되돌리기 문장 ----

  /**
   * MariaDB 처럼 세션 되돌리기 문장이 있는 Provider: 처음의 rollback 뒤, SET TRANSACTION READ ONLY 앞에 같은 Statement 로
   * 실행한다.
   */
  @Test
  void aSessionResetStatementRunsAfterTheRollbackAndBeforeSetTransactionReadOnly() {
    spi.sessionResets = List.of("SET SESSION TRANSACTION READ ONLY");
    jdbc.results = FakeJdbc.numbers(1);

    run(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(jdbc.calls)
        .containsExactly(
            "Connection.setAutoCommit(false)",
            "Connection.rollback()",
            "Connection.createStatement()",
            "Statement.execute(SET SESSION TRANSACTION READ ONLY)",
            "Statement.execute(SET TRANSACTION READ ONLY)",
            "Statement.close()",
            "Connection.nativeSQL(" + SQL + ")",
            "Connection.prepareStatement(" + SQL + ",1003,1007)",
            "PreparedStatement.setQueryTimeout(30)",
            "PreparedStatement.setMaxRows(1001)",
            "PreparedStatement.setFetchSize(500)",
            "PreparedStatement.execute()",
            "PreparedStatement.getResultSet()",
            "PreparedStatement.getMoreResults(2)",
            "PreparedStatement.getUpdateCount()",
            "PreparedStatement.close()",
            "Connection.rollback()",
            "Connection.close()");
  }

  /** 세션 되돌리기 문장이 없는 Provider(기본): SET TRANSACTION READ ONLY 하나만 보낸다. */
  @Test
  void aProviderWithoutSessionResetStatementsSendsOnlySetTransactionReadOnly() {
    assertThat(spi.sessionResetStatements()).isEmpty();
    jdbc.results = FakeJdbc.numbers(1);

    run(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(jdbc.calls.stream().filter(call -> call.startsWith("Statement.execute(")))
        .containsExactly("Statement.execute(SET TRANSACTION READ ONLY)");
  }

  /** 세션 되돌리기가 실패하면 조회 실패다 (그 겹을 건너뛰고 조회하지 않는다): 되돌린 다음 내보내며 (C2-R1) 문장을 준비하지 않는다. */
  @Test
  void aFailingSessionResetFailsTheQueryBeforeTheStatementIsPrepared() {
    spi.sessionResets = List.of("SET SESSION TRANSACTION READ ONLY");
    jdbc.failure =
        call ->
            call.equals("Statement.execute")
                ? new SQLException("driver said " + SENTINEL, "HY000", 1568)
                : null;

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(failure.vendorCode()).isEqualTo(1568);
    assertThat(jdbc.calls).noneMatch(call -> call.startsWith("Connection.prepareStatement"));
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  // ---- P2-07a: 드라이버가 글을 고쳐 쓰면 보내지 않는다 ----

  private JdbcQueryExecutor executorFor(FakeProviderSpi provider) {
    return new JdbcQueryExecutor((id, type) -> jdbc.lease(), List.of(provider), now::get);
  }

  private void assertRejectedBeforePreparing(FakeProviderSpi provider) {
    jdbc.calls.clear();
    Throwable thrown =
        catchThrowable(
            () ->
                executorFor(provider)
                    .execute(ID, provider.type(), ReadOnlyQuery.of(SQL), new Recorder()));

    assertThat(thrown).as("%s", provider.type()).isInstanceOf(QueryFailedException.class);
    QueryFailedException failure = (QueryFailedException) thrown;
    assertThat(failure.kind()).isEqualTo(QueryFailureKind.SQL_REJECTED);
    assertThat(failure.rejectionReason()).contains(SqlRejectionReason.LEXICAL_ERROR);
    assertThat(failure).hasNoCause();
    assertThat(failure.toString()).doesNotContain(SENTINEL).doesNotContain("TOP 5");
    assertThat(jdbc.calls).contains("Connection.nativeSQL(" + SQL + ")");
    assertThat(jdbc.calls).noneMatch(call -> call.startsWith("Connection.prepareStatement"));
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aTextTheDriverWouldChangeIsRejectedBeforeItIsPrepared(DatabaseType type) {
    FakeProviderSpi provider = new FakeProviderSpi(new FakeDriver(), type, java.util.Map.of());

    jdbc.nativeSql = sql -> "SELECT TOP 5 n FROM numbers";
    assertRejectedBeforePreparing(provider);

    jdbc.nativeSql = sql -> sql + " ";
    assertRejectedBeforePreparing(provider);

    jdbc.nativeSql = sql -> null;
    assertRejectedBeforePreparing(provider);

    // nativeSQL 의 답이 같아도 Provider 가 아니라고 하면 거부다 (SQL Server 의 nativeSQL 은 받은 글을 그대로 돌려준다).
    jdbc.nativeSql = sql -> sql;
    provider.keepsText = (sql, nativeSql) -> false;
    assertRejectedBeforePreparing(provider);
  }

  /** 드라이버가 읽지 못한 글도 거부다: 드라이버의 예외는 조회 실패로 새지 않는다. */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anExceptionOfNativeSqlIsARejection(DatabaseType type) {
    FakeProviderSpi provider = new FakeProviderSpi(new FakeDriver(), type, java.util.Map.of());
    for (Throwable thrown :
        List.of(
            new SQLException("driver said " + SENTINEL, "99999", 17090),
            new IllegalStateException(SENTINEL))) {
      jdbc.failure = call -> call.equals("Connection.nativeSQL") ? thrown : null;
      assertRejectedBeforePreparing(provider);
    }
  }

  /** 연결이 끊겼거나 닫혔으면 글의 잘못이 아니다: 거부가 아니라 연결의 실패다. */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anExceptionOfNativeSqlOnALostConnectionIsAConnectionFailure(DatabaseType type) {
    FakeProviderSpi provider = new FakeProviderSpi(new FakeDriver(), type, java.util.Map.of());

    assertConnectionFailedAtNativeSql(
        provider, new SQLException("driver said " + SENTINEL, "08006", 17002));

    jdbc.closed = true;
    assertConnectionFailedAtNativeSql(provider, new SQLException(SENTINEL, "99999", 17090));
    assertConnectionFailedAtNativeSql(provider, new SQLException(SENTINEL));
    assertConnectionFailedAtNativeSql(provider, new IllegalStateException(SENTINEL));

    // 닫힌 연결이어도 드라이버가 글을 읽었으면 그 답을 본다.
    jdbc.failure = call -> null;
    jdbc.nativeSql = sql -> sql + " ";
    assertRejectedBeforePreparing(provider);
  }

  private void assertConnectionFailedAtNativeSql(FakeProviderSpi provider, Throwable thrown) {
    jdbc.calls.clear();
    jdbc.failure = call -> call.equals("Connection.nativeSQL") ? thrown : null;

    Throwable failure =
        catchThrowable(
            () ->
                executorFor(provider)
                    .execute(ID, provider.type(), ReadOnlyQuery.of(SQL), new Recorder()));

    assertThat(failure).as("%s", provider.type()).isInstanceOf(QueryFailedException.class);
    assertThat(((QueryFailedException) failure).kind())
        .isEqualTo(QueryFailureKind.CONNECTION_FAILED);
    assertThat(failure).hasNoCause();
    assertThat(failure.toString()).doesNotContain(SENTINEL);
    assertThat(jdbc.calls).noneMatch(call -> call.startsWith("Connection.prepareStatement"));
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  /** 자리표에 번호만 붙이는 드라이버는 Provider 의 훅이 받으므로 조회한다. 드라이버에는 실행기가 받은 글이 간다. */
  @Test
  void aDriverThatOnlyNumbersItsMarkersIsNotRejected() {
    String sql = "SELECT n FROM numbers WHERE n = ?";
    jdbc.nativeSql = text -> text.replace("?", "$1");
    spi.keepsText = (text, nativeSql) -> nativeSql.replace("$1", "?").equals(text);
    jdbc.results = FakeJdbc.numbers(1);

    assertThat(run(ReadOnlyQuery.of(sql), new Recorder()).rowCount()).isEqualTo(1);

    List<String> calls = List.copyOf(jdbc.calls);
    int check = calls.indexOf("Connection.nativeSQL(" + sql + ")");
    assertThat(calls.get(check + 1))
        .isEqualTo("Connection.prepareStatement(" + sql + ",1003,1007)");
    // 세션의 따옴표 모드를 되돌린 뒤에 본다: 드라이버는 그 모드로 글을 읽는다.
    assertThat(check).isGreaterThan(calls.indexOf("Statement.close()"));
  }

  /** 잘못 만든 Provider(세션 되돌리기 문장에 null)는 빌리기 전에 드러난다. */
  @Test
  void aBrokenSessionResetListFailsBeforeBorrowing() {
    spi.sessionResets = java.util.Arrays.asList((String) null);

    assertThatThrownBy(() -> run(ReadOnlyQuery.of(SQL), new Recorder()))
        .isInstanceOf(NullPointerException.class);
    assertThat(jdbc.borrows).hasValue(0);
  }

  @Test
  void aFailureBeforeTheStatementEndsWithRollbackThenEvict() {
    for (String failing :
        List.of(
            "Connection.setAutoCommit",
            "Statement.execute",
            "Connection.prepareStatement",
            "PreparedStatement.setFetchSize")) {
      jdbc.calls.clear();
      AtomicInteger seen = new AtomicInteger();
      jdbc.failure =
          call ->
              call.equals(failing) && seen.incrementAndGet() == 1
                  ? new SQLException(SENTINEL, "HY000", 7)
                  : null;

      QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

      assertThat(failure.kind()).as(failing).isEqualTo(QueryFailureKind.QUERY_FAILED);
      assertEndsWithRollbackThenEvict(jdbc.calls);
    }
  }

  @Test
  void aFailingFinalRollbackFailsTheQueryAndIsEvicted() {
    jdbc.results = FakeJdbc.numbers(1);
    AtomicInteger rollbacks = new AtomicInteger();
    jdbc.failure =
        call ->
            call.equals("Connection.rollback") && rollbacks.incrementAndGet() == 2
                ? new SQLException(SENTINEL, "08006", 0)
                : null;

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED);
    assertThat(failure.sqlState()).isEqualTo("08006");
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  /** 실패 뒤의 rollback, 내보내기(풀이 닫혀 못 함), close 의 실패는 먼저 난 실패를 가리지 않는다. */
  @Test
  void rollbackAndCloseFailuresAfterAFailureDoNotHideIt() {
    jdbc.evictable = false;
    jdbc.failure =
        call ->
            switch (call) {
              case "PreparedStatement.execute" -> new SQLException(SENTINEL, "42P01", 0);
              case "Connection.close" -> new SQLException(SENTINEL, "08003", 0);
              default -> null;
            };
    AtomicInteger rollbacks = new AtomicInteger();
    Function<String, Throwable> first = jdbc.failure;
    jdbc.failure =
        call ->
            call.equals("Connection.rollback") && rollbacks.incrementAndGet() == 2
                ? new IllegalStateException(SENTINEL)
                : first.apply(call);

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(failure.sqlState()).isEqualTo("42P01");
    assertThat(lastCalls(jdbc.calls, 3))
        .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");
  }

  /**
   * P1-12c A-R4: 실패 갈래에서 내보내기(Hikari 의 evictConnection 자리)가 Error(AssertionError)를 던져도 먼저 난 실패가 그대로
   * 나오고(덧붙은 예외 없음), 분류한 실패의 INFO 줄도 하나 남는다. 내보내지 못했으니 연결은 닫는다. 그 닫기마저 Error 를 던져도 같다. 대상: execute 의
   * SQLException, NOT_A_QUERY, 소비자의 예외(같은 객체), 성공한 조회의 마지막 rollback 실패. 두 읽기 전용 방식(PostgreSQL 처럼,
   * SQL Server 처럼) 모두. 그다음 성공한 조회는 그대로 되돌리고 닫는다.
   */
  @Test
  void anEvictOrCloseErrorOnAFailurePathNeverReplacesTheOriginalFailure() {
    for (FakeProviderSpi provider : List.of(spi, sqlServer)) {
      DatabaseType type = provider.type();
      AssertionError evictError = new AssertionError("evict error " + SENTINEL);
      AssertionError closeError = new AssertionError("close error " + SENTINEL);

      jdbc.calls.clear();
      jdbc.failure =
          call ->
              switch (call) {
                case "PreparedStatement.execute" ->
                    new SQLException("driver said " + SENTINEL, "42000", 942);
                case "Pool.evict" -> evictError;
                default -> null;
              };
      try (LogCapture logs = new LogCapture()) {
        QueryFailedException failed =
            expectQueryFailure(type, ReadOnlyQuery.of(SQL), new Recorder());
        assertThat(failed.kind()).as("%s: execute", type).isEqualTo(QueryFailureKind.QUERY_FAILED);
        assertThat(failed.sqlState()).isEqualTo("42000");
        assertThat(failed.vendorCode()).isEqualTo(942);
        assertThat(failed.getSuppressed()).isEmpty();
        assertThat(logs.text()).doesNotContain(SENTINEL, SQL);
        assertThat(logs.events())
            .filteredOn(event -> event.getLoggerName().equals(JdbcQueryExecutor.class.getName()))
            .singleElement()
            .satisfies(
                event -> {
                  assertThat(event.getLevel()).hasToString("INFO");
                  assertThat(event.getFormattedMessage())
                      .contains(
                          JdbcQueryExecutor.QUERY_FAILURE,
                          "type=" + type,
                          "kind=QUERY_FAILED",
                          "sqlState=42000",
                          "vendorCode=942");
                });
      }
      assertThat(lastCalls(jdbc.calls, 3))
          .as("%s: 내보내기가 실패하면 닫는다", type)
          .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");
      assertThat(jdbc.calls).containsOnlyOnce("Pool.evict()");

      jdbc.calls.clear();
      jdbc.returnsResultSet = false;
      jdbc.failure =
          call ->
              switch (call) {
                case "Pool.evict" -> evictError;
                case "Connection.close" -> closeError;
                default -> null;
              };
      try (LogCapture logs = new LogCapture()) {
        QueryFailedException notAQuery =
            expectQueryFailure(type, ReadOnlyQuery.of("DELETE FROM t"), new Recorder());
        assertThat(notAQuery.kind())
            .as("%s: NOT_A_QUERY", type)
            .isEqualTo(QueryFailureKind.NOT_A_QUERY);
        assertThat(notAQuery.getSuppressed()).isEmpty();
        assertThat(logs.events())
            .filteredOn(event -> event.getLoggerName().equals(JdbcQueryExecutor.class.getName()))
            .singleElement()
            .satisfies(
                event -> assertThat(event.getFormattedMessage()).contains("kind=NOT_A_QUERY"));
      }
      assertThat(lastCalls(jdbc.calls, 3))
          .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");
      jdbc.returnsResultSet = true;

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(2);
      jdbc.failure = call -> call.equals("Pool.evict") ? evictError : null;
      IllegalStateException bug = new IllegalStateException("consumer bug");
      Recorder throwing = new Recorder();
      throwing.onRow =
          values -> {
            throw bug;
          };
      Throwable thrown =
          catchThrowable(() -> executor.execute(ID, type, ReadOnlyQuery.of(SQL), throwing));
      assertThat(thrown).as("%s: 소비자의 예외", type).isSameAs(bug);
      assertThat(bug.getSuppressed()).isEmpty();
      assertThat(lastCalls(jdbc.calls, 3))
          .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(1);
      Function<String, Throwable> secondRollback =
          failOnce("Connection.rollback", 2, new SQLException(SENTINEL, "08006", 0));
      jdbc.failure =
          call ->
              switch (call) {
                case "Pool.evict" -> evictError;
                case "Connection.close" -> closeError;
                default -> secondRollback.apply(call);
              };
      QueryFailedException finalRollback =
          expectQueryFailure(type, ReadOnlyQuery.of(SQL), new Recorder());
      assertThat(finalRollback.kind())
          .as("%s: 마지막 rollback", type)
          .isEqualTo(QueryFailureKind.CONNECTION_FAILED);
      assertThat(finalRollback.sqlState()).isEqualTo("08006");
      assertThat(finalRollback.getSuppressed()).isEmpty();
      assertThat(lastCalls(jdbc.calls, 3))
          .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");

      jdbc.calls.clear();
      jdbc.failure = call -> null;
      jdbc.results = FakeJdbc.numbers(1);
      executor.execute(ID, type, ReadOnlyQuery.of(SQL), new Recorder());
      assertEndsWithRollbackThenClose(jdbc.calls);
    }
  }

  /**
   * P1-12e (C2A-R1): 성공 갈래의 닫기(closeQuietly)는 SQLException 과 RuntimeException 만 버린다. 되돌리기가 끝난 뒤 닫기가
   * Error(AssertionError)를 던지면 execute 는 그 Error 를 같은 객체 그대로 던진다(실패 갈래의 closeAfterFailure 처럼 삼키지
   * 않는다). 대조로 같은 자리의 SQLException 은 버려지고 조회는 성공한다. 두 읽기 전용 방식(PostgreSQL 처럼, SQL Server 처럼) 모두.
   */
  @Test
  void aCloseErrorAfterASuccessfulQueryIsRethrownAsTheSameInstance() {
    for (FakeProviderSpi provider : List.of(spi, sqlServer)) {
      DatabaseType type = provider.type();
      AssertionError closeError = new AssertionError("close error " + SENTINEL);

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(1);
      jdbc.failure = call -> call.equals("Connection.close") ? closeError : null;
      Throwable thrown =
          catchThrowable(() -> executor.execute(ID, type, ReadOnlyQuery.of(SQL), new Recorder()));
      assertThat(thrown).as("%s: 성공 뒤 닫기의 Error", type).isSameAs(closeError);
      assertThat(closeError.getSuppressed()).isEmpty();
      assertEndsWithRollbackThenClose(jdbc.calls);

      jdbc.calls.clear();
      jdbc.results = FakeJdbc.numbers(1);
      jdbc.failure =
          call -> call.equals("Connection.close") ? new SQLException(SENTINEL, "08003", 0) : null;
      QueryResultSummary summary =
          executor.execute(ID, type, ReadOnlyQuery.of(SQL), new Recorder());
      assertThat(summary.rowCount()).as("%s: 성공 뒤 닫기의 SQLException 은 버린다", type).isEqualTo(1);
      assertEndsWithRollbackThenClose(jdbc.calls);
    }
  }

  /**
   * NOT_AVAILABLE (P1-12c 부터 이 값을 돌려주는 실제 Provider 는 없다), 잘못 만든 Provider 의 null, Provider 가 없는 종류는
   * 연결을 빌리지 않고 UNSUPPORTED_DATABASE_TYPE 이다.
   */
  @Test
  void aProviderWithoutReadOnlyExecutionMakesNoBorrowCall() {
    spi.readOnlyMode = ReadOnlyMode.NOT_AVAILABLE;

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.UNSUPPORTED_DATABASE_TYPE);
    assertThat(jdbc.borrows).hasValue(0);
    assertThat(jdbc.calls).isEmpty();

    spi.readOnlyMode = null;
    assertThat(expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder()).kind())
        .as("null 인 방법")
        .isEqualTo(QueryFailureKind.UNSUPPORTED_DATABASE_TYPE);
    assertThat(jdbc.borrows).hasValue(0);

    spi.readOnlyMode = ReadOnlyMode.READ_ONLY_TRANSACTION;
    JdbcQueryExecutor withoutSqlServer =
        new JdbcQueryExecutor((id, type) -> jdbc.lease(), List.of(spi), now::get);
    Throwable noProvider =
        catchThrowable(
            () ->
                withoutSqlServer.execute(
                    ID, DatabaseType.MSSQL, ReadOnlyQuery.of(SQL), new Recorder()));
    assertThat(noProvider)
        .isInstanceOfSatisfying(
            QueryFailedException.class,
            f -> assertThat(f.kind()).isEqualTo(QueryFailureKind.UNSUPPORTED_DATABASE_TYPE));
    assertThat(jdbc.borrows).hasValue(0);
  }

  @Test
  void aBorrowFailureIsAConnectionFailure() {
    JdbcQueryExecutor failing =
        new JdbcQueryExecutor(
            (id, type) -> {
              throw new SQLTransientConnectionException("pool timeout " + SENTINEL, "08001");
            },
            List.of(spi),
            now::get);
    Throwable thrown =
        catchThrowable(
            () ->
                failing.execute(
                    ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder()));
    assertThat(thrown)
        .isInstanceOfSatisfying(
            QueryFailedException.class,
            f -> {
              assertThat(f.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED);
              assertThat(f.sqlState()).isEqualTo("08001");
              assertThat(f.getCause()).isNull();
            });

    JdbcQueryExecutor noPool =
        new JdbcQueryExecutor(
            (id, type) -> {
              throw new IllegalStateException("열린 접속 풀이 없다: " + id);
            },
            List.of(spi),
            now::get);
    Throwable closed =
        catchThrowable(
            () ->
                noPool.execute(ID, DatabaseType.POSTGRESQL, ReadOnlyQuery.of(SQL), new Recorder()));
    assertThat(closed)
        .isInstanceOfSatisfying(
            QueryFailedException.class,
            f -> {
              assertThat(f.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED);
              assertThat(f.sqlState()).isNull();
            });
  }

  // ---- P1-12c AC6, AC7 (F8-F12): SQL Server 의 늘 되돌리는 트랜잭션 ----

  private QueryResultSummary runSqlServer(ReadOnlyQuery query, Recorder recorder) {
    return executor.execute(ID, DatabaseType.MSSQL, query, recorder);
  }

  /** SQL Server 틀에 없어야 하는 호출: SET TRANSACTION READ ONLY, commit, setAutoCommit(true), 행 전의 확인. */
  private static void assertNoForbiddenSqlServerCall(List<String> calls) {
    assertThat(calls)
        .doesNotContain(
            "Statement.execute(SET TRANSACTION READ ONLY)",
            "Connection.setAutoCommit(true)",
            "PreparedStatement.getMoreResults(2)")
        .noneMatch(call -> call.startsWith("Connection.commit"));
  }

  /**
   * AC6: SQL Server 의 성공한 조회의 호출 순서. setAutoCommit(false), rollback, SET NOCOUNT OFF (사람의 결정 C2),
   * 앞으로만 읽는 읽기 전용 문장 준비, 제한, execute, getResultSet, 행, 행 뒤의
   * 확인(getMoreResults(CLOSE_CURRENT_RESULT), getUpdateCount), rollback, close. SET TRANSACTION READ
   * ONLY, commit, setAutoCommit(true), getMoreResults(KEEP_CURRENT_RESULT) 는 없다.
   */
  @Test
  void
      theSqlServerFrameRunsInThisExactOrderWithoutSetTransactionReadOnlyAndEndsWithRollbackThenClose() {
    jdbc.results = FakeJdbc.numbers(2);
    Recorder recorder = new Recorder();
    recorder.onRow =
        values -> {
          assertThat(jdbc.calls)
              .noneMatch(call -> call.startsWith("PreparedStatement.getMoreResults"));
          return RowConsumer.Next.CONTINUE;
        };

    QueryResultSummary summary = runSqlServer(ReadOnlyQuery.of(SQL), recorder);

    assertThat(jdbc.calls)
        .containsExactly(
            "Connection.setAutoCommit(false)",
            "Connection.rollback()",
            "Connection.createStatement()",
            "Statement.execute(SET NOCOUNT OFF)",
            "Statement.close()",
            "Connection.nativeSQL(" + SQL + ")",
            "Connection.prepareStatement(" + SQL + ",1003,1007)",
            "PreparedStatement.setQueryTimeout(30)",
            "PreparedStatement.setMaxRows(1001)",
            "PreparedStatement.setFetchSize(500)",
            "PreparedStatement.execute()",
            "PreparedStatement.getResultSet()",
            "PreparedStatement.getMoreResults(1)",
            "PreparedStatement.getUpdateCount()",
            "PreparedStatement.close()",
            "Connection.rollback()",
            "Connection.close()");
    assertNoForbiddenSqlServerCall(jdbc.calls);
    assertThat(jdbc.results.calls).contains("close()");
    assertThat(summary.rowCount()).isEqualTo(2);
    assertThat(summary.truncated()).isFalse();
    assertThat(recorder.rows).hasSize(2);
  }

  /** 늘 되돌리는 트랜잭션인데 세션 되돌리기 문장이 없는 Provider 는 조회 앞에 Statement 를 만들지 않는다 (보낼 문장이 없다). */
  @Test
  void aRollbackOnlyProviderWithoutSessionResetsSendsNoStatementBeforeTheQuery() {
    sqlServer.sessionResets = List.of();
    jdbc.results = FakeJdbc.numbers(1);

    runSqlServer(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(List.copyOf(jdbc.calls).subList(0, 4))
        .containsExactly(
            "Connection.setAutoCommit(false)",
            "Connection.rollback()",
            "Connection.nativeSQL(" + SQL + ")",
            "Connection.prepareStatement(" + SQL + ",1003,1007)");
    assertThat(jdbc.calls).noneMatch(call -> call.startsWith("Connection.createStatement"));
    assertNoForbiddenSqlServerCall(jdbc.calls);
    assertEndsWithRollbackThenClose(jdbc.calls);
  }

  /** SQL Server 의 소비자 멈춤과 잘림은 성공이다: 행 뒤의 확인을 한 뒤 되돌리고 닫는다. 잘린 결과는 다음 행을 읽지 않는다. */
  @Test
  void sqlServerStopAndTruncationAreSuccessesEndingWithRollbackThenClose() {
    jdbc.results = FakeJdbc.numbers(5);
    Recorder stopping = new Recorder();
    stopping.onRow = values -> RowConsumer.Next.STOP;
    QueryResultSummary stopped = runSqlServer(ReadOnlyQuery.of(SQL), stopping);
    assertThat(stopped.rowCount()).isEqualTo(1);
    assertThat(stopped.truncated()).isFalse();
    assertThat(jdbc.calls)
        .containsSubsequence("PreparedStatement.getMoreResults(1)", "Connection.rollback()");
    assertNoForbiddenSqlServerCall(jdbc.calls);
    assertEndsWithRollbackThenClose(jdbc.calls);

    jdbc.calls.clear();
    jdbc.results = FakeJdbc.numbers(5);
    Recorder truncated = new Recorder();
    QueryResultSummary cut = runSqlServer(ReadOnlyQuery.of(SQL).withMaxRows(3), truncated);
    assertThat(cut.rowCount()).isEqualTo(3);
    assertThat(cut.truncated()).isTrue();
    assertThat(truncated.rows).hasSize(3);
    assertThat(jdbc.calls)
        .contains("PreparedStatement.setMaxRows(4)", "PreparedStatement.getMoreResults(1)");
    assertNoForbiddenSqlServerCall(jdbc.calls);
    assertEndsWithRollbackThenClose(jdbc.calls);
  }

  /**
   * AC7: SQL Server 의 실패 갈래는 모두 rollback 다음 내보내기로 끝난다 (닫지 않고 커밋하지 않는다). INSERT(execute 가 false)는
   * NOT_A_QUERY, 행 뒤의 결과(결과 집합이나 갱신 수)는 소비자가 행을 받은 뒤 MULTIPLE_STATEMENTS, execute 의 실패는
   * QUERY_FAILED, SQLState HY008 은 TIMEOUT, SET NOCOUNT OFF 의 실패는 문장을 준비하기 전의 QUERY_FAILED, 값 읽기의
   * 실패, 기한의 TIMEOUT, 마지막 rollback 의 실패(다시 되돌리지 않는다), 소비자의 예외.
   */
  @Test
  void everySqlServerFailurePathEndsWithRollbackThenEvict() {
    List<String> observed = new ArrayList<>();

    jdbc.returnsResultSet = false;
    Recorder insert = new Recorder();
    observed.add(
        "insert "
            + sqlServerEvicted(call -> null, ReadOnlyQuery.of("INSERT INTO t VALUES (1)"), insert));
    assertThat(insert.columnCalls).isZero();
    assertThat(jdbc.calls).doesNotContain("PreparedStatement.getResultSet()");
    jdbc.returnsResultSet = true;

    jdbc.nextUpdateCount = 1;
    Recorder afterRows = new Recorder();
    observed.add(
        "update count after rows "
            + sqlServerEvicted(call -> null, ReadOnlyQuery.of(SQL), afterRows));
    assertThat(afterRows.rows).as("행은 이미 받았다").hasSize(2);
    assertThat(jdbc.calls)
        .containsSubsequence(
            "PreparedStatement.getMoreResults(1)",
            "PreparedStatement.getUpdateCount()",
            "PreparedStatement.close()",
            "Connection.rollback()");
    jdbc.nextUpdateCount = -1;

    jdbc.moreResultSets = true;
    Recorder secondResult = new Recorder();
    observed.add(
        "result set after rows "
            + sqlServerEvicted(call -> null, ReadOnlyQuery.of(SQL), secondResult));
    assertThat(secondResult.rows).hasSize(2);
    jdbc.moreResultSets = false;

    observed.add(
        "execute "
            + sqlServerEvicted(
                failOnce("PreparedStatement.execute", 1, new SQLException(SENTINEL, "S0002", 208)),
                ReadOnlyQuery.of(SQL),
                new Recorder()));
    observed.add(
        "query timeout "
            + sqlServerEvicted(
                failOnce("PreparedStatement.execute", 1, new SQLException(SENTINEL, "HY008", 0)),
                ReadOnlyQuery.of(SQL),
                new Recorder()));
    observed.add(
        "nocount off "
            + sqlServerEvicted(
                failOnce("Statement.execute", 1, new SQLException(SENTINEL, "S0001", 102)),
                ReadOnlyQuery.of(SQL),
                new Recorder()));
    assertThat(jdbc.calls).noneMatch(call -> call.startsWith("Connection.prepareStatement"));

    jdbc.results.failure =
        call -> call.equals("getLong") ? new SQLException(SENTINEL, "22003", 8115) : null;
    observed.add(
        "value read " + sqlServerEvicted(call -> null, ReadOnlyQuery.of(SQL), new Recorder()));

    Recorder late = new Recorder();
    late.onRow =
        values -> {
          now.addAndGet(Duration.ofSeconds(3).toNanos());
          return RowConsumer.Next.CONTINUE;
        };
    observed.add(
        "deadline "
            + sqlServerEvicted(
                call -> null, ReadOnlyQuery.of(SQL).withTimeout(Duration.ofSeconds(2)), late));

    observed.add(
        "final rollback "
            + sqlServerEvicted(
                failOnce("Connection.rollback", 2, new SQLException(SENTINEL, "08S01", 0)),
                ReadOnlyQuery.of(SQL),
                new Recorder()));
    assertThat(jdbc.calls.stream().filter(call -> call.equals("Connection.rollback()")))
        .as("실패한 마지막 rollback 뒤에 다시 되돌리지 않는다")
        .hasSize(2);

    jdbc.calls.clear();
    jdbc.failure = call -> null;
    IllegalStateException bug = new IllegalStateException("consumer bug");
    Recorder throwing = new Recorder();
    throwing.onRow =
        values -> {
          throw bug;
        };
    assertThat(catchThrowable(() -> runSqlServer(ReadOnlyQuery.of(SQL), throwing))).isSameAs(bug);
    assertNoForbiddenSqlServerCall(jdbc.calls);
    assertEndsWithRollbackThenEvict(jdbc.calls);

    assertThat(observed)
        .containsExactly(
            "insert NOT_A_QUERY null/0",
            "update count after rows MULTIPLE_STATEMENTS null/0",
            "result set after rows MULTIPLE_STATEMENTS null/0",
            "execute QUERY_FAILED S0002/208",
            "query timeout TIMEOUT HY008/0",
            "nocount off QUERY_FAILED S0001/102",
            "value read QUERY_FAILED 22003/8115",
            "deadline TIMEOUT null/0",
            "final rollback CONNECTION_FAILED 08S01/0");
  }

  /**
   * SQL Server 의 실패: calls 를 비우고 실행해 분류와 코드를 돌려준다. 끝은 rollback 다음 내보내기이고 금지된 호출이 없어야 한다. 끝나면 실패와 결과
   * 집합을 되돌린다 (행 둘).
   */
  private String sqlServerEvicted(
      Function<String, Throwable> failure, ReadOnlyQuery query, Recorder recorder) {
    jdbc.calls.clear();
    jdbc.failure = failure;
    try {
      QueryFailedException thrown = expectQueryFailure(DatabaseType.MSSQL, query, recorder);
      assertNoForbiddenSqlServerCall(jdbc.calls);
      assertEndsWithRollbackThenEvict(jdbc.calls);
      return thrown.kind() + " " + thrown.sqlState() + "/" + thrown.vendorCode();
    } finally {
      jdbc.failure = call -> null;
      jdbc.results = FakeJdbc.numbers(2);
    }
  }

  /** SQL Server 의 실패한 조회도 INFO 한 줄이다 (종류 MSSQL, 분류, SQLState, 오류 코드). SQL 과 드라이버 글은 없다. */
  @Test
  void aFailedSqlServerQueryLogsOneInfoLineWithoutSqlOrDriverText() {
    jdbc.failure =
        call ->
            call.equals("PreparedStatement.execute")
                ? new SQLException("driver said " + SENTINEL, "HY008", 0)
                : null;
    try (LogCapture logs = new LogCapture()) {
      assertThat(
              expectQueryFailure(DatabaseType.MSSQL, ReadOnlyQuery.of(SQL), new Recorder()).kind())
          .isEqualTo(QueryFailureKind.TIMEOUT);
      assertThat(logs.text()).doesNotContain(SENTINEL, SQL);
      assertThat(logs.events())
          .filteredOn(event -> event.getLoggerName().equals(JdbcQueryExecutor.class.getName()))
          .singleElement()
          .satisfies(
              event -> {
                assertThat(event.getLevel()).hasToString("INFO");
                assertThat(event.getFormattedMessage())
                    .contains("type=MSSQL", "kind=TIMEOUT", "sqlState=HY008")
                    .doesNotContain(SENTINEL, SQL);
              });
    }
  }

  // ---- AC5: 최대 행 수, 잘림, 기한 ----

  @Test
  void oneRowMoreThanMaxRowsDeliversMaxRowsAndMarksTheResultTruncated() {
    jdbc.results = FakeJdbc.numbers(4);
    Recorder recorder = new Recorder();

    QueryResultSummary summary = run(ReadOnlyQuery.of(SQL).withMaxRows(3), recorder);

    assertThat(recorder.rows).hasSize(3);
    assertThat(summary.rowCount()).isEqualTo(3);
    assertThat(summary.truncated()).isTrue();
    assertThat(jdbc.calls).contains("PreparedStatement.setMaxRows(4)");
    assertThat(jdbc.results.gettersFor(1)).as("넷째 행은 읽지 않는다").hasSize(3);
    assertEndsWithRollbackThenClose(jdbc.calls);
  }

  @Test
  void exactlyMaxRowsIsNotTruncatedAndFewerIsNeither() {
    jdbc.results = FakeJdbc.numbers(3);
    QueryResultSummary exact = run(ReadOnlyQuery.of(SQL).withMaxRows(3), new Recorder());
    assertThat(exact.rowCount()).isEqualTo(3);
    assertThat(exact.truncated()).isFalse();

    jdbc.results = FakeJdbc.numbers(0);
    Recorder empty = new Recorder();
    QueryResultSummary none = run(ReadOnlyQuery.of(SQL).withMaxRows(3), empty);
    assertThat(none.rowCount()).isZero();
    assertThat(none.truncated()).isFalse();
    assertThat(empty.columnCalls).as("행이 없어도 열 목록은 한 번").isEqualTo(1);
    assertThat(empty.columns)
        .containsExactly(new ColumnInfo(1, "N", -5, "BIGINT", ValueKind.INTEGER, 0, 0));
  }

  @Test
  void aClockPastTheDeadlineBetweenRowsIsATimeoutAfterRollbackThenEvict() {
    jdbc.results = FakeJdbc.numbers(5);
    ReadOnlyQuery query = ReadOnlyQuery.of(SQL).withTimeout(Duration.ofSeconds(2));
    long start = now.get();
    Recorder recorder = new Recorder();
    recorder.onRow =
        values -> {
          // 첫 행 뒤: 기한 바로 그 순간까지는 계속, 둘째 행 뒤에 기한을 넘긴다.
          now.set(
              recorder.rows.size() == 1
                  ? start + Duration.ofSeconds(2).toNanos()
                  : start + Duration.ofSeconds(2).toNanos() + 1);
          return RowConsumer.Next.CONTINUE;
        };

    QueryFailedException failure = expectQueryFailure(query, recorder);

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(failure.sqlState()).isNull();
    assertThat(failure.getSuppressed()).isEmpty();
    assertThat(recorder.rows).hasSize(2);
    assertThat(jdbc.results.calls.stream().filter(call -> call.equals("next()")).count())
        .as("기한을 넘긴 뒤에는 다음 행을 가져오지 않는다")
        .isEqualTo(2);
    assertEndsWithRollbackThenEvict(jdbc.calls);
  }

  @Test
  void theSummaryCarriesTheElapsedTimeAndRowsAreUnmodifiable() {
    jdbc.results = FakeJdbc.numbers(1);
    Recorder recorder = new Recorder();
    recorder.onRow =
        values -> {
          now.addAndGet(Duration.ofMillis(250).toNanos());
          assertThatThrownBy(() -> values.add(QueryValue.NULL))
              .isInstanceOf(UnsupportedOperationException.class);
          return RowConsumer.Next.CONTINUE;
        };

    QueryResultSummary summary = run(ReadOnlyQuery.of(SQL), recorder);

    assertThat(summary.elapsed()).isEqualTo(Duration.ofMillis(250));
    assertThatThrownBy(() -> recorder.columns.add(recorder.columns.get(0)))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void argumentsAndProvidersAreChecked() {
    ReadOnlyQuery query = ReadOnlyQuery.of(SQL);
    Recorder recorder = new Recorder();
    assertThatThrownBy(() -> executor.execute(null, DatabaseType.POSTGRESQL, query, recorder))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> executor.execute(ID, null, query, recorder))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> executor.execute(ID, DatabaseType.POSTGRESQL, null, recorder))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> executor.execute(ID, DatabaseType.POSTGRESQL, query, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(
            () ->
                new JdbcQueryExecutor(
                    (id, type) -> jdbc.lease(),
                    List.of(spi, new FakeProviderSpi(new FakeDriver())),
                    now::get))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(jdbc.borrows).hasValue(0);
  }

  private QueryFailedException expectQueryFailure(ReadOnlyQuery query, Recorder recorder) {
    return expectQueryFailure(DatabaseType.POSTGRESQL, query, recorder);
  }

  private QueryFailedException expectQueryFailure(
      DatabaseType type, ReadOnlyQuery query, Recorder recorder) {
    Throwable thrown = catchThrowable(() -> executor.execute(ID, type, query, recorder));
    assertThat(thrown).isExactlyInstanceOf(QueryFailedException.class);
    QueryFailedException failure = (QueryFailedException) thrown;
    assertThat(failure.getCause()).isNull();
    assertThat(failure.getMessage()).isEqualTo(failure.kind().message()).doesNotContain(SENTINEL);
    return failure;
  }

  /** 받은 열과 행을 기록하는 소비자. */
  static final class Recorder implements RowConsumer {
    final List<List<QueryValue>> rows = new ArrayList<>();
    List<ColumnInfo> columns;
    int columnCalls;
    Runnable onColumns = () -> {};
    Function<List<QueryValue>, Next> onRow = values -> Next.CONTINUE;

    @Override
    public void columns(List<ColumnInfo> given) {
      columnCalls++;
      assertThat(rows).as("열 목록은 행보다 먼저").isEmpty();
      columns = given;
      onColumns.run();
    }

    @Override
    public Next row(List<QueryValue> values) {
      rows.add(values);
      return onRow.apply(values);
    }
  }
}
