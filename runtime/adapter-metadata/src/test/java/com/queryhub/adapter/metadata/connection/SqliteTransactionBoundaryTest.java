package com.queryhub.adapter.metadata.connection;

import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.T0;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.assertStoreFailure;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.count;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.optionRows;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.pool;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.transactions;
import static com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.values;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.metadata.connection.SqliteConnectionRepositoryTest.TestClock;
import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreBootstrap;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.adapter.metadata.store.StorePragmas;
import com.queryhub.adapter.metadata.support.TestSqlite;
import com.queryhub.application.connection.ConnectionStoreException.Kind;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.domain.connection.ConnectionId;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.CannotCreateTransactionException;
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

  @Test
  void busyIsFoundAnywhereInTheCauseChainByThePrimaryResultCode() {
    SQLException busy = new SQLException("[SQLITE_BUSY] The database file is locked", null, 5);
    SQLException busySnapshot = new SQLException("[SQLITE_BUSY_SNAPSHOT]", null, 517);
    SQLException locked = new SQLException("[SQLITE_LOCKED]", null, 6);
    SQLException constraint = new SQLException("[SQLITE_CONSTRAINT]", null, 19);

    assertThat(JdbcConnectionRepository.classify(new UncategorizedSQLException("x", "sql", busy)))
        .isEqualTo(Kind.BUSY);
    assertThat(
            JdbcConnectionRepository.classify(
                new CannotCreateTransactionException("Could not open JDBC Connection", busy)))
        .isEqualTo(Kind.BUSY);
    assertThat(
            JdbcConnectionRepository.classify(
                new TransactionSystemException(
                    "commit", new IllegalStateException("wrapped", busySnapshot))))
        .isEqualTo(Kind.BUSY);
    assertThat(JdbcConnectionRepository.classify(new UncategorizedSQLException("x", "sql", locked)))
        .isEqualTo(Kind.FAILED);
    assertThat(
            JdbcConnectionRepository.classify(
                new DataIntegrityViolationException("unique", constraint)))
        .isEqualTo(Kind.FAILED);
    assertThat(
            JdbcConnectionRepository.classify(
                new CannotCreateTransactionException("pool timeout", new SQLException("timeout"))))
        .isEqualTo(Kind.FAILED);

    IllegalStateException first = new IllegalStateException("a");
    IllegalStateException second = new IllegalStateException("b", first);
    first.initCause(second);
    assertThat(JdbcConnectionRepository.classify(first))
        .as("순환하는 원인 사슬도 끝난다")
        .isEqualTo(Kind.FAILED);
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
