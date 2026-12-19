package com.queryhub.domain.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P2-03 AC10 (F9): 읽기와 바꾸기의 결과, 그 부품의 toString, 모든 예외 메시지에 SQL 의 글이 없다. SQL 의 문자열, 주석, 본문, 매개변수 이름에
 * 같은 표지 글을 넣고 어디에도 나오지 않는지 본다.
 */
class NamedParameterNoSqlTextTest {

  /** 어디에도 나오면 안 되는 표지 글. 매개변수 이름으로도 쓸 수 있는 글자로 만든다. */
  private static final String SENTINEL = "SENTINEL_sql_7f3e";

  private static final String SQL =
      "SELECT '"
          + SENTINEL
          + "' AS "
          + SENTINEL
          + "_col /* "
          + SENTINEL
          + " */ FROM "
          + SENTINEL
          + "_table WHERE id IN (:"
          + SENTINEL
          + ") AND b = :b -- "
          + SENTINEL
          + "\n";

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void theParseAndRewriteResultsDoNotShowTheSql(DatabaseType type) {
    NamedParameterSql parsed = NamedParameterSql.parse(type, SQL);
    JdbcSql jdbc = parsed.toJdbc(Map.of(SENTINEL, 3));

    assertThat(parsed.occurrences()).hasSize(2);
    assertThat(jdbc.bindSlots()).hasSize(4);
    List<Object> shown = new ArrayList<>();
    shown.add(parsed);
    shown.add(parsed.occurrences());
    shown.addAll(parsed.occurrences());
    shown.add(parsed.findings());
    shown.add(jdbc);
    shown.add(jdbc.bindSlots());
    shown.addAll(jdbc.bindSlots());
    for (Object value : shown) {
      assertThat(String.valueOf(value)).doesNotContainIgnoringCase(SENTINEL);
    }
    assertThat(parsed.toString()).contains("sqlLength=" + SQL.length());
    assertThat(jdbc.toString()).contains("bindCount=4");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void findingsAndRewriteRefusalsDoNotShowTheSql(DatabaseType type) {
    List<String> withFindings =
        List.of(
            "SELECT '" + SENTINEL + " :a",
            "SELECT \"" + SENTINEL + " :a",
            "SELECT /* " + SENTINEL + " :a",
            "SELECT " + SENTINEL + " FROM t WHERE a = ? AND b = :" + SENTINEL + "$",
            "SELECT " + SENTINEL + " FROM t WHERE a = :1 AND b = :" + SENTINEL + "x".repeat(64));
    for (String sql : withFindings) {
      NamedParameterSql parsed = NamedParameterSql.parse(type, sql);

      assertThat(parsed.hasFindings()).as(sql).isTrue();
      assertThat(parsed.toString()).doesNotContainIgnoringCase(SENTINEL);
      assertThat(String.valueOf(parsed.findings())).doesNotContainIgnoringCase(SENTINEL);
      assertNoSentinelIn(parsed::toJdbc);
      assertNoSentinelIn(() -> parsed.toJdbc(Map.of(SENTINEL, 2)));
    }
  }

  @Test
  void dialectSpecificLexicalErrorsDoNotShowTheSql() {
    Map<DatabaseType, String> unterminated =
        Map.of(
            DatabaseType.POSTGRESQL, "SELECT $tag$ " + SENTINEL + " :a",
            DatabaseType.ORACLE, "SELECT q'[ " + SENTINEL + " :a",
            DatabaseType.MSSQL, "SELECT [" + SENTINEL + " :a",
            DatabaseType.MARIADB, "SELECT `" + SENTINEL + " /*! " + SENTINEL + " */");
    unterminated.forEach(
        (type, sql) -> {
          NamedParameterSql parsed = NamedParameterSql.parse(type, sql);

          assertThat(parsed.hasLexicalErrors()).as(sql).isTrue();
          assertThat(parsed.toString()).doesNotContainIgnoringCase(SENTINEL);
          assertThat(String.valueOf(parsed.findings())).doesNotContainIgnoringCase(SENTINEL);
          assertNoSentinelIn(parsed::toJdbc);
        });
    assertNoSentinelIn(
        () -> NamedParameterSql.parse(DatabaseType.ORACLE, "SELECT q' " + SENTINEL).toJdbc());
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void everyRewriteRefusalHasAMessageWithoutTheSqlOrNames(DatabaseType type) {
    NamedParameterSql parsed = NamedParameterSql.parse(type, SQL);
    NamedParameterSql notSole =
        NamedParameterSql.parse(type, "SELECT 1 FROM t WHERE a = :" + SENTINEL);
    NamedParameterSql manyBinds =
        NamedParameterSql.parse(
            type,
            "SELECT 1 FROM t WHERE a IN (:"
                + SENTINEL
                + ") OR b IN (:"
                + SENTINEL
                + ") OR c = :"
                + SENTINEL
                + "_c");

    assertNoSentinelIn(() -> parsed.toJdbc(Map.of(SENTINEL, 0)));
    assertNoSentinelIn(() -> parsed.toJdbc(Map.of(SENTINEL, 1_001)));
    assertNoSentinelIn(() -> parsed.toJdbc(Map.of(SENTINEL + "_other", 2)));
    assertNoSentinelIn(() -> notSole.toJdbc(Map.of(SENTINEL, 2)));
    assertNoSentinelIn(() -> manyBinds.toJdbc(Map.of(SENTINEL, 1_000)));
    assertNoSentinelIn(() -> new ParameterName(SENTINEL + "-x"));
    assertNoSentinelIn(() -> new ParameterName(SENTINEL + "x".repeat(64)));
    assertNoSentinelIn(() -> NamedParameterSql.parse(type, null));
  }

  /** 예외가 나야 하고, 그 메시지와 toString 에 표지 글이 없어야 한다. */
  private static void assertNoSentinelIn(ThrowingCallable call) {
    Throwable thrown = catchThrowable(call);

    assertThat(thrown).isNotNull();
    assertThat(String.valueOf(thrown.getMessage())).doesNotContainIgnoringCase(SENTINEL);
    assertThat(thrown.toString()).doesNotContainIgnoringCase(SENTINEL);
  }
}
