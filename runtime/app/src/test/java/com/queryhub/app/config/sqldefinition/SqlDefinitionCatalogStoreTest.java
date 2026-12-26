package com.queryhub.app.config.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.application.sqldefinition.SqlDefinitionCatalog;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionSummary;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.sql.SqlRejectionReason;
import com.queryhub.domain.sqldefinition.SqlDefinition;
import com.queryhub.domain.sqldefinition.SqlDefinitionException;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import com.queryhub.domain.sqldefinition.SqlDefinitionVersion;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P2-06b (AC13, AC16, AC21): SQL 정의의 유스케이스를 앱의 빈 그대로, 실제 SQL 검사기와 실제 SQLite 파일로 시험한다. 차례와 갈래 하나하나는
 * 가짜 검사기를 쓰는 SqlDefinitionCatalogTest(application)가 본다.
 *
 * <p>앱 하나를 클래스 동안 쓰고, 시험마다 자기 연결과 자기 코드의 정의를 만든다.
 */
class SqlDefinitionCatalogStoreTest {

  private static final int ROUNDS = 40;

  /** PostgreSQL 에서는 사용자가 만든 함수의 호출일 뿐이고, MariaDB 에서는 금지 함수다. */
  private static final String FORBIDDEN_IN_MARIADB = "SELECT sleep(:p) FROM t";

  @TempDir static Path tmp;

  private static DefinitionRuntime app;
  private static SqlDefinitionCatalog definitions;

  @BeforeAll
  static void start() throws Exception {
    app = new DefinitionRuntime(tmp.resolve("data"));
    definitions = app.definitions;
  }

  @AfterAll
  static void stop() {
    if (app != null) {
      app.close();
    }
  }

  // ---- 네 DB 의 보통 정의 ----

  /** 이름 있는 파라미터, IN 의 목록, 기본값과 규칙, CRLF, 줄 끝의 공백, 한글이 있는 SQL. */
  private static String report(DatabaseType type) {
    String keyword =
        switch (type) {
          case POSTGRESQL -> "u.memo::text LIKE :keyword";
          case MARIADB -> "u.`메모` LIKE CONCAT(:keyword, '%')";
          case ORACLE -> "NVL(u.\"메모\", '없음') LIKE :keyword || '%'";
          case MSSQL -> "ISNULL(u.[메모], N'없음') LIKE :keyword + '%'";
        };
    return "SELECT u.id, '사용자' AS kind -- 한글 설명\r\n"
        + "  FROM users u  \r\n"
        + " WHERE u.status IN (:statuses)\r\n"
        + "   AND u.joined_on >= :since\r\n"
        + "   AND "
        + keyword
        + "\r\n ORDER BY u.id\r\n  ";
  }

  private static final List<Parameter> REPORT_PARAMETERS =
      List.of(
          new Parameter(
              "statuses",
              "STRING",
              true,
              true,
              null,
              "상태 목록",
              new Rule(null, null, null, null, null, List.of("활성", "휴면"))),
          new Parameter(
              "since",
              "DATE",
              true,
              false,
              "2026-01-01",
              null,
              new Rule(null, null, null, "2000-01-01", "2099-12-31", null)),
          new Parameter(
              "keyword",
              "STRING",
              false,
              false,
              "가나다",
              "첫 글자\r\n두 줄",
              new Rule(1, 20, "[가-힣]{1,20}", null, null, null)));

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aDefinitionOfEveryDatabaseIsSavedChangedListedAndDeleted(DatabaseType type) {
    ConnectionId connection = app.connection(type);
    SqlDefinitionInput first =
        new SqlDefinitionInput(
            code(), "가입자 보고서", "설명 한 줄", connection.value(), report(type), true, REPORT_PARAMETERS);
    SqlDefinition created = definitions.create(first);
    SqlDefinitionId id = created.id();

    assertThat(created.version()).isEqualTo(1);
    assertThat(created.content()).isEqualTo(first.toContent());
    assertThat(created.content().sql()).isEqualTo(report(type)).contains("\r\n", "한글");
    assertThat(definitions.get(id)).isEqualTo(created);

    SqlDefinitionInput second =
        new SqlDefinitionInput(
            first.code(),
            "이름만 바꾼 보고서",
            null,
            connection.value(),
            "SELECT id FROM users WHERE status IN (:statuses)",
            false,
            REPORT_PARAMETERS.subList(0, 1));
    SqlDefinition changed = definitions.update(id, 1, second);
    assertThat(changed.version()).isEqualTo(2);
    assertThat(changed.createdAt()).isEqualTo(created.createdAt());
    assertThat(definitions.get(id)).isEqualTo(changed);

    assertThat(definitions.version(id, 1))
        .isEqualTo(new SqlDefinitionVersion(1, created.content(), created.updatedAt()));
    assertThat(definitions.version(id, 2).content()).isEqualTo(second.toContent());
    assertThat(definitions.versions(id))
        .extracting(
            StoredSqlDefinitionSummary::version,
            StoredSqlDefinitionSummary::name,
            StoredSqlDefinitionSummary::enabled)
        .containsExactly(tuple(2L, "이름만 바꾼 보고서", false), tuple(1L, "가입자 보고서", true));
    assertThat(listed(id).code()).isEqualTo(first.code());
    assertThat(inspectedType(id, 2)).isEqualTo(type.name());

    assertKind(() -> definitions.delete(id, 1), Kind.VERSION_CONFLICT);
    definitions.delete(id, 2);
    assertKind(() -> definitions.get(id), Kind.NOT_FOUND);
    assertThat(definitions.list())
        .extracting(StoredSqlDefinitionSummary::definitionId)
        .doesNotContain(id.value());
    app.assertConsistent();
  }

