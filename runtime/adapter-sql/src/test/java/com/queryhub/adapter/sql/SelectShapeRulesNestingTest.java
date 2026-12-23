package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlRejectionReason;
import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * R9 의 구조 규칙(잠금 절, INTO, 데이터를 바꾸는 CTE)이 문장 안의 모든 SELECT 에 닿는다: 선택 목록, FROM, JOIN, WHERE, HAVING,
 * CASE, 함수 인자, 집합 연산, CTE, 중첩 WITH, LATERAL, APPLY. 그리고 순회가 모르는 노드는 닫힌 쪽으로 실패한다.
 */
class SelectShapeRulesNestingTest {

  /** {@code %s} 자리에 괄호로 싼 SELECT 가 들어간다. */
  private static final List<String> POSITIONS =
      List.of(
          "SELECT %s AS v FROM t",
          "SELECT * FROM %s x",
          "SELECT a FROM t JOIN %s x ON x.a = t.a",
          "SELECT a FROM t JOIN u ON u.a IN %s",
          "SELECT a FROM t WHERE a IN %s",
          "SELECT a FROM t WHERE EXISTS %s",
          "SELECT a FROM t GROUP BY a HAVING max(a) > ALL %s",
          "SELECT CASE WHEN a = 1 THEN %s END AS v FROM t",
          "SELECT coalesce(a, %s) AS v FROM t",
          "SELECT a FROM t ORDER BY %s",
          "SELECT a FROM t UNION ALL SELECT a FROM %s x",
          "WITH c AS (SELECT * FROM %s x) SELECT * FROM c",
          "WITH c AS (WITH d AS (SELECT * FROM %s x) SELECT * FROM d) SELECT * FROM c",
          "SELECT * FROM (SELECT * FROM (SELECT * FROM %s x) y) z");

