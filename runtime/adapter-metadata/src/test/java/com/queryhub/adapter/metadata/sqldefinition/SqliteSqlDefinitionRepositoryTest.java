package com.queryhub.adapter.metadata.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.adapter.metadata.connection.JdbcConnectionRepository;
import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreBootstrap;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.adapter.metadata.support.TestSqlite;
import com.queryhub.application.connection.ConnectionStoreException;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository.Saved;
import com.queryhub.application.sqldefinition.SqlDefinitionRepositoryContract;
import com.queryhub.application.sqldefinition.SqlDefinitionStoreException;
import com.queryhub.application.sqldefinition.SqlDefinitionStoreException.Kind;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow.Unreadable;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionSummary;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionException;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.MessageFormat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P2-06b AC14, AC15, AC21(저장소): 실제 SQLite 저장소(임시 데이터 디렉터리, V1–V3, 연결 4 개 Hikari 풀)에서
 * JdbcSqlDefinitionRepository 의 의미. 답과 검사의 차례는 물려받은 계약 시험이 메모리 구현과 똑같이 본다. 스키마가 스스로 지키는 것은
 * SqliteSqlDefinitionSchemaTest 가 본다.
 *
 * <p>처음 상태: 연결 pg(PostgreSQL)와 maria(MariaDB).
 */
class SqliteSqlDefinitionRepositoryTest extends SqlDefinitionRepositoryContract {

  private static final Instant T0 = Instant.parse("2026-01-02T03:04:05.123456789Z");
  private static final Instant T0_STORED = Instant.parse("2026-01-02T03:04:05.123456Z");

  /** CRLF, 줄 끝과 글 끝의 공백, 탭, 풀어쓴 한글, 이모지. */
  private static final String ODD_SQL =
      "SELECT a,\r\n\tb  \r\nFROM \"\u1112\u1161\u11ab\" -- \ud83d\ude00 \n WHERE a = :p  \n ";

  @TempDir private Path tmp;

  private OpenedMetadataStore store;
  private HikariDataSource dataSource;
  private JdbcClient jdbcClient;
  private volatile Instant now = T0;
  private JdbcConnectionRepository connections;
  private JdbcSqlDefinitionRepository repository;

  @BeforeAll
  static void loadNative() throws SQLException {
    TestSqlite.loadNativeOnce();
  }

  @BeforeEach
  void openStore() {
    store = StoreBootstrap.open(StoreLayout.resolve(tmp.resolve("data").toString(), null));
    dataSource = new HikariDataSource();
    dataSource.setJdbcUrl(store.jdbcUrl());
    dataSource.setPoolName("sqlite-sql-definition-repository-test");
    dataSource.setMaximumPoolSize(4);
    Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
    jdbcClient = JdbcClient.create(dataSource);
    TransactionTemplate transactions =
        new TransactionTemplate(JdbcConnectionRepository.transactionManager(dataSource));
    Clock clock = new TestClock();
    connections = new JdbcConnectionRepository(jdbcClient, transactions, clock);
    repository = new JdbcSqlDefinitionRepository(jdbcClient, transactions, clock);
    connections.insert(new ConnectionId("pg"), connection("pg", PG));
    connections.insert(new ConnectionId("maria"), connection("maria", MARIA));
  }

  @AfterEach
  void closeStore() throws Exception {
    dataSource.close();
    store.close();
  }

  // ---- 계약 시험의 상태 ----

  @Override
  protected SqlDefinitionRepository repository() {
    return repository;
  }

  @Override
  protected void damageCreatedAtOfD1() throws SQLException {
    damage("UPDATE sql_definition SET created_at = '2026-01-01'");
  }

  @Override
  protected void loseCurrentVersionOfD1() throws SQLException {
    damage("DELETE FROM sql_definition_version");
  }

  // ---- 왕복과 버전 (AC14) ----

