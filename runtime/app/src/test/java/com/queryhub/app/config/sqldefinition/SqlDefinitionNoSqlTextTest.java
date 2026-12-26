package com.queryhub.app.config.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinition;
import com.queryhub.domain.sqldefinition.SqlDefinitionException;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggerConfiguration;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * P2-06b AC19: 사용자가 SQL 정의에 쓴 글은 로그에도, 예외에도, toString 에도 없다. 앱의 빈과 실제 저장소로 모든 작업과 모든 실패({@link
 * Kind} 전부)를 루트까지 TRACE 로 켜고 돌린다.
 *
 * <p>글이란 SQL, 기본값, 패턴, 경계, 허용 값, 설명, 이름만이 아니라 코드와 파라미터의 이름도 말한다: 사용자가 쓴 것은 무엇이든 넣지 않는다. 나와도 되는 것은
 * ID, 버전, 필드의 이름, 파라미터의 자리와 수, 실패의 분류다. 실패한 파라미터의 이름은 메시지가 아니라 예외의 메서드로만 얻는다.
 */
@ExtendWith(OutputCaptureExtension.class)
class SqlDefinitionNoSqlTextTest {

  /** 글로 된 표지의 앞부분. 표지마다 자리의 이름이 뒤에 붙는다. */
  private static final String MARK = "QhMark";

  private static final String CODE = MARK + "Code";
  private static final String NAME = MARK + "Name";
  private static final String DESCRIPTION = MARK + "Description";
  private static final String SQL = MARK + "Sql";
  private static final String PARAMETER = MARK + "Parameter";
  private static final String PARAMETER_DESCRIPTION = MARK + "Explained";
  private static final String DEFAULT = MARK + "Default";
  private static final String PATTERN = MARK + "Pattern";
  private static final String ALLOWED = MARK + "Allowed";

  /** 경계의 표지. 숫자여야 해서 앞부분이 없다. */
  private static final String BOUND = "918273645546372";

  private static final List<String> MARKERS =
      List.of(
          CODE,
          NAME,
          DESCRIPTION,
          SQL,
          PARAMETER,
          PARAMETER_DESCRIPTION,
          DEFAULT,
          PATTERN,
          ALLOWED,
          BOUND);

  private static final List<String> TRACE_LOGGERS =
      List.of(
          LoggingSystem.ROOT_LOGGER_NAME,
          "com.queryhub",
          "org.springframework",
          "org.springframework.jdbc",
          "org.springframework.jdbc.core");

  private static final String BIND_VALUE_LOGGER =
      "org.springframework.jdbc.core.StatementCreatorUtils";

  @TempDir static Path tmp;

  private static DefinitionRuntime app;

  /** 화면이나 로그에 나올 수 있는 모든 것: 결과와 예외의 toString, 메시지, 원인까지의 스택 추적. */
  private final List<String> shown = new ArrayList<>();

  private final Set<Kind> kinds = EnumSet.noneOf(Kind.class);

  @BeforeAll
  static void start() throws Exception {
    app = new DefinitionRuntime(tmp.resolve("data"));
  }

  @AfterAll
  static void stop() {
    if (app != null) {
      app.close();
    }
  }

  @Test
  @Timeout(120)
  void noTextOfADefinitionReachesTheLogsTheExceptionsOrToString(CapturedOutput output)
      throws Exception {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    Map<String, LogLevel> previous = setLevels(TRACE_LOGGERS);
    try {
      SqlDefinitionId id = everyOperation(connection.value());
      everyRefusal(id, connection.value());
      everyStoreFailure(id, connection);
    } finally {
      restore(previous);
    }

    assertThat(kinds).as("이 시험이 낸 실패의 분류").containsExactlyInAnyOrder(Kind.values());
    String all = output.getAll();
    assertThat(all)
        .as("Spring JDBC, 트랜잭션, SQLite 드라이버의 TRACE 가 켜져 있었다")
        .contains(
            "Executing prepared SQL statement [INSERT INTO sql_definition_version",
            "o.s.jdbc.support.JdbcTransactionManager",
            "org.sqlite.core.NativeDB")
        .contains("SQL 정의 작업이 실패했다");
    assertNoMarker("출력", all);
    assertThat(shown).hasSizeGreaterThan(60).allSatisfy(text -> assertNoMarker("보이는 글", text));
  }