  // ---- 거부 (AC13) ----

  static Stream<Arguments> refusedSql() {
    return Arrays.stream(DatabaseType.values())
        .flatMap(
            type -> {
              String locking =
                  type == DatabaseType.MSSQL
                      ? "SELECT a FROM t (UPDLOCK) WHERE b = :p"
                      : "SELECT a FROM t WHERE b = :p FOR UPDATE";
              String forbidden =
                  switch (type) {
                    case POSTGRESQL -> "SELECT pg_sleep(1) FROM t WHERE b = :p";
                    case MARIADB -> "SELECT SLEEP(1) FROM t WHERE b = :p";
                    case ORACLE -> "SELECT DBMS_LOCK.SLEEP(1) FROM t WHERE b = :p";
                    case MSSQL -> "SELECT a FROM OPENROWSET('x', 'y', 'z') WHERE b = :p";
                  };
              return Stream.of(
                  Arguments.of(
                      type,
                      "SELECT a FROM t WHERE b = :p; DELETE FROM t",
                      SqlRejectionReason.MULTIPLE_STATEMENTS),
                  Arguments.of(type, "DELETE FROM t WHERE b = :p", SqlRejectionReason.NOT_SELECT),
                  Arguments.of(type, forbidden, SqlRejectionReason.FORBIDDEN_FUNCTION),
                  Arguments.of(type, locking, SqlRejectionReason.LOCKING_CLAUSE),
                  Arguments.of(
                      type,
                      "SELECT a FROM t WHERE b = :p AND c = ?",
                      SqlRejectionReason.POSITIONAL_PARAMETER),
                  Arguments.of(
                      type,
                      "SELECT a FROM t WHERE b = :p AND c = :1",
                      SqlRejectionReason.POSITIONAL_PARAMETER));
            });
  }

  @ParameterizedTest(name = "{0}: {1}")
  @MethodSource("refusedSql")
  void aRefusedSqlWritesNothingOnCreateAndOnUpdate(
      DatabaseType type, String sql, SqlRejectionReason reason) {
    String connection = app.connection(type).value();
    SqlDefinition stored = definitions.create(simple(code(), connection, "SELECT :p"));
    List<List<Map<String, Object>>> before = app.rows();
    for (ThrowingCallable save :
        List.<ThrowingCallable>of(
            () -> definitions.create(simple(code(), connection, sql)),
            () ->
                definitions.update(
                    stored.id(), 1, simple(stored.content().code().value(), connection, sql)))) {
      SqlDefinitionException refused = assertKind(save, Kind.SQL_REJECTED);
      assertThat(refused.rejectionReason()).contains(reason);
      assertThat(refused.errorCode()).isEqualTo(ErrorCode.SQL_REJECTED);
    }
    assertThat(app.rows()).isEqualTo(before);
  }

