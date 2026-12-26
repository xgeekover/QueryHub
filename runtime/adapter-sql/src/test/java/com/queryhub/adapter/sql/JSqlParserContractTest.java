package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.TokenMgrException;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.PlainSelect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P2-04 F8: 검사기(adapter-sql)가 기대는 JSqlParser 5.4 의 쓰는 길을 고정한다. 라이브러리를 올리면 이 시험이 먼저 본다.
 *
 * <p>진입점은 {@link CCJSqlParserUtil#newParser(String)} 와 {@link
 * CCJSqlParserUtil#parseStatements(CCJSqlParser, ExecutorService)} 다: 한 번만 읽고, 호출한 쪽이 준 실행기의 스레드에서
 * 돈다. {@code CCJSqlParserUtil.parse(String, ...)} 는 쓰지 않는다 (부를 때마다 데몬이 아닌 스레드를 만들고, 두 번 읽을 수 있으며,
 * java.util.logging 으로 INFO 를 남기고, 실패를 SQL 이 든 메시지로 감싼다. ADR-036).
 */
class JSqlParserContractTest {

  @Test
  void oneSelectWithANamedParameterIsParsedOnTheGivenDaemonThread() throws Exception {
    AtomicReference<Thread> parsing = new AtomicReference<>();
    ExecutorService executor =
        Executors.newSingleThreadExecutor(
            task -> {
              Thread thread = new Thread(task, "qh-sql-contract-test");
              thread.setDaemon(true);
              parsing.set(thread);
              return thread;
            });
    try {
      CCJSqlParser parser =
          CCJSqlParserUtil.newParser("SELECT a FROM t WHERE b = :b AND c IN (:ids)")
              .withTimeOut(5_000);

      Statements statements = CCJSqlParserUtil.parseStatements(parser, executor);

      assertThat(statements).hasSize(1);
      assertThat(statements.get(0)).isInstanceOf(PlainSelect.class);
      assertThat(parsing.get()).isNotNull().isNotSameAs(Thread.currentThread());
      assertThat(parsing.get().isDaemon()).isTrue();
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void dialectFeaturesReadBracketIdentifiersAndBackslashEscapes() throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Statements mssql =
          CCJSqlParserUtil.parseStatements(
              CCJSqlParserUtil.newParser("SELECT [a b] FROM [t]").withSquareBracketQuotation(true),
              executor);
      // MariaDB 기본 sql_mode: 역슬래시가 따옴표를 숨기므로 문자열 안의 ; 는 문장 구분자가 아니다.
      Statements mariaDb =
          CCJSqlParserUtil.parseStatements(
              CCJSqlParserUtil.newParser("SELECT 'it\\'s ; x' AS s")
                  .withBackslashEscapeCharacter(true),
              executor);

      assertThat(mssql).hasSize(1);
      assertThat(mssql.get(0)).isInstanceOf(PlainSelect.class);
      assertThat(mariaDb).hasSize(1);
      assertThat(mariaDb.get(0)).isInstanceOf(PlainSelect.class);
    } finally {
      executor.shutdownNow();
    }
  }

  /**
   * 검사기 설정({@link JSqlParserSqlInspector#configure})의 토큰 줄을 글로 적는다: 토큰마다 {@code 종류[글]@시작(1 부터)}, 붙은
   * 주석은 {@code SPECIAL 종류[글]}.
   */
  private static String tokens(DatabaseType type, String sql) {
    CCJSqlParser parser =
        JSqlParserSqlInspector.configure(type, CCJSqlParserUtil.newParser(sql), 5_000);
    List<String> out = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      Token token = parser.getNextToken();
      for (Token special = token.specialToken; special != null; special = special.specialToken) {
        out.add("SPECIAL " + name(special) + "[" + special.image + "]");
      }
      if (token.kind == CCJSqlParserConstants.EOF) {
        out.add("EOF");
        break;
      }
      out.add(name(token) + "[" + token.image + "]@" + token.absoluteBegin);
    }
    return String.join(" ", out);
  }

  private static String name(Token token) {
    String image = CCJSqlParserConstants.tokenImage[token.kind];
    return image.startsWith("<") ? image.substring(1, image.length() - 1) : image;
  }

  // P2-04 cycle 2: ParserViewGuard 가 기대는 토큰 규칙 (검사기 설정, 방언 설정과 관계없는 것은 모든 방언에서).

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void lineCommentsStartAtDoubleDashOrDoubleSlashAndEndAtCrOrLf(DatabaseType type) {
    assertThat(tokens(type, "SELECT 1 --1"))
        .isEqualTo("K_SELECT[SELECT]@1 S_LONG[1]@8 SPECIAL LINE_COMMENT[--1] EOF");
    assertThat(tokens(type, "SELECT 1 // x\r, 2"))
        .isEqualTo(
            "K_SELECT[SELECT]@1 S_LONG[1]@8 SPECIAL LINE_COMMENT[// x] K_COMMA[,]@15 S_LONG[2]@17 EOF");
    assertThat(tokens(type, "SELECT 1 -- x\n, 2"))
        .isEqualTo(
            "K_SELECT[SELECT]@1 S_LONG[1]@8 SPECIAL LINE_COMMENT[-- x] K_COMMA[,]@15 S_LONG[2]@17 EOF");
  }

  /**
   * P2-06a (D-P206-4): 문장 구분자 토큰의 글은 {@code ;}, 이어진 LF 셋, 앞뒤가 LF 인 {@code GO} 와 {@code /} 넷이다. 그래서
   * 파서용 글은 코드의 LF 와 CR 을 공백으로 바꾼다 (탭도, D-P206-5). 파서를 올려 여기서 실패하면 {@code SqlParserView} 의 그 규칙을 다시
   * 본다.
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void theSeparatorTokenAlsoReadsLineFeeds(DatabaseType type) {
    for (String separator : List.of(";", "\n\n\n", "\nGO\n", "\ngo\n", "\n/\n")) {
      assertThat(tokens(type, "a" + separator + "b"))
          .isEqualTo(
              "S_IDENTIFIER[a]@1 ST_SEMICOLON["
                  + separator
                  + "]@2 S_IDENTIFIER[b]@"
                  + (2 + separator.length())
                  + " EOF");
    }
    for (String gap : List.of("\n\n", "\r\n\r\n\r\n", "\r\r\r", "\n \n\t\n", "   ")) {
      assertThat(tokens(type, "a" + gap + "b"))
          .isEqualTo("S_IDENTIFIER[a]@1 S_IDENTIFIER[b]@" + (2 + gap.length()) + " EOF");
    }
    assertThat(tokens(type, "a GO b"))
        .isEqualTo("S_IDENTIFIER[a]@1 S_IDENTIFIER[GO]@3 S_IDENTIFIER[b]@6 EOF");
  }

  /** 유니코드의 공백, 제어 문자, 서식 문자 (Java 의 두 가지 공백을 모두 본다). */
  static boolean isSpaceControlOrFormat(int c) {
    return Character.isWhitespace(c)
        || Character.isSpaceChar(c)
        || Character.isISOControl(c)
        || Character.getType(c) == Character.FORMAT;
  }

  /**
   * P2-06a (D-P206-5): 렉서가 토큰 사이에서 건너뛰는 글자는 공백, 탭, LF, CR 뿐이다. U+0001 은 설정과 관계없이 줄 주석을 연다. 파서를 올려
   * 여기서 실패하면 {@code SqlParserView} 가 공백으로 바꾸는 글자를 다시 본다.
   */
  @Test
  void onlySpaceTabLineFeedAndCarriageReturnAreSkipped() {
    List<Integer> skipped = new ArrayList<>();
    for (int c = 0; c <= Character.MAX_VALUE; c++) {
      if (Character.isSurrogate((char) c)) {
        continue;
      }
      try {
        if (tokens(DatabaseType.MSSQL, "a" + (char) c + "b")
            .equals("S_IDENTIFIER[a]@1 S_IDENTIFIER[b]@3 EOF")) {
          skipped.add(c);
        }
      } catch (TokenMgrException e) {
        // 렉서가 읽지 못하는 글자다.
      }
    }
    assertThat(skipped).containsExactly((int) '\t', (int) '\n', (int) '\r', (int) ' ');
    assertThat(tokens(DatabaseType.MSSQL, "a \u0001 b"))
        .startsWith("S_IDENTIFIER[a]@1 SPECIAL ")
        .endsWith(" b] EOF");
  }

  /** 낱말이 여럿인 키워드 토큰의 사이에 렉서가 받는 공백·제어·서식 글자도 그 넷뿐이다. */
  @Test
  void keywordTokensAreJoinedOnlyByTheSkippedCharacters() {
    List<String> words = ParserKeywords.all().stream().filter(word -> word.contains(" ")).toList();
    assertThat(words)
        .contains("NEXT VALUE FOR", "NEXTVAL FOR", "WITH TIES")
        .hasSizeGreaterThan(100);
    Set<Integer> inside = new TreeSet<>();
    for (int c = 0; c <= Character.MAX_VALUE; c++) {
      if (!isSpaceControlOrFormat(c)) {
        continue;
      }
      for (String word : words) {
        String text = word.replace(' ', (char) c);
        try {
          Token first = ParserKeywords.tokens(DatabaseType.MSSQL, text).next;
          // 서식 문자는 이름의 글자라 글 전체가 이름 하나가 된다. 키워드로 읽힌 것만 센다.
          if (first.image.equals(text)
              && first.kind != CCJSqlParserConstants.S_IDENTIFIER
              && first.next.kind == CCJSqlParserConstants.EOF) {
            inside.add(c);
          }
        } catch (TokenMgrException e) {
          // 렉서가 읽지 못하는 글자다.
        }
      }
    }
    assertThat(inside).containsExactly((int) '\t', (int) '\n', (int) '\r', (int) ' ');
  }

  /** 키워드가 아닌 토큰의 종류마다 글 하나 이상. */
  private static final List<String> OTHER_TOKENS =
      List.of(
          // 이름, 숫자, 매개변수
          "a",
          "@a",
          "#a",
          "$t$a$t$",
          "\"a\"",
          "`a`",
          "[a]",
          "1",
          "1.5",
          ".5",
          "1.",
          "1e5",
          "0x0A",
          "$1",
          // 문자열과 접두사
          "'0'",
          "N'0'",
          "E'0'",
          "R'0'",
          "B'0'",
          "RB'0'",
          "_utf8'0'",
          "$$0$$",
          "q'[0]'",
          "nq'(0)'",
          "X'0'",
          "x'0A'",
          "X''",
          "X'0' '0'",
          // 기호
          "(",
          ")",
          "{",
          "}",
          ":",
          ">=",
          "<=>",
          "<=",
          "<>",
          "!=",
          "^=",
          "||",
          "|",
          "^",
          "/",
          "<<",
          ">>",
          "&&",
          "&>",
          "<&",
          "#",
          "=",
          "..",
          ".",
          "...",
          "%",
          "|>",
          "<",
          ">",
          "*",
          "]",
          "?",
          "!",
          "+",
          "*=",
          "=*",
          "@@",
          "~",
          "~*",
          "!~",
          "!~*",
          "@>",
          "<@",
          "?|",
          "?&",
          "-",
          "-#",
          "<->",
          "<#>",
          "->",
          "&",
          "{d",
          "{t",
          "{ts",
          "::",
          "->>",
          "#>",
          "#>>",
          ";");

  /**
   * 렉서가 내지 않는 종류: {@code ParserReadingCorpusTest} 의 사본에 까닭이 있다. {@code [} 는 SQL Server 설정에서 이름을 연다.
   */
  private static final Set<String> NEVER_READ =
      Set.of(
          "DIGIT",
          "HEX_VALUE",
          "HEX_DIGIT",
          "SPECIAL_ESC",
          "ESC",
          "LETTER",
          "CJK",
          "PART_LETTER",
          "PART_LETTER_NO_DOLLAR",
          "UnicodeIdentifierStart",
          "UnicodeIdentifierExtend",
          "Ll",
          "Lm",
          "Lo",
          "Lt",
          "Lu",
          "Nl",
          "Cf",
          "Mc",
          "Mn",
          "Nd",
          "Pc",
          "EOF",
          "MIN_NON_RESERVED_WORD",
          "MAX_NON_RESERVED_WORD",
          "WHITESPACE",
          "LINE_COMMENT",
          "HASH_LINE_COMMENT",
          "/*",
          "MULTI_LINE_COMMENT",
          "S_DOLLAR_QUOTED_STRING",
          "[");

  /**
   * P2-06a cycle 2 (D-P206-8): 끝난 뒤의 공백까지 글에 담는 토큰은 {@code X'...'} 뿐이고, 담는 글자도 공백뿐이다 (탭, LF, CR 은
   * 담지 않는다). {@link ParserViewGuard} 가 그 공백을 빼고 센다. 모든 토큰 종류를 본다. 파서를 올려 여기서 실패하면 {@code endOf} 를
   * 다시 본다.
   */
  @Test
  void onlyHexLiteralsReadSpacesBehindTheirEnd() {
    List<String> samples = new ArrayList<>(ParserKeywords.all());
    samples.addAll(OTHER_TOKENS);
    Set<String> kindsSeen = new TreeSet<>();
    Set<String> readBehind = new TreeSet<>();
    for (String sample : samples) {
      for (char c : new char[] {' ', '\t', '\n', '\r'}) {
        // 뒤에 무엇이 오든 같다: 글의 끝, 이름.
        for (String rest : List.of("", "" + c, "a")) {
          CCJSqlParser parser = CCJSqlParserUtil.newParser(sample + c + rest);
          Token token = parser.withSquareBracketQuotation(true).getNextToken();
          kindsSeen.add(name(token).replaceAll("^\"|\"$", ""));
          assertThat(token.image).as(sample).startsWith(sample);
          if (token.image.length() > sample.length()) {
            assertThat(token.image.strip()).isEqualTo(sample);
            readBehind.add(name(token) + " " + sample + " U+" + Integer.toHexString(c));
          }
        }
      }
    }
    assertThat(readBehind)
        .containsExactlyInAnyOrder(
            "S_HEX X'0' U+20", "S_HEX x'0A' U+20", "S_HEX X'' U+20", "S_HEX X'0' '0' U+20");
    Set<String> notSeen = new TreeSet<>(ParserKeywords.kinds());
    notSeen.removeAll(kindsSeen);
    notSeen.removeIf(kind -> kind.startsWith("TYPE_"));
    assertThat(notSeen).containsExactlyInAnyOrderElementsOf(NEVER_READ);
  }

  /** {@code X'0'} 의 토큰: 뒤의 공백과, 공백을 사이에 둔 자리표까지 하나다. 다른 자리표는 따옴표에서 끝난다. */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aHexLiteralTokenHoldsTheSpacesAndLiteralsBehindIt(DatabaseType type) {
    assertThat(tokens(type, "X'0'  AND")).isEqualTo("S_HEX[X'0'  ]@1 K_AND[AND]@7 EOF");
    assertThat(tokens(type, "X'0'AND")).isEqualTo("S_HEX[X'0']@1 K_AND[AND]@5 EOF");
    assertThat(tokens(type, "X'0' ")).isEqualTo("S_HEX[X'0' ]@1 EOF");
    assertThat(tokens(type, "X'0' '0' a")).isEqualTo("S_HEX[X'0' '0' ]@1 S_IDENTIFIER[a]@10 EOF");
    assertThat(tokens(type, "0x0A a")).isEqualTo("S_HEX[0x0A]@1 S_IDENTIFIER[a]@6 EOF");
    assertThat(tokens(type, "N'0' a")).isEqualTo("S_CHAR_LITERAL[N'0']@1 S_IDENTIFIER[a]@6 EOF");
  }

  /**
   * P2-06a cycle 2 (D-P206-9): 이름이나 {@code *} 뒤에서 글이 렉서가 읽지 못하는 글자 하나로 끝나면 파서는 그 글자를 말없이 버리고 문장을
   * 받는다. 렉서의 예외를 그 다음의 토큰을 미리 볼 때 삼키기 때문이다. 뒤에 공백 하나라도 더 있거나 앞이 다른 것이면 실패한다. {@link
   * ParserViewGuard#tokensMatch} 가 토큰 사이와 끝의 글을 본다.
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anUnreadableLastCharacterBehindANameIsDroppedWithoutAnError(DatabaseType type)
      throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      for (String c : List.of("\\", "\u0000", "\u2603", "\uFF1B", "\u00A0")) {
        CCJSqlParser parser = parser(type, "SELECT a FROM t " + c);
        Token first = parser.token;
        assertThat(CCJSqlParserUtil.parseStatements(parser, executor)).hasSize(1);
        Token table = first.next.next.next.next;
        assertThat(table.image).isEqualTo("t");
        assertThat(table.next.kind).isEqualTo(CCJSqlParserConstants.EOF);

        assertThatExceptionOfType(TokenMgrException.class)
            .isThrownBy(() -> tokens(type, "SELECT a FROM t " + c));
        for (String sql : List.of("SELECT a FROM t " + c + " ", "SELECT 1 " + c, c + " SELECT a")) {
          assertThatExceptionOfType(JSQLParserException.class)
              .isThrownBy(() -> CCJSqlParserUtil.parseStatements(parser(type, sql), executor));
        }
      }
    } finally {
      executor.shutdownNow();
    }
  }

  private static CCJSqlParser parser(DatabaseType type, String sql) {
    return JSqlParserSqlInspector.configure(type, CCJSqlParserUtil.newParser(sql), 5_000);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void blockCommentsNestInEveryDialect(DatabaseType type) {
    assertThat(tokens(type, "SELECT 1 /* /* */ , 2 */ , 3"))
        .isEqualTo(
            "K_SELECT[SELECT]@1 S_LONG[1]@8 SPECIAL MULTI_LINE_COMMENT[/* /* */ , 2 */]"
                + " K_COMMA[,]@26 S_LONG[3]@28 EOF");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void hashIsNotACommentWithTheInspectorSettings(DatabaseType type) {
    assertThat(tokens(type, "SELECT 1 # x"))
        .isEqualTo("K_SELECT[SELECT]@1 S_LONG[1]@8 S_HASH_OPERATOR[#]@10 S_IDENTIFIER[x]@12 EOF");
    assertThat(tokens(type, "SELECT a FROM #tmp")).contains("S_IDENTIFIER[#tmp]@15");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void stringAndQuotedIdentifierTokens(DatabaseType type) {
    // 태그 없는 달러 인용은 방언과 관계없이 문자열이고, 태그 있는 것은 식별자다.
    assertThat(tokens(type, "SELECT $$a$$"))
        .isEqualTo("K_SELECT[SELECT]@1 S_CHAR_LITERAL[$$a$$]@8 EOF");
    assertThat(tokens(type, "SELECT $t$a$t$"))
        .isEqualTo("K_SELECT[SELECT]@1 S_IDENTIFIER[$t$a$t$]@8 EOF");
    // q-quote 는 ' 도 구분자로 받고 마지막 닫는 글자까지 읽는다: 그래서 자리표는 '' 가 아니다.
    assertThat(tokens(type, "SELECT q'', 1, ''"))
        .isEqualTo("K_SELECT[SELECT]@1 S_CHAR_LITERAL[q'', 1, '']@8 EOF");
    // 자리표 '0' 은 접두사가 붙어도 토큰 하나다. 두 자리표 사이의 공백이 둘을 가른다.
    assertThat(tokens(type, "SELECT '0', N'0', X'0', B'0', E'0', DATE '0'"))
        .isEqualTo(
            "K_SELECT[SELECT]@1 S_CHAR_LITERAL['0']@8 K_COMMA[,]@11 S_CHAR_LITERAL[N'0']@13"
                + " K_COMMA[,]@17 S_HEX[X'0']@19 K_COMMA[,]@23 S_CHAR_LITERAL[B'0']@25"
                + " K_COMMA[,]@29 S_CHAR_LITERAL[E'0']@31 K_COMMA[,]@35"
                + " K_DATETIMELITERAL[DATE]@37 S_CHAR_LITERAL['0']@42 EOF");
    assertThat(tokens(type, "SELECT '0' '0'"))
        .isEqualTo("K_SELECT[SELECT]@1 S_CHAR_LITERAL['0']@8 S_CHAR_LITERAL['0']@12 EOF");
    assertThat(tokens(type, "SELECT '0''0'"))
        .isEqualTo("K_SELECT[SELECT]@1 S_CHAR_LITERAL['0''0']@8 EOF");
    assertThat(tokens(type, "SELECT `a`, \"b\""))
        .isEqualTo(
            "K_SELECT[SELECT]@1 S_QUOTED_IDENTIFIER[`a`]@8 K_COMMA[,]@11 S_QUOTED_IDENTIFIER[\"b\"]@13 EOF");
    assertThat(tokens(type, "SELECT U&\"x\""))
        .isEqualTo(
            "K_SELECT[SELECT]@1 S_IDENTIFIER[U]@8 \"&\"[&]@9 S_QUOTED_IDENTIFIER[\"x\"]@10 EOF");
  }

  @Test
  void bracketsAreIdentifiersOnlyWithTheSqlServerSettings() {
    assertThat(tokens(DatabaseType.MSSQL, "SELECT [a b]"))
        .isEqualTo("K_SELECT[SELECT]@1 S_QUOTED_IDENTIFIER[[a b]]@8 EOF");
    assertThat(tokens(DatabaseType.POSTGRESQL, "SELECT a[1]"))
        .isEqualTo("K_SELECT[SELECT]@1 S_IDENTIFIER[a]@8 \"[\"[[]@9 S_LONG[1]@10 \"]\"[]]@11 EOF");
  }
}