  /** 대조: 묶는 값의 로거 하나를 TRACE 로 낮추면 같은 저장이 표지를 모두 남긴다. 위의 시험은 그 로거의 고정이 없어지면 실패한다. */
  @Test
  void everyMarkerIsLoggedWhenTheBindValueLoggerItselfIsSetToTrace(CapturedOutput output) {
    ConnectionId connection = app.connection(DatabaseType.POSTGRESQL);
    Map<String, LogLevel> previous = setLevels(List.of(BIND_VALUE_LOGGER));
    try {
      SqlDefinition saved = app.definitions.create(marked("Control", connection.value()));
      app.definitions.delete(saved.id(), 1);
    } finally {
      restore(previous);
    }
    assertThat(output.getAll()).contains(MARKERS);
    assertThat(previous.get(BIND_VALUE_LOGGER)).as("application.yml 의 고정").isEqualTo(LogLevel.WARN);
  }

  // ---- 작업 ----

  private SqlDefinitionId everyOperation(String connection) {
    SqlDefinitionInput input = marked("", connection);
    show(input, input.parameters(), input.parameters().get(0).validationRule());
    SqlDefinition created = app.definitions.create(input);
    SqlDefinitionId id = created.id();
    show(created, created.content(), created.content().code(), created.content().parameters());
    show(created.content().parameters().get(0).validationRule());
    show(app.definitions.update(id, 1, input));
    show(app.definitions.get(id), app.definitions.version(id, 1));
    show(app.definitions.list(), app.definitions.versions(id));
    return id;
  }

  private void everyRefusal(SqlDefinitionId id, String connection) {
    for (String sql :
        List.of(
            "SELECT 1; DELETE FROM " + SQL,
            "DELETE FROM " + SQL,
            "SELECT a INTO " + SQL + " FROM t",
            "SELECT a FROM " + SQL + " FOR UPDATE",
            "SELECT pg_sleep(1) FROM " + SQL,
            "SELECT a FROM " + SQL + " WHERE b = ?",
            "SELECT '" + SQL,
            "SELECT FROM WHERE " + SQL + " ((")) {
      SqlDefinitionInput refused =
          new SqlDefinitionInput(CODE + "2", NAME, DESCRIPTION, connection, sql, true, List.of());
      refuse(Kind.SQL_REJECTED, () -> app.definitions.create(refused));
      refuse(Kind.SQL_REJECTED, () -> app.definitions.update(id, 2, refused));
    }

    String select = "SELECT '" + SQL + "', :" + PARAMETER;
    refuse(Kind.PARAMETER_MISMATCH, definition(CODE + "2", NAME, connection, select, null));
    refuse(
        Kind.PARAMETER_MISMATCH,
        definition(CODE + "2", NAME, connection, "SELECT '" + SQL + "'", text(null, null)));

    refuse(Kind.INVALID_DEFINITION, definition("1" + CODE, NAME, connection, select, null));
    refuse(Kind.INVALID_DEFINITION, definition(CODE, NAME.repeat(100), connection, select, null));
    refuse(Kind.INVALID_DEFINITION, definition(CODE, NAME, SQL + "!", select, null));
    refuse(
        Kind.INVALID_DEFINITION, definition(CODE + "2", NAME, MARK, select, text(DEFAULT, null)));
    refuse(Kind.INVALID_DEFINITION, definition(CODE, NAME, connection, SQL + '\0', null));

    refuse(
        Kind.INVALID_PARAMETER_DEFINITION,
        definition(CODE, NAME, connection, select, text(DEFAULT + '\0', null)));
    refuse(
        Kind.INVALID_PARAMETER_DEFINITION,
        definition(CODE, NAME, connection, select, text(DEFAULT, List.of(ALLOWED))));
    refuse(
        Kind.INVALID_PARAMETER_DEFINITION,
        definition(
            CODE,
            NAME,
            connection,
            select,
            parameter("STRING", null, new Rule(null, null, "(" + PATTERN, null, null, null))));
    refuse(
        Kind.INVALID_PARAMETER_DEFINITION,
        definition(
            CODE,
            NAME,
            connection,
            select,
            parameter("LONG", null, new Rule(null, null, null, BOUND, "1", null))));
    refuse(
        Kind.INVALID_PARAMETER_DEFINITION,
        definition(CODE, NAME, connection, select, parameter(DEFAULT, null, null)));

    refuse(
        Kind.CODE_TAKEN,
        () -> app.definitions.create(marked("", connection, CODE.toUpperCase(Locale.ROOT))));
    refuse(Kind.VERSION_CONFLICT, () -> app.definitions.update(id, 1, marked("", connection)));
    refuse(Kind.VERSION_CONFLICT, () -> app.definitions.delete(id, 1));
    refuse(Kind.NOT_FOUND, () -> app.definitions.version(id, 99));
    refuse(Kind.NOT_FOUND, () -> app.definitions.get(new SqlDefinitionId("none")));
  }

