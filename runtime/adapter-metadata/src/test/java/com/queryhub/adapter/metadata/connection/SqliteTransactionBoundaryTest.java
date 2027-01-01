package com.queryhub.adapter.metadata.connection;

import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.T0;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.assertStoreFailure;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.count;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.definitionSql;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.ofType;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.optionRows;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.pool;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.transactions;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.values;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.TestClock;
import com.queryhub.adapter.metadata.sqldefinition.JdbcSqlDefinitionRepository;
import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreBootstrap;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.adapter.metadata.store.StorePragmas;
import com.queryhub.adapter.metadata.support.TestSqlite;
import com.queryhub.application.connection.ConnectionStoreException;
import com.queryhub.application.connection.ConnectionStoreException.Kind;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.application.sqldefinition.SqlDefinitionStoreException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P1-08b AC14 (1), (2), F8: 실제 저장소에서 트랜잭션 경계. 읽기는 autocommit 의 SQL 문 하나라 다른 연결의 쓰기 잠금을 기다리지 않는다.
 * 쓰기는 트랜잭션 하나이고 BEGIN IMMEDIATE 에서 잠금을 기다린다. busy_timeout(5 초) 뒤에는 BUSY 이고 아무것도 남지 않는다.
 *
 * <p>잠금을 쥐는 쪽은 런타임 설정이 없는 원시 연결이다(다른 프로세스나 sqlite3 도구와 같다). 잠금 시험은 실제 시간으로 5 초씩 걸린다.
 */
class SqliteTransactionBoundaryTest {

  private static final Duration READ_LIMIT = Duration.ofSeconds(1);
  private static final Duration BUSY_AT_LEAST = Duration.ofMillis(4_500);
  private static final Duration BUSY_AT_MOST = Duration.ofSeconds(15);

  private static TimeZone originalZone;

  @TempDir private Path tmp;

  private OpenedMetadataStore store;
  private HikariDataSource dataSource;
  private JdbcClient jdbcClient;
  private JdbcConnectionRepository repository;

  @BeforeAll
  static void seoulDefaultZone() throws Exception {
    TestSqlite.loadNativeOnce();
    originalZone = TimeZone.getDefault();
    TimeZone.setDefault(TimeZone.getTimeZone(SqliteConnectionRepositoryTest.SEOUL));
  }

  @AfterAll
  static void restoreZone() {
    TimeZone.setDefault(originalZone);
  }

  @BeforeEach
  void openStore() {
    store = StoreBootstrap.open(StoreLayout.resolve(tmp.resolve("data").toString(), null));
    dataSource =
        pool(store, "sqlite-transaction-boundary-test", SqliteConnectionRepositoryTest.POOL_SIZE);
    Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
    jdbcClient = JdbcClient.create(dataSource);
    repository = repositoryOn(dataSource, transactions(dataSource));
  }

  @AfterEach
  void closeStore() throws Exception {
    dataSource.close();
    store.close();
  }

  @Test
  @Timeout(60)
  void readsDoNotWaitForAnUncommittedWriteAndAWriteFailsAsBusyAfterTheTimeoutLeavingNothing()
      throws Exception {
    assertThat(StorePragmas.BUSY_TIMEOUT_MILLIS).as("이 시험의 시간 기준").isEqualTo(5_000);
    StoredConnectionRow existing =
        repository.insert(new ConnectionId("existing"), values("e", "e", Map.of("o", "1")));
    long rowsBefore = count(jdbcClient, "database_connection");
    long optionsBefore = count(jdbcClient, "database_connection_option");
    List<String> observed = new ArrayList<>();

    try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = holder.createStatement()) {
      statement.execute("BEGIN IMMEDIATE");
      statement.execute(
          "INSERT INTO database_connection VALUES ('held', 'held', 'held', 'POSTGRESQL', 'h',"
              + " 5432, 'd', 'u', 'qh1.k1.abc', 5000, 5, 1, 1, '2026-01-02T03:04:05.123456Z',"
              + " '2026-01-02T03:04:05.123456Z')");

      long started = System.nanoTime();
      assertThat(repository.find(new ConnectionId("held"))).as("커밋하지 않은 행은 안 보인다").isEmpty();
      Duration findTook = since(started);
      started = System.nanoTime();
      assertThat(repository.findAll()).containsExactly(existing);
      Duration findAllTook = since(started);
      assertThat(findTook).isLessThan(READ_LIMIT);
      assertThat(findAllTook).isLessThan(READ_LIMIT);
      observed.add("find=" + findTook.toMillis() + "ms findAll=" + findAllTook.toMillis() + "ms");

      started = System.nanoTime();
      assertStoreFailure(
              () ->
                  repository.insert(
                      new ConnectionId("blocked"), values("b", "b", Map.of("p", "1"))))
          .isEqualTo(Kind.BUSY);
      Duration insertWaited = since(started);
      started = System.nanoTime();
      assertStoreFailure(
              () -> repository.update(existing.connectionId(), 1, values("x", "x", Map.of())))
          .isEqualTo(Kind.BUSY);
      Duration updateWaited = since(started);
      assertThat(insertWaited).isBetween(BUSY_AT_LEAST, BUSY_AT_MOST);
      assertThat(updateWaited).isBetween(BUSY_AT_LEAST, BUSY_AT_MOST);
      observed.add(
          "insert BUSY after "
              + insertWaited.toMillis()
              + "ms, update BUSY after "
              + updateWaited.toMillis()
              + "ms");

      statement.execute("ROLLBACK");
    }

