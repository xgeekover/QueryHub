package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.findingStarts;
import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P2-03 AC4 (F4, F5): PostgreSQL (standard_conforming_strings on) 규칙. */
class SqlLexerPostgreSqlTest {

  private static NamedParameterSql parse(String sql) {
    return NamedParameterSql.parse(DatabaseType.POSTGRESQL, sql);
  }

  @Test
  void anEscapeStringHidesTheColonBehindABackslashQuote() {
    assertThat(names(parse("SELECT E'\\' :x' FROM t WHERE a = :y"))).containsExactly("y");
    assertThat(names(parse("SELECT e'\\' :x' FROM t WHERE a = :y"))).containsExactly("y");
    assertThat(parse("SELECT E'\\' :x' FROM t").findings()).isEmpty();
  }

  @Test
  void aBackslashIsLiteralInAStandardString() {
    NamedParameterSql parsed = parse("SELECT 'a\\' || :x FROM t");

    assertThat(names(parsed)).containsExactly("x");
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void dollarQuotesHideColonsAndSeparators() {
    NamedParameterSql parsed =
        parse("SELECT $$ :x ; ? $$, $tag$ :y ; $tag$, $a$ $b$ :z $b$ $a$ FROM t");

    assertThat(parsed.occurrences()).isEmpty();
    assertThat(parsed.findings()).isEmpty();
    assertThat(parsed.separatorCount()).isZero();
    assertThat(parsed.statementCount()).isEqualTo(1);
    assertThat(names(parse("SELECT $tag$ :x ; $tag$ = :y"))).containsExactly("y");
  }

  @Test
  void aDollarAfterAnIdentifierCharacterIsPartOfTheIdentifier() {
    NamedParameterSql parsed = parse("SELECT foo$bar$ = :x, a$1 FROM t");

    assertThat(names(parsed)).containsExactly("x");
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void nestedBlockCommentsHideEverythingInside() {
    NamedParameterSql parsed = parse("SELECT /* /* :x */ :y */ :z FROM t");

    assertThat(names(parsed)).containsExactly("z");
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void aDollarFollowedByDigitsIsAPositionalPlaceholder() {
    String sql = "SELECT * FROM t WHERE a = $1 AND b = $23";
    NamedParameterSql parsed = parse(sql);

    assertThat(kinds(parsed))
        .containsExactly(SqlLexFindingKind.POSITIONAL_DOLLAR, SqlLexFindingKind.POSITIONAL_DOLLAR);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf("$1"), sql.indexOf("$23"));
    assertThat(parsed.hasLexicalErrors()).isFalse();
  }

  @Test
  void jsonbQuestionMarkOperatorsArePositionalQuestionMarks() {
    String sql =
        "SELECT * FROM t WHERE data ?| array['a', 'b'] AND data ?& array['c'] AND data ? 'd'";
    NamedParameterSql parsed = parse(sql);

    assertThat(kinds(parsed))
        .containsExactly(
            SqlLexFindingKind.POSITIONAL_QUESTION_MARK,
            SqlLexFindingKind.POSITIONAL_QUESTION_MARK,
            SqlLexFindingKind.POSITIONAL_QUESTION_MARK);
    assertThat(findingStarts(parsed).get(0)).isEqualTo(sql.indexOf("?|"));
  }

  @Test
  void castsAndOtherDialectsQuotingArePlainText() {
    assertThat(names(parse("SELECT :a::text, '1'::int FROM t"))).containsExactly("a");
    // # 와 ` 와 [ 는 PostgreSQL 에서 주석이나 인용이 아니다.
    assertThat(names(parse("SELECT 1 # :x, a[1] FROM t"))).containsExactly("x");
    assertThat(names(parse("SELECT `a:b` FROM t"))).containsExactly("b");
  }

  @Test
  void aDollarRightAfterADigitIsNeitherAPlaceholderNorADollarQuote() {
    assertThat(kinds(parse("SELECT :1$2 FROM t")))
        .containsExactly(SqlLexFindingKind.NUMBERED_COLON_PLACEHOLDER);
    assertThat(kinds(parse("SELECT $1$2 FROM t")))
        .containsExactly(SqlLexFindingKind.POSITIONAL_DOLLAR);
    // 서버는 $1 뒤의 $a$ 를 달러 인용으로 연다 (렉서와 PgJDBC 는 열지 않는다): 리뷰 R1 의 규칙으로 AMBIGUOUS_QUOTE.
    assertThat(kinds(parse("SELECT $1$a$ :x FROM t")))
        .containsExactly(SqlLexFindingKind.POSITIONAL_DOLLAR, SqlLexFindingKind.AMBIGUOUS_QUOTE);
    assertThat(names(parse("SELECT $1$a$ :x FROM t"))).containsExactly("x");
  }

  /**
   * PostgreSQL 은 ASCII 밖의 모든 글자를 식별자 글자로 본다 (scan.l 의 {@code ident_cont}). 그런 글자 바로 뒤의 {@code
   * $tag$} 와 {@code E'} 가 인용을 열면 서버가 실행하는 {@code ;} 를 숨긴다 (cycle 1 리뷰 A-R1). 여기의 글자는 PgJDBC 42.7.14
   * 도 식별자 글자로 보므로({@code Character.isJavaIdentifierPart}, {@code E'} 앞의 연산자·공백 글자가 아님) 두 쪽이 같다.
   */
  @Test
  void aNonAsciiCharacterBeforeADollarQuoteOrAnEscapeStringIsPartOfAnIdentifier() {
    for (String sql :
        List.of(
            "SELECT 1 AS \u20ac$a$ ; DROP TABLE t; SELECT $a$ x$a$",
            "SELECT \u20acE'\\' ; DROP TABLE t; SELECT 'a' --'",
            "SELECT 1,\u2003E'\\' ; DROP TABLE t; SELECT 'a' --'",
            "SELECT 1 AS \u00e9$a$ ; DROP TABLE t; SELECT $a$ x$a$")) {
      NamedParameterSql parsed = parse(sql);

      assertThat(parsed.separatorCount()).as(sql).isEqualTo(2);
      assertThat(parsed.statementCount()).as(sql).isEqualTo(3);
      assertThat(parsed.findings()).as(sql).isEmpty();
    }
  }

  /**
   * 리뷰 R1 (cycle 2)의 입력 N1, N2, N5, T1, T2: 서버는 {@code --} 줄 주석으로 읽고 PgJDBC 는 달러 인용이나 문자열로 읽어 그 뒤의
   * {@code ;} 에서 둘째 문장을 보낸다. 렉서는 어느 쪽도 고르지 않고 거부할 오류를 남긴다.
   */
  @Test
  void reviewerInputsWherePgJdbcAndTheServerDisagreeAreAmbiguousQuotes() {
    for (String sql :
        List.of(
            "SELECT 1 AS x\u00b7$a$ -- $a$ ; DROP TABLE t",
            "SELECT 1 AS x\u00a0$a$ -- $a$ ; DROP TABLE t",
            "SELECT 1 AS x\u00a9$a$ -- $a$ ; DROP TABLE t",
            "SELECT $\u00b7$ ' $\u00b7$ -- ' ; DROP TABLE t",
            "SELECT $\u00a0$ ' $\u00a0$ -- ' ; DROP TABLE t")) {
      NamedParameterSql parsed = parse(sql);

      assertThat(kinds(parsed)).as(sql).containsExactly(SqlLexFindingKind.AMBIGUOUS_QUOTE);
      assertThat(findingStarts(parsed)).as(sql).containsExactly(sql.indexOf('$'));
      assertThat(parsed.hasLexicalErrors()).as(sql).isTrue();
      assertThatThrownBy(parsed::toJdbc)
          .as(sql)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(NamedParameterSql.HAS_FINDINGS);
    }
  }

  /** 서버와 PgJDBC 중 한쪽만 달러 인용을 여는 {@code $}: 앞 글자, 태그 글자, 숫자·{@code $n}·닫힌 달러 인용 바로 뒤. */
  @Test
  void aDollarThatOnlyTheServerOrOnlyPgJdbcOpensIsAnAmbiguousQuote() {
    for (String sql :
        List.of(
            "SELECT x\u00b7$a$ ; DELETE FROM t; SELECT $a$ x$a$",
            "SELECT 1 AS \u00a0$$ ; DROP TABLE t; SELECT $$ x$$",
            "SELECT 1,\u2003$a$ ; DROP TABLE t; SELECT $a$ x$a$",
            "SELECT 1 AS x\ud83d\ude00$a$ -- $a$ ; DROP TABLE t",
            "SELECT 1 AS \u0001$a$ -- $a$ ; DROP TABLE t",
            "SELECT $a\u0001$ ' $a\u0001$ -- ' ; DROP TABLE t",
            "SELECT :a\u00b7$b$ -- $b$ ; DROP TABLE t",
            "SELECT 0x1F$a$ -- $a$ ; DROP TABLE t",
            "SELECT $a$x$a$$b$ -- $b$ ; DROP TABLE t")) {
      NamedParameterSql parsed = parse(sql);

      assertThat(kinds(parsed)).as(sql).contains(SqlLexFindingKind.AMBIGUOUS_QUOTE);
      assertThat(parsed.hasLexicalErrors()).as(sql).isTrue();
    }
  }

  /**
   * PgJDBC 는 {@code E} 앞이 {@code "}, ASCII 공백 다섯, 연산자 글자일 때만(입력의 첫 글자가 아니어야 한다) E 문자열을 열고, {@code
   * ''} 에서 닫은 뒤 표준 문자열로 다시 열며, 줄 바꿈을 넘는 문자열 이음을 모른다. 서버와 다르게 읽을 수 있는 곳은 모두 AMBIGUOUS_QUOTE 다.
   */
  @Test
  void anEscapeStringThatPgJdbcAndTheServerReadDifferentlyIsAnAmbiguousQuote() {
    for (String sql :
        List.of(
            "E'\\' ; DROP TABLE t; --'",
            "SELECT 'a'E'\\' ; DROP TABLE t; --'",
            "SELECT $E'\\' ; DROP TABLE t; --'",
            "SELECT \u000bE'\\' ; DROP TABLE t; --'",
            "SELECT {E'\\' ; DROP TABLE t; --'",
            "SELECT :E'\\' ; ' ; DROP TABLE t; --'",
            "SELECT 1E'\\' ; ' ; DROP TABLE t; --'",
            "SELECT E'a''\\' ; DROP TABLE t; --'",
            "SELECT E'a'\n'\\' ; ' ; DROP TABLE t; --'",
            "SELECT E'a' -- c\n'\\' ; ' ; DROP TABLE t; --'")) {
      NamedParameterSql parsed = parse(sql);

      assertThat(kinds(parsed)).as(sql).contains(SqlLexFindingKind.AMBIGUOUS_QUOTE);
      assertThat(parsed.hasLexicalErrors()).as(sql).isTrue();
    }
  }

  /**
   * P2-04 C3-R2: PgJDBC 는 E 문자열의 {@code ''} 에서 닫고 표준 문자열로 다시 연다. 그 뒤의 역슬래시 가운데 경계를 바꾸는 것은 따옴표를 숨기는
   * {@code \'} 뿐이다 ({@code \n}, {@code \\} 는 서버와 드라이버가 같은 곳에서 닫는다). 그래서 {@code ''} 뒤의 다른 역슬래시는 받는다.
   */
  @Test
  void anEscapeStringWithABackslashAfterADoubledQuoteIsAcceptedUnlessTheBackslashEscapesAQuote() {
    NamedParameterSql dont = parse("SELECT E'Don''t\\n' AS s");
    assertThat(dont.findings()).isEmpty();
    assertThat(dont.statementCount()).isEqualTo(1);

    for (String sql :
        List.of(
            "SELECT E'a''\\n' ; DROP TABLE t; --'",
            "SELECT E'a''\\\\' ; DROP TABLE t; --'",
            "SELECT E'it''s \\t :x' || :y FROM t")) {
      NamedParameterSql parsed = parse(sql);

      assertThat(parsed.findings()).as(sql).isEmpty();
    }
    assertThat(parse("SELECT E'a''\\n' ; DROP TABLE t; --'").statementCount()).isEqualTo(2);
    assertThat(names(parse("SELECT E'it''s \\t :x' || :y FROM t"))).containsExactly("y");

    // 따옴표를 숨기는 역슬래시: 서버는 E 문자열을 잇고 드라이버는 \ 뒤의 ' 에서 닫는다. \\\' 의 셋째 \ 도 그렇다.
    for (String sql :
        List.of(
            "SELECT E'a''\\' ; DROP TABLE t; --'",
            "SELECT E'a''\\\\\\' ; DROP TABLE t; --'",
            "SELECT E'a''b\\'' ; DROP TABLE t; --'",
            "SELECT E'Don''t\\n\\'' AS s")) {
      NamedParameterSql parsed = parse(sql);

      assertThat(kinds(parsed)).as(sql).contains(SqlLexFindingKind.AMBIGUOUS_QUOTE);
      assertThat(findingStarts(parsed).get(0)).as(sql).isEqualTo(sql.indexOf("E'"));
      assertThat(parsed.hasLexicalErrors()).as(sql).isTrue();
    }
  }

  /**
   * PgJDBC 는 {@code /*}{@code /} 를 여는 {@code *} 로 바로 닫고, 실행 전에 JDBC 이스케이프({@code {fn ...}})를 고쳐 쓰며
   * 따옴표를 지울 수 있다. 서버에는 <code>&#123;</code> 토큰이 없다.
   */
  @Test
  void aSlashStarSlashAndABraceAreAmbiguousQuotes() {
    String comment = "SELECT 1 /*/ ; DROP TABLE t; */";
    String brace = "SELECT 1 {fn \"; DROP TABLE t; --\"";

    assertThat(kinds(parse(comment))).containsExactly(SqlLexFindingKind.AMBIGUOUS_QUOTE);
    assertThat(findingStarts(parse(comment))).containsExactly(comment.indexOf("/*"));
    assertThat(kinds(parse(brace))).containsExactly(SqlLexFindingKind.AMBIGUOUS_QUOTE);
    assertThat(findingStarts(parse(brace))).containsExactly(brace.indexOf('{'));
    assertThat(parse("SELECT '{1,2}', \"{\" FROM t /* { */").findings()).isEmpty();
  }

  /** 보통의 SQL 은 AMBIGUOUS_QUOTE 가 없다: 한글 식별자, 낱말 안의 {@code $}, E 문자열의 {@code ''}, 빈 블록 주석. */
  @Test
  void ordinarySqlAroundDollarsAndEscapeStringsHasNoAmbiguousQuote() {
    for (String sql :
        List.of(
            "SELECT \ud55c$a$, \ub370\uc774\ud130 FROM t WHERE e = E'x' AND n = :n",
            "SELECT E'it''s', E'a\\'b' || 'c', (E'x'), 'x' /**/ /* / */ FROM t",
            "SELECT foo$bar$, a$$b$, $$ ; $$ FROM t WHERE x = :x",
            "SELECT 1 AS \u20ac$$ ? :x $$ x$$",
            "SELECT\tE'\\n',E'y', 'a'\n|| 'b' FROM t")) {
      assertThat(kinds(parse(sql))).as(sql).doesNotContain(SqlLexFindingKind.AMBIGUOUS_QUOTE);
    }
  }

  @Test
  void aQuestionMarkAndAParameterAfterANonAsciiDollarWordAreSeen() {
    String sql = "SELECT \u20ac$$ ? :x $$ x$$";
    NamedParameterSql parsed = parse(sql);

    assertThat(kinds(parsed)).containsExactly(SqlLexFindingKind.POSITIONAL_QUESTION_MARK);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf('?'));
    assertThat(names(parsed)).containsExactly("x");
  }

  @Test
  void asciiPunctuationAndWhitespaceBeforeADollarQuoteOrAnEscapeStringStillOpenIt() {
    NamedParameterSql parsed = parse("SELECT ($a$ ; ? :x $a$), (E'\\' ; ? :y'),\tE'\\' ; :z'");

    assertThat(parsed.separatorCount()).isZero();
    assertThat(parsed.statementCount()).isEqualTo(1);
    assertThat(parsed.occurrences()).isEmpty();
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void aSegmentWithOnlyNonAsciiSpaceIsAStatementBecauseTheServerReadsAnIdentifier() {
    assertThat(parse("SELECT 1;\u00a0").statementCount()).isEqualTo(2);
    assertThat(parse("SELECT 1;\u2003").statementCount()).isEqualTo(2);
    assertThat(parse("SELECT 1; \t\n").statementCount()).isEqualTo(1);
  }

  /**
   * P2-04 C3-R1 (리뷰 cycle 3 R1): PgJDBC 는 SQL 을 {@code String.getBytes(UTF_8)} 로 보내고 Java 는 홀로 남은
   * 서로게이트를 {@code ?} 로 바꾼다. 렉서와 PgJDBC 에게 U+D83D 는 식별자 글자라 {@code E'} 를 열지 않지만, 서버는 {@code ?E'\' '}
   * 를 E 문자열로 읽어 {@code ;} 뒤의 {@code DROP TABLE t} 를 본다. 그래서 짝이 맞지 않는 서로게이트는 렉서 오류다.
   */
  @Test
  void theC3R1LoneSurrogateBeforeAnEscapeStringIsALexicalError() {
    String sql = "SELECT '{}'::jsonb \ud83dE'\\' '; DROP TABLE t; --'";
    NamedParameterSql parsed = parse(sql);

    assertThat(kinds(parsed)).containsExactly(SqlLexFindingKind.UNPAIRED_SURROGATE);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf('\ud83d'));
    assertThat(parsed.hasLexicalErrors()).isTrue();
    assertThatThrownBy(parsed::toJdbc)
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(NamedParameterSql.HAS_FINDINGS);

    // 서버가 받는 글: 서로게이트가 ? 가 되고, 렉서도 그 글에서는 문장 둘을 센다.
    String wire = new String(sql.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    assertThat(wire).isEqualTo("SELECT '{}'::jsonb ?E'\\' '; DROP TABLE t; --'");
    assertThat(parse(wire).statementCount()).isEqualTo(2);
  }

  @Test
  void aLoneDollarIsNotADollarQuote() {
    NamedParameterSql parsed = parse("SELECT $ :x, $abc :y FROM t");

    assertThat(names(parsed)).containsExactly("x", "y");
    assertThat(parsed.findings()).isEmpty();
  }
}
