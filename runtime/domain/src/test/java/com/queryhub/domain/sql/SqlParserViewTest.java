package com.queryhub.domain.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlParserView.Problem;
import com.queryhub.domain.sql.SqlParserView.Span;
import com.queryhub.domain.sql.SqlParserView.SpanKind;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P2-04 cycle 2 (사람의 결정 Q3): 파서용 글은 렉서가 본 경계로 만든다. DB 가 주석으로 보는 자리는 같은 길이의 공백, 문자열은 자리표 {@code
 * '0'}, 코드의 LF, CR, 탭은 공백 하나씩, 나머지는 그대로다. 리뷰 A 의 R1–R5 입력에서 DB 가 실행하는 코드가 파서용 글에 코드로 남는다.
 */
class SqlParserViewTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  private static SqlParserView view(DatabaseType type, String sql) {
    return NamedParameterSql.parse(type, sql).parserView();
  }

  private static String text(DatabaseType type, String sql) {
    SqlParserView view = view(type, sql);
    assertThat(view.problem()).as(sql).isEmpty();
    return view.text();
  }

  private static Problem problem(DatabaseType type, String sql) {
    return view(type, sql).problem().orElseThrow();
  }

  /** 주석을 뺀 자리: 같은 길이의 공백 (P2-07a, Q11). */
  private static String gone(String comment) {
    return " ".repeat(comment.length());
  }

  // ---- 리뷰 A 의 R1–R5: DB 가 실행하는 코드가 코드로 남는다 ----

  @Test
  void r1NestedBlockCommentsCloseAtTheFirstCloserOnMariaDbAndOracle() {
    assertThat(text(MARIA, "SELECT a FROM t /* /* */ INTO OUTFILE '/tmp/x' -- */"))
        .isEqualTo("SELECT a FROM t " + gone("/* /* */") + " INTO OUTFILE '0' " + gone("-- */"));
    assertThat(text(ORA, "SELECT a FROM t /* /* */ FOR UPDATE -- */"))
        .isEqualTo("SELECT a FROM t " + gone("/* /* */") + " FOR UPDATE " + gone("-- */"));
    assertThat(text(MARIA, "SELECT 1 /* /* */ , sleep(1) -- */"))
        .isEqualTo("SELECT 1 " + gone("/* /* */") + " , sleep(1) " + gone("-- */"));
  }

  @Test
  void blockCommentsNestOnPostgreSqlAndSqlServer() {
    assertThat(text(PG, "SELECT 1 /* /* */ , pg_sleep(1) */ , 2"))
        .isEqualTo("SELECT 1 " + gone("/* /* */ , pg_sleep(1) */") + " , 2");
    assertThat(text(MS, "SELECT 1 /* /* */ , NEXT VALUE FOR s */ , 2"))
        .isEqualTo("SELECT 1 " + gone("/* /* */ , NEXT VALUE FOR s */") + " , 2");
  }

  @Test
  void r2MariaDbDoubleDashWithoutWhitespaceStaysCode() {
    assertThat(text(MARIA, "SELECT a FROM t WHERE 1 --1 INTO OUTFILE '/tmp/x'"))
        .isEqualTo("SELECT a FROM t WHERE 1 --1 INTO OUTFILE '0'");
    assertThat(text(MARIA, "SELECT 1 --sleep(5)")).isEqualTo("SELECT 1 --sleep(5)");
    // U+00A0 은 MariaDB 에게 공백이 아니다: 주석이 아니라 코드다.
    assertThat(text(MARIA, "SELECT 1 --\u00A0sleep(5)")).isEqualTo("SELECT 1 --\u00A0sleep(5)");
    // 공백, 제어 문자, 입력 끝이 오면 주석이다.
    assertThat(text(MARIA, "SELECT 1 -- sleep(5)")).isEqualTo("SELECT 1 " + gone("-- sleep(5)"));
    assertThat(text(MARIA, "SELECT 1 --\u0001sleep(5)"))
        .isEqualTo("SELECT 1 " + gone("-- sleep(5)"));
    assertThat(text(MARIA, "SELECT 1 --")).isEqualTo("SELECT 1   ");
    // 다른 방언에서 -- 는 언제나 주석이다.
    assertThat(text(PG, "SELECT 1 --sleep(5)")).isEqualTo("SELECT 1 " + gone("--sleep(5)"));
  }

  @Test
  void r3PostgreSqlEscapeStringsEndWhereTheServerEndsThem() {
    assertThat(text(PG, "SELECT E'\\'' INTO newtab FROM t --'"))
        .isEqualTo("SELECT '0' INTO newtab FROM t " + gone("--'"));
    assertThat(text(PG, "SELECT E'\\'' FROM t FOR UPDATE --'"))
        .isEqualTo("SELECT '0' FROM t FOR UPDATE " + gone("--'"));
    assertThat(text(PG, "SELECT e'a\\'' , pg_sleep(5) --'"))
        .isEqualTo("SELECT '0' , pg_sleep(5) " + gone("--'"));
  }

  @Test
  void r4OracleQQuotesCloseAtTheFirstCloser() {
    assertThat(text(ORA, "SELECT q'[a]' FROM t FOR UPDATE --]'"))
        .isEqualTo("SELECT '0' FROM t FOR UPDATE " + gone("--]'"));
    assertThat(text(ORA, "SELECT q'{'}' || dbms_lock.sleep(5) || q'{'}' FROM dual"))
        .isEqualTo("SELECT '0' || dbms_lock.sleep(5) || '0' FROM dual");
    assertThat(text(ORA, "SELECT nq'[']' || dbms_lock.sleep(5) || NQ'(')' FROM dual"))
        .isEqualTo("SELECT '0' || dbms_lock.sleep(5) || '0' FROM dual");
    // 첫 ]' 가 끝에 있으면 Oracle 에게 문자열 하나다 (그 안의 호출은 실행되지 않는다).
    assertThat(text(ORA, "SELECT q'['] || dbms_lock.sleep(5) || q'[']' FROM dual"))
        .isEqualTo("SELECT '0' FROM dual");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT U&\"pg_sl\\0065ep\"(5)",
        "SELECT u&\"pg_sl\\0065ep\"(5)",
        "SELECT pg_catalog.U&\"pg_sl\\0065ep\"(1)",
        "SELECT * FROM U&\"\\0070g_ls_dir\"('.')",
        "SELECT U&'\\0041' AS s",
        "SELECT u&'x' AS s",
        "SELECT 'x' UESCAPE '!'",
        "SELECT 1 AS uescape",
        "SELECT a FROM t WHERE b = :UEscape"
      })
  void r5PostgreSqlUnicodeEscapesHaveNoParserView(String sql) {
    assertThat(problem(PG, sql)).isEqualTo(Problem.UNICODE_ESCAPE);
    SqlParserView view = view(PG, sql);
    assertThat(view.spans()).isEmpty();
    assertThatThrownBy(view::text)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(SqlParserView.NOT_AVAILABLE);
  }

  @Test
  void unicodeEscapeFormsAreOnlyAProblemOnPostgreSql() {
    for (DatabaseType type : List.of(ORA, MS, MARIA)) {
      assertThat(view(type, "SELECT U&\"x\" FROM t").problem()).as("%s", type).isEmpty();
    }
    assertThat(text(PG, "SELECT U & \"x\" FROM t")).isEqualTo("SELECT U & \"x\" FROM t");
    assertThat(text(PG, "SELECT 'uescape' /* UESCAPE */ AS s"))
        .isEqualTo("SELECT '0' " + gone("/* UESCAPE */") + " AS s");
  }

  // ---- 주석 ----

  @Test
  void aHashCommentIsACommentOnlyOnMariaDb() {
    assertThat(text(MARIA, "SELECT 1 # sleep(5)\nFROM t"))
        .isEqualTo("SELECT 1 " + gone("# sleep(5)") + " FROM t");
    assertThat(text(PG, "SELECT j #> '{a}' FROM t")).isEqualTo("SELECT j #> '0' FROM t");
    assertThat(text(MS, "SELECT a FROM #tmp")).isEqualTo("SELECT a FROM #tmp");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aLineCommentEndsAtALineFeedOrACrLf(DatabaseType type) {
    assertThat(text(type, "SELECT 1 -- x\n, f(1)"))
        .isEqualTo("SELECT 1 " + gone("-- x") + " , f(1)");
    assertThat(text(type, "SELECT 1 -- x\r\n, f(1)"))
        .isEqualTo("SELECT 1 " + gone("-- x") + "  , f(1)");
  }

  /**
   * P2-04 cycle 3 (D-C3-1): 렉서는 PostgreSQL(scan.l)에서만 홀로 선 CR 에서 줄 주석을 끝낸다. 서버로는 SQL Server 도 CR 에서
   * 끝내고(2022 에서 한 번 관찰) MariaDB 와 Oracle 은 끝내지 않지만, 그 셋에서는 파서용 글을 만들지 않는다 (렉서 오류).
   */
  @Test
  void aLoneCarriageReturnEndsALineCommentOnlyOnPostgreSql() {
    assertThat(text(PG, "SELECT 1 -- x\r, f(1)")).isEqualTo("SELECT 1 " + gone("-- x") + " , f(1)");
    for (DatabaseType type : List.of(ORA, MS, MARIA)) {
      assertThatThrownBy(() -> view(type, "SELECT 1 -- x\r, f(1)"))
          .as("%s", type)
          .isExactlyInstanceOf(IllegalStateException.class);
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void eachCommentIsBlankSoNeighboursDoNotJoin(DatabaseType type) {
    assertThat(text(type, "SELECT 2/**/*3, 4/* x */-5")).isEqualTo("SELECT 2    *3, 4       -5");
    assertThat(text(type, "SELECT 1/* a */")).isEqualTo("SELECT 1       ");
  }

  @Test
  void aKeptHintIsOneSpaceBecauseTheParserReadsHints() {
    for (DatabaseType type : List.of(ORA, PG, MARIA)) {
      assertThat(text(type, "SELECT /*+ INDEX(t i) */ a FROM t")).isEqualTo("SELECT   a FROM t");
    }
    assertThat(text(MS, "SELECT /*+ x */ a FROM t")).isEqualTo("SELECT          a FROM t");
  }

  // ---- 코드의 줄 바꿈과 탭 (P2-06a, D-P206-4, D-P206-5) ----

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void everyLineFeedCarriageReturnAndTabInCodeIsOneSpace(DatabaseType type) {
    assertThat(text(type, "SELECT a\n\n\nFROM t")).isEqualTo("SELECT a   FROM t");
    assertThat(text(type, "SELECT a\r\nGO\r\nFROM t")).isEqualTo("SELECT a  GO  FROM t");
    assertThat(text(type, "SELECT 4\r/\n2")).isEqualTo("SELECT 4 / 2");
    assertThat(text(type, "\n\rSELECT\n'x'\r")).isEqualTo("  SELECT '0' ");
    assertThat(text(type, "\tSELECT\ta\t\tFROM t\t")).isEqualTo(" SELECT a  FROM t ");
    assertThat(text(type, "SELECT NEXT\tVALUE\r\n\tFOR s")).isEqualTo("SELECT NEXT VALUE   FOR s");
    // 파서가 건너뛰지 않는 공백 글자는 그대로다. 그런 글은 파서가 읽지 못한다.
    assertThat(text(type, "SELECT a\fFROM\u000Bt")).isEqualTo("SELECT a\fFROM\u000Bt");
  }

  @Test
  void lineBreaksMoveNoPositionAndTheExecutedSqlKeepsThem() {
    String sql = "SELECT 'a\n\n\nb',\r\n\"c\"\n\n\nFROM t\nGO\nWHERE a = :a";
    NamedParameterSql parsed = NamedParameterSql.parse(PG, sql);

    assertThat(parsed.parserView().text()).isEqualTo("SELECT '0',  \"c\"   FROM t GO WHERE a = :a");
    assertThat(parsed.parserView().spans())
        .containsExactly(
            new Span(SpanKind.LITERAL, 7, 10), new Span(SpanKind.QUOTED_IDENTIFIER, 13, 16));
    assertThat(parsed.sql()).isEqualTo(sql);
    assertThat(parsed.toJdbc().sql())
        .isEqualTo("SELECT 'a\n\n\nb',\r\n\"c\"\n\n\nFROM t\nGO\nWHERE a = ?");
  }

  @Test
  void tabsMoveNoPositionAndTheExecutedSqlKeepsThem() {
    String sql = "SELECT\t'a\tb',\t\"c\"\tFROM t\tWHERE a = :a";
    NamedParameterSql parsed = NamedParameterSql.parse(PG, sql);

    assertThat(parsed.parserView().text()).isEqualTo("SELECT '0', \"c\" FROM t WHERE a = :a");
    assertThat(parsed.parserView().spans())
        .containsExactly(
            new Span(SpanKind.LITERAL, 7, 10), new Span(SpanKind.QUOTED_IDENTIFIER, 12, 15));
    assertThat(parsed.sql()).isEqualTo(sql);
    assertThat(parsed.toJdbc().sql()).isEqualTo("SELECT\t'a\tb',\t\"c\"\tFROM t\tWHERE a = ?");
  }

  // ---- 문자열 ----

  @Test
  void everyDialectStringBecomesOnePlaceholderAndPrefixWordsStayCode() {
    assertThat(text(PG, "SELECT 'it''s', E'x\\n', $$a ' b$$, $tag$ -- $tag$, B'01', X'1F', N'n'"))
        .isEqualTo("SELECT '0', '0', '0', '0', B'0', X'0', N'0'");
    assertThat(text(ORA, "SELECT q'[it's]', Q'!x!', nq'<y>', N'z', DATE '2020-01-01' FROM dual"))
        .isEqualTo("SELECT '0', '0', '0', N'0', DATE '0' FROM dual");
    assertThat(text(MS, "SELECT N'한글', 'a''b', 0x1F")).isEqualTo("SELECT N'0', '0', 0x1F");
    assertThat(text(MARIA, "SELECT 'it\\'s', \"say \\\" x\", _utf8mb4'x', X'0F', b'01'"))
        .isEqualTo("SELECT '0', '0', _utf8mb4'0', X'0', b'0'");
    assertThat(text(MARIA, "SELECT 'x\\'; DROP TABLE t; -- ' AS s")).isEqualTo("SELECT '0' AS s");
  }

  @Test
  void adjacentProtectedSpansAreSeparatedByOneSpace() {
    SqlParserView view = view(MARIA, "SELECT 'a'\"b\"`c` FROM t");

    assertThat(view.text()).isEqualTo("SELECT '0' '0' `c` FROM t");
    assertThat(view.spans())
        .containsExactly(
            new Span(SpanKind.LITERAL, 7, 10),
            new Span(SpanKind.LITERAL, 11, 14),
            new Span(SpanKind.QUOTED_IDENTIFIER, 15, 18));
  }

  // ---- 따옴표 식별자 ----

  @Test
  void safeQuotedIdentifiersAreKeptAndReportedAsSpans() {
    SqlParserView pg = view(PG, "SELECT \"a b\", 'x' FROM \"S\".\"T\" WHERE c = :p");
    assertThat(pg.text()).isEqualTo("SELECT \"a b\", '0' FROM \"S\".\"T\" WHERE c = :p");
    assertThat(pg.spans())
        .containsExactly(
            new Span(SpanKind.QUOTED_IDENTIFIER, 7, 12),
            new Span(SpanKind.LITERAL, 14, 17),
            new Span(SpanKind.QUOTED_IDENTIFIER, 23, 26),
            new Span(SpanKind.QUOTED_IDENTIFIER, 27, 30));
    assertThat(text(MS, "SELECT [a b] FROM [dbo].[t]")).isEqualTo("SELECT [a b] FROM [dbo].[t]");
    assertThat(text(MARIA, "SELECT `a` FROM `t`")).isEqualTo("SELECT `a` FROM `t`");
    assertThat(text(ORA, "SELECT \"EMP#\", \"S\".\"NEXTVAL\" FROM dual"))
        .isEqualTo("SELECT \"EMP#\", \"S\".\"NEXTVAL\" FROM dual");
    assertThat(text(MS, "SELECT a FROM [#tmp]")).isEqualTo("SELECT a FROM [#tmp]");
  }

  @Test
  void quotedIdentifiersWithUnsafeContentHaveNoParserView() {
    List<String> unsafe =
        List.of(
            "SELECT \"a\"\"b\" FROM t",
            "SELECT \"a'b\" FROM t",
            "SELECT \"a`b\" FROM t",
            "SELECT \"a[b]\" FROM t",
            "SELECT \"a\\b\" FROM t",
            "SELECT \"a--b\" FROM t",
            "SELECT \"a/*b\" FROM t",
            "SELECT \"a*/b\" FROM t",
            "SELECT \"a//b\" FROM t",
            "SELECT \"a\tb\" FROM t",
            "SELECT \"a\nb\" FROM t");
    for (String sql : unsafe) {
      assertThat(problem(PG, sql)).as(sql).isEqualTo(Problem.UNSAFE_QUOTED_IDENTIFIER);
      assertThat(problem(ORA, sql)).as(sql).isEqualTo(Problem.UNSAFE_QUOTED_IDENTIFIER);
    }
    assertThat(problem(MS, "SELECT [a]]b] FROM t")).isEqualTo(Problem.UNSAFE_QUOTED_IDENTIFIER);
    assertThat(problem(MS, "SELECT [a[b] FROM t")).isEqualTo(Problem.UNSAFE_QUOTED_IDENTIFIER);
    assertThat(problem(MARIA, "SELECT `a``b` FROM t")).isEqualTo(Problem.UNSAFE_QUOTED_IDENTIFIER);
    // 경계: 한 글자짜리 - 와 / 는 괜찮다.
    assertThat(text(PG, "SELECT \"a-b/c*d\" FROM t")).isEqualTo("SELECT \"a-b/c*d\" FROM t");
  }

  // ---- 매개변수와 원문 ----

  @Test
  void parametersStayAsTheyAreAndTheViewIsMadeFromTheSentText() {
    String sql = "SELECT a /* :x */ FROM t WHERE b = :b AND c IN (:ids) AND d = 'e:f'";
    NamedParameterSql parsed = NamedParameterSql.parse(PG, sql);

    assertThat(parsed.parserView().text())
        .isEqualTo("SELECT a          FROM t WHERE b = :b AND c IN (:ids) AND d = '0'");
    assertThat(parsed.sql()).isEqualTo(sql);
    assertThat(parsed.sqlWithoutComments())
        .isEqualTo("SELECT a          FROM t WHERE b = :b AND c IN (:ids) AND d = 'e:f'");
    assertThat(parsed.toJdbc().sql())
        .isEqualTo("SELECT a          FROM t WHERE b = ? AND c IN (?) AND d = 'e:f'");
  }

  @Test
  void theViewIsTheSameEveryTime() {
    NamedParameterSql parsed = NamedParameterSql.parse(ORA, "SELECT q'[x]' /* c */ FROM dual");

    assertThat(parsed.parserView().text()).isEqualTo(parsed.parserView().text());
    assertThat(parsed.parserView().spans()).isEqualTo(parsed.parserView().spans());
  }

  // ---- 만들 수 없는 경우와 SQL 이 보이지 않음 ----

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void lexicalErrorsHaveNoParserViewAndTheMessageIsFixed(DatabaseType type) {
    for (String sql : List.of("SELECT 'qh_marker", "SELECT /* qh_marker", "SELECT '\uD800'")) {
      NamedParameterSql parsed = NamedParameterSql.parse(type, sql);
      for (ThrowingCallable text :
          List.<ThrowingCallable>of(parsed::parserView, parsed::sqlWithoutComments)) {
        assertThat(catchThrowable(text))
            .as(sql)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(NamedParameterSql.NOT_READABLE)
            .hasNoCause();
      }
    }
  }

  @Test
  void mariaDbExecutableCommentsHaveNoParserView() {
    assertThatThrownBy(() -> view(MARIA, "SELECT 1 /*!50000 , sleep(1) */"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(NamedParameterSql.NOT_READABLE);
    NamedParameterSql parsed = NamedParameterSql.parse(MARIA, "SELECT 1 /*!50000 , sleep(1) */");
    assertThatThrownBy(parsed::sqlWithoutComments)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(NamedParameterSql.NOT_READABLE);
  }

  @Test
  void otherFindingsStillHaveAParserView() {
    assertThat(text(PG, "SELECT ? , :1 , $1")).isEqualTo("SELECT ? , :1 , $1");
  }

  @Test
  void toStringShowsNoSqlText() {
    String marker = "qh_marker_view";
    SqlParserView ok = view(PG, "SELECT '" + marker + "', \"" + marker + "\" /* " + marker + " */");
    SqlParserView bad = view(PG, "SELECT U&\"" + marker + "\"");

    assertThat(ok.toString()).doesNotContain(marker).contains("spanCount=2");
    assertThat(bad.toString()).doesNotContain(marker).contains("UNICODE_ESCAPE");
    assertThat(String.valueOf(ok.spans())).doesNotContain(marker);
  }

  @Test
  void spansValidateTheirArguments() {
    assertThatThrownBy(() -> new Span(null, 0, 1))
        .isInstanceOf(NullPointerException.class)
        .hasMessage(SqlParserView.SPAN_KIND_REQUIRED);
    assertThatThrownBy(() -> new Span(SpanKind.LITERAL, -1, 1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage(SqlParserView.SPAN_RANGE);
    assertThatThrownBy(() -> new Span(SpanKind.LITERAL, 2, 1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage(SqlParserView.SPAN_RANGE);
    assertThat(new Span(SpanKind.LITERAL, 1, 1).end()).isEqualTo(1);
  }

  @Test
  void thePlaceholderHasNoQuoteBackslashOrCommentCharacterInside() {
    String inside =
        SqlParserView.LITERAL_PLACEHOLDER.substring(
            1, SqlParserView.LITERAL_PLACEHOLDER.length() - 1);
    assertThat(SqlParserView.LITERAL_PLACEHOLDER).startsWith("'").endsWith("'");
    assertThat(inside).isEqualTo("0").doesNotContain("'", "\"", "`", "\\", "-", "/", "*", "#", "$");
  }

  /** P2-07a: 렉서가 찾은 매개변수의 자리를 이 글의 위치로 옮긴다 (주석과 문자열이 앞의 글자 수를 바꾼다). */
  @Test
  void theParametersKeepTheirPlacesInTheViewText() {
    String sql = "SELECT /* :x */ :a, 'long literal' || :bb -- c\n, \"q\" FROM t WHERE c IN (:ids)";
    for (DatabaseType type : DatabaseType.values()) {
      SqlParserView view = NamedParameterSql.parse(type, sql).parserView();

      assertThat(view.parameters())
          .as("%s", type)
          .extracting(p -> view.text().substring(p.start(), p.end()))
          .containsExactly(":a", ":bb", ":ids");
      assertThat(view.parameters())
          .extracting(ParameterOccurrence::soleInListItem)
          .containsExactly(false, false, true);
    }
    SqlParserView none = NamedParameterSql.parse(PG, "SELECT U&\"x\", :a").parserView();
    assertThat(none.problem()).isPresent();
    assertThat(none.parameters()).isEmpty();
  }
}