  private void everyStoreFailure(SqlDefinitionId id, ConnectionId connection) throws Exception {
    // 정의가 쓰는 연결의 삭제와 종류 변경
    connectionRefused(
        ConnectionCatalogException.Kind.CONNECTION_IN_USE,
        () -> app.connections.delete(connection));
    connectionRefused(
        ConnectionCatalogException.Kind.CONNECTION_IN_USE,
        () -> app.changeType(connection, 1, DatabaseType.ORACLE));

    // 손으로 넣고 공개하지 않은 다음 버전: 기본 키가 막아서 STORE_FAILED 이고 저장소가 경고를 남긴다.
    try (Connection tool = app.tool();
        Statement statement = tool.createStatement()) {
      statement.execute(
          "INSERT INTO sql_definition_version SELECT definition_id, 3, sql_code, sql_name,"
              + " description, connection_id, database_type, enabled, 0, saved_at, sql_content"
              + " FROM sql_definition_version WHERE version = 2 AND definition_id = '"
              + id
              + "'");
      refuse(
          Kind.STORE_FAILED, () -> app.definitions.update(id, 2, marked("", connection.value())));
      statement.execute(
          "DELETE FROM sql_definition_version WHERE version = 3 AND definition_id = '" + id + "'");

      // 다른 도구가 쓰기 잠금을 대기 시간(5 초)보다 오래 쥔다.
      statement.execute("BEGIN IMMEDIATE");
      refuse(Kind.STORE_BUSY, () -> app.definitions.update(id, 2, marked("", connection.value())));
      statement.execute("ROLLBACK");
    }

    // 밖에서 망가뜨린 행: 읽기, 목록, 고치기
    int version = 2;
    for (List<String> damage :
        List.of(
            List.of("sql_parameter SET validation_rule", PATTERN),
            List.of("sql_parameter SET validation_rule", "{\"" + PATTERN + "\":1}"),
            List.of("sql_parameter SET data_type", DEFAULT),
            List.of("sql_definition_version SET sql_content", SQL + '\0'),
            List.of("sql_definition_version SET sql_code", "1" + CODE),
            List.of("sql_definition_version SET sql_name", NAME + '\0'),
            List.of("sql_definition_version SET saved_at", NAME))) {
      app.damage(
          "UPDATE " + damage.get(0) + " = ? WHERE version = " + version + " AND definition_id = ?",
          damage.get(1),
          id.value());
      int damaged = version;
      refuse(Kind.STORED_DEFINITION_INVALID, () -> app.definitions.get(id));
      refuse(Kind.STORED_DEFINITION_INVALID, () -> app.definitions.version(id, damaged));
      show(app.definitions.list(), app.definitions.versions(id));
      show(app.definitions.update(id, version, marked("", connection.value())));
      version++;
    }

    // 저장이 읽는 연결의 행도 망가질 수 있다.
    app.damage(
        "UPDATE database_connection SET host = '' WHERE connection_id = '" + connection + "'");
    int last = version;
    connectionRefused(
        ConnectionCatalogException.Kind.STORED_CONNECTION_INVALID,
        () -> app.definitions.update(id, last, marked("", connection.value())));

    app.definitions.delete(id, last);
  }

