package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.distinctNames;
import static com.queryhub.domain.sql.SqlLexTestSupport.findingStarts;
import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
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
  void onlyUnterminatedInputBadQuoteDelimitersAndAmbiguousQuotesAreLexicalErrors() {
    assertThat(SqlLexFindingKind.values())
        .filteredOn(SqlLexFindingKind::isLexicalError)
        .containsExactlyInAnyOrder(
            SqlLexFindingKind.UNTERMINATED_STRING,
            SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER,
            SqlLexFindingKind.UNTERMINATED_COMMENT,
            SqlLexFindingKind.UNTERMINATED_DOLLAR_QUOTE,
            SqlLexFindingKind.INVALID_QUOTE_DELIMITER,
            SqlLexFindingKind.AMBIGUOUS_QUOTE);
  }
}