  static Stream<Arguments> nestedViolations() {
    return Stream.of(
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "(SELECT b FROM u FOR UPDATE)",
            SqlRejectionReason.LOCKING_CLAUSE),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "(SELECT b FROM u FOR SHARE)",
            SqlRejectionReason.LOCKING_CLAUSE),
        Arguments.of(
            DatabaseType.ORACLE,
            "(SELECT b FROM u FOR UPDATE NOWAIT)",
            SqlRejectionReason.LOCKING_CLAUSE),
        Arguments.of(
            DatabaseType.MARIADB,
            "(SELECT b FROM u FOR UPDATE)",
            SqlRejectionReason.LOCKING_CLAUSE),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "(WITH d AS (DELETE FROM u RETURNING b) SELECT b FROM d)",
            SqlRejectionReason.DATA_MODIFYING_CTE),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "(WITH d AS (UPDATE u SET b = 1 RETURNING b) SELECT b FROM d)",
            SqlRejectionReason.DATA_MODIFYING_CTE));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("nestedViolations")
  void aNestedViolationIsFoundInEveryPosition(
      DatabaseType type, String nested, SqlRejectionReason reason) {
    SoftAssertions softly = new SoftAssertions();
    for (String position : POSITIONS) {
      String sql = String.format(Locale.ROOT, position, nested);
      softly
          .assertThat(INSPECTOR.inspect(type, sql))
          .as("%s: %s", type, sql)
          .isEqualTo(SqlInspection.reject(reason));
    }
    softly.assertAll();
  }

  @Test
  void aNestedViolationIsFoundInLateralAndApply() {
    assertThat(
            INSPECTOR.inspect(
                DatabaseType.POSTGRESQL,
                "SELECT * FROM t, LATERAL (SELECT b FROM u WHERE u.a = t.a FOR UPDATE) l"))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.LOCKING_CLAUSE));
    for (String apply : List.of("CROSS APPLY", "OUTER APPLY")) {
      assertThat(
              INSPECTOR.inspect(
                  DatabaseType.MSSQL,
                  "SELECT * FROM t " + apply + " (SELECT b INTO x FROM u WHERE u.a = t.a) l"))
          .as(apply)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.SELECT_INTO));
    }
    assertThat(
            INSPECTOR.inspect(
                DatabaseType.POSTGRESQL, "SELECT a FROM t WHERE a IN (SELECT b INTO x FROM u)"))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.SELECT_INTO));
  }

  @Test
  void theWalkKnowsNoStatementOtherThanTheSelectForms() {
    assertThat(SelectShapeRules.KNOWN_NODES)
        .allSatisfy(node -> assertThat(node.getName()).startsWith("net.sf.jsqlparser."))
        .filteredOn(Statement.class::isAssignableFrom)
        .allSatisfy(node -> assertThat(Select.class).isAssignableFrom(node));
    assertThat(SelectShapeRules.check(DatabaseType.POSTGRESQL, null))
        .isEqualTo(SqlRejectionReason.NOT_SELECT);
  }

  /**
   * review B R1: 구조 규칙의 우선순위는 enum 의 선언 순서가 아니라 따로 적은 목록이다. 여러 이유가 맞는 SQL 에서 앞의 이유를 하나씩 빼면 다음 이유가
   * 나온다.
   */
  @Test
  void theAstPrecedenceIsAnExplicitListAndTheFirstMatchingReasonWins() {
    assertThat(SelectShapeRules.PRECEDENCE)
        .containsExactly(
            SqlRejectionReason.NOT_SELECT,
            SqlRejectionReason.DATA_MODIFYING_CTE,
            SqlRejectionReason.SELECT_INTO,
            SqlRejectionReason.LOCKING_CLAUSE,
            SqlRejectionReason.FORBIDDEN_FUNCTION);
    record Row(DatabaseType type, String sql, SqlRejectionReason reason) {}
    List<Row> chain =
        List.of(
            new Row(
                DatabaseType.POSTGRESQL,
                "WITH d AS (DELETE FROM u RETURNING b) SELECT a COMMENT 'x' FROM d",
                SqlRejectionReason.NOT_SELECT),
            new Row(
                DatabaseType.MARIADB,
                "SELECT sleep(1) INTO OUTFILE '/tmp/x' FROM t PROCEDURE ANALYSE()",
                SqlRejectionReason.NOT_SELECT),
            new Row(
                DatabaseType.POSTGRESQL,
                "WITH d AS (DELETE FROM u RETURNING b) SELECT pg_sleep(1) INTO x FROM d FOR UPDATE",
                SqlRejectionReason.DATA_MODIFYING_CTE),
            new Row(
                DatabaseType.POSTGRESQL,
                "SELECT pg_sleep(1) INTO x FROM t FOR UPDATE",
                SqlRejectionReason.SELECT_INTO),
            new Row(
                DatabaseType.MSSQL,
                "SELECT xp_cmdshell('dir') INTO x FROM t AS y (UPDLOCK)",
                SqlRejectionReason.SELECT_INTO),
            new Row(
                DatabaseType.POSTGRESQL,
                "SELECT pg_sleep(1) FROM t FOR UPDATE",
                SqlRejectionReason.LOCKING_CLAUSE),
            new Row(
                DatabaseType.MSSQL,
                "SELECT xp_cmdshell('dir') FROM t (UPDLOCK)",
                SqlRejectionReason.LOCKING_CLAUSE),
            new Row(
                DatabaseType.POSTGRESQL,
                "SELECT pg_sleep(1) FROM t",
                SqlRejectionReason.FORBIDDEN_FUNCTION));
    SoftAssertions softly = new SoftAssertions();
    for (Row row : chain) {
      softly
          .assertThat(INSPECTOR.inspect(row.type(), row.sql()))
          .as("%s: %s", row.type(), row.sql())
          .isEqualTo(SqlInspection.reject(row.reason()));
    }
    softly.assertAll();
  }

  @Test
  void anUnknownNodeIsRejectedAsNotSelect() {
    // JSON_TABLE(JsonTableFunction)과 PROCEDURE ANALYSE(MySqlProcedureAnalyse)는 순회의 목록에 없다.
    assertThat(
            INSPECTOR.inspect(
                DatabaseType.ORACLE,
                "SELECT * FROM t WHERE a IN (SELECT a FROM json_table('{}', '$' COLUMNS (a NUMBER PATH"
                    + " '$.a')))"))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.NOT_SELECT));
    assertThat(INSPECTOR.inspect(DatabaseType.MARIADB, "SELECT a FROM t PROCEDURE ANALYSE()"))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.NOT_SELECT));
  }
}
