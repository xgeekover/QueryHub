package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P2-03 AC4 (F4, F5): Oracle 규칙. */
class SqlLexerOracleTest {

  private static NamedParameterSql parse(String sql) {
    return NamedParameterSql.parse(DatabaseType.ORACLE, sql);
  }

  @Test
  void qQuotesWithPairedOrRepeatedDelimitersHideColons() {
    for (String literal :
        List.of(
            "q'[ :x ]'",
            "q'{ :x }'",
            "q'( :x )'",
            "q'< :x >'",
            "q'! :x !'",
            "Q'[ :x ]'",
            "nq'[ :x ]'",
            "NQ'[ :x ]'",
            "Nq'# :x #'",
            "q'[ it's :x ; ? ]'",
            "q'[ ] :x ]'")) {
      NamedParameterSql parsed = parse("SELECT " + literal + " FROM t WHERE a = :y");

      assertThat(names(parsed)).as(literal).containsExactly("y");
      assertThat(parsed.findings()).as(literal).isEmpty();
      assertThat(parsed.separatorCount()).as(literal).isZero();
    }
  }

  @Test
  void aWordQOrNqWithoutAQuoteIsAnIdentifier() {
    assertThat(names(parse("SELECT q, nq FROM t WHERE a = :x"))).containsExactly("x");
    // aq 는 접두사가 아니므로 '[ ' 와 ' ]' 는 보통 문자열이고 :x 가 보인다. q 이면 q-quote 가 :x 를 감춘다.
    assertThat(names(parse("SELECT aq'[ ' || :x || ' ]' FROM t"))).containsExactly("x");
    assertThat(names(parse("SELECT q'[ ' || :x || ' ]' FROM t"))).isEmpty();
  }

  @Test
  void nationalStringsHideColons() {
    assertThat(names(parse("SELECT N':x', n'it''s :y' FROM t WHERE a = :z"))).containsExactly("z");
  }

  @Test
  void blockCommentsAreNotNested() {
    NamedParameterSql parsed = parse("SELECT /* /* */ :x FROM t");

    assertThat(names(parsed)).containsExactly("x");
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void numberedPlaceholdersAreFindingsAndDollarsArePlainText() {
    assertThat(kinds(parse("SELECT * FROM t WHERE a = :1")))
        .containsExactly(SqlLexFindingKind.NUMBERED_COLON_PLACEHOLDER);
    assertThat(parse("SELECT $1, a$b, v$session# FROM t").findings()).isEmpty();
  }

  /**
   * 리뷰 R3 (cycle 2): 렉서는 결합 문자 같은 글자·숫자가 아닌 ASCII 밖의 글자를 식별자 글자로 보지 않아 바로 뒤의 {@code q'} 를 열지만
   * Oracle 이 그 글자를 식별자에 받으면 {@code q'} 는 식별자의 일부다. Oracle 12c 이상의 {@code WITH FUNCTION} 은 한 SELECT
   * 안에 {@code ;} 로 나뉜 PL/SQL 을 받으므로 숨은 {@code ;} 를 그냥 두지 않는다.
   */
  @Test
  void aNonLetterNonAsciiCharacterBeforeAQuotePrefixIsAnAmbiguousQuote() {
    for (String sql :
        List.of(
            "SELECT x\u0301q'[ ; ? :y ]' FROM dual",
            "SELECT x\u0301NQ'{ ; }' FROM dual",
            "SELECT x\u0301nq'< ; >' FROM dual",
            "SELECT x\u0301N' ; ' FROM dual",
            "SELECT \u00a0q'[ ; ]' FROM dual")) {
      NamedParameterSql parsed = parse(sql);

      assertThat(kinds(parsed)).as(sql).containsExactly(SqlLexFindingKind.AMBIGUOUS_QUOTE);
      assertThat(parsed.hasLexicalErrors()).as(sql).isTrue();
    }
  }

  @Test
  void aLetterOrAsciiCharacterBeforeAQuotePrefixIsNotAnAmbiguousQuote() {
    for (String sql :
        List.of(
            "SELECT \u00e9q'[ ; ]' FROM dual",
            "SELECT (q'[ ; ? :y ]'), N'a', nq'#x#' FROM dual",
            "SELECT \ud55cq'[ ; ]', x\u0301 FROM dual")) {
      assertThat(kinds(parse(sql))).as(sql).doesNotContain(SqlLexFindingKind.AMBIGUOUS_QUOTE);
    }
  }
}
