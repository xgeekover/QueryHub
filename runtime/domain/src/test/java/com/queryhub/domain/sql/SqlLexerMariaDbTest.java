package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.findingStarts;
import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import org.junit.jupiter.api.Test;

/** P2-03 AC4 (F4, F5): MariaDB 의 기본 sql_mode 규칙. */
class SqlLexerMariaDbTest {

  private static NamedParameterSql parse(String sql) {
    return NamedParameterSql.parse(DatabaseType.MARIADB, sql);
  }

  @Test
  void aBackslashEscapedQuoteKeepsTheStringOpen() {
    NamedParameterSql parsed = parse("SELECT 'it\\'s :x' FROM t WHERE a = :y");

    assertThat(names(parsed)).containsExactly("y");
    assertThat(parsed.findings()).isEmpty();
    assertThat(names(parse("SELECT 'a\\\\' , :x FROM t"))).containsExactly("x");
  }

  @Test
  void doubleQuotesAreStringsWithBackslashEscapes() {
    NamedParameterSql parsed = parse("SELECT \"say \\\" :x\" FROM t WHERE a = :y");

    assertThat(names(parsed)).containsExactly("y");
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void backtickIdentifiersHideColons() {
    NamedParameterSql parsed = parse("SELECT `a:x`, `b``:y` FROM `t;u` WHERE a = :z");

    assertThat(names(parsed)).containsExactly("z");
    assertThat(parsed.findings()).isEmpty();
    assertThat(parsed.separatorCount()).isZero();
  }

  @Test
  void aHashStartsALineComment() {
    NamedParameterSql parsed = parse("SELECT 1 # :x ; ?\nFROM t WHERE a = :y");

    assertThat(names(parsed)).containsExactly("y");
    assertThat(parsed.findings()).isEmpty();
    assertThat(parsed.separatorCount()).isZero();
  }

  @Test
  void doubleDashIsACommentOnlyWhenFollowedByWhitespaceOrAControlCharacterOrTheEnd() {
    assertThat(names(parse("SELECT 1--:x FROM t"))).containsExactly("x");
    assertThat(names(parse("SELECT 1-- :x FROM t"))).isEmpty();
    assertThat(names(parse("SELECT 1--\t:x FROM t"))).isEmpty();
    assertThat(names(parse("SELECT 1--\u0001:x FROM t"))).isEmpty();
    assertThat(parse("SELECT 1--").findings()).isEmpty();
  }

  @Test
  void executableCommentsAreFindings() {
    String sql = "SELECT 1 /*! STRAIGHT_JOIN */ /*M!100000 :x */ /* ! */ FROM t";
    NamedParameterSql parsed = parse(sql);

    assertThat(kinds(parsed))
        .containsExactly(
            SqlLexFindingKind.EXECUTABLE_COMMENT, SqlLexFindingKind.EXECUTABLE_COMMENT);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf("/*!"), sql.indexOf("/*M!"));
    assertThat(parsed.occurrences()).isEmpty();
    assertThat(parsed.hasLexicalErrors()).isFalse();
  }

  /**
   * 실행되는 주석 안의 문장은 세지 않는다 (리뷰 R2): 수는 1 이지만 서버는 주석 안의 DROP 도 실행한다. 그래서 한 문장만 받는 검사는 이 발견 사항도 거부해야
   * 한다 ({@link NamedParameterSql#statementCount()}).
   */
  @Test
  void anExecutableCommentIsNotCountedAsAStatementButIsReported() {
    String sql = "SELECT 1; /*!50000 DROP TABLE t */";
    NamedParameterSql parsed = parse(sql);

    assertThat(parsed.separatorCount()).isEqualTo(1);
    assertThat(parsed.statementCount()).isEqualTo(1);
    assertThat(kinds(parsed)).containsExactly(SqlLexFindingKind.EXECUTABLE_COMMENT);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf("/*!"));
    assertThat(parsed.hasLexicalErrors()).isFalse();
  }

  @Test
  void blockCommentsAreNotNested() {
    assertThat(names(parse("SELECT /* /* */ :x FROM t"))).containsExactly("x");
  }

  @Test
  void otherDialectsQuotingIsPlainText() {
    // 대괄호는 식별자가 아니고, $1 과 $$ 는 낱말이다.
    assertThat(names(parse("SELECT [a:b] FROM t"))).containsExactly("b");
    assertThat(parse("SELECT $1, $$ FROM t").findings()).isEmpty();
  }
}