    assertThat(count(jdbcClient, "database_connection")).isEqualTo(rowsBefore);
    assertThat(count(jdbcClient, "database_connection_option")).isEqualTo(optionsBefore);
    assertThat(repository.find(new ConnectionId("blocked"))).as("부분 행이 없다").isEmpty();
    assertThat(repository.find(existing.connectionId())).as("바뀌지 않았다").contains(existing);
    // 저장소는 다시 쓸 수 있다.
    StoredConnectionRow after =
        repository.insert(new ConnectionId("after"), values("a", "a", Map.of("q", "1")));
    assertThat(repository.findAll()).containsExactly(after, existing);
    System.out.println("AC14(1) observed: " + String.join("; ", observed));
  }

  /** P1-08c AC6: 비밀번호만 바꾸기도 다른 쓰기와 같다. 잠금을 기다리다 BUSY 이고 아무것도 쓰지 않으며, 그 풀 연결의 다음 쓰기는 커밋된다. */
  @Test
  @Timeout(60)
  void aReplaceWaitingForTheWriteLockIsBusyAfterTheTimeoutAndWritesNothing() throws Exception {
    try (HikariDataSource single = pool(store, "sqlite-single-connection-replace-test", 1)) {
      JdbcConnectionRepository onSingle = repositoryOn(single, transactions(single));
      ConnectionId id = new ConnectionId("busy-replace");
      onSingle.insert(id, values("b", "b", Map.of("o", "1")));
      StoredConnectionRow before = onSingle.find(id).orElseThrow();
      Duration waited;
      try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
          Statement statement = holder.createStatement()) {
        statement.execute("BEGIN IMMEDIATE");
        long started = System.nanoTime();
        assertStoreFailure(
                () ->
                    onSingle.replaceEncryptedPassword(
                        id, 1, SqliteConnectionRepositoryTest.CIPHERTEXT, "qh1.k2.bmV3"))
            .isEqualTo(Kind.BUSY);
        waited = since(started);
        statement.execute("ROLLBACK");
      }
      assertThat(waited).isBetween(BUSY_AT_LEAST, BUSY_AT_MOST);
      assertThat(onSingle.find(id)).contains(before);
      try (Connection pooled = single.getConnection()) {
        assertThat(pooled.getAutoCommit()).as("풀에 돌아온 연결은 autocommit 이다").isTrue();
      }
      assertThat(
              onSingle.replaceEncryptedPassword(
                  id, 1, SqliteConnectionRepositoryTest.CIPHERTEXT, "qh1.k2.bmV3"))
          .isTrue();
      assertThat(onSingle.find(id).orElseThrow().version()).isEqualTo(2);
    }
  }

  @Test
  @Timeout(60)
  void aBusyFailureAtBeginLeavesThePoolConnectionInAutocommitAndLaterWritesStayAtomic()
      throws Exception {
    // 연결 하나짜리 풀: BEGIN 에서 실패한 그 연결을 다음 쓰기가 다시 쓴다.
    try (HikariDataSource single = pool(store, "sqlite-single-connection-test", 1)) {
      JdbcClient singleClient = JdbcClient.create(single);
      JdbcConnectionRepository onSingle = repositoryOn(single, transactions(single));
      try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
          Statement statement = holder.createStatement()) {
        statement.execute("BEGIN IMMEDIATE");
        assertStoreFailure(
                () -> onSingle.insert(new ConnectionId("blocked"), values("b", "b", Map.of())))
            .isEqualTo(Kind.BUSY);
        statement.execute("ROLLBACK");
      }

      try (Connection pooled = single.getConnection()) {
        assertThat(pooled.getAutoCommit()).as("풀에 돌아온 연결은 autocommit 이다").isTrue();
      }
      singleClient
          .sql(
              "CREATE TRIGGER boom BEFORE INSERT ON database_connection_option"
                  + " WHEN NEW.option_name = 'boom' BEGIN SELECT RAISE(ABORT, 'boom'); END")
          .update();
      assertStoreFailure(
              () ->
                  onSingle.insert(
                      new ConnectionId("partial"), values("p", "p", Map.of("a", "1", "boom", "x"))))
          .isEqualTo(Kind.FAILED);
      assertThat(count(singleClient, "database_connection"))
          .as("실패한 쓰기는 접속 행도 남기지 않는다(트랜잭션 안에서 돌았다)")
          .isZero();
      StoredConnectionRow next =
          onSingle.insert(new ConnectionId("next"), values("n", "n", Map.of("o", "1")));
      assertThat(onSingle.findAll()).containsExactly(next);
    }
  }

  @Test
  @Timeout(60)
  void withSpringsPlainTransactionManagerTheDriverKeepsAutocommitOffAfterAFailedBegin()
      throws Exception {
    // 관찰 기록: JdbcConnectionRepository.transactionManager 가 있는 이유. 드라이버를 올린 뒤 이 시험이 실패하면 그 감싸기가 아직
    // 필요한지 다시 본다.
    try (HikariDataSource single = pool(store, "sqlite-plain-manager-test", 1)) {
      JdbcClient singleClient = JdbcClient.create(single);
      JdbcConnectionRepository plain =
          repositoryOn(single, new TransactionTemplate(new JdbcTransactionManager(single)));
      try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
          Statement statement = holder.createStatement()) {
        statement.execute("BEGIN IMMEDIATE");
        assertStoreFailure(
                () -> plain.insert(new ConnectionId("blocked"), values("b", "b", Map.of())))
            .isEqualTo(Kind.BUSY);
        statement.execute("ROLLBACK");
      }

      try (Connection pooled = single.getConnection()) {
        assertThat(pooled.getAutoCommit()).as("감싸지 않으면 autocommit 이 꺼진 채 돌아온다").isFalse();
      }
      singleClient
          .sql(
              "CREATE TRIGGER boom BEFORE INSERT ON database_connection_option"
                  + " WHEN NEW.option_name = 'boom' BEGIN SELECT RAISE(ABORT, 'boom'); END")
          .update();
      assertStoreFailure(
              () ->
                  plain.insert(
                      new ConnectionId("partial"), values("p", "p", Map.of("a", "1", "boom", "x"))))
          .isEqualTo(Kind.FAILED);
      assertThat(count(singleClient, "database_connection"))
          .as("BEGIN 없이 돌아 접속 행이 이미 커밋됐다")
          .isEqualTo(1);
    }
  }

  /**
   * P2-06b AC30: 공개하지 않은 정의를 커밋하면 미룬 외래 키가 커밋을 거부한다. SQLite 는 그 트랜잭션을 열어 두므로 관리자가 롤백한다. 하지 않으면 풀의 그
   * 연결이 트랜잭션과 쓰기 잠금을 쥔 채 남아 뒤의 쓰기가 모두 실패한다. 연결 하나짜리 풀이라 뒤의 쓰기는 바로 그 연결을 쓴다.
   */
  @Test
  @Timeout(60)
  void aCommitThatAForeignKeyRefusesIsRolledBackAndLaterWritesWork() throws Exception {
    try (HikariDataSource single = pool(store, "sqlite-refused-commit-test", 1)) {
      JdbcClient singleClient = JdbcClient.create(single);
      TransactionOperations transactions = transactions(single);
      JdbcConnectionRepository onSingle = repositoryOn(single, transactions);
      onSingle.insert(new ConnectionId("c1"), values("c", "c", Map.of()));

      assertThatThrownBy(
              () ->
                  transactions.executeWithoutResult(
                      status ->
                          singleClient.sql(definitionSql("unpublished", 1, "c1").get(0)).update()))
          .isInstanceOf(TransactionSystemException.class)
          .rootCause()
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("FOREIGN KEY constraint failed");

      assertThat(count(singleClient, "sql_definition")).as("커밋되지 않은 행은 안 보인다").isZero();
      try (Connection other =
              DriverManager.getConnection(store.layout().plainJdbcUrl() + "?busy_timeout=0");
          Statement statement = other.createStatement()) {
        statement.execute("BEGIN IMMEDIATE");
        statement.execute("ROLLBACK");
      }
      try (Connection pooled = single.getConnection()) {
        assertThat(pooled.getAutoCommit()).isTrue();
      }
      onSingle.insert(new ConnectionId("c2"), values("d", "d", Map.of()));
      transactions.executeWithoutResult(
          status ->
              definitionSql("published", 1, "c2").forEach(sql -> singleClient.sql(sql).update()));
      assertThat(onSingle.findAll()).hasSize(2);
      assertThat(
              singleClient
                  .sql("SELECT definition_id FROM sql_definition")
                  .query(String.class)
                  .list())
          .containsExactly("published");
    }
  }

  /**
   * 알려진 한계 (BACKLOG P108-8 (1)): 커밋은 됐는데 드라이버가 바로 뒤에 여는 BEGIN IMMEDIATE 가 SQLITE_BUSY 면 커밋이 실패한 것으로
   * 보이고 답은 BUSY 다. 연결은 롤백하려 하지만 열린 트랜잭션이 없어 그것도 실패한다. 그 실패가 답을 바꾸지 않는다. 쓴 것은 남고 뒤의 쓰기는 보통이다. 그 순간을
   * 노릴 수 없으므로 드라이버의 상태를 만든다: 커밋한 뒤에 드라이버가 새로 연 트랜잭션을 끝내고 BUSY 를 던진다.
   */
  @Test
  void aCommittedWriteWhoseNextBeginIsBusyIsReportedAsBusy() {
    AtomicBoolean late = new AtomicBoolean(true);
    DataSource pool =
        new DelegatingDataSource(dataSource) {
          @Override
          public Connection getConnection() throws SQLException {
            Connection target = super.getConnection();
            return (Connection)
                Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, arguments) -> {
                      try {
                        Object result = method.invoke(target, arguments);
                        if (method.getName().equals("commit") && late.getAndSet(false)) {
                          try (Statement statement = target.createStatement()) {
                            statement.execute("ROLLBACK");
                          }
                          throw new SQLException("the next begin is busy", null, 5);
                        }
                        return result;
                      } catch (InvocationTargetException failure) {
                        throw failure.getTargetException();
                      }
                    });
          }
        };
    JdbcConnectionRepository onLate =
        new JdbcConnectionRepository(
            JdbcClient.create(pool),
            new TransactionTemplate(JdbcConnectionRepository.transactionManager(pool)),
            new TestClock(T0));

    assertStoreFailure(() -> onLate.insert(new ConnectionId("late"), values("l", "l", Map.of())))
        .isEqualTo(Kind.BUSY);

    assertThat(late).isFalse();
    assertThat(repository.find(new ConnectionId("late"))).as("커밋됐다").isPresent();
    onLate.insert(new ConnectionId("next"), values("n", "n", Map.of()));
    assertThat(repository.findAll()).hasSize(2);
  }

  static List<Throwable> anyFailure() {
    return List.of(
        new SQLException("fails"), new IllegalStateException("fails"), new OutOfMemoryError());
  }

  /**
   * P2-06b 리뷰 A3-R4: 커밋이 SQLException 이 아닌 것으로 실패해도 롤백한다. 트랜잭션이 열린 채면 뒤의 {@code
   * setAutoCommit(true)} 가 그것을 커밋한다: 부른 쪽은 실패를 받았는데 쓴 것이 남는다. Spring 의 관리자는 RuntimeException 과
   * Error 뒤에 스스로도 롤백하므로 여기서는 감싼 연결을 바로 쓴다.
   */
  @ParameterizedTest
  @MethodSource("anyFailure")
  void aCommitThatFailsInAnyWayIsRolledBack(Throwable failure) throws SQLException {
    List<String> calls = new ArrayList<>();
    try (Connection pooled = dataSource.getConnection()) {
      Connection guarded =
          JdbcConnectionRepository.BeginGuard.wrap(
              failing(pooled, calls, Map.of("commit", failure)));
      guarded.setAutoCommit(false);
      try (Statement statement = guarded.createStatement()) {
        statement.executeUpdate(
            "INSERT INTO app_setting VALUES ('commit.probe', 'v', '2026-01-02T03:04:05.123456Z',"
                + " '2026-01-02T03:04:05.123456Z')");
      }

      assertThat(catchThrowable(guarded::commit)).isSameAs(failure);
      guarded.setAutoCommit(true);
    }

    assertThat(failure).hasNoSuppressedExceptions();
    assertThat(calls).containsExactly("commit", "rollback");
    assertThat(count(jdbcClient, "app_setting")).isZero();
  }

  /** 롤백까지 실패하면 커밋의 실패를 던지고 롤백의 실패를 붙인다. */
  @ParameterizedTest
  @MethodSource("anyFailure")
  void aFailedRollbackDoesNotHideTheFailedCommit(Throwable rollbackFailure) {
    for (Throwable commitFailure : anyFailure()) {
      List<String> calls = new ArrayList<>();
      Connection guarded =
          JdbcConnectionRepository.BeginGuard.wrap(
              failing(null, calls, Map.of("commit", commitFailure, "rollback", rollbackFailure)));

      assertThat(catchThrowable(guarded::commit)).isSameAs(commitFailure);

      assertThat(commitFailure.getSuppressed()).containsExactly(rollbackFailure);
      assertThat(calls).containsExactly("commit", "rollback");
    }
  }

  /** 시작이 어떻게 실패하든 드라이버가 끈 autocommit 을 되돌리고, 되돌리는 것까지 실패하면 그것을 시작의 실패에 붙인다. */
  @ParameterizedTest
  @MethodSource("anyFailure")
  void aBeginThatFailsInAnyWayTurnsAutocommitOnAgain(Throwable beginFailure) throws SQLException {
    for (Throwable resetFailure : anyFailure()) {
      List<String> calls = new ArrayList<>();
      Connection guarded = JdbcConnectionRepository.BeginGuard.wrap(beginning(calls, beginFailure));

      assertThat(catchThrowable(() -> guarded.setAutoCommit(false))).isSameAs(beginFailure);
      assertThat(beginFailure).hasNoSuppressedExceptions();
      assertThat(calls).containsExactly("setAutoCommit(false)", "setAutoCommit(true)");

      Throwable begin = new IllegalStateException("begin");
      Connection broken =
          JdbcConnectionRepository.BeginGuard.wrap(
              beginning(new ArrayList<>(), begin, resetFailure));
      assertThat(catchThrowable(() -> broken.setAutoCommit(false))).isSameAs(begin);
      assertThat(begin.getSuppressed()).containsExactly(resetFailure);
    }
    Error same = new OutOfMemoryError();
    Connection guarded =
        JdbcConnectionRepository.BeginGuard.wrap(beginning(new ArrayList<>(), same, same));
    assertThat(catchThrowable(() -> guarded.setAutoCommit(false))).isSameAs(same);
    assertThat(same).hasNoSuppressedExceptions();
  }

  /** {@code setAutoCommit} 이 부를 때마다 차례로 던지는 연결. 더 던질 것이 없으면 성공한다. */
  private static Connection beginning(List<String> calls, Throwable... failures) {
    Iterator<Throwable> next = List.of(failures).iterator();
    return (Connection)
        Proxy.newProxyInstance(
            SqliteTransactionBoundaryTest.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (self, method, args) -> {
              calls.add(method.getName() + "(" + args[0] + ")");
              if (next.hasNext()) {
                throw next.next();
              }
              return null;
            });
  }

  /** JVM 은 미리 만들어 둔 OutOfMemoryError 하나를 다시 던질 수 있다. 예외는 자기 자신을 붙이지 못한다. */
  @Test
  void theSameErrorFromCommitAndRollbackIsThrownAsItIs() {
    Error same = new OutOfMemoryError();
    Connection guarded =
        JdbcConnectionRepository.BeginGuard.wrap(
            failing(null, new ArrayList<>(), Map.of("commit", same, "rollback", same)));

    assertThat(catchThrowable(guarded::commit)).isSameAs(same);
    assertThat(same).hasNoSuppressedExceptions();
  }

  @Test
  void theTransactionsConnectionIsBoundUnderThePoolSoJdbcClientOnThePoolJoinsIt() {
    TransactionTemplate template =
        new TransactionTemplate(JdbcConnectionRepository.transactionManager(dataSource));

    template.executeWithoutResult(
        status -> {
          assertThat(TransactionSynchronizationManager.hasResource(dataSource)).isTrue();
          jdbcClient
              .sql(
                  "INSERT INTO app_setting VALUES ('tx.probe', 'v', '2026-01-02T03:04:05.123456Z',"
                      + " '2026-01-02T03:04:05.123456Z')")
              .update();
          status.setRollbackOnly();
        });

    assertThat(count(jdbcClient, "app_setting")).as("롤백했다: 같은 연결, 같은 트랜잭션").isZero();
    assertThat(TransactionSynchronizationManager.hasResource(dataSource)).isFalse();
  }

  @Test
  @Timeout(60)
  void aBusyStatementIsAlsoBusy() throws Exception {
    // 트랜잭션 없이 돌리면 SQLITE_BUSY 는 BEGIN 이 아니라 INSERT 문에서 난다(DataAccessException). 분류는 같다.
    JdbcConnectionRepository withoutTransaction =
        repositoryOn(dataSource, TransactionOperations.withoutTransaction());
    try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = holder.createStatement()) {
      statement.execute("BEGIN IMMEDIATE");
      long started = System.nanoTime();
      assertStoreFailure(
              () -> withoutTransaction.insert(new ConnectionId("stmt"), values("s", "s", Map.of())))
          .isEqualTo(Kind.BUSY);
      assertThat(since(started)).isBetween(BUSY_AT_LEAST, BUSY_AT_MOST);
      statement.execute("ROLLBACK");
    }
    assertThat(count(jdbcClient, "database_connection")).isZero();
  }

  @Test
  void setReadOnlyOnAStorePoolConnectionIsRefusedAndTheConnectionStaysUsable() throws Exception {
    String observed;
    try (Connection pooled = dataSource.getConnection()) {
      assertThat(pooled.isReadOnly()).isFalse();
      pooled.setReadOnly(false);

      assertThatThrownBy(() -> pooled.setReadOnly(true))
          .isInstanceOf(SQLException.class)
          .hasMessageStartingWith("Cannot change read-only flag after establishing a connection");
      SQLException refusal = catchSqlException(() -> pooled.setReadOnly(true));
      observed =
          refusal.getClass().getName()
              + " sqlState="
              + refusal.getSQLState()
              + " errorCode="
              + refusal.getErrorCode()
              + " message="
              + refusal.getMessage();

      assertThat(pooled.isReadOnly()).as("읽기 전용이 되지 않았다").isFalse();
      assertThat(pooled.getAutoCommit()).isTrue();
      assertThat(pooled.isClosed()).isFalse();
      try (Statement statement = pooled.createStatement();
          ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM database_connection")) {
        assertThat(rs.next()).isTrue();
        assertThat(rs.getLong(1)).isZero();
      }
      try (Statement statement = pooled.createStatement()) {
        assertThat(
                statement.executeUpdate(
                    "INSERT INTO app_setting VALUES ('ro.probe', 'v', '2026-01-02T03:04:05.123456Z',"
                        + " '2026-01-02T03:04:05.123456Z')"))
            .as("그 연결로 계속 쓸 수 있다")
            .isEqualTo(1);
      }
    }
    assertThat(dataSource.getHikariPoolMXBean().getTotalConnections())
        .as("풀이 그 연결을 버리지 않았다")
        .isGreaterThanOrEqualTo(1);
    StoredConnectionRow row = repository.insert(new ConnectionId("ro"), values("r", "r", Map.of()));
    assertThat(repository.find(row.connectionId())).contains(row);
    System.out.println("AC14(2) observed: " + observed);
  }

  @Test
  @Timeout(60)
  void concurrentWritersThroughTheFourConnectionPoolAllCommit() throws Exception {
    int threads = 8;
    int updatesPerThread = 20;
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    try {
      for (int t = 0; t < threads; t++) {
        ConnectionId id = new ConnectionId("thread-" + t);
        String key = "thread " + t;
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  repository.insert(id, values(key, key, Map.of("n", "0")));
                  for (int i = 1; i <= updatesPerThread; i++) {
                    repository.update(id, i, values(key, key, Map.of("n", String.valueOf(i))));
                  }
                  return null;
                }));
      }
      start.countDown();
      for (Future<?> future : futures) {
        future.get(50, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }

    List<StoredConnectionRow> all = repository.findAll();
    assertThat(all).hasSize(threads);
    assertThat(all).allSatisfy(row -> assertThat(row.version()).isEqualTo(updatesPerThread + 1));
    for (StoredConnectionRow row : all) {
      assertThat(optionRows(jdbcClient, row.connectionId()))
          .containsExactly(List.of("n", String.valueOf(updatesPerThread)));
    }
  }

  /**
   * P2-06b: 쓰이는지의 검사는 쓰기 잠금을 잡은 뒤에 한다. 다른 연결이 정의를 공개하는 동안 온 삭제와 종류 변경은 기다렸다가 그 정의를 보고 IN_USE 로 끝난다.
   * 잠금 전에 보면 아직 없는 정의를 놓치고 외래 키나 트리거에서 FAILED 가 된다.
   */
  @Test
  @Timeout(60)
  void aDeleteOrATypeChangeThatWaitedForADefinitionToBePublishedIsInUse() throws Exception {
    for (boolean delete : new boolean[] {true, false}) {
      String name = delete ? "wait-delete" : "wait-type";
      ConnectionId id = new ConnectionId(name);
      StoredConnectionRow row = repository.insert(id, values(name, name, Map.of("o", "1")));
      ExecutorService executor = Executors.newSingleThreadExecutor();
      try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
          Statement statement = holder.createStatement()) {
        statement.execute("BEGIN IMMEDIATE");
        for (String sql : definitionSql("d-" + name, 1, name)) {
          statement.executeUpdate(sql);
        }
        Future<Throwable> writer =
            executor.submit(
                () ->
                    catchThrowable(
                        () -> {
                          if (delete) {
                            repository.delete(id);
                          } else {
                            repository.update(id, 1, ofType("MARIADB", name));
                          }
                        }));
        assertThatThrownBy(() -> writer.get(500, TimeUnit.MILLISECONDS))
            .as("쓰기 잠금을 기다린다")
            .isInstanceOf(TimeoutException.class);
        statement.execute("COMMIT");
        assertThat(writer.get(20, TimeUnit.SECONDS))
            .isInstanceOfSatisfying(
                ConnectionStoreException.class,
                failure -> assertThat(failure.kind()).isEqualTo(Kind.IN_USE));
      } finally {
        executor.shutdownNow();
      }
      assertThat(repository.find(id)).contains(row);
    }
  }

  /** P2-06b: 접속의 삭제와 그 접속을 쓰는 정의의 공개가 겹치면 하나만 된다. 접속 없는 정의는 남지 않고, 진 삭제는 언제나 IN_USE 다. */
  @Test
  @Timeout(60)
  void deletingAConnectionWhileADefinitionThatUsesItIsPublishedNeverLeavesAnOrphan()
      throws Exception {
    int rounds = 40;
    int deleted = 0;
    TransactionOperations publishing = transactions(dataSource);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < rounds; round++) {
        String name = "race-" + round;
        ConnectionId id = new ConnectionId(name);
        repository.insert(id, values(name, name, Map.of("o", "1")));
        CyclicBarrier start = new CyclicBarrier(2);
        Future<Throwable> delete =
            executor.submit(
                () -> {
                  start.await();
                  return catchThrowable(() -> repository.delete(id));
                });
        Future<Throwable> publish =
            executor.submit(
                () -> {
                  start.await();
                  return catchThrowable(
                      () ->
                          publishing.executeWithoutResult(
                              status ->
                                  definitionSql("d-" + name, 1, name)
                                      .forEach(sql -> jdbcClient.sql(sql).update())));
                });
        Throwable deleteFailure = delete.get(20, TimeUnit.SECONDS);
        Throwable publishFailure = publish.get(20, TimeUnit.SECONDS);
        if (deleteFailure == null) {
          deleted++;
          assertThat(publishFailure).as("접속이 없으면 공개할 수 없다").isInstanceOf(DataAccessException.class);
          assertThat(repository.find(id)).isEmpty();
        } else {
          assertThat(publishFailure).isNull();
          assertThat(deleteFailure)
              .isInstanceOfSatisfying(
                  ConnectionStoreException.class,
                  failure -> assertThat(failure.kind()).isEqualTo(Kind.IN_USE));
          assertThat(repository.find(id)).isPresent();
        }
      }
    } finally {
      executor.shutdownNow();
    }
    assertThat(jdbcClient.sql("PRAGMA foreign_key_check").query().listOfRows()).isEmpty();
    assertThat(count(jdbcClient, "sql_definition"))
        .isEqualTo(count(jdbcClient, "database_connection"))
        .isEqualTo(rounds - deleted);
  }

  /**
   * P2-06b: SQL 정의의 저장소도 같다. 쓰기는 트랜잭션 하나이고 그 안에는 메타데이터 SQL 만 있으며, 읽기는 트랜잭션 없는 문장 하나다. 저장소가 연결에 부른
   * 것을 순서대로 본다.
   */
  @Test
  void
      everyWriteOfTheSqlDefinitionRepositoryIsOneTransactionAndEveryReadIsOneStatementWithoutOne() {
    repository.insert(new ConnectionId("c1"), values("c", "c", Map.of()));
    List<String> calls = new ArrayList<>();
    DataSource recording = recording(calls);
    JdbcSqlDefinitionRepository definitions =
        new JdbcSqlDefinitionRepository(
            JdbcClient.create(recording),
            new TransactionTemplate(JdbcConnectionRepository.transactionManager(recording)),
            new TestClock(T0));
    SqlDefinitionId id = new SqlDefinitionId("d1");
    SqlDefinitionContent content =
        new SqlDefinitionInput(
                "code",
                "name",
                null,
                "c1",
                "SELECT :p",
                true,
                List.of(
                    new SqlDefinitionInput.Parameter("p", "LONG", true, false, null, null, null)))
            .toContent();

    definitions.create(id, DatabaseType.POSTGRESQL, content);
    assertThat(drain(calls))
        .containsExactly(
            "begin",
            "SELECT sql_definition",
            "SELECT database_connection",
            "SELECT sql_definition",
            "INSERT sql_definition",
            "INSERT sql_definition_version",
            "INSERT sql_parameter",
            "UPDATE sql_definition",
            "commit");
    definitions.update(id, 1, DatabaseType.POSTGRESQL, content);
    assertThat(drain(calls))
        .containsExactly(
            "begin",
            "SELECT sql_definition",
            "SELECT database_connection",
            "SELECT sql_definition",
            "INSERT sql_definition_version",
            "INSERT sql_parameter",
            "UPDATE sql_definition",
            "commit");
    assertThatThrownBy(() -> definitions.update(id, 1, DatabaseType.POSTGRESQL, content))
        .isInstanceOf(SqlDefinitionStoreException.class);
    assertThat(drain(calls)).containsExactly("begin", "SELECT sql_definition", "rollback");

    List<Runnable> reads =
        List.of(
            () -> assertThat(definitions.find(id)).isPresent(),
            () -> assertThat(definitions.findVersion(id, 1)).isPresent(),
            () -> assertThat(definitions.findVersions(id)).hasSize(2),
            () -> assertThat(definitions.findAll()).hasSize(1));
    for (Runnable read : reads) {
      read.run();
      assertThat(drain(calls)).singleElement().asString().startsWith("SELECT ");
    }

    definitions.delete(id, 2);
    assertThat(drain(calls))
        .containsExactly("begin", "SELECT sql_definition", "DELETE sql_definition", "commit");
  }

  /** 이 풀의 연결에 부른 트랜잭션의 시작과 끝, 준비한 문장(동사와 첫 테이블)을 적는 DataSource. */
  private DataSource recording(List<String> calls) {
    Pattern verbAndTable = Pattern.compile("(\\w+).*?(?:FROM|INTO|UPDATE) (\\w+).*");
    return new DelegatingDataSource(dataSource) {
      @Override
      public Connection getConnection() throws SQLException {
        Connection target = super.getConnection();
        return (Connection)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, arguments) -> {
                  switch (method.getName()) {
                    case "prepareStatement" -> {
                      Matcher sql =
                          verbAndTable.matcher(
                              ((String) arguments[0]).replaceFirst("^UPDATE", "UPDATE UPDATE"));
                      assertThat(sql.matches()).isTrue();
                      calls.add(sql.group(1) + " " + sql.group(2));
                    }
                    case "createStatement" -> calls.add("createStatement");
                    case "commit", "rollback" -> calls.add(method.getName());
                    case "setAutoCommit" -> {
                      if (arguments[0].equals(false)) {
                        calls.add("begin");
                      }
                    }
                    default -> {}
                  }
                  try {
                    return method.invoke(target, arguments);
                  } catch (InvocationTargetException failure) {
                    throw failure.getTargetException();
                  }
                });
      }
    };
  }

  /** commit 과 rollback 을 적고, {@code failures} 에 있으면 드라이버에 닿기 전에 그것을 던지는 연결. */
  private static Connection failing(
      Connection target, List<String> calls, Map<String, Throwable> failures) {
    return (Connection)
        Proxy.newProxyInstance(
            SqliteTransactionBoundaryTest.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (proxy, method, arguments) -> {
              if (method.getName().equals("commit") || method.getName().equals("rollback")) {
                calls.add(method.getName());
              }
              Throwable failure = failures.get(method.getName());
              if (failure != null) {
                throw failure;
              }
              try {
                return method.invoke(target, arguments);
              } catch (InvocationTargetException failed) {
                throw failed.getTargetException();
              }
            });
  }

  private static List<String> drain(List<String> calls) {
    List<String> drained = List.copyOf(calls);
    calls.clear();
    return drained;
  }

  private static JdbcConnectionRepository repositoryOn(
      HikariDataSource pool, TransactionOperations transactions) {
    return new JdbcConnectionRepository(JdbcClient.create(pool), transactions, new TestClock(T0));
  }

  private static Duration since(long startedNanos) {
    return Duration.ofNanos(System.nanoTime() - startedNanos);
  }

  private interface SqlCall {
    void run() throws SQLException;
  }

  private static SQLException catchSqlException(SqlCall call) {
    try {
      call.run();
    } catch (SQLException expected) {
      return expected;
    }
    throw new AssertionError("SQLException 이 나야 한다");
  }
}
