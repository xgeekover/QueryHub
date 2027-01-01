package com.queryhub.adapter.dbprovider;

import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.query.RowConsumer;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 읽기 전용 조회 실행기 (P1-12b F4, F5, F8, F9; {@link QueryExecutor} 의 구현). {@link HikariConnectionPools} 의
 * 풀에서 연결을 빌린다: 그 연결과 그 연결이 돌려준 JDBC 객체는 {@link SanitizingJdbcProxy} 로 감싸여 있어서 여기에 오는 드라이버 실패는 모두
 * 정리된 예외다.
 *
 * <p>실행 틀 ({@link ReadOnlyMode#READ_ONLY_TRANSACTION}, ADR-004 결정 2, BACKLOG P110-1, 그리고 {@link
 * ReadOnlyMode#ROLLBACK_ONLY_TRANSACTION}, P1-12c F8-F10), 이 순서로:
 *
 * <ol>
 *   <li>풀에서 빌리기. 풀의 DB 종류가 SQL 을 검사한 종류({@code execute} 의 type)와 다르면 빌리지 않고, 열린 풀이 없을 때처럼
 *       CONNECTION_FAILED 다 (P2-05 cycle 2: 검사와 빌리기 사이에 저장된 행의 종류가 바뀌고 다른 조회가 새 풀을 열었을 때).
 *   <li>{@code setAutoCommit(false)}, {@code rollback()} (앞에 남은 트랜잭션이 없게), Provider 의 세션 되돌리기
 *       문장({@link JdbcProviderSpi#sessionResetStatements()}, MariaDB 는 {@code SET SESSION
 *       TRANSACTION READ ONLY}, 사람의 결정 B4, 그리고 {@code sql_mode} 에서 따옴표 모드를 빼는 문장, PostgreSQL 은
 *       {@code SET standard_conforming_strings = on}, P2-05 의 사람의 결정 「조회마다 고정 (권장)」. SQL Server 는
 *       {@code SET NOCOUNT OFF}, 사람의 결정 C2 「기록 + NOCOUNT 되돌리기 (권장)」), {@code SET TRANSACTION READ
 *       ONLY} (READ_ONLY_TRANSACTION 만. 늘 되돌리는 트랜잭션은 이 문장을 보내지 않는다: SQL Server 에는 읽기 전용 트랜잭션이 없다,
 *       AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」). 보낼 문장이 없으면 Statement 를 만들지 않는다.
 *   <li>드라이버가 글을 고쳐 쓰는지 (P2-07a, ADR-036 결정 13): {@code nativeSQL(sql)} 의 답을 {@link
 *       JdbcProviderSpi#driverKeepsText} 가 보낼 글과 견준다. 다르거나 드라이버가 예외를 던지면
 *       SQL_REJECTED(LEXICAL_ERROR)이고 그 글은 서버로 가지 않는다 (끊기거나 닫힌 연결의 예외는 CONNECTION_FAILED). 검사기가 본
 *       글과 서버가 받는 글이 같아야 하기 때문이다. 세션 되돌리기 뒤에 본다: 드라이버는 세션의 따옴표 모드에 맞춰 글을 읽는다.
 *   <li>{@code prepareStatement(sql, TYPE_FORWARD_ONLY, CONCUR_READ_ONLY)}, {@code
 *       setQueryTimeout(제한 시간 초)}, {@code setMaxRows(최대 행 수 + 1)}, {@code setFetchSize(fetchSize)},
 *       {@code execute()}. 결과 집합이 없으면 NOT_A_QUERY.
 *   <li>여러 결과 확인 (P1-12b F14, 사람의 결정 B5 「사후 감지+기록 (권장)」, Provider 의 {@link
 *       JdbcProviderSpi#moreResultsCheck()}): 기본({@link MoreResultsCheck#BEFORE_ROWS}, PostgreSQL,
 *       Oracle)은 소비자에게 열이나 행을 주기 전에 첫 결과 집합을 연 채로({@link Statement#KEEP_CURRENT_RESULT}) {@code
 *       getMoreResults} 와 {@code getUpdateCount} 로 다음 결과를 본다. pgjdbc 42.7.14 는 {@code execute()} 가
 *       돌아올 때 모든 문장의 결과를 이미 받아 두었고 이 확인은 다음 결과로 넘어갈 뿐이다. MariaDB({@link
 *       MoreResultsCheck#AFTER_ROWS})는 행을 다 준 뒤 {@link Statement#CLOSE_CURRENT_RESULT} 로 본다:
 *       Connector/J 3.5.11 은 행 전의 확인에서 스트리밍 중인 첫 결과의 남은 행을 드라이버 안에 다 읽어 두기 때문이다 ({@code
 *       Result.fetchRemaining}, javap, ADR-005). MariaDB 는 한 호출에 여러 문장을 보내지
 *       않으므로(allowMultiQueries=false) 남는 경우는 결과 집합을 돌려주는 CALL 이다. SQL Server 도 행 뒤에 본다: mssql-jdbc
 *       13.4.0 의 {@code getMoreResults(KEEP_CURRENT_RESULT)} 는 늘 지원하지 않는다고 던진다 (javap, P1-12c F9).
 *       결과 집합이나 갱신 수가 더 있으면 MULTIPLE_STATEMENTS 이고 요약을 돌려주지 않는다. 이 실행기는 SQL 을 검사하지 않는다. 검사는 조회
 *       유스케이스가 복호화와 풀보다 먼저 한다 (P2-05). 검사를 거치지 않고 여기에 온 SQL 이라면 뒤의 문장들은 이미 실행되었으므로 그 안의 COMMIT 이
 *       확정한 쓰기는 남는다 (남는 위험, 통합 시험이 DB 마다 고정한다. SQL Server 는 갱신 수를 알리지 않는 문장(SET NOCOUNT ON 아래의 문장,
 *       SET, USE, COMMIT)을 이 확인이 보지 못한다: 사람의 결정 C2 의 남는 위험).
 *   <li>행을 하나씩 읽어 소비자에게 준다 (목록에 모으지 않는다, ADR-005). 행마다 읽기 전에 전체 기한(조회의 제한 시간, 실행을 시작한 때부터)을 보고 지났으면
 *       TIMEOUT. 최대 행 수 다음 행이 있으면 주지 않고 잘렸다고 표시한다 (오류가 아니다, 사람의 결정 B2 「1천/10만 행, 넘으면 잘림 (권장)」).
 *       소비자가 STOP 을 돌려주면 거기서 멈춘다.
 *   <li>끝 (모든 DB 에 한 규칙, Queen 의 정함 C2-R1, 사람의 결정 B5 「사후 감지+기록 (권장)」 의 목표 「세션 변경이 남는 일을 막는다」를 이룬다):
 *       성공한 조회(요약을 돌려준다)만 {@code rollback()} 다음 {@code close()} 로 연결을 풀에 돌려준다 (소비자의 멈춤과 잘림도 성공이다).
 *       빌린 연결에서 틀이 시작된 뒤의 실패는 모두 {@code rollback()} 다음 연결을 풀에서 내보낸다 ({@link Borrowed#evict()}): 세션
 *       되돌리기와 {@code SET TRANSACTION READ ONLY} 의 실패, {@code execute()} 의 실패, 조회가 아닌
 *       문장(NOT_A_QUERY, F13, 사람의 결정 B4 「둘 다 적용 (권장)」), 여러 결과(MULTIPLE_STATEMENTS, F14), 여러 결과 확인의
 *       실패, 값 읽기의 실패, 기한의 TIMEOUT, 소비자의 예외, 성공한 조회의 마지막 rollback 의 실패. 그 문장이 실패 전에 바꾼 세션 설정(SET
 *       SESSION, USE, ALTER SESSION, SET search_path, PL/SQL 블록이나 CALL 안의 바꿈 등)이 다음 조회로 넘어가지 않는다.
 *       내보내지 못하면(풀이 이미 닫혔다) 보통처럼 닫는다. 빌리기의 실패는 내보낼 연결이 없다. {@code commit()} 과 {@code
 *       setAutoCommit(true)} 는 부르지 않는다 (SQL Server 에서 둘 다 열린 트랜잭션을 COMMIT 한다). 성공한 조회의 마지막 rollback
 *       이 실패하면 조회 실패다 (분류는 아래). 실패 뒤의 rollback(Error 까지), 내보내기, close 의 실패는 버린다 (먼저 난 실패를 던진다,
 *       C3A-R1). 내보내기는 실행기의 줄을 따로 남기지 않는다.
 * </ol>
 *
 * <p>늘 되돌리는 트랜잭션 (SQL Server, P1-12c F8-F14, 검증하지 않음: 단위 시험과 javap 뿐): 성공한 조회의 끝에서 연결을 닫으면 HikariCP
 * 7.0.2 가 풀의 기본값으로 {@code setAutoCommit(true)} 를 보낸다 (javap {@code PoolBase.resetConnectionState}).
 * mssql-jdbc 는 그때 열린 트랜잭션이 있으면 COMMIT TRAN 하는 문장을 보내지만, 실행기의 마지막 rollback 이 먼저 성공했고 그 뒤에는 아무 문장도
 * 없으므로 열린 트랜잭션이 없다. 마지막 rollback 이 실패하면 닫지 않고 내보낸다 (내보낸 연결은 Hikari 가 되돌리기 없이 물리 연결만 닫는다). 풀이 이미 닫혀
 * 보통처럼 닫을 때에도 Hikari 의 close 는 커밋 상태가 더러우면 먼저 rollback 하고, 그 rollback 이 실패하면 상태 되돌리기에 가지 않는다 (javap
 * {@code ProxyConnection.close}). mssql-jdbc 의 {@code setMaxRows} 는 실행할 때 세션 설정 {@code SET ROWCOUNT
 * n} 을 따로 보낸다 (드라이버가 연결의 값을 기억해 바뀔 때만, javap {@code SQLServerConnection.setMaxRows}): 세션 되돌리기 문장의
 * Statement 가 0 으로, 조회의 PreparedStatement 가 최대 행 수 + 1 로 조회마다 다시 맞춘다.
 *
 * <p>MariaDB 와 PostgreSQL 은 풀의 세션 읽기 전용(readOnly, readOnlyPropagatesToServer, ADR-027 결정 8)이 한 겹 더
 * 있다. PostgreSQL 은 자동 커밋을 끈 앞으로만 읽는 결과라서 fetchSize 만큼씩 가져온다. 드라이버 안에서 멈춘 fetch 는 풀의 읽기 제한({@link
 * QueryTimeouts#POOL_READ_TIMEOUT} 330 초)만 끊는다 (남는 위험).
 *
 * <p>실패는 {@link QueryFailedException} 이다 (분류, SQLState, 오류 코드만, 원인 없음, {@link
 * QueryFailureClassifier}). Provider 의 {@link JdbcProviderSpi#readOnlyMode()} 가 {@link
 * ReadOnlyMode#NOT_AVAILABLE} 이거나 Provider 가 없으면 연결을 빌리지 않고 UNSUPPORTED_DATABASE_TYPE 이다. 소비자의 예외는
 * (몰래 던진 checked 예외도, C3A-R1) 되돌리고 내보낸 뒤 바꾸지 않고 그대로 던진다.
 *
 * <p>로그 (사람의 결정 B3 「조회당 INFO 한 줄 (권장)」, BACKLOG P112A-3): 실패한 조회마다 INFO 한 줄 (DB 종류, 분류, SQLState,
 * 오류 코드, 걸린 시간). SQL, 값, 드라이버 메시지는 어떤 수준에도 남기지 않는다. Statement 계열과 ResultSet 의 호출 실패 줄은 {@link
 * DriverConnectDataSource} 가 DEBUG 로, Connection 과 풀의 실패 줄은 WARN 으로 남긴다.
 *
 * <p>Spring 빈으로 만드는 것은 app 이다. 여러 스레드에서 함께 써도 된다 (조회마다 연결과 읽는 쪽을 따로 쓴다).
 */
public final class JdbcQueryExecutor implements QueryExecutor {

  private static final Logger LOG = LoggerFactory.getLogger(JdbcQueryExecutor.class);

  /** 조회마다 실행하는 읽기 전용 트랜잭션 문장 (MariaDB, PostgreSQL, Oracle 모두 이 글이다). */
  static final String SET_TRANSACTION_READ_ONLY = "SET TRANSACTION READ ONLY";

  static final String QUERY_FAILURE = "업무 DB 조회 실패";

  /** SQL 표준의 08003: 연결이 없다. */
  private static final String CONNECTION_DOES_NOT_EXIST = "08003";

  private static final String CLOSED_CONNECTION = "연결이 닫혔다";

  /** 풀에서 연결을 빌린다 (시험이 가짜 연결을 줄 수 있게). */
  @FunctionalInterface
  interface Borrower {
    /**
     * @param type SQL 을 검사한 DB 종류. 다른 종류의 풀에서는 빌리지 않는다
     * @throws SQLException 빌리지 못하면
     * @throws IllegalStateException 열린 풀이 없거나 그 풀의 DB 종류가 type 이 아니면
     */
    Borrowed borrow(ConnectionId id, DatabaseType type) throws SQLException;
  }

  /** 빌린 연결과 그 연결을 풀에서 내보내는 방법 (P1-12b F13, 실패한 조회마다 쓴다: C2-R1). */
  interface Borrowed {

    /** 빌린 연결. */
    Connection connection();

    /**
     * 연결을 그 연결을 준 풀에서 내보낸다: 물리 연결은 풀이 닫고 다시 빌려주지 않는다. 내보냈으면 실행기는 이 연결을 닫지 않는다.
     *
     * @return 내보냈으면 true, 내보낼 수 없으면(풀이 이미 닫혔다) false
     */
    boolean evict();
  }

  /**
   * 실행 틀 안에서 조회를 거부하는 표시. 자원을 닫을 때 덧붙는 예외가 도메인 예외에 붙지 않도록 밖에서 {@link QueryFailedException} 으로 바꾼다.
   */
  private static final class Refusal extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final QueryFailureKind kind;

    private Refusal(QueryFailureKind kind) {
      super(null, null, false, false);
      this.kind = kind;
    }

    /** SQL_REJECTED 는 드라이버가 글을 고쳐 쓸 때뿐이다: 검사기의 같은 거부와 이유가 같다 (LEXICAL_ERROR). */
    private QueryFailedException toFailure() {
      return kind == QueryFailureKind.SQL_REJECTED
          ? QueryFailedException.sqlRejected(SqlRejectionReason.LEXICAL_ERROR)
          : QueryFailedException.of(kind);
    }
  }

  private final Map<DatabaseType, JdbcProviderSpi> providers;
  private final Borrower borrower;
  private final LongSupplier nanoTime;

  /**
   * @throws IllegalArgumentException 같은 DB 종류의 Provider 가 둘 이상이면
   */
  public JdbcQueryExecutor(
      HikariConnectionPools pools, Collection<? extends JdbcProviderSpi> providers) {
    this(Objects.requireNonNull(pools, "pools")::lease, providers, System::nanoTime);
  }

  /** 시험용: 빌리는 쪽과 시계를 바꾼다. */
  JdbcQueryExecutor(
      Borrower borrower, Collection<? extends JdbcProviderSpi> providers, LongSupplier nanoTime) {
    Objects.requireNonNull(providers, "providers");
    EnumMap<DatabaseType, JdbcProviderSpi> byType = new EnumMap<>(DatabaseType.class);
    for (JdbcProviderSpi provider : providers) {
      DatabaseType type = Objects.requireNonNull(provider.type(), "provider.type()");
      if (byType.putIfAbsent(type, provider) != null) {
        throw new IllegalArgumentException("DB 종류 " + type + " 의 Provider 가 둘 이상이다.");
      }
    }
    this.providers = byType;
    this.borrower = Objects.requireNonNull(borrower, "borrower");
    this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
  }

  @Override
  public QueryResultSummary execute(
      ConnectionId id, DatabaseType type, ReadOnlyQuery query, RowConsumer consumer) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(query, "query");
    Objects.requireNonNull(consumer, "consumer");
    long start = nanoTime.getAsLong();
    JdbcProviderSpi spi = providers.get(type);
    ReadOnlyMode mode = spi == null ? null : spi.readOnlyMode();
    if (mode != ReadOnlyMode.READ_ONLY_TRANSACTION
        && mode != ReadOnlyMode.ROLLBACK_ONLY_TRANSACTION) {
      // Provider 가 없거나, NOT_AVAILABLE 이거나, 잘못 만든 Provider(null): 연결을 빌리지 않는다.
      throw logged(
          type, QueryFailedException.of(QueryFailureKind.UNSUPPORTED_DATABASE_TYPE), start);
    }
    // 틀의 문장: Provider 의 세션 되돌리기 문장(고정 글. 잘못 만든 Provider(null)는 빌리기 전에 드러난다), 그다음 읽기 전용
    // 트랜잭션이면 SET TRANSACTION READ ONLY. 늘 되돌리는 트랜잭션(SQL Server)은 그 문장을 보내지 않는다 (P1-12c F8).
    List<String> frameStatements = new ArrayList<>(List.copyOf(spi.sessionResetStatements()));
    if (mode == ReadOnlyMode.READ_ONLY_TRANSACTION) {
      frameStatements.add(SET_TRANSACTION_READ_ONLY);
    }
    Borrowed borrowed;
    try {
      borrowed = Objects.requireNonNull(borrower.borrow(id, type), "borrower.borrow()");
    } catch (SQLException | IllegalStateException failure) {
      throw logged(type, QueryFailureClassifier.borrowFailure(failure), start);
    }
    Connection connection = Objects.requireNonNull(borrowed.connection(), "connection()");
    // 여기서부터 틀이 시작된다: 실패는 모두 되돌린 다음 내보낸다 (C2-R1). 성공만 풀로 돌려준다.
    QueryResultSummary summary;
    try {
      summary = run(connection, spi, frameStatements, query, consumer, start);
    } catch (Refusal refusal) {
      endAfterFailure(borrowed);
      throw logged(type, refusal.toFailure(), start);
    } catch (SQLException failure) {
      endAfterFailure(borrowed);
      throw logged(type, QueryFailureClassifier.classify(failure, spi), start);
    } catch (Throwable failure) {
      // 소비자의 예외, 프로그램 오류, 소비자가 몰래 던진 checked 예외 (C3A-R1: 어느 catch 에도 맞지 않던 갈래): 되돌리고 내보낸 뒤
      // 바꾸지 않고 그대로 던진다. 정확한 다시 던지기라서 이 메서드의 throws 는 늘지 않는다.
      endAfterFailure(borrowed);
      throw failure;
    }
    try {
      endAfterSuccess(borrowed);
    } catch (SQLException failure) {
      throw logged(type, QueryFailureClassifier.classify(failure, spi), start);
    }
    return summary;
  }

  private QueryResultSummary run(
      Connection connection,
      JdbcProviderSpi spi,
      List<String> frameStatements,
      ReadOnlyQuery query,
      RowConsumer consumer,
      long start)
      throws SQLException {
    connection.setAutoCommit(false);
    connection.rollback();
    if (!frameStatements.isEmpty()) {
      try (Statement transaction = connection.createStatement()) {
        for (String statement : frameStatements) {
          transaction.execute(statement);
        }
      }
    }
    if (!driverKeepsText(connection, spi, query.sql())) {
      throw new Refusal(QueryFailureKind.SQL_REJECTED);
    }
    try (PreparedStatement statement =
        connection.prepareStatement(
            query.sql(), ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
      statement.setQueryTimeout(query.timeoutSeconds());
      statement.setMaxRows(query.maxRows() + 1);
      statement.setFetchSize(query.fetchSize());
      if (!statement.execute()) {
        throw new Refusal(QueryFailureKind.NOT_A_QUERY);
      }
      MoreResultsCheck check = spi.moreResultsCheck();
      try (ResultSet results = statement.getResultSet()) {
        if (results == null) {
          throw new Refusal(QueryFailureKind.NOT_A_QUERY);
        }
        if (check != MoreResultsCheck.AFTER_ROWS && hasMoreResults(statement)) {
          throw new Refusal(QueryFailureKind.MULTIPLE_STATEMENTS);
        }
        QueryResultSummary summary = stream(results, spi, query, consumer, start);
        if (check == MoreResultsCheck.AFTER_ROWS && hasMoreResultsAfterRows(statement)) {
          throw new Refusal(QueryFailureKind.MULTIPLE_STATEMENTS);
        }
        return summary;
      }
    }
  }

  /**
   * 드라이버가 이 글을 고쳐 쓰지 않는지 (P2-07a, ADR-036 결정 13). {@link Connection#nativeSQL} 은 네 드라이버 모두 서버와 통신하지
   * 않고 드라이버 안에서만 글을 읽는다 (javap). 그 예외는 고장이 아니라 거부다: 드라이버가 읽지 못한 글이다. 다만 연결이 끊겼거나 닫혔으면(빌린 사이에 풀이 닫힐
   * 수 있다) 글의 잘못이 아니므로 연결의 실패로 던진다.
   */
  private static boolean driverKeepsText(Connection connection, JdbcProviderSpi spi, String sql)
      throws SQLException {
    String nativeSql;
    try {
      nativeSql = connection.nativeSQL(sql);
    } catch (SQLException | RuntimeException failure) {
      if (failure instanceof SQLException broken && isConnectionFailure(broken)) {
        throw broken;
      }
      if (connection.isClosed()) {
        throw new SQLNonTransientConnectionException(CLOSED_CONNECTION, CONNECTION_DOES_NOT_EXIST);
      }
      return false;
    }
    return nativeSql != null && spi.driverKeepsText(sql, nativeSql);
  }

  private static boolean isConnectionFailure(SQLException failure) {
    String sqlState = failure.getSQLState();
    return sqlState != null
        && sqlState.startsWith(QueryFailureClassifier.CONNECTION_EXCEPTION_CLASS);
  }

  /**
   * 한 번의 호출이 결과를 더 돌려주었는가 (P1-12b F14, 사람의 결정 B5 「사후 감지+기록 (권장)」). 첫 결과 집합은 닫지 않고({@link
   * Statement#KEEP_CURRENT_RESULT}) 다음 결과로 넘어간다: 결과 집합이면 {@code getMoreResults} 가 true, 갱신
   * 수(COMMIT, SET, INSERT 등)이면 {@code getUpdateCount} 가 -1 이 아니다. 소비자에게 열이나 행을 주기 전에 부른다.
   */
  private static boolean hasMoreResults(Statement statement) throws SQLException {
    return statement.getMoreResults(Statement.KEEP_CURRENT_RESULT)
        || statement.getUpdateCount() != -1;
  }

  /**
   * {@link MoreResultsCheck#AFTER_ROWS} 의 확인: 행을 다 준 뒤 첫 결과 집합을 닫고({@link
   * Statement#CLOSE_CURRENT_RESULT}, 남은 행은 모으지 않고 버린다) 다음 결과가 있는지 본다.
   */
  private static boolean hasMoreResultsAfterRows(Statement statement) throws SQLException {
    return statement.getMoreResults(Statement.CLOSE_CURRENT_RESULT)
        || statement.getUpdateCount() != -1;
  }

  private QueryResultSummary stream(
      ResultSet results, JdbcProviderSpi spi, ReadOnlyQuery query, RowConsumer consumer, long start)
      throws SQLException {
    JdbcValueReader reader = new JdbcValueReader(spi);
    JdbcValueReader.Columns columns = reader.columns(results.getMetaData());
    consumer.columns(columns.infos());
    long deadline = start + query.timeout().toNanos();
    long delivered = 0;
    boolean truncated = false;
    while (true) {
      if (nanoTime.getAsLong() - deadline > 0) {
        throw new Refusal(QueryFailureKind.TIMEOUT);
      }
      if (!results.next()) {
        break;
      }
      if (delivered == query.maxRows()) {
        truncated = true;
        break;
      }
      List<QueryValue> row = reader.read(results, columns);
      delivered++;
      RowConsumer.Next next = Objects.requireNonNull(consumer.row(row), "consumer.row()");
      if (next == RowConsumer.Next.STOP) {
        break;
      }
    }
    return new QueryResultSummary(delivered, truncated, elapsed(start));
  }

  /**
   * 성공 뒤: 되돌린 다음 닫아 풀에 돌려준다. 닫기의 실패는 버린다 (감싸개가 WARN 줄을 남겼다). 되돌리기가 실패하면 조회 실패다: 그 연결은 돌려주지 않고 내보낸다
   * (C2-R1, 다시 되돌리지 않는다).
   */
  private static void endAfterSuccess(Borrowed borrowed) throws SQLException {
    Connection connection = borrowed.connection();
    boolean rolledBack = false;
    try {
      connection.rollback();
      rolledBack = true;
    } finally {
      if (rolledBack) {
        closeQuietly(connection);
      } else {
        evictOrClose(borrowed);
      }
    }
  }

  /**
   * 틀이 시작된 뒤의 실패 (P1-12b F13, F14, 사람의 결정 B4, B5, Queen 의 정함 C2-R1): 되돌린 다음 연결을 풀에서 내보낸다. 되돌리기의 실패는
   * Error 까지 모두 버린다 (먼저 난 실패가 이긴다. 감싸개가 줄을 남겼다). 내보내기는 finally 라서 되돌리기가 어떻게 끝나도 한다 (C3A-R1). 내보내기와
   * 닫기의 실패도 Error 까지 버린다 (A-R4, {@link #evictOrClose}). 실행기의 로그를 따로 남기지 않는다.
   */
  private static void endAfterFailure(Borrowed borrowed) {
    try {
      borrowed.connection().rollback();
    } catch (Throwable ignored) {
      // 먼저 난 실패를 던진다 (C3A-R1: 되돌리기의 Error 도 그 실패를 가리지 않는다).
    } finally {
      evictOrClose(borrowed);
    }
  }

  /**
   * 실패 뒤에 연결을 풀에서 내보낸다 (부르는 곳은 둘뿐이고 둘 다 실패가 이미 났다: {@link #endAfterFailure} 와 성공 뒤의 되돌리기가 실패한
   * {@link #endAfterSuccess}). 내보냈으면 닫지 않는다 (물리 연결은 풀이 닫는다, {@link Borrowed#evict()}). 내보내지 못하면(풀이
   * 이미 닫혔거나 내보내기가 실패했다) 보통처럼 닫는다. 내보내기와 닫기의 실패는 Error 까지 모두 버린다 (P1-12c A-R4: 먼저 난 실패가 이긴다. 그 실패의
   * INFO 줄도 그대로 남는다).
   */
  private static void evictOrClose(Borrowed borrowed) {
    boolean evicted;
    try {
      evicted = borrowed.evict();
    } catch (Throwable ignored) {
      // 먼저 난 실패를 던진다 (A-R4: 내보내기의 Error 도 그 실패를 가리지 않는다). 내보내지 못했으니 닫는다.
      evicted = false;
    }
    if (!evicted) {
      closeAfterFailure(borrowed.connection());
    }
  }

  /** 실패 뒤의 닫기: Error 까지 모두 버린다 (A-R4: 먼저 난 실패가 이긴다. 닫기 실패는 풀이 연결을 버리는 것으로 끝난다). */
  private static void closeAfterFailure(Connection connection) {
    try {
      connection.close();
    } catch (Throwable ignored) {
      // 먼저 난 실패를 던진다.
    }
  }

  /** 성공 뒤의 닫기 (되돌리기가 끝났다). 닫기의 SQLException, RuntimeException 은 버린다 (풀이 연결을 버리는 것으로 끝난다). */
  private static void closeQuietly(Connection connection) {
    try {
      connection.close();
    } catch (SQLException | RuntimeException ignored) {
      // 되돌리기는 이미 끝났다. 닫기 실패는 풀이 연결을 버리는 것으로 끝난다.
    }
  }

  private Duration elapsed(long start) {
    return Duration.ofNanos(Math.max(0, nanoTime.getAsLong() - start));
  }

  /** 실패한 조회의 INFO 한 줄 (B3): DB 종류, 분류, SQLState, 오류 코드, 걸린 시간. SQL 과 값과 드라이버 메시지는 없다. */
  private QueryFailedException logged(DatabaseType type, QueryFailedException failure, long start) {
    LOG.info(
        "{}: type={}, kind={}, sqlState={}, vendorCode={}, elapsedMs={}",
        QUERY_FAILURE,
        type,
        failure.kind(),
        failure.sqlState(),
        failure.vendorCode(),
        TimeUnit.NANOSECONDS.toMillis(elapsed(start).toNanos()));
    return failure;
  }
}
