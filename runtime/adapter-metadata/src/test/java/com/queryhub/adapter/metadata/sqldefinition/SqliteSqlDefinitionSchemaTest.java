package com.queryhub.adapter.metadata.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreBootstrap;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.adapter.metadata.support.TestSqlite;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.ParameterDataType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-06b AC11, AC27, AC29, D-P206b-1, D-P206b-3, D-P206b-7, D-P206b-8: V3 의 스키마가 스스로 지키는 것. Flyway
 * 가 V1–V3 을 적용한 실제 파일에 저장소 구현 없이 SQL 만 쓴다. 저장소 코드가 잘못되거나 다른 도구가 파일을 고쳐도 남는 규칙이다.
 *
 * <p>처음 상태: 연결 c1(PostgreSQL)과 c2(MariaDB, 아무도 쓰지 않는다). 정의 d1 은 코드 Code, 연결 c1, 버전 둘(파라미터 a·b 와
 * a)이고, d2 는 코드 Other, 연결 c1, 버전 하나(파라미터 없음)다.
 *
 * <p>거부는 외래 키 검사의 설정마다({@link ForeignKeys}), 그리고 recursive_triggers 를 끄고(SQLite 의 기본값) 한 번, 켜고 한 번
 * 본다: OR REPLACE 가 지우는 행의 DELETE 트리거는 켰을 때만 돈다. 트리거가 막는 것은 모든 설정에서 막히고, 외래 키가 막는 것은 그 검사를 끄거나 버리면
 * 커밋된다. 둘째 것도 시험으로 고정한다: 문서가 그렇게 적고 있다.
 */
class SqliteSqlDefinitionSchemaTest {

  private static final String TIME = "2026-01-02T03:04:05.123456Z";

  private static final String FOREIGN_KEY = "FOREIGN KEY constraint failed";
  private static final String NO_ROWID = "has no column named rowid";

  private static final String HEAD_INSERT = "sql_definition: insert refused";
  private static final String HEAD_UPDATE = "sql_definition: update refused";
  private static final String VERSION_INSERT = "sql_definition_version: insert refused";
  private static final String VERSION_UPDATE = "sql_definition_version: update refused";
  private static final String VERSION_DELETE = "sql_definition_version: delete refused";
  private static final String PARAMETER_INSERT = "sql_parameter: insert refused";
  private static final String PARAMETER_UPDATE = "sql_parameter: update refused";
  private static final String PARAMETER_DELETE = "sql_parameter: delete refused";
  private static final String TYPE_CHANGE = "database_connection: type change refused";
  private static final String ID_CHANGE = "database_connection: id change refused";
  private static final String CONNECTION_DELETE = "database_connection: delete refused";
  private static final String CONNECTION_INSERT = "database_connection: insert refused";

  private static final String VERSION_COLUMNS =
      "definition_id, version, sql_code, sql_name, connection_id, database_type, enabled,"
          + " parameter_count, saved_at, sql_content";
  private static final String PARAMETER_COLUMNS =
      "definition_id, version, position, parameter_name, data_type, required, multiple,"
          + " default_value, validation_rule";

  /** Flyway 가 마이그레이션하고 처음 상태를 넣은 파일. 테스트마다 베껴 쓴다. */
  private static Path template;

  @TempDir private Path tmp;

  private Connection connection;

  /** 트랜잭션 하나에서 SQLite 가 외래 키를 언제 검사하는가. */
  enum ForeignKeys {
    /** 런타임의 연결: 문장마다. DEFERRABLE INITIALLY DEFERRED 인 키만 커밋할 때 본다. */
    ON,
    /** PRAGMA defer_foreign_keys=ON: 모두 커밋할 때. ON DELETE RESTRICT 도 그렇다. */
    DEFERRED,
    /** 미루었다가 마지막 문장(또는 커밋) 바로 앞에서 PRAGMA defer_foreign_keys=OFF: 미룬 검사가 버려진다. */
    DISCARDED,
    /** PRAGMA foreign_keys=OFF: 검사하지 않는다. sqlite3 같은 도구의 처음 상태다. */
    OFF
  }

  /**
   * 거부해야 하는 쓰기 하나. 마지막 문장만 실패하고 그 앞은 모두 된다.
   *
   * @param name 보이는 이름
   * @param message 예외 메시지에 있어야 하는 글: 무엇을 왜 거부했는지. {@link #FOREIGN_KEY} 면 외래 키만 막는 쓰기다
   * @param recursiveMessage recursive_triggers 를 켰을 때의 글. OR REPLACE 가 지우는 행의 DELETE 트리거가 먼저 막으면
   *     {@code message} 와 다르다
   * @param atCommit true 면 문장은 모두 되고 커밋이 실패한다
   * @param sql 한 트랜잭션으로 실행하는 문장들
   */
  record Refusal(
      String name, String message, String recursiveMessage, boolean atCommit, List<String> sql) {

    String message(boolean recursiveTriggers) {
      return recursiveTriggers ? recursiveMessage : message;
    }

    @Override
    public String toString() {
      return name;
    }
  }

  @BeforeAll
  static void migrateTemplate(@TempDir Path shared) throws Exception {
    TestSqlite.loadNativeOnce();
    StoreLayout layout = StoreLayout.resolve(shared.resolve("data").toString(), null);
    try (OpenedMetadataStore store = StoreBootstrap.open(layout)) {
      Flyway.configure()
          .dataSource(store.jdbcUrl(), null, null)
          .locations("classpath:db/migration")
          .load()
          .migrate();
      try (Connection seed = DriverManager.getConnection(store.jdbcUrl())) {
        execute(seed, connection("c1", "POSTGRESQL"));
        execute(seed, connection("c2", "MARIADB"));
        save(seed, "d1", 1, "Code", "c1", "a", "b");
        save(seed, "d1", 2, "Code", "c1", "a");
        save(seed, "d2", 1, "Other", "c1");
      }
    }
    template = layout.dbFile();
  }

  @BeforeEach
  void openCopy() throws Exception {
    Path db = Files.copy(template, tmp.resolve("queryhub.db"));
    connection = DriverManager.getConnection("jdbc:sqlite:" + db + "?" + StoreLayout.URL_OPTIONS);
  }

  @AfterEach
  void close() throws SQLException {
    connection.close();
  }

  // ---- 거부 ----

  private static Stream<Refusal> allRefusals() {
    return Stream.of(
            versionRefusals(),
            parameterRefusals(),
            definitionInsertRefusals(),
            publishRefusals(),
            connectionRefusals())
        .flatMap(List::stream);
  }

  /** 외래 키만 막는 쓰기는 그 검사를 하는 설정에서만 거부된다. 나머지는 모든 설정에서 거부된다. */
  static Stream<Arguments> refusals() {
    return allRefusals()
        .flatMap(
            refusal ->
                Stream.of(false, true)
                    .flatMap(
                        recursive ->
                            Stream.of(ForeignKeys.values())
                                .filter(
                                    keys ->
                                        keys == ForeignKeys.ON
                                            || keys == ForeignKeys.DEFERRED
                                            || !refusal.message(recursive).equals(FOREIGN_KEY))
                                .map(keys -> Arguments.of(keys, recursive, refusal))));
  }

  @ParameterizedTest(name = "foreign keys {0}, recursive_triggers={1}: {2}")
  @MethodSource("refusals")
  void aForbiddenWriteIsRefusedAndChangesNothing(
      ForeignKeys keys, boolean recursiveTriggers, Refusal refusal) throws SQLException {
    execute("PRAGMA recursive_triggers = " + (recursiveTriggers ? "ON" : "OFF"));
    assertThat(number("PRAGMA recursive_triggers")).isEqualTo(recursiveTriggers ? 1 : 0);

    assertRefused(keys, recursiveTriggers, refusal);

    // 연결은 그대로 쓸 수 있다.
    save(connection, "d1", 3, "Code", "c1", "a", "b");
    assertThat(versionsOf("d1")).containsExactly(1L, 2L, 3L);
    assertConsistent();
  }

  static Stream<Arguments> letThrough() {
    return allRefusals()
        .filter(refusal -> refusal.message().equals(FOREIGN_KEY))
        .flatMap(
            refusal ->
                Stream.of(ForeignKeys.DISCARDED, ForeignKeys.OFF)
                    .map(keys -> Arguments.of(keys, refusal)));
  }