  @Test
  void everyValueComesBackExactlyAsSaved() {
    SqlDefinitionInput input =
        new SqlDefinitionInput(
            "Code_1-x",
            "보고서 이름",
            "설명 \r\n \ud83d\ude00 ",
            "pg",
            ODD_SQL,
            false,
            List.of(
                new Parameter(
                    "p",
                    "STRING",
                    false,
                    false,
                    "\"\u0001한",
                    "파라미터 \n 설명",
                    new Rule(0, 40, "[^x]*", null, null, List.of("\"\u0001한", "", "a'b"))),
                new Parameter("P", "LONG", true, true, null, null, null),
                new Parameter(
                    "d", "DECIMAL", true, false, "1.50", null, rule("-1.0", "99999999999.5"))));
    SqlDefinitionContent content = input.toContent();

    Saved saved = repository.create(D1, PG, content);

    assertThat(saved).isEqualTo(new Saved(1, T0_STORED, T0_STORED));
    StoredSqlDefinitionRow row = repository.find(D1).orElseThrow();
    assertThat(row)
        .isEqualTo(new StoredSqlDefinitionRow(D1, 1, input, T0_STORED, T0_STORED, List.of()));
    assertThat(row.values().toContent()).isEqualTo(content);
    assertThat(repository.findVersion(D1, 1)).contains(row);
    assertThat(repository.find(MISSING)).isEmpty();
    assertThat(jdbcClient.sql("SELECT created_at FROM sql_definition").query(String.class).single())
        .as("UTC, 마이크로초")
        .isEqualTo("2026-01-02T03:04:05.123456Z");
    assertThat(
            jdbcClient
                .sql(
                    "SELECT database_type || enabled || parameter_count"
                        + " FROM sql_definition_version")
                .query(String.class)
                .single())
        .isEqualTo("POSTGRESQL03");
  }

  @Test
  void everySaveAddsExactlyOneVersionAndEarlierOnesStayIdentical() {
    SqlDefinitionContent first = content("Code", "pg", ODD_SQL, true, "처음", "p");
    List<SqlDefinitionContent> saves =
        List.of(
            first,
            content("Code", "pg", ODD_SQL, true, "설명만", "p"),
            content("Code", "pg", ODD_SQL, false, "설명만", "p"),
            content("Code", "pg", ODD_SQL, false, "설명만", "p"),
            content("CODE", "pg", ODD_SQL, false, "설명만", "p"),
            content("CODE", "pg", "SELECT 1", false, null));
    repository.create(D2, PG, content("Other", "pg", "SELECT 2", true, null));
    List<List<Map<String, Object>>> earlier = List.of(List.of(), List.of());

    for (int version = 1; version <= saves.size(); version++) {
      now = T0.plus(Duration.ofHours(version));
      SqlDefinitionContent content = saves.get(version - 1);
      Saved saved =
          version == 1
              ? repository.create(D1, PG, content)
              : repository.update(D1, version - 1, PG, content);

      assertThat(saved)
          .isEqualTo(
              new Saved(
                  version,
                  T0_STORED.plus(Duration.ofHours(1)),
                  T0_STORED.plus(Duration.ofHours(version))));
      List<List<Map<String, Object>>> history = historyOf("d1");
      assertThat(history.get(0)).as("버전의 행").hasSize(version);
      for (int table = 0; table < 2; table++) {
        assertThat(history.get(table).subList(0, earlier.get(table).size()))
            .as("앞의 버전은 그대로다")
            .isEqualTo(earlier.get(table));
      }
      assertThat(history.get(1)).hasSize(Math.min(version, 5));
      earlier = history;
    }

    for (int version = 1; version <= saves.size(); version++) {
      StoredSqlDefinitionRow row = repository.findVersion(D1, version).orElseThrow();
      assertThat(row.values().toContent()).isEqualTo(saves.get(version - 1));
      assertThat(row.version()).isEqualTo(version);
      assertThat(row.savedAt()).isEqualTo(T0_STORED.plus(Duration.ofHours(version)));
      assertThat(row.unreadable()).isEmpty();
    }
    assertThat(repository.find(D1)).isEqualTo(repository.findVersion(D1, saves.size()));
    assertConsistent();
  }

  /** 파라미터가 많아도 SQL 원문은 결과의 첫 행에만 있다. 가장 큰 정의도 그대로 돌아온다. */
  @Test
  void theLargestDefinitionRoundTripsAndItsSqlIsReadOnce() {
    String sql = "한".repeat(SqlDefinitionContent.MAX_SQL_LENGTH);
    String[] names =
        IntStream.rangeClosed(1, SqlDefinitionContent.MAX_PARAMETERS)
            .mapToObj(i -> "p" + i)
            .toArray(String[]::new);
    SqlDefinitionContent content = content("Code", "pg", sql, true, null, names);

    repository.create(D1, PG, content);

    assertThat(repository.find(D1).orElseThrow().values().toContent()).isEqualTo(content);
    for (String select :
        List.of(JdbcSqlDefinitionRepository.FIND, JdbcSqlDefinitionRepository.FIND_VERSION)) {
      List<Boolean> hasSql =
          jdbcClient
              .sql(select)
              .param("id", "d1")
              .param("version", 1)
              .query((rs, rowNum) -> rs.getString("sql_content") != null)
              .list();
      assertThat(hasSql).hasSize(100).startsWith(true);
      assertThat(hasSql.subList(1, 100)).containsOnly(false);
    }
  }