  // ---- 검사하는 동안 바뀐 연결 (AC16) ----

  @Test
  void aConnectionDeletedDuringTheInspectionIsAnUnknownConnection() {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    List<DatabaseType> inspected = new ArrayList<>();
    SqlDefinitionCatalog racing =
        afterEachInspection(inspected, () -> app.connections.delete(connection));
    List<List<Map<String, Object>>> before = app.rows();

    SqlDefinitionException refused =
        assertKind(
            () -> racing.create(simple(code(), connection.value(), "SELECT :p")),
            Kind.INVALID_DEFINITION);

    assertThat(refused.field()).isEqualTo("connectionId");
    assertThat(inspected).containsExactly(DatabaseType.POSTGRESQL);
    assertThat(app.rows()).isEqualTo(before);
  }

  @Test
  void aTypeChangedDuringTheInspectionIsInspectedOnceMoreWithTheNewType() {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    List<DatabaseType> inspected = new ArrayList<>();
    SqlDefinitionCatalog racing =
        afterEachInspection(
            inspected,
            () -> {
              if (inspected.size() == 1) {
                app.changeType(connection, 1, DatabaseType.ORACLE);
              }
            });

    SqlDefinition saved = racing.create(simple(code(), connection.value(), "SELECT :p FROM dual"));

    assertThat(inspected).containsExactly(DatabaseType.POSTGRESQL, DatabaseType.ORACLE);
    assertThat(inspectedType(saved.id(), 1)).isEqualTo("ORACLE");
    app.assertConsistent();
  }

  /** 새 종류로 다시 한 검사도 검사다: MariaDB 의 금지 함수를 부르는 글은 MariaDB 가 된 연결에 저장되지 않는다. */
  @Test
  void aSqlThatTheNewTypeRefusesIsNotSaved() {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    List<DatabaseType> inspected = new ArrayList<>();
    SqlDefinitionCatalog racing =
        afterEachInspection(
            inspected,
            () -> {
              if (inspected.size() == 1) {
                app.changeType(connection, 1, DatabaseType.MARIADB);
              }
            });
    List<List<Map<String, Object>>> before = app.rows();

    assertKind(
        () -> racing.create(simple(code(), connection.value(), FORBIDDEN_IN_MARIADB)),
        Kind.SQL_REJECTED);

    assertThat(inspected).containsExactly(DatabaseType.POSTGRESQL, DatabaseType.MARIADB);
    assertThat(app.rows()).isEqualTo(before);
  }

  @Test
  void aTypeThatChangesAgainEndsAsBusy() {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    List<DatabaseType> types =
        List.of(DatabaseType.POSTGRESQL, DatabaseType.MARIADB, DatabaseType.ORACLE);
    List<DatabaseType> inspected = new ArrayList<>();
    SqlDefinitionCatalog racing =
        afterEachInspection(
            inspected,
            () -> app.changeType(connection, inspected.size(), types.get(inspected.size())));
    List<List<Map<String, Object>>> before = app.rows();

    assertKind(
        () -> racing.create(simple(code(), connection.value(), "SELECT :p FROM t")),
        Kind.STORE_BUSY);

    assertThat(inspected).containsExactly(DatabaseType.POSTGRESQL, DatabaseType.MARIADB);
    assertThat(app.rows()).isEqualTo(before);
  }

  // ---- 함께 쓰기 (AC16) ----

  /**
   * 앱의 빈으로 저장과 연결의 삭제가 겹친다. 시작을 라운드마다 조금씩 어긋나게 해서 읽기, 검사, 쓰기의 여러 자리에 닿게 한다. 어느 쪽이 먼저든 하나만 되고, 연결 없는
   * 정의는 남지 않는다.
   */
  @Test
  @Timeout(120)
  void aSaveAndTheDeletionOfItsConnectionNeverBothSucceed() throws Exception {
    String stable = app.connection(DatabaseType.POSTGRESQL).value();
    for (int round = 0; round < ROUNDS; round++) {
      ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
      SqlDefinitionInput input = simple(code(), connection.value(), "SELECT :p");
      List<Throwable> results =
          together(
              stagger(round), save(round, stable, input), () -> app.connections.delete(connection));

      if (results.get(0) == null) {
        assertInUse(results.get(1));
      } else {
        assertThat(results.get(1)).isNull();
        SqlDefinitionException refused = assertKind(results.get(0), Kind.INVALID_DEFINITION);
        assertThat(refused.field()).isEqualTo("connectionId");
      }
    }
    app.assertConsistent();
  }