  /**
   * D-P206b-8: 외래 키만 막는 쓰기는 그 검사를 버리거나 끄면 커밋된다. 버릴 때는 foreign_keys 가 내내 켜져 있다. SQLite 가 달라져 이 시험이
   * 실패하면 V3 의 머리 주석, ADR-039, DEPLOYMENT 의 글도 고쳐야 한다.
   */
  @ParameterizedTest(name = "foreign keys {0}: {1}")
  @MethodSource("letThrough")
  void whatOnlyAForeignKeyRefusesIsCommittedWhenItsCheckIsDiscardedOrOff(
      ForeignKeys keys, Refusal refusal) throws SQLException {
    begin(keys);
    for (String sql : refusal.sql()) {
      execute(sql);
    }
    beforeTheLastStep(keys);
    connection.commit();
    connection.setAutoCommit(true);

    assertThat(number("PRAGMA foreign_keys")).isEqualTo(keys == ForeignKeys.OFF ? 0 : 1);
    assertThat(rows("PRAGMA foreign_key_check")).as(refusal.name()).isNotEmpty();
    // 공개한 것과 종류의 약속은 그래도 그대로다.
    assertThat(mismatches()).isEmpty();
    assertThat(versionsOf("d1")).containsExactly(1L, 2L);

    // DEPLOYMENT 의 고치는 법이면 다시 맞는다.
    execute("PRAGMA foreign_keys = ON");
    execute("DELETE FROM sql_definition WHERE current_version = 0");
    execute(
        "DELETE FROM sql_parameter WHERE NOT EXISTS (SELECT 1 FROM sql_definition_version v"
            + " WHERE v.definition_id = sql_parameter.definition_id"
            + " AND v.version = sql_parameter.version)");
    if (number("SELECT COUNT(*) FROM database_connection WHERE connection_id = 'c1'") == 0) {
      execute(connection("c1", "POSTGRESQL").replace("name-c1", "name-again"));
    }
    assertConsistent();
    save(connection, "d1", 3, "Code", "c1", "a");
  }

  static Stream<Refusal> refusedAtCommit() {
    return allRefusals().filter(Refusal::atCommit);
  }

  /**
   * 알려진 한계 (P2-06b 리뷰 B3-R1): V3 이 스스로 미루는 키(정의에서 지금 버전으로)의 검사는 defer_foreign_keys 를 켠 적이 없어도, 쓴 뒤
   * 커밋 전에 OFF 를 한 번 실행하면 버려진다. V3 의 머리 주석은 켰다가 끄는 것만 적었고 고칠 수 없다. ADR-039 결정 3 과 DEPLOYMENT 가 이 규칙을
   * 적는다. 쓰기 전의 OFF 는 아무것도 버리지 않는다. 런타임은 이 PRAGMA 를 쓰지 않는다.
   */
  @ParameterizedTest
  @MethodSource("refusedAtCommit")
  void offAloneAfterTheWriteDiscardsTheCheckThatV3Defers(Refusal refusal) throws SQLException {
    begin(ForeignKeys.ON);
    execute("PRAGMA defer_foreign_keys = OFF");
    for (String sql : refusal.sql()) {
      execute(sql);
    }
    assertThatThrownBy(() -> connection.commit())
        .as("쓰기 전의 OFF")
        .isInstanceOf(SQLException.class)
        .hasMessageContaining(FOREIGN_KEY);
    connection.rollback();
    connection.setAutoCommit(true);
    assertConsistent();

    begin(ForeignKeys.ON);
    for (String sql : refusal.sql()) {
      execute(sql);
    }
    assertThat(number("PRAGMA defer_foreign_keys")).as("켠 적이 없다").isZero();
    execute("PRAGMA defer_foreign_keys = OFF");
    connection.commit();
    connection.setAutoCommit(true);

    assertThat(number("PRAGMA foreign_keys")).isEqualTo(1);
    assertThat(rows("PRAGMA foreign_key_check")).as("도구가 볼 수 있다").isNotEmpty();
    assertThat(rows("SELECT definition_id FROM sql_definition WHERE current_version = 0"))
        .as("공개하지 않은 정의가 남았다")
        .isNotEmpty();
  }

  private static List<Refusal> versionRefusals() {
    String ofD1V1 = " WHERE definition_id = 'd1' AND version = 1";
    String ofD1V2 = " WHERE definition_id = 'd1' AND version = 2";
    return List.of(
        refused(
            "지난 버전의 SQL 을 고친다",
            VERSION_UPDATE,
            "UPDATE sql_definition_version SET sql_content = 'SELECT 2'" + ofD1V1),
        refused(
            "지금 버전을 고친다", VERSION_UPDATE, "UPDATE sql_definition_version SET enabled = 0" + ofD1V2),
        refused(
            "같은 값으로 고친다",
            VERSION_UPDATE,
            "UPDATE sql_definition_version SET enabled = enabled" + ofD1V2),
        refused(
            "UPDATE OR REPLACE 로 다른 버전의 자리를 차지한다",
            VERSION_UPDATE,
            "UPDATE OR REPLACE sql_definition_version SET version = 2" + ofD1V1),
        refused(
            "UPDATE OR IGNORE 로 고친다",
            VERSION_UPDATE,
            "UPDATE OR IGNORE sql_definition_version SET sql_name = 'x'" + ofD1V1),
        refused(
            "공개하지 않은 버전을 고친다",
            VERSION_UPDATE,
            version("d1", 3, "Code", "c1", 0),
            "UPDATE sql_definition_version SET sql_name = 'x' WHERE version = 3"),
        refused("지난 버전을 지운다", VERSION_DELETE, "DELETE FROM sql_definition_version" + ofD1V1),
        refused("지금 버전을 지운다", VERSION_DELETE, "DELETE FROM sql_definition_version" + ofD1V2),
        refused(
            "파라미터가 없는 지금 버전을 지운다",
            VERSION_DELETE,
            "DELETE FROM sql_definition_version WHERE definition_id = 'd2'"),
        refused("모든 버전을 지운다", VERSION_DELETE, "DELETE FROM sql_definition_version"),
        refused(
            "INSERT OR REPLACE 로 지난 버전을 바꾼다",
            VERSION_INSERT,
            orReplace(version("d1", 1, "Code", "c1", 2))),
        refused(
            "INSERT OR REPLACE 로 지금 버전을 바꾼다",
            VERSION_INSERT,
            orReplace(version("d1", 2, "Code", "c1", 1))),
        refused(
            "ON CONFLICT DO UPDATE 로 지금 버전을 고친다",
            VERSION_INSERT,
            version("d1", 2, "Code", "c1", 1) + " ON CONFLICT DO UPDATE SET sql_content = 'x'"),
        refused(
            "INSERT OR REPLACE 에 rowid 를 적어 지난 버전을 지운다",
            NO_ROWID,
            "INSERT OR REPLACE INTO sql_definition_version (rowid, "
                + VERSION_COLUMNS
                + ")"
                + " SELECT 1, 'd2', 2, 'Other', sql_name, connection_id, database_type, enabled,"
                + " parameter_count, saved_at, sql_content FROM sql_definition_version"
                + ofD1V1),
        refused("버전을 건너뛴다", VERSION_INSERT, version("d1", 4, "Code", "c1", 0)),
        refused("버전 0 을 넣는다", VERSION_INSERT, version("d1", 0, "Code", "c1", 0)),
        refused("없는 정의의 버전을 넣는다", VERSION_INSERT, version("none", 1, "None", "c1", 0)));
  }

  private static List<Refusal> parameterRefusals() {
    String ofD1V1 = " WHERE definition_id = 'd1' AND version = 1";
    String ofD1V2 = " WHERE definition_id = 'd1' AND version = 2";
    return List.of(
        refused(
            "지난 버전의 파라미터를 고친다",
            PARAMETER_UPDATE,
            "UPDATE sql_parameter SET default_value = 'x'" + ofD1V1),
        refused(
            "지금 버전의 파라미터를 고친다", PARAMETER_UPDATE, "UPDATE sql_parameter SET required = 0" + ofD1V2),
        refused(
            "UPDATE OR REPLACE 로 다른 파라미터의 자리를 차지한다",
            PARAMETER_UPDATE,
            "UPDATE OR REPLACE sql_parameter SET position = 2" + ofD1V1 + " AND position = 1"),
        refused(
            "지난 버전의 파라미터를 지운다",
            PARAMETER_DELETE,
            "DELETE FROM sql_parameter" + ofD1V1 + " AND position = 2"),
        refused("지금 버전의 파라미터를 지운다", PARAMETER_DELETE, "DELETE FROM sql_parameter" + ofD1V2),
        refused("모든 파라미터를 지운다", PARAMETER_DELETE, "DELETE FROM sql_parameter"),
        refused("지금 버전에 늦게 넣는다", PARAMETER_INSERT, parameter("d1", 2, 2, "late")),
        refused("지난 버전에 늦게 넣는다", PARAMETER_INSERT, parameter("d1", 1, 3, "late")),
        refused(
            "INSERT OR REPLACE 로 같은 순서의 파라미터를 바꾼다",
            PARAMETER_INSERT,
            orReplace(parameter("d1", 2, 1, "z"))),
        refused(
            "INSERT OR REPLACE 로 같은 이름의 파라미터를 바꾼다",
            PARAMETER_INSERT,
            orReplace(parameter("d1", 2, 9, "a"))),
        refused(
            "INSERT OR REPLACE 에 rowid 를 적어 공개한 파라미터를 지운다",
            NO_ROWID,
            version("d2", 2, "Other", "c1", 1),
            "INSERT OR REPLACE INTO sql_parameter (rowid, "
                + PARAMETER_COLUMNS
                + ")"
                + " VALUES (1, 'd2', 2, 1, 'a', 'STRING', 1, 0, NULL, NULL)"),
        refused("건너뛴 버전에 넣는다", PARAMETER_INSERT, parameter("d1", 4, 1, "a")),
        refused("버전의 행보다 먼저 넣는다", FOREIGN_KEY, parameter("d1", 3, 1, "a")),
        refused(
            "한 버전에 같은 이름을 두 번 넣는다",
            "UNIQUE constraint failed",
            version("d1", 3, "Code", "c1", 2),
            parameter("d1", 3, 1, "a"),
            parameter("d1", 3, 2, "a")),
        refused(
            "한 버전에 같은 순서를 두 번 넣는다",
            "UNIQUE constraint failed",
            version("d1", 3, "Code", "c1", 2),
            parameter("d1", 3, 1, "a"),
            parameter("d1", 3, 1, "b")));
  }