  // ---- 실패와 그 순서 ----

  /** 쓰기 전에 직접 보고 거부한 것은 저장소의 실패가 아니다. */
  @Test
  void aRefusalBeforeTheWriteIsNotLogged() {
    SqlDefinitionContent content = content("Code", "pg", "SELECT 1", true, null);
    repository.create(D1, PG, content);

    assertThat(records(() -> assertFailure(() -> repository.create(D1, PG, content), Kind.FAILED)))
        .isEmpty();
  }

  @Test
  void deleteNeedsTheCurrentVersionAndRemovesTheHistory() {
    repository.create(D1, PG, content("Code", "pg", "SELECT 1", true, null, "p", "q"));
    repository.update(D1, 1, MARIA, content("Code", "maria", "SELECT 2", true, null, "p"));
    repository.create(D2, PG, content("Other", "pg", "SELECT 3", true, null, "p"));
    List<List<Map<String, Object>>> before = everything();

    assertFailure(() -> repository.delete(MISSING, 1), Kind.NOT_FOUND);
    for (long wrong : new long[] {1, 3, 0}) {
      assertFailure(() -> repository.delete(D1, wrong), Kind.VERSION_CONFLICT);
    }
    assertThat(everything()).isEqualTo(before);

    repository.delete(D1, 2);

    assertThat(historyOf("d1")).containsExactly(List.of(), List.of());
    assertThat(repository.find(D1)).isEmpty();
    assertThat(repository.findVersion(D1, 1)).isEmpty();
    assertThat(historyOf("d2").get(1)).as("다른 정의는 그대로다").hasSize(1);
    connections.delete(new ConnectionId("maria"));
    repository.create(D1, PG, content("CODE", "pg", "SELECT 1", true, null));
    assertConsistent();
  }

  @Test
  void aDefinitionCanMoveToAConnectionOfAnotherType() {
    SqlDefinitionContent onPg = content("Code", "pg", "SELECT 1", true, null);
    SqlDefinitionContent onMaria = content("Code", "maria", "SELECT 1", true, null);
    repository.create(D1, PG, onPg);
    assertFailure(() -> repository.update(D1, 1, PG, onMaria), Kind.CONNECTION_TYPE_CHANGED);

    repository.update(D1, 1, MARIA, onMaria);

    assertThat(repository.find(D1).orElseThrow().values().connectionId()).isEqualTo("maria");
    connections.delete(new ConnectionId("pg"));
    assertThat(repository.findVersion(D1, 1).orElseThrow().values().toContent())
        .as("지난 버전의 연결은 글로 남는다")
        .isEqualTo(onPg);
    assertThatThrownBy(() -> connections.delete(new ConnectionId("maria")))
        .isInstanceOf(ConnectionStoreException.class);
  }

  // ---- 목록 ----

  @Test
  void theListsHaveNoSqlAndTheirOrderIsFixed() {
    repository.create(D1, PG, content("beta", "pg", "SELECT 1", true, "설명", "p", "q"));
    now = T0.plus(Duration.ofHours(1));
    repository.update(D1, 1, MARIA, content("Beta", "maria", "SELECT 2", false, null));
    repository.create(D2, PG, content("alpha", "pg", "SELECT 3", true, null));
    repository.create(
        new SqlDefinitionId("d3"), PG, content("Gamma", "pg", "SELECT 4", true, null));
    Instant later = T0_STORED.plus(Duration.ofHours(1));

    StoredSqlDefinitionSummary current =
        new StoredSqlDefinitionSummary("d1", 2, "Beta", "name", null, "maria", false, later);
    assertThat(repository.findAll())
        .extracting(StoredSqlDefinitionSummary::code)
        .containsExactly("alpha", "Beta", "Gamma");
    assertThat(repository.findAll().get(1)).isEqualTo(current);
    assertThat(repository.findVersions(D1))
        .containsExactly(
            current,
            new StoredSqlDefinitionSummary("d1", 1, "beta", "name", "설명", "pg", true, T0_STORED));
    assertThat(repository.findVersions(MISSING)).isEmpty();
  }