  // ---- 도우미 ----

  /** 표지가 모든 자리에 하나씩 있는 정의. */
  private static SqlDefinitionInput marked(String suffix, String connection) {
    return marked(suffix, connection, CODE + suffix);
  }

  private static SqlDefinitionInput marked(String suffix, String connection, String code) {
    return new SqlDefinitionInput(
        code,
        NAME,
        DESCRIPTION,
        connection,
        "SELECT '" + SQL + suffix + "' FROM t WHERE a = :" + PARAMETER + " AND b < :bounded",
        true,
        List.of(
            new Parameter(
                PARAMETER,
                "STRING",
                false,
                false,
                DEFAULT,
                PARAMETER_DESCRIPTION,
                new Rule(
                    null,
                    null,
                    PATTERN + "|" + MARK + ".*",
                    null,
                    null,
                    List.of(ALLOWED, DEFAULT))),
            new Parameter(
                "bounded",
                "LONG",
                true,
                false,
                null,
                null,
                new Rule(null, null, null, "-" + BOUND, BOUND, null))));
  }

  private static ThrowingCallable definition(
      String code, String name, String connection, String sql, Parameter parameter) {
    SqlDefinitionInput input =
        new SqlDefinitionInput(
            code,
            name,
            DESCRIPTION,
            connection,
            sql,
            true,
            parameter == null ? List.of() : List.of(parameter));
    return () -> app.definitions.create(input);
  }

  private static Parameter text(String defaultValue, List<String> allowed) {
    return parameter("STRING", defaultValue, new Rule(null, null, null, null, null, allowed));
  }

  private static Parameter parameter(String type, String defaultValue, Rule rule) {
    return new Parameter(PARAMETER, type, false, false, defaultValue, PARAMETER_DESCRIPTION, rule);
  }

  private void refuse(Kind kind, ThrowingCallable call) {
    Throwable failure = catchThrowable(call);
    assertThat(failure)
        .isInstanceOfSatisfying(
            SqlDefinitionException.class,
            refused -> {
              assertThat(refused.kind()).isEqualTo(kind);
              if (refused.mismatch() != null) {
                show(refused.mismatch());
              }
            });
    kinds.add(kind);
    show(failure, failure.getMessage(), stackTrace(failure));
  }

  private void connectionRefused(ConnectionCatalogException.Kind kind, ThrowingCallable call) {
    Throwable failure = catchThrowable(call);
    assertThat(failure)
        .isInstanceOfSatisfying(
            ConnectionCatalogException.class,
            refused -> assertThat(refused.kind()).isEqualTo(kind));
    show(failure, failure.getMessage(), stackTrace(failure));
  }

  private void show(Object... values) {
    for (Object value : values) {
      shown.add(String.valueOf(value));
    }
  }

  private static String stackTrace(Throwable failure) {
    StringWriter text = new StringWriter();
    failure.printStackTrace(new PrintWriter(text));
    return text.toString();
  }

  private static void assertNoMarker(String where, String text) {
    // 글 전체를 실패 메시지에 싣지 않는다: TRACE 출력은 수 MB 다.
    String lower = text.toLowerCase(Locale.ROOT);
    for (String marker : List.of(MARK.toLowerCase(Locale.ROOT), BOUND)) {
      int found = lower.indexOf(marker);
      assertThat(found < 0 ? "" : text.substring(Math.max(0, found - 300), found + 60))
          .as(where)
          .isEmpty();
    }
  }

  private static Map<String, LogLevel> setLevels(List<String> loggers) {
    LoggingSystem logging = app.context.getBean(LoggingSystem.class);
    Map<String, LogLevel> previous = new LinkedHashMap<>();
    for (String logger : loggers) {
      LoggerConfiguration configuration = logging.getLoggerConfiguration(logger);
      previous.put(logger, configuration == null ? null : configuration.getConfiguredLevel());
      logging.setLogLevel(logger, LogLevel.TRACE);
    }
    return previous;
  }

  private static void restore(Map<String, LogLevel> previous) {
    previous.forEach(app.context.getBean(LoggingSystem.class)::setLogLevel);
  }
}
