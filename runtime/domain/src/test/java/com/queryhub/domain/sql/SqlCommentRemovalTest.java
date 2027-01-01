package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P2-07a (사람의 결정 Q11 「주석을 빼고 보내기」, AC16): 실행하는 글은 주석을 같은 길이의 공백으로 바꾼 글이고, 검사는 그 글에 한다. DB 의 힌트는
 * 남는다. 공백으로 바꾸면 다르게 읽히는 글은 거부한다.
 */
class SqlCommentRemovalTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  private static String blanks(int count) {
    return " ".repeat(count);
  }

  private static void assertSent(DatabaseType type, String sql, String sent) {
    NamedParameterSql parsed = parse(type, sql);
    assertThat(parsed.findings()).as("%s %s", type, sql).isEmpty();
    assertThat(parsed.sqlWithoutComments()).as("%s %s", type, sql).isEqualTo(sent);
    assertThat(parsed.sql()).as("원문은 그대로다").isSameAs(sql);
  }

  private static void assertNotRemovable(DatabaseType type, String sql, int start) {
    assertThat(parse(type, sql).findings())
        .as("%s %s", type, sql)
        .containsExactly(new SqlLexFinding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, start));
  }

  // ---- 주석은 같은 길이의 공백이 된다 ----

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCommentBecomesBlanksOfTheSameLengthAndKeepsItsLineBreaks(DatabaseType type) {
    assertSent(type, "SELECT a/* c */+b FROM t", "SELECT a       +b FROM t");
    assertSent(type, "a -- :x '\n, :b -- c\r\n", "a " + blanks(7) + "\n, :b " + blanks(4) + "\r\n");
    assertSent(type, "a /* x\ny\r\n\tz */ b", "a     \n \r\n      b");
    assertSent(type, "a/**/b", "a    b");
    assertSent(type, "/* a */", blanks(7));
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aTextWithoutCommentsIsTheSameObject(DatabaseType type) {
    String sql = "SELECT '/* c */', \"-- c\", :a FROM t WHERE a - -1 / 2 * 3 = 1";
    assertThat(parse(type, sql).sqlWithoutComments()).isSameAs(sql);
  }

  @Test
  void eachDialectDecidesWhatIsAComment() {
    assertSent(MARIA, "1 # c\n--1 -- c", "1    \n--1     ");
    assertSent(PG, "1 # 2 --1 -- c\r2", "1 # 2 " + blanks(8) + "\r2");
    assertSent(PG, "1 /* a /* b */ c */ + 2", "1 " + blanks(17) + " + 2");
    assertSent(MS, "1 /* a /* b */ c */ + 2", "1 " + blanks(17) + " + 2");
    assertSent(ORA, "1 /* a /* b */ + 2", "1 " + blanks(12) + " + 2");
    assertSent(ORA, "q'[/* c */]' /* c */", "q'[/* c */]' " + blanks(7));
    assertSent(PG, "$$ -- c\n$$ -- c", "$$ -- c\n$$ " + blanks(4));
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void theParametersKeepTheirPlaces(DatabaseType type) {
    String sql = "/* :x */ :a -- :y\n IN (/*c*/:ids /*d*/)";
    NamedParameterSql parsed = parse(type, sql);

    assertThat(names(parsed)).containsExactly("a", "ids");
    for (ParameterOccurrence occurrence : parsed.occurrences()) {
      String text = ":" + occurrence.name().value();
      assertThat(parsed.sql().startsWith(text, occurrence.start())).isTrue();
      assertThat(parsed.sqlWithoutComments().startsWith(text, occurrence.start())).isTrue();
    }
    assertThat(parsed.occurrences().get(1).soleInListItem()).isTrue();
  }

  // ---- 빼면 다르게 읽히는 글 ----

  @Test
  void mariaDbDashesInFrontOfACommentWouldOpenALineComment() {
    assertNotRemovable(MARIA, "1--/*c*/2", 1);
    assertNotRemovable(MARIA, "1--/*c*/ 2", 1);
    assertNotRemovable(MARIA, "SELECT 1--/*c*/:a", 8);
    assertNotRemovable(MARIA, "1--#c\n+2", 1);
    assertSent(MARIA, "1-/*c*/-2", "1-     -2");
    assertSent(MARIA, "1--2/*c*/", "1--2     ");
    // 다른 방언에서는 -- 가 언제나 주석이다.
    assertSent(PG, "1--/*c*/2", "1" + blanks(8));
  }

  /** 서버는 줄 바꿈을 넘어 이어진 문자열을 앞의 접두사로 읽는다. 블록 주석이 있으면 잇지 않지만 공백만 남으면 잇는다. */
  @Test
  void aPostgreSqlEscapeStringWouldGoOnBehindTheLineBreak() {
    assertThat(kinds(parse(PG, "SELECT E'a' /*c*/\n'b\\'' , pg_sleep(1) --'")))
        .contains(SqlLexFindingKind.AMBIGUOUS_QUOTE);
    assertThat(kinds(parse(PG, "SELECT E'a' /*c\n*/'b'")))
        .containsExactly(SqlLexFindingKind.AMBIGUOUS_QUOTE);
    assertSent(PG, "SELECT E'a' /*c*/, 'b'", "SELECT E'a'      , 'b'");
  }

  /**
   * review A3-R1: 보통의 문자열도 줄 바꿈을 넘어 이어진다. 블록 주석이 사이에 있는 원문은 서버에게 문자열 둘이고 (구문 오류다), 주석을 뺀 글은 하나다.
   * 자리는 사이의 첫 블록 주석이다.
   */
  @Test
  void twoPostgreSqlStringsMustNotJoinBehindARemovedBlockComment() {
    assertNotRemovable(PG, "SELECT 'a' /*\n*/ 'b' FROM t", 11);
    assertNotRemovable(PG, "SELECT 'a'||'b' /*c*/\n'c'", 16);
    assertNotRemovable(PG, "SELECT B'1' /*c*/\n'0'", 12);
    assertNotRemovable(PG, "SELECT DATE '2020-01-0' /*c*/\n'1'", 24);
    for (String prefix : List.of("", "b", "X", "x", "N", "n", "U&", "u&")) {
      assertNotRemovable(PG, prefix + "'1'/*c*/\n'0'", prefix.length() + 3);
    }
    // 줄 바꿈은 주석의 앞, 뒤, 안 어디에 있어도 되고 CR 하나도 줄 바꿈이다. 블록 주석은 중첩된다.
    assertNotRemovable(PG, "'a'\n/*c*/'b'", 4);
    assertNotRemovable(PG, "'a'/*c*/\r'b'", 3);
    assertNotRemovable(PG, "'a' /* /* c */\n*/ 'b'", 4);
    assertNotRemovable(PG, "'a' -- ' /* \n \t\f\u000b/*c*/ 'b'", 17);
    assertNotRemovable(PG, "'a' /*c*/ -- d\n /*e*/'b'", 4);
    assertNotRemovable(PG, "'a'''/*c*/\n'''b'", 5);
    // 짝마다 하나다.
    assertThat(parse(PG, "'a' /*c*/\n'b' /*d*/ 'c'\n/*e*/'d'").findings())
        .containsExactly(
            new SqlLexFinding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, 4),
            new SqlLexFinding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, 24));
  }

  /** 두 글을 서버가 같게 읽으면 받는다: 블록 주석이 없으면 둘 다 잇고, 줄 바꿈이 없거나 사이에 다른 것이 있으면 둘 다 잇지 않는다. */
  @Test
  void stringsThatReadTheSameWithoutTheCommentStay() {
    assertSent(PG, "'a'\n'b'", "'a'\n'b'");
    assertSent(PG, "'a' -- c\n'b'", "'a'     \n'b'");
    assertSent(PG, "'a' /*c*/ 'b'", "'a'       'b'");
    assertSent(PG, "'a' /*c*/\n, 'b'", "'a'      \n, 'b'");
    assertSent(PG, "'a' /*c*/\n", "'a'      \n");
    assertSent(PG, "'a' /*c*/\nx 'b'", "'a'      \nx 'b'");
    assertSent(PG, "'a' /*c*/\nN'b'", "'a'      \nN'b'");
    assertSent(PG, "'a' /*c*/\n\"b\"", "'a'      \n\"b\"");
    assertSent(PG, "\"a\" /*c*/\n'b'", "\"a\"      \n'b'");
    assertSent(PG, "$$a$$ /*c*/\n'b'", "$$a$$      \n'b'");
    assertSent(PG, "'a' /*c*/\n$$b$$", "'a'      \n$$b$$");
    // NBSP 는 PostgreSQL 에게 공백이 아니라 이름의 글자다.
    assertSent(PG, "'a' /*c*/\n 'b'", "'a'      \n 'b'");
    for (DatabaseType type : List.of(MARIA, ORA, MS)) {
      assertSent(type, "'a' /*c*/\n'b'", "'a'      \n'b'");
    }
    assertThat(kinds(parse(PG, "'a' \n/* c")))
        .containsExactly(SqlLexFindingKind.UNTERMINATED_COMMENT);
  }

  /** 주석은 언제나 공백 하나 이상이 되므로 앞뒤의 글자가 붙어 새 토큰이 되지 않는다. */
  @Test
  void theCharactersAroundACommentNeverJoin() {
    for (DatabaseType type : DatabaseType.values()) {
      assertSent(type, "N /*c*/'x'", "N      'x'");
      assertSent(type, "N/*c*/'x'", "N     'x'");
      assertSent(type, ":a/*c*/:b", ":a     :b");
      assertThat(names(parse(type, ":a/*c*/:b"))).containsExactly("a", "b");
      assertThat(names(parse(type, ":a/*c*/b"))).containsExactly("a");
    }
    assertSent(ORA, "q/*c*/'[x]'", "q     '[x]'");
    assertSent(PG, "U&/*c*/'x'", "U&     'x'");
    assertSent(PG, "$/*c*/$", "$     $");
    assertSent(PG, "E/*c*/'a\\'", "E     'a\\'");
    for (DatabaseType type : List.of(PG, MS, MARIA)) {
      assertSent(type, ":/*c*/a", ":     a");
    }
    // Oracle 은 홀로 선 콜론을 드라이버가 자리표로 센다.
    assertThat(kinds(parse(ORA, ":/*c*/a"))).containsExactly(SqlLexFindingKind.AMBIGUOUS_QUOTE);
  }

  /** 렉서의 두 읽기를 견주는 것만 따로 본다: 새 주석, 없어진·생긴·달라진 매개변수의 자리를 돌려준다. */
  @Test
  void theTwoReadingsAreCompared() {
    ParameterOccurrence a = new ParameterOccurrence(new ParameterName("a"), 3, 5, false);
    ParameterOccurrence b = new ParameterOccurrence(new ParameterName("b"), 7, 9, false);
    ParameterOccurrence listB = new ParameterOccurrence(new ParameterName("b"), 7, 9, true);
    int[] none = {};
    int[] hint = {SqlLexer.SPAN_HINT, 1, 2, SqlLexer.SPAN_LITERAL, 4, 6};
    int[] comment = {SqlLexer.SPAN_HINT, 1, 2, SqlLexer.SPAN_COMMENT, 4, 6};

    assertThat(compared(List.of(a, b), List.of(a, b), hint)).isEqualTo(-1);
    assertThat(compared(List.of(), List.of(), none)).isEqualTo(-1);
    assertThat(compared(List.of(a, b), List.of(a, b), comment)).isEqualTo(4);
    assertThat(compared(List.of(a, b), List.of(a), none)).isEqualTo(7);
    assertThat(compared(List.of(a), List.of(a, b), none)).isEqualTo(7);
    assertThat(compared(List.of(a, b), List.of(a, listB), none)).isEqualTo(7);
    assertThat(compared(List.of(a), List.of(b), none)).isEqualTo(3);
  }

  private static int compared(
      List<ParameterOccurrence> original, List<ParameterOccurrence> sent, int[] sentSpans) {
    return NamedParameterSql.readsDifferently(
        new SqlReading(original, List.of(), 0, 1, new int[] {SqlLexer.SPAN_COMMENT, 0, 2}),
        new SqlReading(sent, List.of(), 0, 1, sentSpans));
  }

  /** 받은 글의 발견 사항은 주석을 빼도 남고, 두 읽기가 함께 찾은 것은 하나이며, 순서는 자리의 순서다. */
  @Test
  void theFindingsOfBothReadingsAreReported() {
    assertThat(parse(ORA, "JSON_OBJECT(k : v) -- a\u000bb\n, ?").findings())
        .containsExactly(
            new SqlLexFinding(SqlLexFindingKind.AMBIGUOUS_QUOTE, 14),
            new SqlLexFinding(SqlLexFindingKind.AMBIGUOUS_COMMENT_END, 23),
            new SqlLexFinding(SqlLexFindingKind.POSITIONAL_QUESTION_MARK, 28));
    assertThat(parse(MARIA, "1 /*! 2 */ --/*c*/ ?").findings())
        .containsExactly(
            new SqlLexFinding(SqlLexFindingKind.EXECUTABLE_COMMENT, 2),
            new SqlLexFinding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, 11),
            new SqlLexFinding(SqlLexFindingKind.POSITIONAL_QUESTION_MARK, 19));
  }

  // ---- 힌트 ----

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"MARIADB", "POSTGRESQL", "ORACLE"})
  void aHintDirectlyBehindSelectIsKept(DatabaseType type) {
    for (String sql :
        List.of(
            "SELECT /*+ INDEX(t i) */ a FROM t",
            "select/*+x*/a",
            "SeLeCt\n\t/*+ x ': ?' ; */ :a",
            "SELECT /*+ INDEX(\"T\" \"I\") QB_NAME(`a`) LEADING('t') */ 1",
            "SELECT /*+ '' \"\" `` 'a''b' */ 1",
            "SELECT /*+ a */ /*+ b */ 1",
            "SELECT 1 UNION ALL SELECT /*+ x */ 2",
            "WITH q AS (SELECT /*+ materialize */ 1 FROM t) SELECT /*+ y */ a FROM q",
            "SELECT /*+*/ 1",
            "SELECT /*+ a - b / c * d */ 1")) {
      assertSent(type, sql, sql);
    }
    assertSent(type, "SELECT /* c */ /*+ x */ 1 /* c */", "SELECT         /*+ x */ 1        ");
    assertSent(type, "SELECT -- c\n /*+ x */ 1", "SELECT     \n /*+ x */ 1");
    assertSent(type, "SELECT /*+ x *//*c*/1", "SELECT /*+ x */     1");
  }

  @Test
  void aHintElsewhereIsAnOrdinaryComment() {
    for (DatabaseType type : List.of(MARIA, PG, ORA)) {
      assertSent(type, "SELECT a /*+ x */ FROM t", "SELECT a          FROM t");
      assertSent(type, "SELECT (/*+ x */ 1)", "SELECT (         1)");
      assertSent(type, "SELECT 1 FROM /*+ x */ t", "SELECT 1 FROM          t");
      assertSent(type, "xSELECT /*+ x */ 1", "xSELECT          1");
      assertSent(type, "\"SELECT\" /*+ x */ 1", "\"SELECT\"          1");
      assertSent(type, "SELECTS /*+ x -- {y} */ 1", "SELECTS" + blanks(17) + "1");
      assertSent(type, "SELECT /* + x */ 1", "SELECT           1");
    }
    // SQL Server 에는 주석으로 쓰는 힌트가 없다.
    assertSent(MS, "SELECT /*+ x -- {y} */ 1", "SELECT " + blanks(16) + "1");
  }

  /** pg_hint_plan 은 글의 맨 앞의 힌트도 읽는다. */
  @Test
  void aHintAtTheStartIsKeptOnlyOnPostgreSql() {
    assertSent(PG, "/*+ SeqScan(t) */ SELECT 1", "/*+ SeqScan(t) */ SELECT 1");
    assertSent(PG, " -- c\n/*c*/ /*+ x */ SELECT 1", "     \n      /*+ x */ SELECT 1");
    assertSent(PG, "(/*+ x */ SELECT 1)", "(         SELECT 1)");
    assertNotRemovable(PG, "/*+ {x} */ SELECT 1", 0);
    for (DatabaseType type : List.of(MARIA, ORA, MS)) {
      assertSent(type, "/*+ x */ SELECT 1", "         SELECT 1");
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"MARIADB", "POSTGRESQL", "ORACLE"})
  void aHintWithACommentOpenerOrABraceIsRefused(DatabaseType type) {
    for (String content : List.of(" a -- b ", "-- b", " { ", " } ", " {limit 5} ")) {
      assertNotRemovable(type, "SELECT /*+" + content + "*/ 1", 7);
    }
    String nested = type == PG ? "SELECT /*+ a /* b */ */ 1" : "SELECT /*+ a /* b */ 1";
    assertNotRemovable(type, nested, 7);
  }

  /** review A3-R2: 따옴표 안의 닫는 표시를 건너뛰는 서버가 있어도 힌트의 끝은 하나여야 한다. */
  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"MARIADB", "POSTGRESQL", "ORACLE"})
  void aHintWithAnOpenQuoteOrABackslashIsRefused(DatabaseType type) {
    for (String content :
        List.of(
            "'",
            " x ' ",
            " \" ",
            " ` ",
            " 'a' ' ",
            " \"a' ",
            " \"a'b'\" ",
            " 'a`b' ",
            " `a\"b` ",
            " a\\ ",
            " 'a\\' ",
            "\\")) {
      assertNotRemovable(type, "SELECT /*+" + content + "*/ 1", 7);
    }
    assertNotRemovable(type, "SELECT /*+ QB_NAME(`a*/ ' `) */ LOAD_FILE(1) -- ' FROM t\n", 7);
    // 다른 자리의 것은 보통의 주석이다.
    assertSent(type, "SELECT 1 /*+ ' */", "SELECT 1         ");
    String pairs = " 'a' \"b\"".repeat(12_000);
    assertThat(parse(type, "SELECT /*+" + pairs + " */ 1").hasFindings()).isFalse();
    assertNotRemovable(type, "SELECT /*+" + pairs + " ' */ 1", 7);
  }

  /** 남긴 힌트의 끝은 어떤 따옴표 안의 닫는 표시를 건너뛰든, 그 안의 백슬래시를 이스케이프로 읽든 같은 자리다. 다섯 글자까지의 모든 내용을 본다. */
  @Test
  void everyReaderEndsAKeptHintAtTheSamePlace() {
    String alphabet = "'\"`\\x";
    int kept = 0;
    for (int length = 0; length <= 5; length++) {
      for (int n = 0; n < Math.pow(alphabet.length(), length); n++) {
        StringBuilder content = new StringBuilder();
        for (int rest = n; content.length() < length; rest /= alphabet.length()) {
          content.append(alphabet.charAt(rest % alphabet.length()));
        }
        String beforeTheEnd = "SELECT /*+" + content;
        String sql = beforeTheEnd + "*/ 1, '*/', \"*/\"";
        for (DatabaseType type : List.of(MARIA, PG, ORA)) {
          if (parse(type, sql).hasFindings()) {
            continue;
          }
          kept++;
          for (int reader = 0; reader < 16; reader++) {
            assertThat(endOfHint(sql, reader))
                .as("%s %s %d", type, sql, reader)
                .isEqualTo(beforeTheEnd.length() + 2);
          }
        }
      }
    }
    assertThat(kept).isGreaterThan(200);
  }

  /** {@code reader} 의 비트 1, 2, 4 는 그 안을 건너뛰는 따옴표(작은, 큰, 거꾸로 된)이고 8 은 그 안의 백슬래시를 이스케이프로 읽는 것이다. */
  private static int endOfHint(String sql, int reader) {
    char open = 0;
    for (int i = "SELECT /*+".length(); i < sql.length(); i++) {
      char c = sql.charAt(i);
      int quote = "'\"`".indexOf(c);
      if (open != 0) {
        if (c == open) {
          open = 0;
        } else if (c == '\\' && (reader & 8) != 0) {
          i++;
        }
      } else if (sql.startsWith("*/", i)) {
        return i + 2;
      } else if (quote >= 0 && (reader & (1 << quote)) != 0) {
        open = c;
      }
    }
    return -1;
  }

  /** {@code --+} 도 Oracle 의 힌트지만 줄 끝까지라서 남기지 않고, 말없이 빼지도 않는다. */
  @Test
  void aLineHintIsRefusedOnOracleOnly() {
    assertNotRemovable(ORA, "SELECT --+ INDEX(t i)\n a FROM t", 7);
    assertNotRemovable(ORA, "SELECT/* c */--+x\n 1", 13);
    assertSent(ORA, "SELECT -- + x\n 1", "SELECT       \n 1");
    assertSent(ORA, "SELECT a --+ x\n FROM t", "SELECT a      \n FROM t");
    assertSent(PG, "SELECT --+ x\n 1", "SELECT      \n 1");
    assertSent(MS, "SELECT --+ x\n 1", "SELECT      \n 1");
    assertSent(MARIA, "SELECT --+1", "SELECT --+1");
  }

  // ---- 만든 글의 성질 ----

  private static final String[] FRAGMENTS = {
    "/*",
    "*/",
    "/*c*/",
    "/*c*/",
    "/* :a */",
    "/* ' */",
    "/*c\n*/",
    "/",
    "*",
    "--",
    "-- ",
    "-- c\n",
    "--+",
    "#",
    "\n",
    "\r\n",
    "\r",
    " ",
    " ",
    "'",
    "''",
    "\"",
    "'x'",
    "\"q\"",
    "`",
    "{",
    "}",
    "'{x}'",
    ":a",
    ":b",
    ":a",
    ":",
    "?",
    "x",
    "1",
    "1--",
    "(",
    ")",
    ",",
    "IN (",
    "IN(:l)",
    "SELECT",
    "SELECT ",
    "/*+ h */",
    "/*+ {x} */",
    "/*+",
    "E'",
    "E'a'",
    "$$",
    "$a$",
    "N'x'",
    "q'[",
    "]'",
    "[",
    "]",
    "JSON(",
    "JSON_OBJECT('k' VALUE ",
    " j ",
    " ",
    "한",
    "😀",
    "\u000b"
  };

  /** 발견 사항이 없는 글: 보낼 글은 길이가 같고 주석 안에서만 다르며, 다시 읽어도 주석이 없고 매개변수가 같다. */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void generatedTextsDifferOnlyInsideTheirComments(DatabaseType type) {
    SplittableRandom random = new SplittableRandom(20_261_227L);
    int compared = 0;
    int withComments = 0;
    for (int n = 0; n < 60_000; n++) {
      StringBuilder text = new StringBuilder();
      for (int k = 1 + random.nextInt(12); k > 0; k--) {
        text.append(FRAGMENTS[random.nextInt(FRAGMENTS.length)]);
      }
      String sql = text.toString();
      NamedParameterSql parsed = parse(type, sql);
      if (parsed.hasFindings()) {
        continue;
      }
      compared++;
      String sent = parsed.sqlWithoutComments();
      withComments += sent.equals(sql) ? 0 : 1;
      assertThat(differsOnlyInside(SqlLexer.original(type, sql).scan().spans(), sql, sent))
          .as("%s %s", type, sql)
          .isTrue();
      NamedParameterSql again = parse(type, sent);
      assertThat(again.sqlWithoutComments()).as("%s %s", type, sql).isSameAs(sent);
      assertThat(again.findings()).as("%s %s", type, sql).isEmpty();
      assertThat(again.occurrences()).as("%s %s", type, sql).isEqualTo(parsed.occurrences());
    }

    assertThat(compared).isGreaterThan(12_000);
    assertThat(withComments).isGreaterThan(6_000);
  }

  private static boolean differsOnlyInside(int[] spans, String sql, String sent) {
    if (sql.length() != sent.length()) {
      return false;
    }
    int span = 0;
    for (int i = 0; i < sql.length(); i++) {
      while (span < spans.length && spans[span + 2] <= i) {
        span += 3;
      }
      boolean inside =
          span < spans.length && spans[span] == SqlLexer.SPAN_COMMENT && spans[span + 1] <= i;
      char c = sql.charAt(i);
      char expected = inside && c != '\n' && c != '\r' ? ' ' : c;
      if (sent.charAt(i) != expected) {
        return false;
      }
    }
    return true;
  }
}
