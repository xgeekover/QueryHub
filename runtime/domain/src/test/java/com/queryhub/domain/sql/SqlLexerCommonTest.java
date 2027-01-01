package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.distinctNames;
import static com.queryhub.domain.sql.SqlLexTestSupport.findingStarts;
import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** P2-03 AC3 (F1-F5): 네 방언 모두에서 같은 규칙. */
class SqlLexerCommonTest {

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void colonsInsideStringsQuotedIdentifiersAndCommentsAreNotParameters(DatabaseType type) {
    for (String sql :
        List.of(
            "SELECT ':x' FROM t",
            "SELECT 'it''s :x' FROM t",
            "SELECT \"a:x\" FROM t",
            "SELECT \"a\"\":x\" FROM t",
            "SELECT 1 -- :x\nFROM t",
            "SELECT 1 /* :x */ FROM t",
            "SELECT 1 /* :x\n :y */ FROM t")) {
      NamedParameterSql parsed = parse(type, sql);

      assertThat(parsed.occurrences()).as("%s %s", type, sql).isEmpty();
      assertThat(parsed.findings()).as("%s %s", type, sql).isEmpty();
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aParameterAfterAStringOrCommentIsFound(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "SELECT ':x' /* :y */ -- :z\nFROM t WHERE a = :w");

    assertThat(names(parsed)).containsExactly("w");
    assertThat(parsed.findings()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aRepeatedNameGivesTwoOccurrencesAndOneDistinctName(DatabaseType type) {
    String sql = "SELECT * FROM t WHERE a = :a OR b = :a";
    NamedParameterSql parsed = parse(type, sql);

    assertThat(names(parsed)).containsExactly("a", "a");
    assertThat(distinctNames(parsed)).containsExactly("a");
    ParameterOccurrence first = parsed.occurrences().get(0);
    assertThat(first.start()).isEqualTo(sql.indexOf(":a"));
    assertThat(first.end()).isEqualTo(sql.indexOf(":a") + 2);
    assertThat(parsed.occurrences().get(1).start()).isEqualTo(sql.lastIndexOf(":a"));
    assertThat(parsed.hasFindings()).isFalse();
    assertThat(parsed.databaseType()).isEqualTo(type);
    assertThat(parsed.sql()).isEqualTo(sql);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void namesAreCaseSensitive(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "SELECT 1 FROM t WHERE a = :id AND b = :ID AND c = :id");

    assertThat(names(parsed)).containsExactly("id", "ID", "id");
    assertThat(distinctNames(parsed)).containsExactly("id", "ID");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void doubleColonIsAnOperatorAndNeverStartsAParameter(DatabaseType type) {
    assertThat(parse(type, "SELECT x::int FROM t").occurrences()).isEmpty();
    assertThat(parse(type, "SELECT x::int FROM t").findings()).isEmpty();

    String sql = "SELECT :a::int FROM t";
    NamedParameterSql parsed = parse(type, sql);
    assertThat(names(parsed)).containsExactly("a");
    assertThat(parsed.occurrences().get(0).end()).isEqualTo(sql.indexOf("::"));
    assertThat(parsed.findings()).isEmpty();

    assertThat(names(parse(type, "SELECT x:::a FROM t"))).containsExactly("a");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aQuestionMarkOutsideLiteralsIsAFindingButNotInsideOne(DatabaseType type) {
    String sql = "SELECT * FROM t WHERE a = ? AND b = ?";
    NamedParameterSql parsed = parse(type, sql);

    assertThat(kinds(parsed))
        .containsExactly(
            SqlLexFindingKind.POSITIONAL_QUESTION_MARK, SqlLexFindingKind.POSITIONAL_QUESTION_MARK);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf('?'), sql.lastIndexOf('?'));
    assertThat(parsed.hasFindings()).isTrue();
    assertThat(parsed.hasLexicalErrors()).isFalse();

    NamedParameterSql hidden = parse(type, "SELECT '?', \"?\" /* ? */ -- ?\nFROM t");
    assertThat(hidden.findings()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aColonFollowedByDigitsIsANumberedPlaceholder(DatabaseType type) {
    String sql = "SELECT * FROM t WHERE a = :1 AND b = :23";
    NamedParameterSql parsed = parse(type, sql);

    assertThat(parsed.occurrences()).isEmpty();
    assertThat(kinds(parsed))
        .containsExactly(
            SqlLexFindingKind.NUMBERED_COLON_PLACEHOLDER,
            SqlLexFindingKind.NUMBERED_COLON_PLACEHOLDER);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf(":1"), sql.indexOf(":23"));
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void separatorsAndStatementsAreCountedOutsideLiterals(DatabaseType type) {
    assertCounts(type, "SELECT 1", 0, 1);
    assertCounts(type, "SELECT 1;", 1, 1);
    assertCounts(type, "SELECT 1; SELECT 2", 1, 2);
    assertCounts(type, "SELECT ';'", 0, 1);
    assertCounts(type, "", 0, 0);
    assertCounts(type, "  \n ", 0, 0);
    assertCounts(type, ";;", 2, 0);
    assertCounts(type, "SELECT 1; /* c */ ;", 2, 1);
    assertCounts(type, "/* only a comment */", 0, 0);
    assertCounts(type, "SELECT \";\" /* ; */ -- ;\n", 0, 1);
  }

  private static void assertCounts(DatabaseType type, String sql, int separators, int statements) {
    NamedParameterSql parsed = parse(type, sql);
    assertThat(parsed.separatorCount())
        .as("%s separators of [%s]", type, sql)
        .isEqualTo(separators);
    assertThat(parsed.statementCount())
        .as("%s statements of [%s]", type, sql)
        .isEqualTo(statements);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void theResultListsAreImmutable(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "SELECT :a, ? FROM t");

    assertThatThrownBy(() -> parsed.occurrences().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> parsed.parameterNames().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> parsed.findings().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void nullArgumentsFailFastWithTheArgumentName() {
    assertThatThrownBy(() -> NamedParameterSql.parse(null, "SELECT 1"))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("type");
    assertThatThrownBy(() -> NamedParameterSql.parse(DatabaseType.POSTGRESQL, null))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("sql");
  }

  @Test
  void valueTypesCheckTheirInvariants() {
    ParameterName name = new ParameterName("abc");

    assertThatThrownBy(() -> new ParameterOccurrence(name, 0, 3, false))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ParameterOccurrence.INVALID_RANGE);
    assertThatThrownBy(() -> new ParameterOccurrence(name, -1, 3, false))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ParameterOccurrence.INVALID_RANGE);
    assertThatThrownBy(() -> new ParameterOccurrence(name, Integer.MAX_VALUE, 3, false))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ParameterOccurrence.INVALID_RANGE);
    assertThat(new ParameterOccurrence(name, 5, 9, true).end()).isEqualTo(9);
    assertThatThrownBy(() -> new SqlLexFinding(SqlLexFindingKind.UNTERMINATED_STRING, -1))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(SqlLexFinding.NEGATIVE_START);
    assertThatThrownBy(() -> new SqlLexFinding(null, 0))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("kind");
  }

  @Test
  void onlyUnreadableInputAndPlacesTheServerMayReadDifferentlyAreLexicalErrors() {
    assertThat(SqlLexFindingKind.values())
        .filteredOn(SqlLexFindingKind::isLexicalError)
        .containsExactlyInAnyOrder(
            SqlLexFindingKind.UNTERMINATED_STRING,
            SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER,
            SqlLexFindingKind.UNTERMINATED_COMMENT,
            SqlLexFindingKind.UNTERMINATED_DOLLAR_QUOTE,
            SqlLexFindingKind.INVALID_QUOTE_DELIMITER,
            SqlLexFindingKind.AMBIGUOUS_QUOTE,
            SqlLexFindingKind.UNPAIRED_SURROGATE,
            SqlLexFindingKind.AMBIGUOUS_COMMENT_END,
            SqlLexFindingKind.COMMENT_NOT_REMOVABLE);
  }

  // ---- P2-04 AC1 (C3-R1): 짝이 맞지 않는 서로게이트 ----

  private static final String LONE_HIGH = "\ud83d";
  private static final String LONE_LOW = "\ude00";
  private static final String PAIR = "😀"; // U+1F600

  /** {@code ~} 자리에 서로게이트를 넣는 틀: 처음, 끝, 코드(낱말 안과 낱말 사이), 문자열, 따옴표 식별자, 줄·블록 주석. */
  private static final List<String> COMMON_SPOTS =
      List.of(
          "~SELECT 1",
          "SELECT 1~",
          "SELECT a~b FROM t",
          "SELECT 1 ~ FROM t",
          "SELECT 'a~b' FROM t",
          "SELECT \"a~b\" FROM t",
          "SELECT 1 -- a~b\nFROM t",
          "SELECT 1 /* a~b */ FROM t");

  /** 그 방언에만 있는 숨기는 곳: 따옴표 식별자, 달러 인용, E 문자열, q-quote. */
  private static List<String> spots(DatabaseType type) {
    List<String> dialect =
        switch (type) {
          case MARIADB -> List.of("SELECT `a~b` FROM t", "SELECT # a~b\n1");
          case POSTGRESQL -> List.of("SELECT $$a~b$$", "SELECT $q$a~b$q$", "SELECT E'a~b'");
          case ORACLE -> List.of("SELECT q'[a~b]' FROM dual", "SELECT N'a~b' FROM dual");
          case MSSQL -> List.of("SELECT [a~b] FROM t", "SELECT N'a~b' FROM t");
        };
    List<String> all = new ArrayList<>(COMMON_SPOTS);
    all.addAll(dialect);
    return all;
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aLoneHighOrLowSurrogateAnywhereIsOneUnpairedSurrogateAtItsIndex(DatabaseType type) {
    for (String spot : spots(type)) {
      for (String lone : List.of(LONE_HIGH, LONE_LOW)) {
        String sql = spot.replace("~", lone);
        NamedParameterSql parsed = parse(type, sql);

        assertThat(kinds(parsed))
            .as("%s %s", type, spot)
            .containsExactly(SqlLexFindingKind.UNPAIRED_SURROGATE);
        assertThat(findingStarts(parsed))
            .as("%s %s", type, spot)
            .containsExactly(spot.indexOf('~'));
        assertThat(parsed.findings().get(0).kind().isLexicalError()).isTrue();
        assertThat(parsed.hasLexicalErrors()).as("%s %s", type, spot).isTrue();
        assertThatThrownBy(parsed::toJdbc)
            .as("%s %s", type, spot)
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasMessage(NamedParameterSql.HAS_FINDINGS);
      }
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aSurrogatePairAnywhereIsNoFinding(DatabaseType type) {
    for (String spot : spots(type)) {
      String sql = spot.replace("~", PAIR);

      assertThat(parse(type, sql).findings()).as("%s %s", type, spot).isEmpty();
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void everyLoneSurrogateIsReportedInPositionOrderAmongTheOtherFindings(DatabaseType type) {
    // 낮은 것 뒤의 높은 것은 짝이 아니다 (둘 다 홀로), 높은 것 둘 뒤의 낮은 것은 둘째 높은 것과 짝이다.
    String sql = "SELECT ? " + LONE_LOW + LONE_HIGH + ", :1 " + LONE_HIGH + PAIR + " FROM t";
    NamedParameterSql parsed = parse(type, sql);

    assertThat(kinds(parsed))
        .containsExactly(
            SqlLexFindingKind.POSITIONAL_QUESTION_MARK,
            SqlLexFindingKind.UNPAIRED_SURROGATE,
            SqlLexFindingKind.UNPAIRED_SURROGATE,
            SqlLexFindingKind.NUMBERED_COLON_PLACEHOLDER,
            SqlLexFindingKind.UNPAIRED_SURROGATE);
    assertThat(findingStarts(parsed))
        .containsExactly(
            sql.indexOf('?'),
            sql.indexOf(LONE_LOW),
            sql.indexOf(LONE_LOW) + 1,
            sql.indexOf(":1"),
            sql.indexOf(LONE_HIGH + PAIR));
    // 렉서의 다른 결과(문장 수, 구분자)는 서로게이트와 상관없이 같다.
    assertThat(parsed.statementCount()).isEqualTo(1);
    assertThat(parsed.separatorCount()).isZero();
  }
}