  private static List<Refusal> definitionInsertRefusals() {
    return List.of(
        refused("대소문자만 다른 코드로 만든다", HEAD_INSERT, definition("d3", "cODE", "c1")),
        refused(
            "INSERT OR REPLACE 로 같은 ID 의 정의를 바꾼다",
            HEAD_INSERT,
            orReplace(definition("d1", "New", "c1"))),
        refused(
            "INSERT OR REPLACE 로 코드가 같은 정의를 지운다",
            HEAD_INSERT,
            orReplace(definition("d3", "cODE", "c1"))),
        refused(
            "ON CONFLICT DO UPDATE 로 정의를 고친다",
            HEAD_INSERT,
            definition("d1", "New", "c1") + " ON CONFLICT DO UPDATE SET connection_id = 'c2'"),
        refused(
            "INSERT OR REPLACE 에 rowid 를 적어 다른 정의를 지운다",
            NO_ROWID,
            "INSERT OR REPLACE INTO sql_definition (rowid, definition_id, sql_code, connection_id,"
                + " current_version, created_at) VALUES (1, 'd3', 'Third', 'c1', 0, '"
                + TIME
                + "')"),
        refused(
            "공개한 것으로 만든다",
            HEAD_INSERT,
            definition("d3", "Third", "c1").replace("'c1', 0,", "'c1', 1,")),
        refused("없는 연결로 만든다", FOREIGN_KEY, definition("d3", "Third", "none")),
        refusedAtCommit("버전 없이 커밋한다", definition("d3", "Third", "c1")),
        refusedAtCommit(
            "공개하지 않고 커밋한다",
            definition("d3", "Third", "c1"),
            version("d3", 1, "Third", "c1", 1),
            parameter("d3", 1, 1, "a")));
  }

  private static List<Refusal> publishRefusals() {
    String version3 = version("d1", 3, "Code", "c1", 0);
    return List.of(
        refused(
            "버전 없이 연결만 바꾼다",
            HEAD_UPDATE,
            "UPDATE sql_definition SET connection_id = 'c2' WHERE definition_id = 'd1'"),
        refused(
            "버전 없이 코드만 바꾼다",
            HEAD_UPDATE,
            "UPDATE sql_definition SET sql_code = 'New' WHERE definition_id = 'd1'"),
        refused("다음 버전의 행이 있는데 번호를 그대로 둔다", HEAD_UPDATE, version3, publish("d1", 2, "Code", "c1")),
        refused("다음 버전의 행 없이 공개한다", HEAD_UPDATE, publish("d1", 3, "Code", "c1")),
        refused("번호를 건너뛴다", HEAD_UPDATE, version3, publish("d1", 4, "Code", "c1")),
        refused("지난 버전으로 되돌린다", HEAD_UPDATE, publish("d1", 1, "Code", "c1")),
        refused("버전과 다른 코드로 공개한다", HEAD_UPDATE, version3, publish("d1", 3, "New", "c1")),
        refused("버전과 대소문자가 다른 코드로 공개한다", HEAD_UPDATE, version3, publish("d1", 3, "CODE", "c1")),
        refused(
            "버전과 다르고 종류는 같은 연결로 공개한다",
            HEAD_UPDATE,
            connection("c3", "POSTGRESQL"),
            version3,
            publish("d1", 3, "Code", "c3")),
        refused(
            "연결과 다른 DB 종류로 검사한 버전을 공개한다",
            HEAD_UPDATE,
            version3.replace("'POSTGRESQL'", "'MARIADB'"),
            publish("d1", 3, "Code", "c1")),
        refused(
            "종류가 다른 연결로 옮기면서 옛 종류로 검사한 버전을 공개한다",
            HEAD_UPDATE,
            version("d1", 3, "Code", "c2", 0),
            publish("d1", 3, "Code", "c2")),
        refused(
            "새 정의를 연결과 다른 DB 종류로 공개한다",
            HEAD_UPDATE,
            definition("d3", "Third", "c2"),
            version("d3", 1, "Third", "c2", 0),
            publish("d3", 1, "Third", "c2")),
        refused(
            "공개하면서 만든 시각을 바꾼다",
            HEAD_UPDATE,
            version3,
            "UPDATE sql_definition SET current_version = 3, created_at = '2027-01-02T03:04:05.000000Z'"
                + " WHERE definition_id = 'd1'"),
        refused(
            "정의의 ID 를 바꾼다",
            HEAD_UPDATE,
            "UPDATE sql_definition SET definition_id = 'd9', current_version = 3"
                + " WHERE definition_id = 'd1'"),
        refused(
            "UPDATE OR REPLACE 로 다른 정의의 ID 를 차지한다",
            HEAD_UPDATE,
            definition("d3", "Third", "c1"),
            version("d3", 1, "Third", "c1", 0),
            publish("d3", 1, "Third", "c1"),
            version("d3", 2, "New", "c1", 0),
            "UPDATE OR REPLACE sql_definition SET definition_id = 'd3', sql_code = 'New',"
                + " current_version = 2 WHERE definition_id = 'd2'"),
        refused(
            "첫 파라미터가 없는 버전을 공개한다",
            HEAD_UPDATE,
            version("d1", 3, "Code", "c1", 2),
            parameter("d1", 3, 2, "b"),
            publish("d1", 3, "Code", "c1")),
        refused(
            "파라미터가 모자란 버전을 공개한다",
            HEAD_UPDATE,
            version("d1", 3, "Code", "c1", 2),
            parameter("d1", 3, 1, "a"),
            publish("d1", 3, "Code", "c1")),
        refused(
            "파라미터가 남는 버전을 공개한다",
            HEAD_UPDATE,
            version("d1", 3, "Code", "c1", 1),
            parameter("d1", 3, 1, "a"),
            parameter("d1", 3, 2, "b"),
            publish("d1", 3, "Code", "c1")),
        refused(
            "파라미터의 순서가 빈 버전을 공개한다",
            HEAD_UPDATE,
            version("d1", 3, "Code", "c1", 2),
            parameter("d1", 3, 1, "a"),
            parameter("d1", 3, 3, "b"),
            publish("d1", 3, "Code", "c1")),
        refused(
            "다른 정의의 코드로 공개한다",
            HEAD_UPDATE,
            version("d1", 3, "oTHER", "c1", 0),
            publish("d1", 3, "oTHER", "c1")),
        refused(
            "UPDATE OR REPLACE 로 코드가 같은 정의를 지운다",
            HEAD_UPDATE,
            version("d1", 3, "oTHER", "c1", 0),
            publish("d1", 3, "oTHER", "c1").replace("UPDATE ", "UPDATE OR REPLACE ")),
        refused(
            "없는 연결로 공개한다",
            HEAD_UPDATE,
            version("d1", 3, "Code", "none", 0),
            publish("d1", 3, "Code", "none")));
  }