  /**
   * 저장과 연결의 종류 변경이 겹친다. 저장이 먼저면 변경이 거부되고, 변경이 먼저면 저장은 새 종류로 검사한 것이거나(둘 다 받는 SQL) 거부된다(MariaDB 가 받지
   * 않는 SQL). 공개한 버전의 종류는 언제나 연결의 종류와 같다.
   */
  @ParameterizedTest
  @ValueSource(strings = {"SELECT :p FROM t", FORBIDDEN_IN_MARIADB})
  @Timeout(120)
  void aSaveAndATypeChangeOfItsConnectionLeaveOnlyWhatWasInspectedForIt(String sql)
      throws Exception {
    boolean refusedAfterwards = sql.equals(FORBIDDEN_IN_MARIADB);
    String stable = app.connection(DatabaseType.POSTGRESQL).value();
    for (int round = 0; round < ROUNDS; round++) {
      ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
      SqlDefinitionInput input = simple(code(), connection.value(), sql);
      List<Throwable> results =
          together(
              stagger(round),
              save(round, stable, input),
              () -> app.changeType(connection, 1, DatabaseType.MARIADB));

      if (results.get(1) != null) {
        assertInUse(results.get(1));
        assertThat(results.get(0)).isNull();
      } else if (refusedAfterwards) {
        assertKind(results.get(0), Kind.SQL_REJECTED);
      } else {
        assertThat(results.get(0)).as("새 종류로 다시 검사한 저장").isNull();
      }
    }
    app.assertConsistent();
  }

  @Test
  @Timeout(120)
  void ofTwoUpdatesOfTheSameVersionOneWinsAndTheOtherIsAConflict() throws Exception {
    String connection = app.connection(DatabaseType.MSSQL).value();
    SqlDefinition stored = definitions.create(simple(code(), connection, "SELECT :p"));
    String code = stored.content().code().value();
    int rounds = 25;
    for (int round = 1; round <= rounds; round++) {
      long expected = round;
      List<Throwable> results =
          together(
              0,
              () ->
                  definitions.update(
                      stored.id(), expected, simple(code, connection, "SELECT :p AS a")),
              () ->
                  definitions.update(
                      stored.id(), expected, simple(code, connection, "SELECT :p AS b")));

      assertThat(results).as("round %s", round).containsOnlyOnce((Throwable) null);
      boolean firstWon = results.get(0) == null;
      assertKind(results.get(firstWon ? 1 : 0), Kind.VERSION_CONFLICT);
      assertThat(definitions.get(stored.id()).content().sql())
          .isEqualTo(firstWon ? "SELECT :p AS a" : "SELECT :p AS b");
    }
    assertThat(definitions.versions(stored.id()))
        .extracting(StoredSqlDefinitionSummary::version)
        .containsExactlyElementsOf(
            LongStream.rangeClosed(-rounds - 1, -1).mapToObj(version -> -version).toList());
    app.assertConsistent();
  }

  /** AC30: 앱의 트랜잭션 관리자로 공개하지 않은 정의를 커밋하면 커밋이 실패하고, 바로 뒤의 저장은 된다. 저장소 풀의 어느 연결도 쓰기 잠금을 쥐고 있지 않다. */
  @Test
  @Timeout(60)
  void afterACommitThatTheStoreRefusedDefinitionsAndConnectionsAreSavedAgain() throws Exception {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    List<List<Map<String, Object>>> before = app.rows();
    TransactionTemplate transaction =
        new TransactionTemplate(app.context.getBean(PlatformTransactionManager.class));

    assertThatThrownBy(
            () ->
                transaction.executeWithoutResult(
                    status ->
                        app.jdbc()
                            .sql(
                                "INSERT INTO sql_definition (definition_id, sql_code,"
                                    + " connection_id, current_version, created_at) VALUES"
                                    + " ('unpublished', 'unpublished', :connection, 0,"
                                    + " '2026-01-02T03:04:05.123456Z')")
                            .param("connection", connection.value())
                            .update()))
        .isInstanceOf(TransactionException.class)
        .rootCause()
        .hasMessageContaining("FOREIGN KEY constraint failed");

    assertThat(app.rows()).as("커밋되지 않은 행은 안 보인다").isEqualTo(before);
    try (Connection tool = app.tool();
        Statement statement = tool.createStatement()) {
      statement.execute("PRAGMA busy_timeout = 0");
      statement.execute("BEGIN IMMEDIATE");
      statement.execute("ROLLBACK");
    }
    ConnectionId next = app.connection(DatabaseType.POSTGRESQL);
    SqlDefinition saved = definitions.create(simple(code(), next.value(), "SELECT :p"));
    assertThat(definitions.get(saved.id())).isEqualTo(saved);
    app.assertConsistent();
  }