  /** 도구로 넣고 공개하지 않은 다음 버전은 정의의 버전이 아니다. 남아 있는 동안 저장은 FAILED 이고, 지우면 다시 된다. */
  @Test
  void aVersionThatWasNeverPublishedIsNotRead() {
    SqlDefinitionContent content = content("Code", "pg", "SELECT 1", true, null);
    repository.create(D1, PG, content);
    jdbcClient
        .sql(
            "INSERT INTO sql_definition_version SELECT definition_id, 2, sql_code, sql_name,"
                + " description, connection_id, database_type, enabled, parameter_count, saved_at,"
                + " sql_content FROM sql_definition_version")
        .update();
    List<List<Map<String, Object>>> before = everything();

    for (long unknown : new long[] {2, 3, 0, -1}) {
      assertThat(repository.findVersion(D1, unknown)).isEmpty();
    }
    assertThat(repository.find(D1).orElseThrow().version()).isEqualTo(1);
    assertThat(repository.findVersions(D1)).hasSize(1);
    assertThat(repository.findAll()).hasSize(1);
    assertFailure(() -> repository.update(D1, 1, PG, content), Kind.FAILED);
    assertThat(everything()).isEqualTo(before);

    jdbcClient.sql("DELETE FROM sql_definition_version WHERE version = 2").update();
    assertThat(repository.update(D1, 1, PG, content).version()).isEqualTo(2);
  }

  // ---- 함께 쓰기 (AC15, AC16 의 저장소) ----

  @Test
  @Timeout(60)
  void ofTwoSavesWithTheSameExpectedVersionOneWinsAndTheOtherIsAConflict() throws Exception {
    int rounds = 25;
    repository.create(D1, PG, content("Code", "pg", "SELECT 0", true, null, "p"));
    for (int round = 1; round <= rounds; round++) {
      long expected = round;
      List<Throwable> results =
          together(
              () -> repository.update(D1, expected, PG, content("Code", "pg", "A", true, null)),
              () ->
                  repository.update(
                      D1, expected, PG, content("Code", "pg", "B", true, null, "p", "q")));

      assertThat(results).as("round %s", round).containsOnlyOnce((Throwable) null);
      Throwable lost = results.get(0) == null ? results.get(1) : results.get(0);
      assertKind(lost, Kind.VERSION_CONFLICT);
      StoredSqlDefinitionRow row = repository.find(D1).orElseThrow();
      assertThat(row.values().sql()).isEqualTo(results.get(0) == null ? "A" : "B");
      assertThat(row.values().parameters()).hasSize(results.get(0) == null ? 0 : 2);
    }
    assertThat(repository.findVersions(D1))
        .extracting(StoredSqlDefinitionSummary::version)
        .containsExactlyElementsOf(
            IntStream.rangeClosed(-rounds - 1, -1).mapToObj(version -> (long) -version).toList());
    assertConsistent();
  }