  private static List<Refusal> connectionRefusals() {
    return List.of(
        refused(
            "쓰이는 연결을 지운다",
            CONNECTION_DELETE,
            "DELETE FROM database_connection WHERE connection_id = 'c1'"),
        refused("모든 연결을 지운다", CONNECTION_DELETE, "DELETE FROM database_connection"),
        refused(
            "INSERT OR REPLACE 로 쓰이는 연결의 종류를 바꾼다",
            CONNECTION_INSERT,
            orReplace(connection("c1", "MARIADB"))),
        refused(
            "INSERT OR REPLACE 로 쓰이는 연결의 종류를 비운다",
            CONNECTION_INSERT,
            orReplace(connection("c1", "MARIADB").replace("'MARIADB'", "NULL"))),
        losing("INSERT OR REPLACE 로 이름이 같은 쓰이는 연결을 없앤다", REPLACE_BY_NAME),
        losing("INSERT OR REPLACE 에 rowid 를 적어 쓰이는 연결을 없앤다", REPLACE_BY_ROWID),
        losing("UPDATE OR REPLACE 로 이름이 같은 쓰이는 연결을 없앤다", TAKE_NAME),
        losing("UPDATE OR REPLACE 로 rowid 가 같은 쓰이는 연결을 없앤다", TAKE_ROWID),
        refused(
            "쓰이는 연결의 ID 를 바꾼다",
            ID_CHANGE,
            "UPDATE database_connection SET connection_id = 'c9' WHERE connection_id = 'c1'"),
        refused(
            "쓰이지 않는 연결의 ID 를 바꾼다",
            ID_CHANGE,
            "UPDATE database_connection SET connection_id = 'c9' WHERE connection_id = 'c2'"),
        refused(
            "UPDATE OR REPLACE 로 쓰이는 연결의 ID 를 차지한다",
            ID_CHANGE,
            "UPDATE OR REPLACE database_connection SET connection_id = 'c1'"
                + " WHERE connection_id = 'c2'"),
        refused(
            "연결의 ID 를 비운다",
            ID_CHANGE,
            "UPDATE database_connection SET connection_id = NULL WHERE connection_id = 'c2'"),
        refused(
            "쓰이는 연결의 종류를 바꾼다",
            TYPE_CHANGE,
            "UPDATE database_connection SET database_type = 'MARIADB' WHERE connection_id = 'c1'"),
        refused(
            "쓰이는 연결의 종류를 비운다",
            TYPE_CHANGE,
            "UPDATE database_connection SET database_type = NULL WHERE connection_id = 'c1'"),
        refused(
            "모든 연결의 종류를 바꾼다",
            TYPE_CHANGE,
            "UPDATE database_connection SET database_type = 'ORACLE'"));
  }

  // ---- 쓰이는 연결의 종류 (AC29) ----

  // 쓰이는 연결 c1 의 행을 다른 행이 밀어낸다. 그때 DELETE 트리거는 돌지 않는다(recursive_triggers 의 기본값).
  private static final String REPLACE_BY_NAME =
      orReplace(connection("c9", "MARIADB").replace("'name-c9'", "'name-c1'"));
  private static final String REPLACE_BY_ROWID =
      orReplace(connection("c9", "MARIADB"))
          .replace("(connection_id,", "(rowid, connection_id,")
          .replace("('c9',", "(1, 'c9',");
  private static final String TAKE_NAME =
      "UPDATE OR REPLACE database_connection SET name_key = 'name-c1' WHERE connection_id = 'c2'";
  private static final String TAKE_ROWID =
      "UPDATE OR REPLACE database_connection SET rowid = 1 WHERE connection_id = 'c2'";

  /** 이름이 비어 있는 c1. 밀려난 c1 의 자리에 넣는다. */
  private static String c1Again(String type) {
    return connection("c1", type).replace("'name-c1'", "'name-again'");
  }

  static Stream<Arguments> waysToAnotherType() {
    String rename =
        "UPDATE database_connection SET connection_id = '%s' WHERE connection_id = '%s'";
    String both =
        REPLACE_BY_NAME + c1Again("MARIADB").replaceFirst("INSERT .* VALUES", ","); // 한 문장의 두 행
    List<Refusal> ways =
        List.of(
            way(
                "지우고 넣는다",
                CONNECTION_DELETE,
                "DELETE FROM database_connection WHERE connection_id = 'c1'",
                connection("c1", "MARIADB")),
            way("ID 로 바꿔 넣는다", CONNECTION_INSERT, orReplace(connection("c1", "MARIADB"))),
            way("이름으로 밀어내고 넣는다", CONNECTION_INSERT, REPLACE_BY_NAME, c1Again("MARIADB")),
            way("rowid 로 밀어내고 넣는다", CONNECTION_INSERT, REPLACE_BY_ROWID, c1Again("MARIADB")),
            way("이름을 차지하고 넣는다", CONNECTION_INSERT, TAKE_NAME, c1Again("MARIADB")),
            way("rowid 를 차지하고 넣는다", CONNECTION_INSERT, TAKE_ROWID, c1Again("MARIADB")),
            way("한 문장의 두 행으로 밀어내고 넣는다", CONNECTION_INSERT, both),
            way("이름으로 밀어낸 행의 ID 를 바꾼다", ID_CHANGE, REPLACE_BY_NAME, rename.formatted("c1", "c9")),
            way("ID 를 바꾸고 넣는다", ID_CHANGE, rename.formatted("cx", "c1"), c1Again("MARIADB")),
            way(
                "두 연결의 ID 를 맞바꾼다",
                ID_CHANGE,
                rename.formatted("tmp", "c1"),
                rename.formatted("c1", "c2"),
                rename.formatted("c2", "tmp")),
            way(
                "같은 종류로 다시 넣고 종류를 바꾼다",
                TYPE_CHANGE,
                REPLACE_BY_NAME,
                c1Again("POSTGRESQL"),
                "UPDATE database_connection SET database_type = 'MARIADB'"
                    + " WHERE connection_id = 'c1'"),
            way(
                "ON CONFLICT 의 UPDATE 로 종류를 바꾼다",
                TYPE_CHANGE,
                connection("c1", "POSTGRESQL")
                    + " ON CONFLICT DO UPDATE SET database_type = 'MARIADB'"),
            way(
                "ON CONFLICT 에 넣은 종류를 쓴다",
                CONNECTION_INSERT,
                connection("c1", "MARIADB")
                    + " ON CONFLICT DO UPDATE SET database_type = excluded.database_type"));
    return ways.stream()
        .flatMap(
            way ->
                Stream.of(ForeignKeys.values())
                    .flatMap(
                        keys ->
                            Stream.of(
                                Arguments.of(keys, false, way), Arguments.of(keys, true, way))));
  }

  /**
   * 쓰이는 연결을 다른 종류의 연결로 바꾸는 길. 어느 설정에서나 한 문장이 거부된다. 외래 키를 문장마다 보거나 DELETE 트리거가 도는 설정에서는 더 앞의 문장이 거부될
   * 수 있다.
   */
  @ParameterizedTest(name = "foreign keys {0}, recursive_triggers={1}: {2}")
  @MethodSource("waysToAnotherType")
  void noWayGivesAUsedConnectionAnotherType(
      ForeignKeys keys, boolean recursiveTriggers, Refusal way) throws SQLException {
    execute("PRAGMA recursive_triggers = " + (recursiveTriggers ? "ON" : "OFF"));
    List<List<Object>> before = state();
    begin(keys);
    SQLException refused = null;
    for (int i = 0; i < way.sql().size() && refused == null; i++) {
      if (i > 0 && i == way.sql().size() - 1) {
        beforeTheLastStep(keys);
      }
      List<List<Object>> beforeTheStatement = state();
      try {
        execute(way.sql().get(i));
      } catch (SQLException refusal) {
        refused = refusal;
        assertThat(state()).isEqualTo(beforeTheStatement);
      }
      assertThat(mismatches()).isEmpty();
    }

    assertThat((Throwable) refused).as("모든 문장이 되었다").isNotNull();
    if (keys == ForeignKeys.ON || recursiveTriggers) {
      assertThat(refused.getMessage()).containsAnyOf(way.message(), FOREIGN_KEY, CONNECTION_DELETE);
    } else {
      assertThat(refused.getMessage()).contains(way.message());
    }
    connection.rollback();
    connection.setAutoCommit(true);
    assertThat(state()).isEqualTo(before);
  }

  /**
   * 위의 목록이 놓친 길이 있는지: 연결과 정의를 고치는 문장들을 세 개까지 어떤 차례로 이어도, 어느 문장 뒤에서도 쓰이는 연결의 종류가 다르지 않고, 쓰이는 연결이
   * DELETE 로 없어지지 않는다. 문장마다 보므로 커밋할 때의 외래 키 검사에 기대지 않는다.
   */
  @ParameterizedTest
  @EnumSource(names = {"DEFERRED", "OFF"})
  void noSequenceOfThreeWritesGivesAUsedConnectionAnotherType(ForeignKeys keys)
      throws SQLException {
    List<String> statements =
        List.of(
            "DELETE FROM database_connection WHERE connection_id = 'c1'",
            "DELETE FROM database_connection WHERE connection_id IN ('c2', 'c9')",
            c1Again("MARIADB"),
            c1Again("POSTGRESQL"),
            orReplace(connection("c1", "MARIADB")),
            orReplace(connection("c1", "POSTGRESQL")),
            REPLACE_BY_NAME,
            REPLACE_BY_ROWID,
            TAKE_NAME,
            TAKE_ROWID,
            "UPDATE OR REPLACE database_connection SET connection_id = 'c1'"
                + " WHERE connection_id IN ('c2', 'c9')",
            "UPDATE database_connection SET connection_id = 'cx' WHERE connection_id = 'c1'",
            "UPDATE database_connection SET database_type = 'MARIADB' WHERE connection_id = 'c1'",
            "UPDATE database_connection SET database_type = 'POSTGRESQL'"
                + " WHERE connection_id IN ('c2', 'c9')",
            version("d1", 3, "Code", "c2", 0).replace("'POSTGRESQL'", "'MARIADB'"),
            publish("d1", 3, "Code", "c2"),
            "DELETE FROM sql_definition WHERE definition_id = 'd1'",
            definition("d1", "Code", "c1"),
            orReplace(version("d1", 1, "Code", "c1", 0)).replace("'POSTGRESQL'", "'MARIADB'"),
            publish("d1", 1, "Code", "c1"));
    begin(keys);
    assertThat(acceptedSequences(statements, 3)).as("거의 모두 거부되면 아무것도 보지 못한다").isGreaterThan(500);
    connection.rollback();
    connection.setAutoCommit(true);
  }