  // ---- 밖에서 망가뜨린 행 (AC21) ----

  /** 지금 버전(2)만 망가뜨린다. 목록에는 언제나 있고, 보이는 값이 망가진 줄은 ID 와 버전만 있다. */
  @ParameterizedTest(name = "{0}@{1}: {3}")
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        "sql            | 0 | true  | UPDATE sql_definition_version SET sql_content = '  ' WHERE",
        "validationRule | 1 | true  | UPDATE sql_parameter SET validation_rule = '{' WHERE position = 1 AND",
        "defaultValue   | 2 | true  | UPDATE sql_parameter SET default_value = 'x' WHERE position = 2 AND",
        "parameters     | 0 | true  | DELETE FROM sql_parameter WHERE position = 1 AND",
        "code           | 0 | false | UPDATE sql_definition_version SET sql_code = '1' WHERE",
        "name           | 0 | false | UPDATE sql_definition_version SET sql_name = '' WHERE",
        "description    | 0 | false | UPDATE sql_definition_version SET description = char(97, 0) WHERE",
        "connectionId   | 0 | false | UPDATE sql_definition_version SET connection_id = 'a b' WHERE",
        "enabled        | 0 | false | UPDATE sql_definition_version SET enabled = 7 WHERE",
        "savedAt        | 0 | false | UPDATE sql_definition_version SET saved_at = 'x' WHERE",
        "version        | 0 | false | DELETE FROM sql_definition_version WHERE",
        "createdAt      | 0 | true  | UPDATE sql_definition SET created_at = 'x' WHERE",
      })
  void aDamagedDefinitionIsReportedByFieldListedAndRepairedOrDeleted(
      String field, int position, boolean listedWhole, String damage) throws Exception {
    boolean createdAt = field.equals("createdAt");
    boolean lost = field.equals("version");
    SqlDefinitionInput input =
        new SqlDefinitionInput(
            code(),
            "보고서",
            null,
            app.connection(DatabaseType.ORACLE).value(),
            report(DatabaseType.ORACLE),
            true,
            REPORT_PARAMETERS);
    SqlDefinition created = definitions.create(input);
    SqlDefinitionId id = created.id();
    definitions.update(id, 1, input);
    app.damage(damage + (createdAt ? "" : " version = 2 AND") + " definition_id = '" + id + "'");

    assertStoredInvalid(() -> definitions.get(id), field, position);
    if (lost) {
      assertKind(() -> definitions.version(id, 2), Kind.NOT_FOUND);
    } else {
      assertStoredInvalid(() -> definitions.version(id, 2), field, position);
    }
    if (!createdAt) {
      assertThat(definitions.version(id, 1).content()).isEqualTo(created.content());
    }
    StoredSqlDefinitionSummary line = listed(id);
    assertThat(line.version()).isEqualTo(2);
    if (listedWhole) {
      assertThat(line.code()).isEqualTo(input.code());
      assertThat(line.savedAt()).isNotNull();
    } else {
      assertThat(line)
          .isEqualTo(
              new StoredSqlDefinitionSummary(id.value(), 2, null, null, null, null, null, null));
    }
    List<StoredSqlDefinitionSummary> versions = definitions.versions(id);
    if (lost) {
      assertThat(versions).extracting(StoredSqlDefinitionSummary::version).containsExactly(1L);
    } else {
      assertThat(versions).extracting(StoredSqlDefinitionSummary::version).containsExactly(2L, 1L);
      assertThat(versions.get(0)).isEqualTo(line);
    }

    if (createdAt) {
      List<List<Map<String, Object>>> before = app.rows();
      assertStoredInvalid(() -> definitions.update(id, 2, input), field, position);
      assertThat(app.rows()).isEqualTo(before);
      definitions.delete(id, 2);
    } else {
      SqlDefinition repaired = definitions.update(id, 2, input);
      assertThat(repaired.version()).isEqualTo(3);
      assertThat(definitions.get(id)).isEqualTo(repaired);
      app.damage(damage + " version = 3 AND definition_id = '" + id + "'");
      definitions.delete(id, 3);
    }
    assertKind(() -> definitions.get(id), Kind.NOT_FOUND);
    if (lost) {
      // 도구가 버전의 행만 지워서 그 파라미터는 이미 끊겨 있었다. 정의를 지워도 남으므로 도구로 치운다 (읽는 곳은 없다).
      app.damage("DELETE FROM sql_parameter WHERE definition_id = '" + id + "'");
    }
    app.assertConsistent();
  }

  /**
   * D-P206b-8: 외래 키를 끄거나 그 검사를 버린 도구는 한 번도 공개하지 않은 정의(버전 0)를 남길 수 있다. 목록에 ID 와 버전 0 으로 보이고, 기대한 버전
   * 0 으로 저장하거나 지울 수 있다. 그동안 코드와 연결은 쓰이는 것이다.
   */
  @Test
  void aDefinitionThatWasNeverPublishedIsListedAndSavedOrDeletedWithVersionZero() throws Exception {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    String code = code();
    SqlDefinitionInput input = simple(code, connection.value(), "SELECT :p");
    SqlDefinitionId id = new SqlDefinitionId(UUID.randomUUID().toString());
    app.unpublished(id, code, connection, false);

    assertStoredInvalid(() -> definitions.get(id), "version", 0);
    assertKind(() -> definitions.version(id, 0), Kind.NOT_FOUND);
    assertKind(() -> definitions.version(id, 1), Kind.NOT_FOUND);
    assertThat(definitions.versions(id)).isEmpty();
    assertThat(listed(id))
        .isEqualTo(
            new StoredSqlDefinitionSummary(id.value(), 0, null, null, null, null, null, null));
    assertInUse(catchThrowable(() -> app.connections.delete(connection)));
    assertKind(() -> definitions.create(input), Kind.CODE_TAKEN);
    assertKind(() -> definitions.update(id, 1, input), Kind.VERSION_CONFLICT);
    assertKind(() -> definitions.delete(id, 1), Kind.VERSION_CONFLICT);

    definitions.delete(id, 0);
    assertKind(() -> definitions.get(id), Kind.NOT_FOUND);

    app.unpublished(id, code, connection, false);
    assertThat(definitions.update(id, 0, input).version()).isEqualTo(1);
    assertThat(definitions.get(id).content()).isEqualTo(input.toContent());
    definitions.delete(id, 1);

    // 공개하지 않은 버전의 행까지 남았으면 저장은 되지 않고 지울 수 있다.
    app.unpublished(id, code, connection, true);
    assertStoredInvalid(() -> definitions.get(id), "version", 0);
    assertThat(definitions.versions(id)).isEmpty();
    assertKind(() -> definitions.update(id, 0, input), Kind.STORE_FAILED);
    definitions.delete(id, 0);
    app.connections.delete(connection);
    app.assertConsistent();
  }

  /**
   * D-P206b-8: 외래 키를 끄거나 그 검사를 버린 도구는 OR REPLACE 로 쓰이는 연결을 없앨 수 있다. 그 정의는 읽히고, 다른 연결로 옮겨 저장하거나 지우면
   * 다시 맞는다.
   */
  @Test
  void aDefinitionWhoseConnectionIsLostIsReadAndMovedToAnotherConnectionOrDeleted()
      throws Exception {
    ConnectionId lost = app.connection(DatabaseType.POSTGRESQL);
    ConnectionId other = app.connection(DatabaseType.MARIADB);
    String code = code();
    SqlDefinition moved = definitions.create(simple(code, lost.value(), "SELECT :p"));
    SqlDefinition deleted = definitions.create(simple(code(), lost.value(), "SELECT :p"));
    app.loseConnection(lost);

    assertThat(definitions.get(moved.id())).isEqualTo(moved);
    assertThat(listed(moved.id()).connectionId()).isEqualTo(lost.value());
    List<List<Map<String, Object>>> before = app.rows();
    SqlDefinitionException refused =
        assertKind(
            () -> definitions.update(moved.id(), 1, simple(code, lost.value(), "SELECT :p")),
            Kind.INVALID_DEFINITION);
    assertThat(refused.field()).isEqualTo("connectionId");
    // AC33: 정의가 아직 쓰는 ID 여도 없는 연결의 삭제는 NOT_FOUND 다. 읽을 때와 같다.
    for (ThrowingCallable call :
        List.<ThrowingCallable>of(
            () -> app.connections.delete(lost), () -> app.connections.get(lost))) {
      assertThatThrownBy(call)
          .isInstanceOfSatisfying(
              ConnectionCatalogException.class,
              missing ->
                  assertThat(missing.kind()).isEqualTo(ConnectionCatalogException.Kind.NOT_FOUND));
    }
    assertThat(app.rows()).isEqualTo(before);

    assertThat(
            definitions.update(moved.id(), 1, simple(code, other.value(), "SELECT :p")).version())
        .isEqualTo(2);
    assertThat(inspectedType(moved.id(), 2)).isEqualTo("MARIADB");
    definitions.delete(deleted.id(), 1);
    app.assertConsistent();
  }

  /** 읽을 때는 SQL 을 다시 검사하지 않는다 (R9). 밖에서 바뀐 SQL 도 읽히지만, 그대로 다시 저장할 수는 없다. */
  @Test
  void aSqlChangedOutsideIsReadButNotSavedAgain() throws Exception {
    String connection = app.connection(DatabaseType.MARIADB).value();
    SqlDefinition stored = definitions.create(simple(code(), connection, "SELECT :p"));
    String foreign = "DELETE FROM t WHERE a = :p";
    app.damage(
        "UPDATE sql_definition_version SET sql_content = '"
            + foreign
            + "' WHERE definition_id = '"
            + stored.id()
            + "'");

    assertThat(definitions.get(stored.id()).content().sql()).isEqualTo(foreign);
    assertKind(
        () ->
            definitions.update(
                stored.id(), 1, simple(stored.content().code().value(), connection, foreign)),
        Kind.SQL_REJECTED);
  }

  // ---- 다시 시작 ----

  /** 다시 시작해도 정의와 버전이 그대로다. 기동은 연결을 읽지만(키 보고) 정의는 읽지 않는다. */
  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void definitionsSurviveARestartAndTheStartDoesNotReadThem(CapturedOutput output)
      throws Exception {
    Path dataDir = tmp.resolve("restart");
    SqlDefinition first;
    SqlDefinition second;
    try (DefinitionRuntime before = new DefinitionRuntime(dataDir)) {
      ConnectionId connection = before.connection(DatabaseType.MSSQL);
      SqlDefinitionInput input =
          new SqlDefinitionInput(
              "Report",
              "보고서",
              null,
              connection.value(),
              report(DatabaseType.MSSQL),
              true,
              REPORT_PARAMETERS);
      first = before.definitions.create(input);
      second =
          before.definitions.update(
              first.id(), 1, simple("Report", connection.value(), "SELECT :p"));
    }
    int alreadyWritten = output.getAll().length();
    try (DefinitionRuntime after =
        new DefinitionRuntime(
            dataDir, "logging.level.org.springframework.jdbc.core.JdbcTemplate=debug")) {
      assertThat(output.getAll().substring(alreadyWritten))
          .contains("Executing prepared SQL statement", "database_connection")
          .doesNotContain("sql_definition");

      assertThat(after.definitions.get(first.id())).isEqualTo(second);
      assertThat(after.definitions.version(first.id(), 1).content()).isEqualTo(first.content());
      assertThat(after.definitions.list())
          .extracting(StoredSqlDefinitionSummary::definitionId)
          .containsExactly(first.id().value());
      assertThat(output.getAll()).as("대조: 정의를 읽으면 그 줄이 보인다").contains("sql_definition");
    }
  }

  // ---- 도우미 ----

  private static String code() {
    return "S" + UUID.randomUUID();
  }

  /** 필수인 STRING 파라미터 p 하나가 있는 정의. */
  private static SqlDefinitionInput simple(String code, String connection, String sql) {
    return new SqlDefinitionInput(
        code,
        "이름",
        null,
        connection,
        sql,
        true,
        List.of(new Parameter("p", "STRING", true, false, null, null, null)));
  }

  /** 짝수 라운드는 새로 만들고, 홀수 라운드는 다른 연결을 쓰던 정의를 옮긴다. */
  private static ThrowingCallable save(int round, String stable, SqlDefinitionInput input) {
    if (round % 2 == 0) {
      return () -> definitions.create(input);
    }
    SqlDefinitionId id = definitions.create(simple(input.code(), stable, "SELECT :p")).id();
    return () -> definitions.update(id, 1, input);
  }

  /** 앱의 저장소와 실제 검사기를 쓰되, 검사가 끝날 때마다 {@code change} 를 돌리는 유스케이스. */
  private static SqlDefinitionCatalog afterEachInspection(
      List<DatabaseType> inspected, Runnable change) {
    SqlInspector real = app.context.getBean(SqlInspector.class);
    return new SqlDefinitionCatalog(
        app.context.getBean(SqlDefinitionRepository.class),
        app.connections,
        (type, sql) -> {
          SqlInspection answer = real.inspect(type, sql);
          inspected.add(type);
          change.run();
          return answer;
        });
  }

  /** 라운드마다 다른 어긋남: 앞의 라운드에서는 저장이, 뒤의 라운드에서는 연결을 바꾸는 쪽이 늦게 시작한다 (1 ms 까지). */
  private static long stagger(int round) {
    return (round - ROUNDS / 2) * 50_000L;
  }

  /**
   * 둘을 함께 돌리고 저마다의 예외(없으면 null)를 돌려준다.
   *
   * @param staggerNanos 둘째가 늦게 시작하는 시간. 음수면 첫째가 그만큼 늦다
   */
  private static List<Throwable> together(
      long staggerNanos, ThrowingCallable first, ThrowingCallable second) throws Exception {
    CyclicBarrier start = new CyclicBarrier(2);
    FutureTask<Throwable> other =
        new FutureTask<>(
            () -> {
              start.await();
              LockSupport.parkNanos(staggerNanos);
              return catchThrowable(second);
            });
    new Thread(other).start();
    start.await();
    LockSupport.parkNanos(-staggerNanos);
    return Arrays.asList(catchThrowable(first), other.get());
  }

  private static StoredSqlDefinitionSummary listed(SqlDefinitionId id) {
    return definitions.list().stream()
        .filter(line -> line.definitionId().equals(id.value()))
        .findFirst()
        .orElseThrow();
  }

  private static String inspectedType(SqlDefinitionId id, long version) {
    return app.jdbc()
        .sql(
            "SELECT database_type FROM sql_definition_version"
                + " WHERE definition_id = :id AND version = :version")
        .param("id", id.value())
        .param("version", version)
        .query(String.class)
        .single();
  }

  private static void assertInUse(Throwable failure) {
    assertThat(failure)
        .isInstanceOfSatisfying(
            ConnectionCatalogException.class,
            refused ->
                assertThat(refused.kind())
                    .isEqualTo(ConnectionCatalogException.Kind.CONNECTION_IN_USE));
  }

  private static void assertStoredInvalid(ThrowingCallable call, String field, int position) {
    SqlDefinitionException failure = assertKind(call, Kind.STORED_DEFINITION_INVALID);
    assertThat(failure.errorCode()).isEqualTo(ErrorCode.STORED_SQL_DEFINITION_INVALID);
    assertThat(failure.field()).isEqualTo(field);
    assertThat(failure.parameterPosition().orElse(0)).isEqualTo(position);
  }

  private static SqlDefinitionException assertKind(ThrowingCallable call, Kind kind) {
    return assertKind(catchThrowable(call), kind);
  }

  private static SqlDefinitionException assertKind(Throwable failure, Kind kind) {
    assertThat(failure).isInstanceOf(SqlDefinitionException.class).hasNoCause();
    SqlDefinitionException refused = (SqlDefinitionException) failure;
    assertThat(refused.kind()).isEqualTo(kind);
    return refused;
  }
}