  /**
   * 저장과 그 연결의 삭제나 종류 변경이 겹치면 하나만 된다. 연결 없는 정의나 종류가 다른 정의는 남지 않고, FAILED 도 없다. 앞의 라운드에서는 저장이, 뒤의
   * 라운드에서는 연결을 바꾸는 쪽이 늦게 시작한다(1 ms 까지). 어느 쪽이 몇 번 먼저였는지는 단언하지 않는다. 순서를 정한 시험은 아래와
   * SqliteConnectionRepositoryTest 에 있다.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @Timeout(60)
  void aSaveAndAChangeOfItsConnectionNeverBothSucceed(boolean delete) throws Exception {
    int rounds = 40;
    for (int round = 0; round < rounds; round++) {
      long changeLater = (round - rounds / 2) * 50_000L;
      String name = "race-" + round;
      ConnectionId connectionId = new ConnectionId(name);
      SqlDefinitionId id = new SqlDefinitionId(name);
      connections.insert(connectionId, connection(name, PG));
      boolean update = round % 2 == 0;
      if (update) {
        repository.create(id, PG, content(name, "pg", "SELECT 1", true, null));
      }
      SqlDefinitionContent content = content(name, name, "SELECT 1", true, null, "p");
      List<Throwable> results =
          together(
              () -> {
                LockSupport.parkNanos(-changeLater);
                return update
                    ? repository.update(id, 1, PG, content)
                    : repository.create(id, PG, content);
              },
              () -> {
                LockSupport.parkNanos(changeLater);
                if (delete) {
                  connections.delete(connectionId);
                } else {
                  connections.update(connectionId, 1, connection(name, MARIA));
                }
                return null;
              });

      if (results.get(0) == null) {
        assertThat(results.get(1))
            .isInstanceOfSatisfying(
                ConnectionStoreException.class,
                failure ->
                    assertThat(failure.kind()).isEqualTo(ConnectionStoreException.Kind.IN_USE));
      } else {
        assertThat(results.get(1)).isNull();
        assertKind(results.get(0), delete ? Kind.CONNECTION_MISSING : Kind.CONNECTION_TYPE_CHANGED);
      }
    }
    assertThat(
            jdbcClient
                .sql(
                    "SELECT COUNT(*) FROM sql_definition d"
                        + " JOIN sql_definition_version v USING (definition_id)"
                        + " JOIN database_connection c ON c.connection_id = d.connection_id"
                        + " WHERE v.version = d.current_version"
                        + " AND c.database_type <> v.database_type")
                .query(Long.class)
                .single())
        .isZero();
    assertConsistent();
  }

  /** 검사는 쓰기 잠금을 잡은 뒤에 한다: 잠금을 기다리는 동안 바뀐 연결을 본다. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "DELETE FROM database_connection WHERE connection_id = 'pg' | CONNECTION_MISSING",
        "UPDATE database_connection SET database_type = 'ORACLE'    | CONNECTION_TYPE_CHANGED",
      })
  @Timeout(60)
  void aSaveThatWaitedForTheLockSeesTheConnectionAsItIsNow(String change, Kind expected)
      throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = holder.createStatement()) {
      statement.execute("BEGIN IMMEDIATE");
      statement.executeUpdate(change);
      Future<Throwable> save =
          executor.submit(
              () ->
                  catchThrowable(
                      () -> repository.create(D1, PG, content("Code", "pg", "A", true, null))));
      assertThatThrownBy(() -> save.get(500, TimeUnit.MILLISECONDS))
          .as("쓰기 잠금을 기다린다")
          .isInstanceOf(TimeoutException.class);
      statement.execute("COMMIT");
      assertKind(save.get(20, TimeUnit.SECONDS), expected);
    } finally {
      executor.shutdownNow();
    }
    assertThat(repository.findAll()).isEmpty();
  }

  @Test
  @Timeout(60)
  void writesAreBusyAfterTheWaitTimeAndReadsDoNotWait() throws Exception {
    SqlDefinitionContent content = content("Code", "pg", "SELECT 1", true, null, "p");
    repository.create(D1, PG, content);
    List<List<Map<String, Object>>> before = everything();
    try (Connection holder = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = holder.createStatement()) {
      statement.execute("BEGIN IMMEDIATE");
      long started = System.nanoTime();
      assertThat(repository.find(D1)).isPresent();
      assertThat(repository.findVersion(D1, 1)).isPresent();
      assertThat(repository.findVersions(D1)).hasSize(1);
      assertThat(repository.findAll()).hasSize(1);
      assertThat(System.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(1));

      started = System.nanoTime();
      List<Throwable> results =
          together(
              () -> repository.create(D2, PG, content("Other", "pg", "SELECT 1", true, null)),
              () -> repository.update(D1, 1, PG, content),
              () -> {
                repository.delete(D1, 1);
                return null;
              });
      assertThat(System.nanoTime() - started).isGreaterThan(TimeUnit.MILLISECONDS.toNanos(4_500));
      assertThat(results).hasSize(3).allSatisfy(failure -> assertKind(failure, Kind.BUSY));
      statement.execute("ROLLBACK");
    }
    assertThat(everything()).isEqualTo(before);
    assertThat(repository.update(D1, 1, PG, content).version()).isEqualTo(2);
  }

  // ---- 손으로 망가뜨린 행 (AC21 의 저장소) ----

  /**
   * 트리거를 떼고 CHECK 와 외래 키를 끈 다른 도구로 d1 의 지금 버전(2)을 망가뜨린다. 읽기는 실패하지 않고, 읽은 값에서 어느 필드가 잘못되었는지 알 수 있다.
   * 목록에는 두 정의가 모두 있고, d1 은 고칠 수도 지울 수도 있다. 만든 시각만은 저장해도 고쳐지지 않아서 고치기를 거부한다.
   */
  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        // 저장소가 읽지 못한 값
        "version@0        | DELETE FROM sql_definition_version WHERE version = 2",
        "createdAt@0      | UPDATE sql_definition SET created_at = 'MARKER'",
        "savedAt@0        | UPDATE sql_definition_version SET saved_at = '2026-01-01T24:30:00.000000Z'",
        "enabled@0        | UPDATE sql_definition_version SET enabled = 2",
        "required@2       | UPDATE sql_parameter SET required = -1 WHERE position = 2",
        "multiple@1       | UPDATE sql_parameter SET multiple = 4294967297 WHERE position = 1",
        "validationRule@2 | UPDATE sql_parameter SET validation_rule = 'MARKER' WHERE position = 2",
        "validationRule@1 | UPDATE sql_parameter SET validation_rule = '{\"Min\":\"1\"}' WHERE position = 1",
        "parameters@0     | DELETE FROM sql_parameter WHERE position = 2",
        "parameters@0     | DELETE FROM sql_parameter WHERE position = 1",
        "parameters@0     | DELETE FROM sql_parameter",
        "parameters@0     | UPDATE sql_parameter SET position = 3 WHERE position = 2",
        "parameters@0     | UPDATE sql_parameter SET position = -1 WHERE position = 1",
        "parameters@0     | UPDATE sql_definition_version SET parameter_count = 3",
        // 도메인의 규칙이 거부하는 값
        "code@0           | UPDATE sql_definition_version SET sql_code = '1x'",
        "name@0           | UPDATE sql_definition_version SET sql_name = ''",
        "description@0    | UPDATE sql_definition_version SET description = char(97, 0, 98)",
        "connectionId@0   | UPDATE sql_definition_version SET connection_id = 'a b'",
        "sql@0            | UPDATE sql_definition_version SET sql_content = '  '",
        "name@1           | UPDATE sql_parameter SET parameter_name = '1' WHERE position = 1",
        "dataType@2       | UPDATE sql_parameter SET data_type = 'long' WHERE position = 2",
        "defaultValue@2   | UPDATE sql_parameter SET default_value = 'MARKER' WHERE position = 2",
        "validationRule@2 | UPDATE sql_parameter SET validation_rule = '{\"minLength\":1}' WHERE position = 2",
      })
  void aDamagedDefinitionIsReadRawListedUpdatedAndDeleted(String problem, String damage)
      throws SQLException {
    SqlDefinitionContent good = content("Code", "pg", "SELECT 1", true, null, "p", "q");
    repository.create(D1, PG, good);
    repository.update(D1, 1, PG, good);
    repository.create(D2, PG, content("Other", "pg", "SELECT 2", true, null));
    StoredSqlDefinitionRow firstVersion = repository.findVersion(D1, 1).orElseThrow();
    damage(damage);

    StoredSqlDefinitionRow damaged = repository.find(D1).orElseThrow();
    assertThat(problemOf(damaged)).isEqualTo(problem);
    assertThat(damaged.toString()).doesNotContain("MARKER");
    if (!problem.equals("version@0")) {
      assertThat(repository.findVersion(D1, 2)).contains(damaged);
    }
    if (!problem.equals("createdAt@0")) {
      assertThat(repository.findVersion(D1, 1)).as("앞의 버전은 읽힌다").contains(firstVersion);
    }
    List<StoredSqlDefinitionSummary> all = repository.findAll();
    assertThat(all)
        .extracting(StoredSqlDefinitionSummary::definitionId)
        .containsExactly("d1", "d2");
    StoredSqlDefinitionSummary listed = all.get(0);
    assertThat(listed.version()).isEqualTo(2);
    assertThat(listed.code()).isEqualTo(damaged.values().code());
    assertThat(listed.name()).isEqualTo(damaged.values().name());
    assertThat(listed.savedAt()).isEqualTo(damaged.savedAt());
    assertThat(listed.enabled() == null)
        .isEqualTo(problem.equals("enabled@0") || problem.equals("version@0"));

    if (problem.equals("createdAt@0")) {
      List<List<Map<String, Object>>> before = everything();
      assertFailure(() -> repository.update(D1, 2, PG, good), Kind.CREATED_AT_UNREADABLE);
      assertThat(everything()).isEqualTo(before);
      repository.delete(D1, 2);
    } else {
      Saved saved = repository.update(D1, 2, PG, good);
      StoredSqlDefinitionRow repaired = repository.find(D1).orElseThrow();
      assertThat(saved.version()).isEqualTo(3);
      assertThat(saved.createdAt()).isEqualTo(repaired.createdAt());
      assertThat(problemOf(repaired)).isEqualTo("-");
      damage(damage.replace("version = 2", "version = 3"));
      repository.delete(D1, 3);
    }
    assertThat(repository.findAll()).hasSize(1);
    assertThat(historyOf("d1").get(0)).isEmpty();
  }

  /** 외래 키를 끈 도구가 남긴, 한 번도 공개하지 않은 정의 (D-P206b-8). 버전 0 으로 읽히고, 버전 0 을 기대하면 고치거나 지울 수 있다. */
  @Test
  void aDefinitionThatWasNeverPublishedIsReadAsVersionZeroUpdatedAndDeleted() throws SQLException {
    for (boolean delete : new boolean[] {true, false}) {
      try (Connection tool = DriverManager.getConnection(store.layout().plainJdbcUrl());
          Statement statement = tool.createStatement()) {
        statement.execute(
            "INSERT INTO sql_definition (definition_id, sql_code, connection_id, current_version,"
                + " created_at) VALUES ('d1', 'Code', 'pg', 0, '2026-01-02T03:04:05.123456Z')");
      }
      assertThat(problemOf(repository.find(D1).orElseThrow())).isEqualTo("version@0");
      assertThat(repository.findVersion(D1, 0)).isEmpty();
      assertThat(repository.findVersions(D1)).isEmpty();
      assertThat(repository.findAll())
          .containsExactly(
              new StoredSqlDefinitionSummary("d1", 0, null, null, null, null, null, null));
      SqlDefinitionContent content = content("Code", "pg", "SELECT 1", true, null);
      assertFailure(() -> repository.update(D1, 1, PG, content), Kind.VERSION_CONFLICT);
      assertFailure(() -> repository.delete(D1, 1), Kind.VERSION_CONFLICT);
      if (delete) {
        repository.delete(D1, 0);
        assertThat(repository.find(D1)).isEmpty();
      } else {
        assertThat(repository.update(D1, 0, PG, content).version()).isEqualTo(1);
        assertThat(problemOf(repository.find(D1).orElseThrow())).isEqualTo("-");
      }
    }
  }

  // ---- 새지 않음 ----

  /** 저장하다 난 실패: 앞의 문장도 되돌리고, 사용자가 쓴 글은 예외, toString, 이 패키지의 로그 어디에도 없다. */
  @Test
  void aFailureInTheMiddleLeavesNothingAndNoTextLeaksIntoExceptionsStringsOrLogs() {
    String marker = "MARKER_4711";
    SqlDefinitionContent content =
        new SqlDefinitionInput(
                marker,
                marker,
                marker,
                "pg",
                "SELECT '" + marker + "'",
                true,
                List.of(
                    new Parameter(
                        marker,
                        "STRING",
                        true,
                        false,
                        marker,
                        marker,
                        new Rule(null, null, marker, null, null, List.of(marker))),
                    new Parameter("boom", "LONG", true, false, null, null, null)))
            .toContent();
    List<String> shown = new ArrayList<>();
    List<LogRecord> records = new ArrayList<>();
    records.addAll(
        records(
            () -> {
              Saved saved = repository.create(D1, PG, content);
              shown.add(saved.toString());
              shown.add(repository.find(D1).toString());
              shown.add(repository.findAll().toString());
              shown.add(repository.findVersions(D1).toString());
              shown.add(catchThrowable(() -> repository.create(D2, PG, content)).toString());
            }));
    assertThat(records).isEmpty();
    jdbcClient
        .sql(
            "CREATE TRIGGER boom BEFORE INSERT ON sql_parameter WHEN NEW.parameter_name = 'boom'"
                + " BEGIN SELECT RAISE(ABORT, '"
                + marker
                + "'); END")
        .update();
    List<List<Map<String, Object>>> before = everything();
    records.addAll(
        records(
            () -> {
              assertFailure(() -> repository.update(D1, 1, PG, content), Kind.FAILED);
              shown.add(new SqlDefinitionStoreException(Kind.FAILED).toString());
            }));

    assertThat(everything()).as("버전의 행도 남지 않는다").isEqualTo(before);
    assertThat(records).as("FAILED 는 경고 하나다").hasSize(1);
    LogRecord warning = records.get(0);
    assertThat(warning.getLevel()).isEqualTo(Level.WARNING);
    assertThat(warning.getThrown()).isNull();
    shown.add(MessageFormat.format(warning.getMessage(), warning.getParameters()));
    assertThat(shown.get(shown.size() - 1)).contains("SQL 정의", "sqliteCode=19");
    assertThat(shown).allSatisfy(text -> assertThat(text).doesNotContain(marker));
  }

  @Test
  void nullArgumentsAreRefused() {
    SqlDefinitionContent content = content("Code", "pg", "SELECT 1", true, null);
    for (ThrowingCallable call :
        List.<ThrowingCallable>of(
            () -> repository.create(null, PG, content),
            () -> repository.create(D1, null, content),
            () -> repository.create(D1, PG, null),
            () -> repository.update(null, 1, PG, content),
            () -> repository.update(D1, 1, null, content),
            () -> repository.update(D1, 1, PG, null),
            () -> repository.delete(null, 1),
            () -> repository.find(null),
            () -> repository.findVersion(null, 1),
            () -> repository.findVersions(null))) {
      assertThatThrownBy(call).isInstanceOf(NullPointerException.class);
    }
  }

  // ---- 도우미 ----

  private static StoredConnectionRow.Values connection(String name, DatabaseType type) {
    return new StoredConnectionRow.Values(
        name, name, type.name(), "h", 5432, "d", "u", 5_000L, 5, true, Map.of(), "qh1.k1.abc");
  }

  /** 유스케이스가 할 것처럼 읽은 행을 정의로 바꿔 보고, 실패하면 "필드@자리", 되면 "-". */
  private static String problemOf(StoredSqlDefinitionRow row) {
    if (!row.unreadable().isEmpty()) {
      Unreadable first = row.unreadable().get(0);
      return first.field() + "@" + first.parameterPosition();
    }
    try {
      row.values().toContent();
      return "-";
    } catch (SqlDefinitionException invalid) {
      return invalid.field() + "@" + invalid.parameterPosition().orElse(0);
    }
  }

  /** d1 의 지금 버전에만 쓴다. 고친 뒤에도 트리거는 없다. */
  private void damage(String sql) throws SQLException {
    try (Connection tool = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = tool.createStatement()) {
      statement.execute("PRAGMA ignore_check_constraints = ON");
      for (String table : List.of("sql_definition_version", "sql_parameter")) {
        statement.execute("DROP TRIGGER IF EXISTS tr_" + table + "_update");
        statement.execute("DROP TRIGGER IF EXISTS tr_" + table + "_delete");
      }
      statement.execute("DROP TRIGGER IF EXISTS tr_sql_definition_update");
      String current =
          "definition_id = 'd1'"
              + (sql.contains("sql_definition ")
                  ? ""
                  : " AND version = (SELECT MAX(version) FROM sql_definition_version"
                      + " WHERE definition_id = 'd1')");
      assertThat(
              statement.executeUpdate(
                  sql + (sql.contains(" WHERE ") ? " AND " : " WHERE ") + current))
          .isPositive();
    }
  }

  /** 한 번에 시작해서 저마다의 예외(없으면 null)를 돌려준다. */
  private static List<Throwable> together(Callable<?>... calls) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(calls.length);
    CyclicBarrier start = new CyclicBarrier(calls.length);
    try {
      List<Future<Throwable>> futures = new ArrayList<>();
      for (Callable<?> call : calls) {
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  return catchThrowable(call::call);
                }));
      }
      List<Throwable> results = new ArrayList<>();
      for (Future<Throwable> future : futures) {
        results.add(future.get(30, TimeUnit.SECONDS));
      }
      return results;
    } finally {
      executor.shutdownNow();
    }
  }

  /** com.queryhub 의 로그를 모두 켜고 돌린 동안의 기록. */
  private static List<LogRecord> records(Runnable work) {
    List<LogRecord> records = new CopyOnWriteArrayList<>();
    Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            records.add(record);
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Logger logger = Logger.getLogger("com.queryhub");
    Level previous = logger.getLevel();
    handler.setLevel(Level.ALL);
    logger.setLevel(Level.ALL);
    logger.addHandler(handler);
    try {
      work.run();
    } finally {
      logger.removeHandler(handler);
      logger.setLevel(previous);
    }
    return records;
  }

  private void assertConsistent() {
    assertThat(jdbcClient.sql("PRAGMA foreign_key_check").query().listOfRows()).isEmpty();
  }

  /** 정의의 버전의 행과 파라미터의 행 (모든 열). */
  private List<List<Map<String, Object>>> historyOf(String id) {
    return Stream.of("sql_definition_version", "sql_parameter")
        .map(
            table ->
                jdbcClient
                    .sql("SELECT * FROM " + table + " WHERE definition_id = :id ORDER BY 1, 2, 3")
                    .param("id", id)
                    .query()
                    .listOfRows())
        .toList();
  }

  /** 네 테이블의 모든 행과 열. */
  @Override
  protected List<List<Map<String, Object>>> everything() {
    return Stream.of(
            "database_connection", "sql_definition", "sql_definition_version", "sql_parameter")
        .map(table -> jdbcClient.sql("SELECT * FROM " + table + " ORDER BY 1, 2, 3"))
        .map(statement -> statement.query().listOfRows())
        .toList();
  }

  private final class TestClock extends Clock {
    @Override
    public ZoneId getZone() {
      return ZoneId.of("Asia/Seoul");
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