  private int acceptedSequences(List<String> statements, int depth) throws SQLException {
    int accepted = 0;
    for (String sql : depth == 0 ? List.<String>of() : statements) {
      String savepoint = "s" + depth;
      execute("SAVEPOINT " + savepoint);
      List<List<Object>> used = usedConnections();
      boolean done = true;
      try {
        execute(sql);
      } catch (SQLException refused) {
        done = false;
      }
      if (done) {
        assertThat(mismatches()).as(sql).isEmpty();
        if (sql.startsWith("DELETE FROM database_connection")) {
          assertThat(usedConnections()).as(sql).isEqualTo(used);
        }
        accepted += 1 + acceptedSequences(statements, depth - 1);
      }
      execute("ROLLBACK TO " + savepoint);
      execute("RELEASE " + savepoint);
    }
    return accepted;
  }

  /** 막지 않아야 하는 쓰기: 어느 설정에서나 된다. */
  @ParameterizedTest
  @EnumSource(ForeignKeys.class)
  void theAllowedWritesOfAConnectionWorkInEverySetting(ForeignKeys keys) throws SQLException {
    begin(keys);
    for (String change :
        List.of(
            "connection_id = connection_id",
            "connection_name = 'x'",
            "name_key = 'x'",
            "database_type = database_type",
            "host = 'x'",
            "port = 1",
            "database_name = 'x'",
            "username = 'x'",
            "encrypted_password = 'qh1.k2.x'",
            "connect_timeout_millis = 1000",
            "max_pool_size = 1",
            "enabled = 0",
            "row_version = row_version + 1",
            "created_at = '2027-01-02T03:04:05.123456Z'",
            "updated_at = '2027-01-02T03:04:05.123456Z'")) {
      execute("UPDATE database_connection SET " + change + " WHERE connection_id = 'c1'");
    }
    execute(connection("c3", "ORACLE"));
    execute("UPDATE database_connection SET database_type = 'MSSQL' WHERE connection_id = 'c2'");
    execute(orReplace(connection("c2", "ORACLE")));
    execute("DELETE FROM database_connection WHERE connection_id = 'c2'");
    beforeTheLastStep(keys);
    connection.commit();
    connection.setAutoCommit(true);

    assertThat(rows("SELECT connection_id, database_type, host FROM database_connection"))
        .containsExactlyInAnyOrder(List.of("c1", "POSTGRESQL", "x"), List.of("c3", "ORACLE", "h"));
    assertConsistent();
  }

  /**
   * 잃은 연결은 그 ID 와 종류로만 되살릴 수 있다. 다른 종류로는 나중의 트랜잭션에서도 넣지 못한다. 견주는 것은 지금 버전의 종류다: 지난 버전이나 공개하지 않은 버전의
   * 종류는 다를 수 있다.
   */
  @ParameterizedTest
  @EnumSource(ForeignKeys.class)
  void aLostConnectionCanBePutBackOnlyWithItsOldType(ForeignKeys keys) throws SQLException {
    String onMariaDb = version("d2", 2, "Other", "c2", 0).replace("'POSTGRESQL'", "'MARIADB'");
    inTransaction(onMariaDb, publish("d2", 2, "Other", "c2"));
    save(connection, "d2", 3, "Other", "c1");
    execute(onMariaDb.replace("'d2', 2,", "'d2', 4,"));
    execute("PRAGMA foreign_keys = OFF");
    execute(TAKE_NAME);
    execute("PRAGMA foreign_keys = ON");
    assertThat(rows("SELECT connection_id FROM database_connection"))
        .containsExactly(List.of("c2"));

    assertRefused(keys, false, refused("다른 종류", CONNECTION_INSERT, c1Again("MARIADB")));

    begin(keys);
    execute(c1Again("POSTGRESQL"));
    beforeTheLastStep(keys);
    connection.commit();
    connection.setAutoCommit(true);
    assertConsistent();
    assertThat(mismatches()).isEmpty();
  }

  /** 밀려난 행을 같은 ID 와 종류로 바로 다시 넣는 것은 검사를 미룬 트랜잭션에서 된다. 쓰이는 연결은 그대로 있다. */
  @Test
  void aUsedConnectionCanBeReplacedByItsOwnIdAndTypeWhenTheCheckIsDeferred() throws SQLException {
    String replace = orReplace(connection("c1", "POSTGRESQL")).replace("'h'", "'other'");
    assertRefused(refused("미루지 않으면 RESTRICT 가 막는다", FOREIGN_KEY, replace));
    execute("PRAGMA recursive_triggers = ON");
    for (ForeignKeys keys : ForeignKeys.values()) {
      assertRefused(keys, true, refused("DELETE 트리거가 돌면 그것이 막는다", CONNECTION_DELETE, replace));
    }
    execute("PRAGMA recursive_triggers = OFF");

    begin(ForeignKeys.DEFERRED);
    execute(replace);
    connection.commit();
    connection.setAutoCommit(true);

    assertThat(rows("SELECT host FROM database_connection WHERE connection_id = 'c1'"))
        .containsExactly(List.of("other"));
    assertThat(mismatches()).isEmpty();
    assertConsistent();
  }

  /** 지금 버전의 행을 잃은 정의는 견줄 종류가 없다. 연결을 되살리는 것을 막지 않고, 다음 버전은 그 연결의 종류로만 공개된다. */
  @Test
  void aDefinitionThatLostItsVersionDoesNotHinderPuttingItsConnectionBack() throws SQLException {
    execute(connection("c3", "POSTGRESQL"));
    save(connection, "d3", 1, "Third", "c3");
    execute("DROP TRIGGER tr_sql_definition_version_delete");
    execute("PRAGMA foreign_keys = OFF");
    execute("DELETE FROM sql_definition_version WHERE definition_id = 'd3'");
    execute(TAKE_NAME.replace("name-c1", "name-c3"));

    execute(connection("c3", "MARIADB").replace("'name-c3'", "'name-again'"));

    assertRefused(
        refused(
            "옛 종류",
            HEAD_UPDATE,
            version("d3", 2, "Third", "c3", 0),
            publish("d3", 2, "Third", "c3")));
    inTransaction(
        version("d3", 2, "Third", "c3", 0).replace("'POSTGRESQL'", "'MARIADB'"),
        publish("d3", 2, "Third", "c3"));
    assertThat(mismatches()).isEmpty();
  }

  // ---- CHECK 와 키: 이름이 있는 제약마다 ----

