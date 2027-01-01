package com.queryhub.application.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.application.connection.ConnectionPools;
import com.queryhub.application.connection.DatabaseProvider;
import com.queryhub.application.connection.InMemoryConnectionRepository;
import com.queryhub.application.connection.RecordingSecretCipher;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.application.connection.TestConnectionUseCase;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ColumnInfo;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P1-12b AC3 (F3): 메모리 저장소, 기록하는 암호기, 가짜 풀과 실행기로 조회 유스케이스를 시험한다. 거부(NOT_FOUND,
 * STORED_CONNECTION_INVALID, CONNECTION_DISABLED)는 복호화 전이고, 같은 버전의 조회 둘은 풀을 한 번 열며, 복호화한 배열과 비밀번호는
 * 성공, 조회 실패, 소비자 예외 어느 경우에도 지워진다. P1-12c AC10 (F13): SQL Server 도 복호화, 풀, 실행기로 간다 (P1-12b 의 SQL
 * Server UNSUPPORTED_DATABASE_TYPE 거부 시험을 대신한다).
 *
 * <p>P2-05 AC3-AC5: SQL 검사는 행 검사 뒤, 복호화 앞이다. 거부하면 복호화, 풀, 실행기, 소비자에 닿지 않고, 예외에는 이유만 있고 SQL 이 없다.
 * 검사기는 가짜이고 기본은 모두 받는다 (진짜 검사기와의 연결은 app 의 ConnectionCatalogConfigurationTest 가 본다).
 *
 * <p>모든 테스트가 끝날 때 {@link #everyPlaintextIsGone()} 가 확인한다: 암호기가 돌려준 배열은 모두 0 으로 덮였고 풀이 받은 비밀번호는 모두
 * 지워졌다.
 */
class RunReadOnlyQueryUseCaseTest {

  private final List<String> events = new ArrayList<>();
  private final String secret = UUID.randomUUID().toString();
  private final InMemoryConnectionRepository repository =
      new InMemoryConnectionRepository(events::add);
  private final RecordingSecretCipher cipher = new RecordingSecretCipher(events::add);
  private final VersionedPools pools = new VersionedPools();
  private final FakeInspector inspector = new FakeInspector();
  private final FakeExecutor executor = new FakeExecutor();
  private final TestConnectionUseCase providers =
      new TestConnectionUseCase(
          List.of(
              new NoTlsProvider(DatabaseType.POSTGRESQL),
              new NoTlsProvider(DatabaseType.ORACLE),
              new NoTlsProvider(DatabaseType.MSSQL)));
  private final ConnectionCatalog catalog =
      new ConnectionCatalog(repository, cipher, providers, pools);
  private final RunReadOnlyQueryUseCase useCase =
      new RunReadOnlyQueryUseCase(catalog, inspector, executor);
  private final ReadOnlyQuery query = ReadOnlyQuery.of("SELECT 1");

  @AfterEach
  void everyPlaintextIsGone() {
    assertThat(cipher.stringPathCalls()).as("String 경로").isZero();
    for (char[] array : cipher.decryptOutputs()) {
      for (char c : array) {
        assertThat(c).as("복호화한 배열을 0 으로 덮었다").isEqualTo('\0');
      }
    }
    assertThat(pools.passwords).allMatch(ConnectionPassword::isDestroyed);
  }

  private ConnectionId create(DatabaseType type, String name, boolean enabled) {
    ConnectionInput input =
        new ConnectionInput(
            name,
            type,
            "db.example.com",
            1521,
            "app",
            "app_user",
            Duration.ofSeconds(5),
            2,
            null,
            enabled);
    ConnectionPassword password = ConnectionPassword.of(secret.toCharArray());
    return catalog.create(input, password).id();
  }

  /** P1-12c F13: SQL Server 도 조회한다 (P1-12b 의 「SQL Server 는 뺀다」 시험을 대신한다). 목록은 바꿀 수 없다. */
  @Test
  void theQueryableTypesAreAllFourIncludingSqlServer() {
    assertThat(RunReadOnlyQueryUseCase.QUERYABLE_TYPES)
        .containsExactlyInAnyOrder(
            DatabaseType.MARIADB, DatabaseType.POSTGRESQL, DatabaseType.ORACLE, DatabaseType.MSSQL)
        .containsExactlyInAnyOrder(DatabaseType.values());
    assertThatThrownBy(() -> RunReadOnlyQueryUseCase.QUERYABLE_TYPES.remove(DatabaseType.MSSQL))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  /**
   * P1-12c AC10 (F13): SQL Server 의 행은 다른 DB 처럼 다시 검사한 뒤 복호화하고, 그 행 버전의 풀을 열고, 다시 읽은 다음 실행기를 부른다
   * (종류 MSSQL). P1-12b 의 복호화 전 UNSUPPORTED_DATABASE_TYPE 거부는 없어졌다.
   */
  @Test
  void aSqlServerRowIsDecryptedThePoolIsEnsuredAndTheExecutorIsCalled() {
    ConnectionId id = create(DatabaseType.MSSQL, "mssql", true);
    events.clear();
    executor.behaviour =
        consumer -> {
          assertThat(pools.passwords)
              .as("실행 전에 비밀번호는 이미 지웠다")
              .allMatch(ConnectionPassword::isDestroyed);
          consumer.columns(List.of(new ColumnInfo(1, "N", 4, "int", ValueKind.INTEGER, 10, 0)));
          consumer.row(List.of(new QueryValue.Integer(7)));
          return new QueryResultSummary(1, false, Duration.ofMillis(2));
        };
    List<List<QueryValue>> rows = new ArrayList<>();

    QueryResultSummary summary = useCase.run(id, query, collecting(rows));

    assertThat(summary.rowCount()).isEqualTo(1);
    assertThat(rows).containsExactly(List.of(new QueryValue.Integer(7)));
    assertThat(events)
        .containsExactly(
            "repository.FIND",
            "inspector.inspect:MSSQL",
            "cipher.decryptChars",
            "pools.ensureOpen",
            "repository.FIND",
            "executor.execute");
    assertThat(cipher.decryptContexts()).hasSize(1);
    assertThat(pools.opened).containsExactly(id.value() + "@1");
    assertThat(pools.received).containsExactly(secret);
    assertThat(executor.calls).containsExactly(id.value() + ":MSSQL:" + query);
  }

  @Test
  void aQueryChecksTheRowDecryptsEnsuresThePoolThenRunsTheExecutor() {
    ConnectionId id = create(DatabaseType.ORACLE, "ora", true);
    events.clear();
    executor.behaviour =
        consumer -> {
          assertThat(pools.passwords)
              .as("실행 전에 비밀번호는 이미 지웠다")
              .allMatch(ConnectionPassword::isDestroyed);
          consumer.columns(List.of(new ColumnInfo(1, "N", 2, "NUMBER", ValueKind.DECIMAL, 0, 0)));
          consumer.row(List.of(new QueryValue.Integer(1)));
          return new QueryResultSummary(1, false, Duration.ofMillis(3));
        };
    List<List<QueryValue>> rows = new ArrayList<>();

    QueryResultSummary summary = useCase.run(id, query, collecting(rows));

    assertThat(summary.rowCount()).isEqualTo(1);
    assertThat(rows).containsExactly(List.of(new QueryValue.Integer(1)));
    assertThat(events)
        .containsExactly(
            "repository.FIND",
            "inspector.inspect:ORACLE",
            "cipher.decryptChars",
            "pools.ensureOpen",
            "repository.FIND",
            "executor.execute");
    assertThat(executor.calls).containsExactly(id.value() + ":ORACLE:" + query);
    assertThat(pools.received).containsExactly(secret);
  }

  @Test
  void twoQueriesAtTheSameVersionOpenThePoolOnceAndAChangedVersionReopensIt() {
    ConnectionId id = create(DatabaseType.POSTGRESQL, "pg", true);

    useCase.run(id, query, collecting(new ArrayList<>()));
    useCase.run(id, query, collecting(new ArrayList<>()));
    assertThat(pools.opened).containsExactly(id.value() + "@1");

    // 저장소 밖의 변경으로 버전만 2 가 된 행 (풀은 열린 채). 같은 ID 의 풀을 새 버전으로 다시 연다.
    bumpVersion(id);
    useCase.run(id, query, collecting(new ArrayList<>()));
    useCase.run(id, query, collecting(new ArrayList<>()));

    assertThat(pools.opened).containsExactly(id.value() + "@1", id.value() + "@2");
    assertThat(pools.ensureCalls).isEqualTo(4);
    assertThat(executor.calls).hasSize(4);
  }

  /**
   * 거부는 복호화 전이다 (CONNECTION_DISABLED, STORED_CONNECTION_INVALID, NOT_FOUND). P1-12c 부터 SQL Server 의
   * UNSUPPORTED_DATABASE_TYPE 은 이 목록에 없다 (위의 SQL Server 시험). 목록 밖 종류의 거부는 ConnectionCatalogTest 가
   * 자기 목록으로 본다.
   */
  @Test
  void refusalsComeBeforeDecryptionAndNeverReachThePoolOrTheExecutor() {
    ConnectionId disabled = create(DatabaseType.POSTGRESQL, "off", false);
    ConnectionId broken = create(DatabaseType.POSTGRESQL, "broken", true);
    StoredConnectionRow row = repository.row(broken).orElseThrow();
    StoredConnectionRow.Values values = row.values();
    repository.replaceValues(
        broken,
        new StoredConnectionRow.Values(
            values.name(),
            values.nameKey(),
            values.databaseType(),
            "a/b",
            values.port(),
            values.databaseName(),
            values.username(),
            values.connectTimeoutMillis(),
            values.maxPoolSize(),
            values.enabled(),
            values.options(),
            values.encryptedPassword()));
    events.clear();

    assertQueryRefusal(disabled, QueryFailureKind.CONNECTION_DISABLED);
    assertCatalogRefusal(broken, ConnectionCatalogException.Kind.STORED_CONNECTION_INVALID);
    assertCatalogRefusal(new ConnectionId("missing"), ConnectionCatalogException.Kind.NOT_FOUND);

    assertThat(cipher.decryptContexts()).as("복호화 없음").isEmpty();
    assertThat(pools.ensureCalls).as("풀 호출 없음").isZero();
    assertThat(executor.calls).as("실행기 호출 없음").isEmpty();
    assertThat(inspector.types).as("P2-05: 거부된 행의 SQL 은 검사하지 않는다").isEmpty();
    assertThat(events).containsOnly("repository.FIND");
  }

  // ---- P2-05: SQL 검사 ----

  /** AC3: 이유마다 SQL_REJECTED 와 그 이유이고, 일어난 일은 행 읽기와 검사뿐이다. */
  @ParameterizedTest
  @EnumSource(SqlRejectionReason.class)
  void aRejectedSqlStopsBeforeDecryptionThePoolTheExecutorAndTheConsumer(
      SqlRejectionReason reason) {
    ConnectionId id = create(DatabaseType.POSTGRESQL, "pg", true);
    inspector.behaviour = (type, sql) -> SqlInspection.reject(reason);
    events.clear();

    Throwable thrown = catchThrowable(() -> useCase.run(id, query, recordingConsumer()));

    assertRejected(thrown, reason);
    assertThat(events).containsExactly("repository.FIND", "inspector.inspect:POSTGRESQL");
    assertThat(inspector.sqls).containsExactly(query.sql());
    assertThat(cipher.decryptContexts()).as("복호화 없음").isEmpty();
    assertThat(pools.ensureCalls).as("풀 호출 없음").isZero();
    assertThat(pools.versions).as("열린 풀 없음").isEmpty();
    assertThat(executor.calls).as("실행기 호출 없음").isEmpty();
  }

  /** 거부는 앞선 조회가 열어 둔 풀을 닫지 않고, 다음의 받은 조회는 그대로 실행된다. */
  @Test
  void aRejectionKeepsThePoolOfEarlierQueriesOpen() {
    ConnectionId id = create(DatabaseType.POSTGRESQL, "pg", true);
    useCase.run(id, query, collecting(new ArrayList<>()));
    inspector.behaviour = (type, sql) -> SqlInspection.reject(SqlRejectionReason.NOT_SELECT);

    assertRejected(
        catchThrowable(() -> useCase.run(id, query, collecting(new ArrayList<>()))),
        SqlRejectionReason.NOT_SELECT);
    assertThat(pools.versions).containsEntry(id, 1L);

    inspector.behaviour = (type, sql) -> SqlInspection.accept(List.of(), sql);
    useCase.run(id, query, collecting(new ArrayList<>()));
    assertThat(pools.opened).containsExactly(id.value() + "@1");
    assertThat(executor.calls).hasSize(2);
  }

  /**
   * AC4: 풀을 여는 사이 저장된 종류가 바뀌면 새 종류로 다시 검사하고, 실행기는 그 종류와 그 종류로 검사한 글을 받는다 (P2-07a: 주석의 규칙은 종류마다 다르므로
   * 검사한 글도 다르다).
   */
  @Test
  void aTypeChangedWhileThePoolOpensIsInspectedAgainAndTheExecutorGetsTheNewType() {
    ConnectionId id = create(DatabaseType.ORACLE, "moving", true);
    pools.beforeEnsure = () -> changeTypeToSqlServer(id);
    inspector.behaviour =
        (type, sql) -> SqlInspection.accept(List.of(), "SELECT " + type.ordinal());

    useCase.run(id, query, collecting(new ArrayList<>()));

    assertThat(inspector.types).containsExactly(DatabaseType.ORACLE, DatabaseType.MSSQL);
    assertThat(inspector.sqls).as("다시 검사하는 것도 원문이다").containsExactly(query.sql(), query.sql());
    assertThat(executor.queries)
        .containsExactly(query.withSql("SELECT " + DatabaseType.MSSQL.ordinal()));
    assertThat(executor.calls).containsExactly(id.value() + ":MSSQL:" + query);
    assertThat(pools.opened).containsExactly(id.value() + "@1", id.value() + "@2");
    assertThat(pools.conditionallyClosed).containsExactly(id.value() + "@1");
    assertThat(pools.versions).containsEntry(id, 2L);
  }

  /** AC4: 새 종류의 검사가 거부하면 실행기를 부르지 않는다. 처음 버전의 풀은 닫혔고 새 행은 복호화하지 않았다. */
  @Test
  void aRejectionForTheChangedTypeLeavesNoPoolAndNeverReachesTheExecutor() {
    ConnectionId id = create(DatabaseType.ORACLE, "moving", true);
    pools.beforeEnsure = () -> changeTypeToSqlServer(id);
    inspector.behaviour =
        (type, sql) ->
            type == DatabaseType.MSSQL
                ? SqlInspection.reject(SqlRejectionReason.PARSE_FAILED)
                : SqlInspection.accept(List.of(), sql);

    Throwable thrown = catchThrowable(() -> useCase.run(id, query, recordingConsumer()));

    assertRejected(thrown, SqlRejectionReason.PARSE_FAILED);
    assertThat(inspector.types).containsExactly(DatabaseType.ORACLE, DatabaseType.MSSQL);
    assertThat(executor.calls).as("실행기 호출 없음").isEmpty();
    assertThat(pools.opened).containsExactly(id.value() + "@1");
    assertThat(pools.conditionallyClosed).as("처음 버전의 풀").containsExactly(id.value() + "@1");
    assertThat(pools.versions).as("남은 풀").isEmpty();
    assertThat(cipher.decryptContexts()).as("처음 행만 복호화했다").hasSize(1);
  }

  /** 검사기가 계약을 어겨도 닫힌 쪽이다: null 결과와 예외는 조회 실패이고 복호화, 풀, 실행기에 닿지 않는다. */
  @Test
  void aNullResultOrAnExceptionFromTheInspectorFailsClosed() {
    ConnectionId id = create(DatabaseType.POSTGRESQL, "pg", true);
    events.clear();

    inspector.behaviour = (type, sql) -> null;
    assertThat(catchThrowable(() -> useCase.run(id, query, recordingConsumer())))
        .isExactlyInstanceOf(NullPointerException.class);

    IllegalStateException bug = new IllegalStateException("inspector bug");
    inspector.behaviour =
        (type, sql) -> {
          throw bug;
        };
    assertThat(catchThrowable(() -> useCase.run(id, query, recordingConsumer()))).isSameAs(bug);

    assertThat(events)
        .containsExactly(
            "repository.FIND",
            "inspector.inspect:POSTGRESQL",
            "repository.FIND",
            "inspector.inspect:POSTGRESQL");
    assertThat(cipher.decryptContexts()).isEmpty();
    assertThat(pools.ensureCalls).isZero();
    assertThat(executor.calls).isEmpty();
  }

  /** AC5: 거부한 SQL 의 글은 예외(메시지, toString, 원인, 찍은 스택)와 가장 낮은 수준의 로그 기록 어디에도 없다. */
  @Test
  void aRejectedSqlLeavesNoTextInTheExceptionOrTheLogs() {
    String marker = "qh_marker_p205";
    ConnectionId id = create(DatabaseType.POSTGRESQL, "pg", true);
    inspector.behaviour = (type, sql) -> SqlInspection.reject(SqlRejectionReason.SELECT_INTO);
    ReadOnlyQuery marked = ReadOnlyQuery.of("SELECT a INTO " + marker + " FROM t");

    try (RootLogCapture logs = new RootLogCapture()) {
      Throwable thrown = catchThrowable(() -> useCase.run(id, marked, recordingConsumer()));

      assertRejected(thrown, SqlRejectionReason.SELECT_INTO);
      StringWriter printed = new StringWriter();
      thrown.printStackTrace(new PrintWriter(printed, true));
      assertThat(inspector.sqls).as("검사기는 표시가 든 원문을 받았다").containsExactly(marked.sql());
      assertThat(printed.toString()).doesNotContain(marker);
      assertThat(((QueryFailedException) thrown).clientMessage()).doesNotContain(marker);
      assertThat(marked.toString()).doesNotContain(marker);
      assertThat(logs.text()).doesNotContain(marker);
      assertThat(logs.records).as("거부는 로그를 남기지 않는다").isEmpty();

      // 대조: 가장 낮은 수준의 기록도 정말 붙잡는다.
      System.getLogger(ConnectionCatalog.class.getName())
          .log(System.Logger.Level.TRACE, "control " + marker);
      assertThat(logs.text()).contains(marker);
    }
  }

  /** P2-07a (Q11): 실행기에는 원문이 아니라 검사기가 돌려준 글이 간다. 제한 시간과 행 수는 호출한 쪽이 준 그대로다. */
  @Test
  void theExecutorGetsTheTextThatWasInspectedAndNeverTheOriginal() {
    ConnectionId id = create(DatabaseType.POSTGRESQL, "pg", true);
    String sql = "  /* 주석 */ select\t\"A\" , 'x''y'\r\n from T -- 끝\n";
    ReadOnlyQuery original =
        ReadOnlyQuery.of(sql).withMaxRows(7).withFetchSize(3).withTimeout(Duration.ofSeconds(9));

    String inspected = "             select\t\"A\" , 'x''y'\r\n from T     \n";
    inspector.behaviour = (type, text) -> SqlInspection.accept(List.of(), inspected);

    useCase.run(id, original, collecting(new ArrayList<>()));

    assertThat(executor.queries).hasSize(1);
    assertThat(executor.queries.get(0).sql()).isSameAs(inspected);
    assertThat(executor.queries.get(0)).isEqualTo(original.withSql(inspected));
    assertThat(executor.queries.get(0).maxRows()).isEqualTo(7);
    assertThat(executor.queries.get(0).fetchSize()).isEqualTo(3);
    assertThat(executor.queries.get(0).timeoutSeconds()).isEqualTo(9);
    assertThat(inspector.sqls.get(0)).as("검사기가 받는 것은 원문이다").isSameAs(sql);
  }

  /**
   * 리뷰 B-R2: 풀을 여는 사이 관리자가 지우거나 끈 접속 정보는 실행기에 닿지 않는다. 카탈로그가 다시 읽고 거부하며, 이 조회가 다시 연 풀(버전 1)은 닫힌다.
   */
  @Test
  void aConnectionDeletedOrDisabledWhileItsPoolOpensNeverReachesTheExecutor() {
    ConnectionId deleted = create(DatabaseType.POSTGRESQL, "gone", true);
    pools.afterEnsure = () -> catalog.delete(deleted);
    assertCatalogRefusal(deleted, ConnectionCatalogException.Kind.NOT_FOUND);
    assertThat(pools.versions).doesNotContainKey(deleted);

    ConnectionId disabled = create(DatabaseType.ORACLE, "off-later", true);
    pools.afterEnsure =
        () ->
            catalog.update(
                disabled,
                1,
                new ConnectionInput(
                    "off-later",
                    DatabaseType.ORACLE,
                    "db.example.com",
                    1521,
                    "app",
                    "app_user",
                    Duration.ofSeconds(5),
                    2,
                    null,
                    false),
                null);
    assertQueryRefusal(disabled, QueryFailureKind.CONNECTION_DISABLED);
    assertThat(pools.versions).doesNotContainKey(disabled);

    assertThat(pools.opened).containsExactly(deleted.value() + "@1", disabled.value() + "@1");
    assertThat(executor.calls).as("실행기 호출 없음").isEmpty();
  }

  @Test
  void thePasswordIsDestroyedOnSuccessOnAQueryFailureAndWhenTheConsumerThrows() {
    ConnectionId id = create(DatabaseType.POSTGRESQL, "pg", true);

    useCase.run(id, query, collecting(new ArrayList<>()));

    executor.behaviour =
        consumer -> {
          throw QueryFailedException.of(QueryFailureKind.TIMEOUT, "57014", 0);
        };
    Throwable failed = catchThrowable(() -> useCase.run(id, query, collecting(new ArrayList<>())));
    assertThat(failed)
        .isInstanceOfSatisfying(
            QueryFailedException.class,
            f -> assertThat(f.kind()).isEqualTo(QueryFailureKind.TIMEOUT));

    IllegalStateException consumerBug = new IllegalStateException("consumer bug");
    executor.behaviour =
        consumer -> {
          consumer.row(List.of(QueryValue.NULL));
          return new QueryResultSummary(1, false, Duration.ZERO);
        };
    RowConsumer throwing =
        new RowConsumer() {
          @Override
          public void columns(List<ColumnInfo> columns) {}

          @Override
          public Next row(List<QueryValue> values) {
            throw consumerBug;
          }
        };
    assertThat(catchThrowable(() -> useCase.run(id, query, throwing))).isSameAs(consumerBug);

    assertThat(pools.passwords).hasSize(3).allMatch(ConnectionPassword::isDestroyed);
    assertThat(cipher.decryptOutputs()).hasSize(3);
    assertThat(pools.received).containsOnly(secret);
  }

  @Test
  void nullArgumentsAreRefusedBeforeAnything() {
    ConnectionId id = new ConnectionId("x");
    RowConsumer consumer = collecting(new ArrayList<>());
    assertThatThrownBy(() -> useCase.run(null, query, consumer))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> useCase.run(id, null, consumer))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> useCase.run(id, query, null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new RunReadOnlyQueryUseCase(null, inspector, executor))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new RunReadOnlyQueryUseCase(catalog, null, executor))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new RunReadOnlyQueryUseCase(catalog, inspector, null))
        .isInstanceOf(NullPointerException.class);
    assertThat(events).isEmpty();
  }

  private static void assertRejected(Throwable thrown, SqlRejectionReason reason) {
    assertThat(thrown).isExactlyInstanceOf(QueryFailedException.class);
    QueryFailedException failure = (QueryFailedException) thrown;
    assertThat(failure.kind()).isEqualTo(QueryFailureKind.SQL_REJECTED);
    assertThat(failure.rejectionReason()).contains(reason);
    assertThat(failure.getMessage()).isEqualTo(QueryFailureKind.SQL_REJECTED.message());
    assertThat(failure.getCause()).isNull();
    assertThat(failure.getSuppressed()).isEmpty();
  }

  /** 불리면 사건을 남기는 소비자. 거부 시험은 사건 목록 전체를 비교하므로 불리면 실패한다. */
  private RowConsumer recordingConsumer() {
    return new RowConsumer() {
      @Override
      public void columns(List<ColumnInfo> columns) {
        events.add("consumer.columns");
      }

      @Override
      public Next row(List<QueryValue> values) {
        events.add("consumer.row");
        return Next.CONTINUE;
      }
    };
  }

  /** 관리자가 접속 정보의 종류를 SQL Server 로 고친다 (새 비밀번호, 버전 2). */
  private void changeTypeToSqlServer(ConnectionId id) {
    catalog.update(
        id,
        1,
        new ConnectionInput(
            "moving",
            DatabaseType.MSSQL,
            "db.example.com",
            1433,
            "app",
            "app_user",
            Duration.ofSeconds(5),
            2,
            null,
            true),
        ConnectionPassword.of(secret.toCharArray()));
  }

  private void assertQueryRefusal(ConnectionId id, QueryFailureKind kind) {
    Throwable thrown = catchThrowable(() -> useCase.run(id, query, collecting(new ArrayList<>())));
    assertThat(thrown).isExactlyInstanceOf(QueryFailedException.class);
    assertThat(thrown)
        .isInstanceOfSatisfying(
            QueryFailedException.class,
            failure -> {
              assertThat(failure.kind()).isEqualTo(kind);
              assertThat(failure.getMessage()).isEqualTo(kind.message());
              assertThat(failure.getCause()).isNull();
            });
  }

  private void assertCatalogRefusal(ConnectionId id, ConnectionCatalogException.Kind kind) {
    Throwable thrown = catchThrowable(() -> useCase.run(id, query, collecting(new ArrayList<>())));
    assertThat(thrown).isExactlyInstanceOf(ConnectionCatalogException.class);
    assertThat(thrown)
        .isInstanceOfSatisfying(
            ConnectionCatalogException.class,
            failure -> assertThat(failure.kind()).isEqualTo(kind));
  }

  /** 저장소 밖에서 버전만 하나 올린다 (같은 값으로 고친 것에 해당). */
  private void bumpVersion(ConnectionId id) {
    StoredConnectionRow row = repository.row(id).orElseThrow();
    repository.update(id, row.version(), row.values());
  }

  private static RowConsumer collecting(List<List<QueryValue>> rows) {
    return new RowConsumer() {
      @Override
      public void columns(List<ColumnInfo> columns) {}

      @Override
      public Next row(List<QueryValue> values) {
        rows.add(values);
        return Next.CONTINUE;
      }
    };
  }

  /** 실제 풀처럼 같은 버전이면 그대로 두고, 없거나 다르면 연다. 받은 비밀번호를 기록한다. */
  private final class VersionedPools implements ConnectionPools {
    final Map<ConnectionId, Long> versions = new HashMap<>();
    final List<String> opened = new ArrayList<>();
    final List<ConnectionPassword> passwords = new ArrayList<>();
    final List<String> received = new ArrayList<>();
    final List<String> conditionallyClosed = new ArrayList<>();
    int ensureCalls;

    /** P2-05: ensureOpen 바로 앞에 일어나는 일 (관리자의 고치기와 풀 닫기). 한 번만 쓴다. */
    Runnable beforeEnsure = () -> {};

    /** 리뷰 B-R2: ensureOpen 바로 뒤에 일어나는 일 (관리자의 지우기, 끄기). 한 번만 쓴다. */
    Runnable afterEnsure = () -> {};

    @Override
    public void open(ConnectionId id, ConnectionSettings settings, ConnectionPassword password) {
      throw new AssertionError("조회 경로는 버전 없는 open 을 부르지 않는다");
    }

    @Override
    public boolean ensureOpen(
        ConnectionId id, long version, ConnectionSettings settings, ConnectionPassword password) {
      events.add("pools.ensureOpen");
      ensureCalls++;
      Runnable before = beforeEnsure;
      beforeEnsure = () -> {};
      before.run();
      assertThat(password.isDestroyed()).isFalse();
      passwords.add(password);
      received.add(new String(password.copyChars()));
      Long current = versions.get(id);
      boolean opening = current == null || current != version;
      if (opening) {
        versions.put(id, version);
        opened.add(id.value() + "@" + version);
      }
      Runnable after = afterEnsure;
      afterEnsure = () -> {};
      after.run();
      return opening;
    }

    @Override
    public void close(ConnectionId id) {
      versions.remove(id);
    }

    @Override
    public boolean closeIfVersion(ConnectionId id, long version) {
      events.add("pools.closeIfVersion");
      Long current = versions.get(id);
      if (current == null || current != version) {
        return false;
      }
      versions.remove(id);
      conditionallyClosed.add(id.value() + "@" + version);
      return true;
    }

    @Override
    public boolean isOpen(ConnectionId id) {
      return versions.containsKey(id);
    }

    @Override
    public void closeAll() {
      versions.clear();
    }
  }

  /** 받은 종류와 SQL 을 기록하고 정해진 결과를 주는 검사기. 기본은 매개변수 없는 ACCEPT 다. */
  private final class FakeInspector implements SqlInspector {
    final List<DatabaseType> types = new ArrayList<>();
    final List<String> sqls = new ArrayList<>();
    BiFunction<DatabaseType, String, SqlInspection> behaviour =
        (type, sql) -> SqlInspection.accept(List.of(), sql);

    @Override
    public SqlInspection inspect(DatabaseType type, String sql) {
      events.add("inspector.inspect:" + type);
      types.add(type);
      sqls.add(sql);
      return behaviour.apply(type, sql);
    }
  }

  /** 루트 로거의 모든 수준의 기록을 붙잡는다. 닫으면 되돌린다. */
  private static final class RootLogCapture extends Handler implements AutoCloseable {
    final List<LogRecord> records = new ArrayList<>();
    private final Logger root = Logger.getLogger("");
    private final Level previous = root.getLevel();

    RootLogCapture() {
      setLevel(Level.ALL);
      root.setLevel(Level.ALL);
      root.addHandler(this);
    }

    String text() {
      StringBuilder text = new StringBuilder();
      for (LogRecord entry : records) {
        text.append(entry.getMessage()).append('\n');
        if (entry.getParameters() != null) {
          text.append(List.of(entry.getParameters())).append('\n');
        }
        for (Throwable t = entry.getThrown(); t != null; t = t.getCause()) {
          text.append(t).append('\n');
        }
      }
      return text.toString();
    }

    @Override
    public void publish(LogRecord entry) {
      records.add(entry);
    }

    @Override
    public void flush() {}

    @Override
    public void close() {
      root.removeHandler(this);
      root.setLevel(previous);
    }
  }

  /** 호출을 기록하고 정해진 대로 소비자를 부르는 실행기. 기본은 행 없는 성공이다. */
  private final class FakeExecutor implements QueryExecutor {
    final List<String> calls = new ArrayList<>();
    final List<ReadOnlyQuery> queries = new ArrayList<>();
    Function<RowConsumer, QueryResultSummary> behaviour =
        consumer -> {
          consumer.columns(List.of());
          return new QueryResultSummary(0, false, Duration.ZERO);
        };

    @Override
    public QueryResultSummary execute(
        ConnectionId id, DatabaseType type, ReadOnlyQuery query, RowConsumer consumer) {
      events.add("executor.execute");
      calls.add(id.value() + ":" + type + ":" + query);
      queries.add(query);
      return behaviour.apply(consumer);
    }
  }

  /** 옵션도 TLS 모드도 없는 Provider. 접속하지 않는다. */
  private static final class NoTlsProvider implements DatabaseProvider {
    private final DatabaseType type;

    NoTlsProvider(DatabaseType type) {
      this.type = type;
    }

    @Override
    public DatabaseType type() {
      return type;
    }

    @Override
    public ConnectionTestResult testConnection(
        ConnectionSettings settings, ConnectionPassword password) {
      throw new AssertionError("조회 경로는 접속 시험을 하지 않는다");
    }

    @Override
    public void checkSettings(ConnectionSettings settings) {
      if (!settings.options().isEmpty()) {
        throw new IllegalArgumentException("옵션 없음");
      }
    }

    @Override
    public Optional<TlsModeOrder> tlsModeOrder() {
      return Optional.empty();
    }
  }
}
