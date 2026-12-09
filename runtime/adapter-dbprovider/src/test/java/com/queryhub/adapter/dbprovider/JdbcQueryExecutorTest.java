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
 * <p>모든 시험 끝에 {@link #neverCommits()} 가 commit 이 한 번도 불리지 않았는지 본다.
 */
class JdbcQueryExecutorTest {

  private static final ConnectionId ID = new ConnectionId("q1");
  private static final String SQL = "SELECT n FROM numbers";
  private static final String SENTINEL = "SENTINEL-drv-5e0d";

  private final FakeJdbc jdbc = new FakeJdbc();
  private final FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
  private final AtomicLong now = new AtomicLong(1_000_000_000L);
  private final JdbcQueryExecutor executor =
      new JdbcQueryExecutor(id -> jdbc.lease(), List.of(spi), now::get);

  @AfterEach
  void neverCommits() {
    assertThat(jdbc.calls).noneMatch(call -> call.startsWith("Connection.commit"));
  }

  private QueryResultSummary run(ReadOnlyQuery query, Recorder recorder) {
    return executor.execute(ID, DatabaseType.POSTGRESQL, query, recorder);
  }

  private static void assertEndsWithRollbackThenClose(List<String> calls) {
    assertThat(calls).hasSizeGreaterThanOrEqualTo(2);
    assertThat(calls.subList(calls.size() - 2, calls.size()))
        .containsExactly("Connection.rollback()", "Connection.close()");
    assertThat(calls).doesNotContain("Pool.evict()");
  }

  /** C2-R1: 틀이 시작된 뒤의 실패. 되돌린 다음 내보내고 닫지 않는다 (물리 연결은 풀이 닫는다). */
  private static void assertEndsWithRollbackThenEvict(List<String> calls) {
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
    assertThat(jdbc.calls.subList(jdbc.calls.size() - 2, jdbc.calls.size()))
        .containsExactly("Connection.rollback()", "Pool.evict()");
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
    assertThat(jdbc.calls.subList(jdbc.calls.size() - 3, jdbc.calls.size()))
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
    assertThat(jdbc.calls.subList(jdbc.calls.size() - 2, jdbc.calls.size()))
        .containsExactly("Connection.rollback()", "Pool.evict()");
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
      assertThat(jdbc.calls.subList(jdbc.calls.size() - 2, jdbc.calls.size()))
          .containsExactly("Connection.rollback()", "Pool.evict()");
    }
  }

  /** 여러 결과인데 풀이 이미 닫혀 내보내지 못하면 NOT_A_QUERY 처럼 보통으로 닫는다. */
  @Test
  void multipleStatementsWhoseConnectionCannotBeEvictedAreClosedNormally() {
    jdbc.nextUpdateCount = 0;
    jdbc.evictable = false;

    assertThat(expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder()).kind())
        .isEqualTo(QueryFailureKind.MULTIPLE_STATEMENTS);
    assertThat(jdbc.calls.subList(jdbc.calls.size() - 3, jdbc.calls.size()))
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
    assertThat(jdbc.calls.subList(jdbc.calls.size() - 2, jdbc.calls.size()))
        .containsExactly("Connection.rollback()", "Pool.evict()");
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
    assertThat(jdbc.calls.subList(jdbc.calls.size() - 3, jdbc.calls.size()))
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
    assertThat(jdbc.calls.subList(jdbc.calls.size() - 3, jdbc.calls.size()))
        .containsExactly("Connection.rollback()", "Pool.evict()", "Connection.close()");
  }

  @Test
  void aProviderWithoutReadOnlyExecutionMakesNoBorrowCall() {
    spi.readOnlyMode = ReadOnlyMode.NOT_AVAILABLE;

    QueryFailedException failure = expectQueryFailure(ReadOnlyQuery.of(SQL), new Recorder());

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.UNSUPPORTED_DATABASE_TYPE);
    assertThat(jdbc.borrows).hasValue(0);
    assertThat(jdbc.calls).isEmpty();

    spi.readOnlyMode = ReadOnlyMode.READ_ONLY_TRANSACTION;
    Throwable noProvider =
        catchThrowable(
            () -> executor.execute(ID, DatabaseType.MSSQL, ReadOnlyQuery.of(SQL), new Recorder()));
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
            id -> {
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
            id -> {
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
                    id -> jdbc.lease(),
                    List.of(spi, new FakeProviderSpi(new FakeDriver())),
                    now::get))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(jdbc.borrows).hasValue(0);
  }

  private QueryFailedException expectQueryFailure(ReadOnlyQuery query, Recorder recorder) {
    Throwable thrown = catchThrowable(() -> run(query, recorder));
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