  static Stream<Arguments> constraintRefusals() {
    List<Refusal> all = new ArrayList<>();
    String id = "ck_sql_definition_definition_id";
    for (String bad : List.of("''", text(65), "'_a'", "'a b'", "'한'", "'a' || char(0)")) {
      all.add(check(id, bad, definition("d3", "Third", "c1").replace("'d3'", bad)));
    }
    String code = "ck_sql_definition_sql_code";
    for (String bad :
        List.of("''", text(65), "'1a'", "'_a'", "'éa'", "'a한'", "'a' || char(0) || 'b'")) {
      all.add(check(code, bad, definition("d3", "Third", "c1").replace("'Third'", bad)));
    }
    List<String> badTimes =
        List.of(
            "''",
            "'2026-01-02 03:04:05.123456Z'",
            "'2026-01-02T03:04:05.123Z'",
            "'2026-01-02T03:04:05.123456'",
            "'2026-01-02T03:04:05.123456+09:00'",
            "'2026-13-02T03:04:05.123456Z'",
            "'2026-01-02T25:04:05.123456Z'");
    for (String bad : badTimes) {
      String time = "'" + TIME + "'";
      all.add(
          check(
              "ck_sql_definition_created_at",
              bad,
              definition("d3", "Third", "c1").replace(time, bad)));
      all.add(
          check(
              "ck_sql_definition_version_saved_at",
              bad,
              version("d1", 3, "Code", "c1", 0).replace(time, bad)));
    }
    // 넣기 트리거가 먼저 막으므로 빼고 본다.
    all.add(
        check(
            "ck_sql_definition_version_version",
            "0",
            "DROP TRIGGER tr_sql_definition_version_insert",
            version("d1", 0, "Code", "c1", 0)));
    for (String bad : List.of("'postgresql'", "'SQLITE'", "''")) {
      all.add(
          check(
              "ck_sql_definition_version_database_type",
              bad,
              version("d1", 3, "Code", "c1", 0).replace("'POSTGRESQL'", bad)));
    }
    for (String bad : List.of("2", "-1")) {
      all.add(
          check(
              "ck_sql_definition_version_enabled",
              bad,
              version("d1", 3, "Code", "c1", 0)
                  .replace("'POSTGRESQL', 1,", "'POSTGRESQL', " + bad + ",")));
      all.add(
          parameterCheck(
              "ck_sql_parameter_required", bad, "'STRING', 1,", "'STRING', " + bad + ","));
      all.add(parameterCheck("ck_sql_parameter_multiple", bad, "1, 0,", "1, " + bad + ","));
    }
    for (int bad : new int[] {-1, 101}) {
      all.add(
          check(
              "ck_sql_definition_version_parameter_count",
              String.valueOf(bad),
              version("d1", 3, "Code", "c1", bad)));
    }
    for (String bad : List.of("''", text(100_001))) {
      all.add(
          check(
              "ck_sql_definition_version_sql_content",
              bad,
              version("d1", 3, "Code", "c1", 0).replace("'SELECT 1'", bad)));
    }
    for (int bad : new int[] {0, -1}) {
      all.add(
          check(
              "ck_sql_parameter_position",
              String.valueOf(bad),
              version("d1", 3, "Code", "c1", 1),
              parameter("d1", 3, bad, "a")));
    }
    for (String bad : List.of("'string'", "'UUID'", "''")) {
      all.add(parameterCheck("ck_sql_parameter_data_type", bad, "'STRING'", bad));
    }
    for (String bad : List.of("''", "'{bad'", "'[]'", "'null'", "'1'", "'{\"min\":1} x'")) {
      all.add(
          parameterCheck(
              "ck_sql_parameter_validation_rule", bad, "NULL, NULL)", "NULL, " + bad + ")"));
    }
    return all.stream().map(Arguments::of);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("constraintRefusals")
  void aNamedCheckRefusesWhatItNames(Refusal refusal) throws SQLException {
    assertRefused(refusal);
  }

  /** 검사한 이름이 스크립트의 CHECK 전부다: CHECK 를 더하거나 빼면 이 테스트를 고쳐야 한다. */
  @Test
  void everyNamedCheckIsCoveredAbove() throws SQLException {
    List<String> covered =
        constraintRefusals()
            .map(arguments -> ((Refusal) arguments.get()[0]).message().replaceAll(".*: ", ""))
            .distinct()
            .sorted()
            .toList();
    List<String> named = new ArrayList<>();
    for (String table : List.of("sql_definition", "sql_definition_version", "sql_parameter")) {
      Matcher matcher = Pattern.compile("CONSTRAINT (ck_\\w+)").matcher(tableSql(table));
      while (matcher.find()) {
        named.add(matcher.group(1));
      }
    }
    assertThat(named).hasSize(14).containsExactlyInAnyOrderElementsOf(covered);
  }

  /** R8 의 상한과 허용하는 형식의 끝. */
  @Test
  void valuesAtTheLimitsAreAccepted() throws SQLException {
    String id = "9" + "-".repeat(63);
    String code = "z" + "9".repeat(63);
    String[] names = new String[100];
    Arrays.setAll(names, i -> "p" + i);
    save(connection, id, 1, code, "c1", names);
    assertThat(number("SELECT COUNT(*) FROM sql_parameter WHERE definition_id = '" + id + "'"))
        .isEqualTo(100);

    // 상한은 코드 포인트로 센다. 런타임의 상한(UTF-16 문자)은 더 엄격하다.
    String emoji = "😀".repeat(100_000);
    execute(version("d1", 3, "Code", "c1", 1).replace("'SELECT 1'", "'" + emoji + "'"));
    execute(parameter("d1", 3, 1, "a").replace("NULL, NULL)", "'', '{}')"));
    execute(publish("d1", 3, "Code", "c1"));
    assertThat(rows("SELECT sql_content FROM sql_definition_version WHERE version = 3"))
        .containsExactly(List.of(emoji));
    assertConsistent();
  }

  /** rowid 가 없으므로 OR REPLACE 가 부딪히는 키는 트리거가 보는 것뿐이다. */
  @Test
  void theTablesAreStrictAndHaveNoRowid() throws SQLException {
    assertThat(
            rows(
                "SELECT name, strict, wr FROM pragma_table_list WHERE name IN ('sql_definition',"
                    + " 'sql_definition_version', 'sql_parameter') ORDER BY name"))
        .containsExactly(
            List.of("sql_definition", 1, 1),
            List.of("sql_definition_version", 1, 1),
            List.of("sql_parameter", 1, 1));
  }

  /**
   * AC34: 가장 새 마이그레이션까지 적용한 저장소에 트리거가 모두 있다. 테이블을 새로 만들어 옮기는 마이그레이션은 그 테이블의 트리거를 말없이 없앤다. 다시 만들지
   * 않으면 이 시험이 실패한다.
   */
  @Test
  void everyTriggerIsThereAfterTheNewestMigration() throws SQLException {
    assertThat(
            rows("SELECT tbl_name || ': ' || name FROM sqlite_master WHERE type = 'trigger'")
                .stream()
                .map(row -> row.get(0)))
        .containsExactlyInAnyOrder(
            "sql_definition: tr_sql_definition_insert",
            "sql_definition: tr_sql_definition_update",
            "sql_definition_version: tr_sql_definition_version_insert",
            "sql_definition_version: tr_sql_definition_version_update",
            "sql_definition_version: tr_sql_definition_version_delete",
            "sql_parameter: tr_sql_parameter_insert",
            "sql_parameter: tr_sql_parameter_update",
            "sql_parameter: tr_sql_parameter_delete",
            "database_connection: tr_database_connection_insert",
            "database_connection: tr_database_connection_type",
            "database_connection: tr_database_connection_id",
            "database_connection: tr_database_connection_delete");
  }

  /** 연결을 지우거나 고칠 때의 검사는 모든 정의를 훑지 않는다. */
  @Test
  void definitionsAreFoundByTheirConnectionThroughTheIndex() throws SQLException {
    assertThat(
            rows("EXPLAIN QUERY PLAN SELECT 1 FROM sql_definition d WHERE d.connection_id = 'c1'"))
        .singleElement()
        .satisfies(
            step -> assertThat((String) step.get(3)).contains("ix_sql_definition_connection"));
  }

  /** 비어 있을 수 있는 열은 넷뿐이다. */
  @Test
  void onlyTheOptionalTextsMayBeNull() throws SQLException {
    Map<String, List<Object>> nullable = new TreeMap<>();
    for (String table : List.of("sql_definition", "sql_definition_version", "sql_parameter")) {
      nullable.put(
          table,
          rows("SELECT name FROM pragma_table_info('" + table + "') WHERE \"notnull\" = 0").stream()
              .map(row -> row.get(0))
              .toList());
    }
    assertThat(nullable)
        .isEqualTo(
            Map.of(
                "sql_definition", List.of(),
                "sql_definition_version", List.of("description"),
                "sql_parameter", List.of("default_value", "description", "validation_rule")));
  }

  /** 트리거가 없어도 고유 인덱스가 대소문자만 다른 코드를 막는다 (보통의 INSERT 와 UPDATE). */
  @Test
  void theUniqueIndexRefusesATakenCodeOnItsOwn() throws SQLException {
    String unique = "UNIQUE constraint failed: sql_definition.sql_code";
    assertRefused(
        refused(
            "INSERT",
            unique,
            "DROP TRIGGER tr_sql_definition_insert",
            definition("d3", "cODE", "c1")));
    assertRefused(
        refused(
            "UPDATE",
            unique,
            "DROP TRIGGER tr_sql_definition_update",
            "UPDATE sql_definition SET sql_code = 'oTHER' WHERE definition_id = 'd1'"));
  }

  /** 스크립트의 목록과 Java 의 열거형이 같다. 열거형에 값을 더하면 새 마이그레이션이 필요하다. */
  @Test
  void theTypeListsAreTheJavaEnums() throws SQLException {
    assertThat(listIn("sql_definition_version", "database_type"))
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(DatabaseType.values()).map(Enum::name).toList())
        .isEqualTo(listIn("database_connection", "database_type"));
    assertThat(listIn("sql_parameter", "data_type"))
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(ParameterDataType.values()).map(Enum::name).toList());
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void everyDatabaseTypeCanBeStored(DatabaseType type) throws SQLException {
    execute(connection("c3", type.name()));
    inTransaction(
        definition("d3", "Third", "c3"),
        version("d3", 1, "Third", "c3", 0).replace("POSTGRESQL", type.name()),
        publish("d3", 1, "Third", "c3"));
    assertThat(rows("SELECT database_type FROM sql_definition_version WHERE definition_id = 'd3'"))
        .containsExactly(List.of(type.name()));
  }

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void everyDataTypeCanBeStored(ParameterDataType type) throws SQLException {
    inTransaction(
        version("d1", 3, "Code", "c1", 1),
        parameter("d1", 3, 1, "a").replace("STRING", type.name()),
        publish("d1", 3, "Code", "c1"));
    assertThat(rows("SELECT data_type FROM sql_parameter WHERE version = 3"))
        .containsExactly(List.of(type.name()));
  }

