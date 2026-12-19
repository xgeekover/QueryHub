package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.findingStarts;
import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** P2-03 AC6 (F5): 닫히지 않은 입력은 예외가 아니라 발견 사항이다. 읽기는 정상으로 끝나고, 바꾸기(toJdbc)는 거부한다. */
class SqlLexerUnterminatedTest {

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anUnterminatedStringIsALexicalError(DatabaseType type) {
    assertLexicalError(
        type, "SELECT 1 FROM t WHERE a = 'abc :x", 26, SqlLexFindingKind.UNTERMINATED_STRING);
    assertLexicalError(type, "SELECT 'it''s", 7, SqlLexFindingKind.UNTERMINATED_STRING);
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"POSTGRESQL", "ORACLE", "MSSQL"})
  void anUnterminatedDoubleQuotedIdentifierIsALexicalError(DatabaseType type) {
    assertLexicalError(
        type, "SELECT \"abc :x FROM t", 7, SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER);
  }

  @Test
  void mariaDbDoubleQuotesAreStringsSoTheyAreUnterminatedStrings() {
    assertLexicalError(
        DatabaseType.MARIADB, "SELECT \"abc :x FROM t", 7, SqlLexFindingKind.UNTERMINATED_STRING);
    assertLexicalError(
        DatabaseType.MARIADB,
        "SELECT `abc :x FROM t",
        7,
        SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER);
  }

  @Test
  void anUnterminatedSqlServerBracketIdentifierIsALexicalError() {
    assertLexicalError(
        DatabaseType.MSSQL,
        "SELECT [abc]] :x FROM t",
        7,
        SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anUnterminatedBlockCommentIsALexicalError(DatabaseType type) {
    assertLexicalError(type, "SELECT 1 /* :x FROM t", 9, SqlLexFindingKind.UNTERMINATED_COMMENT);
    assertLexicalError(type, "SELECT 1 /*", 9, SqlLexFindingKind.UNTERMINATED_COMMENT);
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"POSTGRESQL", "MSSQL"})
  void aNestedCommentClosedOnlyOnceIsUnterminated(DatabaseType type) {
    assertLexicalError(type, "SELECT /* /* :x */ :y", 7, SqlLexFindingKind.UNTERMINATED_COMMENT);
  }

  @Test
  void anUnterminatedPostgreSqlDollarQuoteIsALexicalError() {
    assertLexicalError(
        DatabaseType.POSTGRESQL,
        "SELECT $tag$ :x ; $tag",
        7,
        SqlLexFindingKind.UNTERMINATED_DOLLAR_QUOTE);
    assertLexicalError(
        DatabaseType.POSTGRESQL,
        "SELECT 1, $$ :x",
        10,
        SqlLexFindingKind.UNTERMINATED_DOLLAR_QUOTE);
    assertLexicalError(
        DatabaseType.POSTGRESQL,
        "SELECT $a$ :x $b$",
        7,
        SqlLexFindingKind.UNTERMINATED_DOLLAR_QUOTE);
  }

  @Test
  void anUnterminatedPostgreSqlEscapeStringIsALexicalError() {
    assertLexicalError(
        DatabaseType.POSTGRESQL, "SELECT E'it\\' :x", 8, SqlLexFindingKind.UNTERMINATED_STRING);
  }

  @Test
  void anUnterminatedOracleQQuoteIsALexicalError() {
    assertLexicalError(
        DatabaseType.ORACLE, "SELECT q'[ :x ] FROM t", 8, SqlLexFindingKind.UNTERMINATED_STRING);
    assertLexicalError(
        DatabaseType.ORACLE, "SELECT nq'{ :x }", 9, SqlLexFindingKind.UNTERMINATED_STRING);
    assertLexicalError(DatabaseType.ORACLE, "SELECT q'", 8, SqlLexFindingKind.UNTERMINATED_STRING);
  }

  @Test
  void anOracleQQuoteWithAWhitespaceDelimiterIsALexicalError() {
    NamedParameterSql parsed =
        assertLexicalError(
            DatabaseType.ORACLE,
            "SELECT q' x ' FROM t WHERE a = :a",
            8,
            SqlLexFindingKind.INVALID_QUOTE_DELIMITER);
    assertThat(SqlLexTestSupport.names(parsed)).containsExactly("a");
    assertThat(SqlLexTestSupport.kinds(parse(DatabaseType.ORACLE, "SELECT q'\tx\t' FROM t")))
        .containsExactly(SqlLexFindingKind.INVALID_QUOTE_DELIMITER);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anyFindingAlsoBlocksTheRewriteButIsNotALexicalError(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "SELECT * FROM t WHERE a = :a AND b = ?");

    assertThat(parsed.hasFindings()).isTrue();
    assertThat(parsed.hasLexicalErrors()).isFalse();
    assertThatThrownBy(parsed::toJdbc)
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(NamedParameterSql.HAS_FINDINGS);
  }

  /** 읽기가 정상으로 끝나고, 발견 사항이 하나이며, 바꾸기를 거부하는지. */
  private static NamedParameterSql assertLexicalError(
      DatabaseType type, String sql, int start, SqlLexFindingKind kind) {
    NamedParameterSql parsed = parse(type, sql);

    assertThat(parsed.hasLexicalErrors()).as("%s %s", type, sql).isTrue();
    assertThat(kinds(parsed)).as("%s %s", type, sql).containsExactly(kind);
    assertThat(findingStarts(parsed)).as("%s %s", type, sql).containsExactly(start);
    assertThatThrownBy(parsed::toJdbc)
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(NamedParameterSql.HAS_FINDINGS);
    assertThatThrownBy(() -> parsed.toJdbc(Map.of()))
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(NamedParameterSql.HAS_FINDINGS);
    return parsed;
  }
}