  // ---- 되는 길 ----

  @Test
  void aDefinitionIsCreatedAndEverySaveAddsOneVersion() throws SQLException {
    List<List<Object>> d1 = rows("SELECT * FROM sql_definition_version WHERE definition_id = 'd1'");

    execute(connection("c3", "POSTGRESQL"));
    save(connection, "d3", 1, "Third", "c1", "a", "A");
    // 코드의 대소문자, 연결, 파라미터를 함께 바꾼다.
    save(connection, "d3", 2, "THIRD", "c3");
    // 아무것도 바꾸지 않은 저장도 버전이 된다.
    save(connection, "d3", 3, "THIRD", "c3");

    assertThat(rows("SELECT * FROM sql_definition WHERE definition_id = 'd3'"))
        .containsExactly(List.of("d3", "THIRD", "c3", 3, TIME));
    assertThat(
            rows(
                "SELECT version, sql_code, connection_id, parameter_count"
                    + " FROM sql_definition_version WHERE definition_id = 'd3' ORDER BY version"))
        .containsExactly(
            List.of(1, "Third", "c1", 2),
            List.of(2, "THIRD", "c3", 0),
            List.of(3, "THIRD", "c3", 0));
    assertThat(
            rows(
                "SELECT version, position, parameter_name FROM sql_parameter"
                    + " WHERE definition_id = 'd3' ORDER BY version, position"))
        .containsExactly(List.of(1, 1, "a"), List.of(1, 2, "A"));
    assertThat(rows("SELECT * FROM sql_definition_version WHERE definition_id = 'd1'"))
        .isEqualTo(d1);
    assertConsistent();
  }

  /** Q1 「이력도 함께 삭제」: 정의를 지우면 버전과 파라미터도 지워지고 코드를 다시 쓸 수 있다. */
  @Test
  void deletingADefinitionRemovesItsHistoryAndFreesItsCode() throws SQLException {
    execute(version("d1", 3, "Code", "c1", 1));
    execute(parameter("d1", 3, 1, "a"));

    execute("DELETE FROM sql_definition WHERE definition_id = 'd1'");

    assertThat(rows("SELECT definition_id FROM sql_definition")).containsExactly(List.of("d2"));
    assertThat(versionsOf("d1")).isEmpty();
    assertThat(versionsOf("d2")).containsExactly(1L);
    assertThat(number("SELECT COUNT(*) FROM sql_parameter")).isZero();
    assertConsistent();

    save(connection, "d3", 1, "CODE", "c1", "a");
    assertThat(versionsOf("d3")).containsExactly(1L);
    // 지운 ID 도 다시 1 부터다.
    save(connection, "d1", 1, "New", "c1");
    assertThat(versionsOf("d1")).containsExactly(1L);
    assertConsistent();
  }

  /** 종류가 다른 연결로도 옮길 수 있다: 그 종류로 검사한 버전이면 된다. */
  @Test
  void aDefinitionCanMoveToAConnectionOfAnotherTypeWithAVersionInspectedForThatType()
      throws SQLException {
    inTransaction(
        version("d1", 3, "Code", "c2", 0).replace("'POSTGRESQL'", "'MARIADB'"),
        publish("d1", 3, "Code", "c2"));
    assertThat(rows("SELECT connection_id FROM sql_definition WHERE definition_id = 'd1'"))
        .containsExactly(List.of("c2"));
    assertConsistent();
  }

  /** 지금 버전의 연결만 쓰이는 연결이다. */
  @Test
  void aConnectionThatNoCurrentVersionUsesCanChangeItsTypeAndBeDeleted() throws SQLException {
    execute("UPDATE database_connection SET database_type = 'ORACLE' WHERE connection_id = 'c2'");
    execute("DELETE FROM database_connection WHERE connection_id = 'c2'");

    execute(connection("c3", "POSTGRESQL"));
    save(connection, "d1", 3, "Code", "c3");
    save(connection, "d2", 2, "Other", "c3");
    execute("UPDATE database_connection SET database_type = 'MARIADB' WHERE connection_id = 'c1'");
    execute("DELETE FROM database_connection WHERE connection_id = 'c1'");

    assertThat(rows("SELECT connection_id FROM database_connection"))
        .containsExactly(List.of("c3"));
    assertThat(rows("SELECT DISTINCT connection_id FROM sql_definition_version ORDER BY 1"))
        .as("지난 버전에는 연결의 ID 가 글로 남는다")
        .containsExactly(List.of("c1"), List.of("c3"));
    execute("DELETE FROM sql_definition");
    execute("DELETE FROM database_connection");
    assertConsistent();
  }

  /** 연결을 고치는 런타임의 UPDATE 는 모든 열을 쓴다. 종류가 같으면 쓰이는 연결도 고칠 수 있다. */
  @Test
  void aUsedConnectionCanChangeEverythingButItsType() throws SQLException {
    execute(
        "UPDATE database_connection SET database_type = 'POSTGRESQL', host = 'other', enabled = 0,"
            + " row_version = row_version + 1 WHERE connection_id = 'c1'");
    assertThat(
            rows(
                "SELECT database_type, host, enabled, row_version FROM database_connection"
                    + " WHERE connection_id = 'c1'"))
        .containsExactly(List.of("POSTGRESQL", "other", 0, 2));
  }

  /** D-P206b-1: 손으로 넣고 공개하지 않은 버전은 다음 저장을 막지만 지울 수 있다. 공개한 버전은 그동안에도 지울 수 없다. */
  @Test
  void aVersionThatWasNeverPublishedBlocksTheNextSaveUntilItIsDeleted() throws SQLException {
    execute(version("d1", 3, "Code", "c1", 2));
    execute(parameter("d1", 3, 1, "a"));
    execute(parameter("d1", 3, 2, "b"));
    String unique = "UNIQUE constraint failed: sql_definition_version";
    assertRefused(refused("다음 저장", unique, version("d1", 3, "Code", "c1", 0)));
    for (int published : new int[] {1, 2}) {
      String where = " WHERE definition_id = 'd1' AND version = " + published;
      assertRefused(refused("버전", VERSION_DELETE, "DELETE FROM sql_definition_version" + where));
      assertRefused(refused("파라미터", PARAMETER_DELETE, "DELETE FROM sql_parameter" + where));
    }

    execute("DELETE FROM sql_parameter WHERE version = 3 AND position = 2");
    execute("DELETE FROM sql_definition_version WHERE definition_id = 'd1' AND version = 3");

    assertThat(versionsOf("d1")).containsExactly(1L, 2L);
    assertThat(number("SELECT COUNT(*) FROM sql_parameter WHERE version = 3")).isZero();
    save(connection, "d1", 3, "Code", "c1", "a");
    assertThat(versionsOf("d1")).containsExactly(1L, 2L, 3L);
    assertRefused(
        refused("공개한 뒤", VERSION_DELETE, "DELETE FROM sql_definition_version WHERE version = 3"));
    assertConsistent();
  }

  /** autocommit 에서는 공개하지 않은 새 정의가 문장이 끝날 때 거부된다. */
  @Test
  void aNewDefinitionAloneIsRefusedInAutocommitToo() throws SQLException {
    List<List<Object>> before = state();
    assertThatThrownBy(() -> execute(definition("d3", "Third", "c1")))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining(FOREIGN_KEY);
    assertThat(state()).isEqualTo(before);
    save(connection, "d3", 1, "Third", "c1");
    assertConsistent();
  }

  // ---- 도우미 ----

  private void assertRefused(Refusal refusal) throws SQLException {
    assertRefused(ForeignKeys.ON, false, refusal);
  }

  /**
   * 마지막 문장(또는 커밋)이 거부되는지, 거부된 문장이 그 앞의 상태를 바꾸지 않았는지, 되돌린 뒤에 처음 상태인지 본다. 되돌리기만 보면 거부된 문장이 남긴 것을 놓친다.
   */
  private void assertRefused(ForeignKeys keys, boolean recursiveTriggers, Refusal refusal)
      throws SQLException {
    String message = refusal.message(recursiveTriggers);
    boolean atCommit =
        refusal.atCommit() || (keys == ForeignKeys.DEFERRED && message.equals(FOREIGN_KEY));
    List<List<Object>> before = state();
    begin(keys);
    int accepted = refusal.sql().size() - (atCommit ? 0 : 1);
    for (String sql : refusal.sql().subList(0, accepted)) {
      execute(sql);
    }
    beforeTheLastStep(keys);
    List<List<Object>> beforeTheLast = state();
    assertThatThrownBy(
            () -> {
              if (atCommit) {
                connection.commit();
              } else {
                execute(refusal.sql().get(accepted));
              }
            })
        .as(refusal.name())
        .isInstanceOf(SQLException.class)
        .hasMessageContaining(message);
    assertThat(state()).as("거부된 문장은 아무것도 바꾸지 않는다: %s", refusal).isEqualTo(beforeTheLast);
    connection.rollback();
    connection.setAutoCommit(true);
    assertThat(state()).as("되돌린 뒤: %s", refusal).isEqualTo(before);
  }

  /** 그 설정으로 트랜잭션을 시작한다. defer_foreign_keys 는 트랜잭션이 끝나면 SQLite 가 끈다. */
  private void begin(ForeignKeys keys) throws SQLException {
    execute("PRAGMA foreign_keys = " + (keys == ForeignKeys.OFF ? "OFF" : "ON"));
    connection.setAutoCommit(false);
    if (keys == ForeignKeys.DEFERRED || keys == ForeignKeys.DISCARDED) {
      execute("PRAGMA defer_foreign_keys = ON");
    }
    assertThat(number("PRAGMA foreign_keys")).isEqualTo(keys == ForeignKeys.OFF ? 0 : 1);
  }

  private void beforeTheLastStep(ForeignKeys keys) throws SQLException {
    if (keys == ForeignKeys.DISCARDED) {
      execute("PRAGMA defer_foreign_keys = OFF");
    }
  }

  /** 지금 버전을 검사한 종류가 연결의 종류와 다른 정의. 언제나 없어야 한다. */
  private List<List<Object>> mismatches() throws SQLException {
    return rows(
        "SELECT d.definition_id, v.database_type, c.database_type FROM sql_definition d"
            + " JOIN sql_definition_version v"
            + " ON v.definition_id = d.definition_id AND v.version = d.current_version"
            + " JOIN database_connection c ON c.connection_id = d.connection_id"
            + " WHERE v.database_type IS NOT c.database_type");
  }

  private List<List<Object>> usedConnections() throws SQLException {
    return rows(
        "SELECT DISTINCT c.connection_id FROM database_connection c"
            + " JOIN sql_definition d ON d.connection_id = c.connection_id ORDER BY 1");
  }

  private void assertConsistent() throws SQLException {
    assertThat(rows("PRAGMA foreign_key_check")).isEmpty();
    assertThat(rows("PRAGMA integrity_check")).containsExactly(List.of("ok"));
  }

  /** 네 테이블의 모든 행과 열. */
  private List<List<Object>> state() throws SQLException {
    List<List<Object>> state = new ArrayList<>();
    for (String table :
        List.of(
            "database_connection", "sql_definition", "sql_definition_version", "sql_parameter")) {
      state.add(List.of(table));
      state.addAll(rows("SELECT * FROM " + table + " ORDER BY 1, 2, 3"));
    }
    return state;
  }

  private List<Long> versionsOf(String id) throws SQLException {
    return rows(
            "SELECT version FROM sql_definition_version WHERE definition_id = '"
                + id
                + "' ORDER BY version")
        .stream()
        .map(row -> ((Number) row.get(0)).longValue())
        .toList();
  }

  private String tableSql(String table) throws SQLException {
    return (String)
        rows("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = '" + table + "'")
            .get(0)
            .get(0);
  }

  /** 테이블의 CHECK (열 IN ('A', 'B')) 의 값들. */
  private List<String> listIn(String table, String column) throws SQLException {
    Matcher matcher =
        Pattern.compile("CHECK \\(" + column + " IN \\('([^)]*)'\\)\\)").matcher(tableSql(table));
    assertThat(matcher.find()).as("%s.%s 의 목록", table, column).isTrue();
    return List.of(matcher.group(1).split("', '"));
  }

  private long number(String sql) throws SQLException {
    return ((Number) rows(sql).get(0).get(0)).longValue();
  }

  private List<List<Object>> rows(String sql) throws SQLException {
    List<List<Object>> rows = new ArrayList<>();
    try (Statement statement = connection.createStatement();
        ResultSet rs = statement.executeQuery(sql)) {
      int columns = rs.getMetaData().getColumnCount();
      while (rs.next()) {
        List<Object> row = new ArrayList<>();
        for (int i = 1; i <= columns; i++) {
          row.add(rs.getObject(i));
        }
        rows.add(row);
      }
    }
    return rows;
  }

  private void execute(String sql) throws SQLException {
    execute(connection, sql);
  }

  private static void execute(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private void inTransaction(String... sql) throws SQLException {
    inTransaction(connection, List.of(sql));
  }

  private static void inTransaction(Connection connection, List<String> sql) throws SQLException {
    connection.setAutoCommit(false);
    for (String statement : sql) {
      execute(connection, statement);
    }
    connection.commit();
    connection.setAutoCommit(true);
  }

  /** 저장 하나: 버전 1 이면 정의를 먼저 넣고, 버전, 파라미터, 공개의 순서로 쓴다. */
  private static void save(
      Connection connection,
      String id,
      int version,
      String code,
      String connectionId,
      String... parameterNames)
      throws SQLException {
    List<String> sql = new ArrayList<>();
    if (version == 1) {
      sql.add(definition(id, code, connectionId));
    }
    sql.add(version(id, version, code, connectionId, parameterNames.length));
    for (int i = 0; i < parameterNames.length; i++) {
      sql.add(parameter(id, version, i + 1, parameterNames[i]));
    }
    sql.add(publish(id, version, code, connectionId));
    inTransaction(connection, sql);
  }

  private static String connection(String id, String type) {
    return "INSERT INTO database_connection (connection_id, connection_name, name_key,"
        + " database_type, host, port, database_name, username, encrypted_password,"
        + " connect_timeout_millis, max_pool_size, enabled, row_version, created_at, updated_at)"
        + " VALUES ('%s', 'Name-%s', 'name-%s', '%s', 'h', 5432, 'd', 'u', 'qh1.k1.abc', 5000, 5,"
            .formatted(id, id, id, type)
        + " 1, 1, '%s', '%s')".formatted(TIME, TIME);
  }

  private static String definition(String id, String code, String connectionId) {
    return "INSERT INTO sql_definition (definition_id, sql_code, connection_id, current_version,"
        + " created_at) VALUES ('%s', '%s', '%s', 0, '%s')".formatted(id, code, connectionId, TIME);
  }

  private static String version(
      String id, int version, String code, String connectionId, int parameters) {
    return "INSERT INTO sql_definition_version (%s) VALUES ('%s', %d, '%s', 'name', '%s',"
            .formatted(VERSION_COLUMNS, id, version, code, connectionId)
        + " 'POSTGRESQL', 1, %d, '%s', 'SELECT 1')".formatted(parameters, TIME);
  }

  private static String parameter(String id, int version, int position, String name) {
    return "INSERT INTO sql_parameter (%s) VALUES ('%s', %d, %d, '%s', 'STRING', 1, 0, NULL, NULL)"
        .formatted(PARAMETER_COLUMNS, id, version, position, name);
  }

  private static String publish(String id, int version, String code, String connectionId) {
    return "UPDATE sql_definition SET current_version = %d, sql_code = '%s', connection_id = '%s'"
            .formatted(version, code, connectionId)
        + " WHERE definition_id = '%s'".formatted(id);
  }

  private static String orReplace(String insert) {
    return insert.replace("INSERT INTO", "INSERT OR REPLACE INTO");
  }

  /** 영문자 length 자의 SQL 문자열 리터럴. */
  private static String text(int length) {
    return "'" + "a".repeat(length) + "'";
  }

  private static Refusal refused(String name, String message, String... sql) {
    return new Refusal(name, message, message, false, List.of(sql));
  }

  private static Refusal refusedAtCommit(String name, String... sql) {
    return new Refusal(name, FOREIGN_KEY, FOREIGN_KEY, true, List.of(sql));
  }

  /** 쓰이는 연결 c1 의 행을 밀어내는 문장. 보통은 외래 키만 막고, recursive_triggers 를 켜면 DELETE 트리거가 막는다. */
  private static Refusal losing(String name, String sql) {
    return new Refusal(name, FOREIGN_KEY, CONNECTION_DELETE, false, List.of(sql));
  }

  /** 여러 문장으로 된 길. 어느 문장이 거부되는지는 설정에 따라 다르다. */
  private static Refusal way(String name, String message, String... sql) {
    return refused(name, message, sql);
  }

  private static Refusal check(String constraint, String value, String... sql) {
    String shown = value.length() > 40 ? "글자 " + (value.length() - 2) + " 개" : value;
    return refused(constraint + ": " + shown, "CHECK constraint failed: " + constraint, sql);
  }

  private static Refusal parameterCheck(String constraint, String value, String from, String to) {
    return check(
        constraint,
        value,
        version("d1", 3, "Code", "c1", 1),
        parameter("d1", 3, 1, "a").replace(from, to));
  }
}
