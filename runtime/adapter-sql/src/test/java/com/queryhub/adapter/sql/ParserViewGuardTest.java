package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.SqlParserView;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P2-04 cycle 2: 파서용 글을 JSqlParser 가 DB 와 같은 경계로 읽는지 보는 두 단계 ({@link ParserViewGuard}). 두 번째 단계(토큰
 * 줄)는 첫 번째 단계를 거치지 않은 글로도 시험한다: 첫 단계가 모르는 규칙이 있어도 두 번째 단계가 거부한다.
 */
class ParserViewGuardTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  private static ExecutorService executor;

  @BeforeAll
  static void startExecutor() {
    executor = Executors.newSingleThreadExecutor();
  }

  @AfterAll
  static void stopExecutor() {
    executor.shutdownNow();
  }

  private static SqlParserView view(DatabaseType type, String sql) {
    return NamedParameterSql.parse(type, sql).parserView();
  }

  /** 검사기와 같은 설정으로 파서용 글을 읽고 두 번째 단계의 답을 돌려준다. */
  private static boolean parsedTokensMatch(DatabaseType type, SqlParserView view) throws Exception {
    CCJSqlParser parser =
        JSqlParserSqlInspector.configure(type, CCJSqlParserUtil.newParser(view.text()), 5_000);
    Token first = parser.token;
    CCJSqlParserUtil.parseStatements(parser, executor);
    return ParserViewGuard.tokensMatch(first, view);
  }

  private static Token token(int kind, String image, int zeroBasedStart) {
    Token token = new Token(kind, image);
    token.absoluteBegin = zeroBasedStart + 1;
    token.absoluteEnd = zeroBasedStart + image.length();
    return token;
  }

  private static Token chain(Token... tokens) {
    Token first = new Token();
    Token previous = first;
    for (Token token : tokens) {
      previous.next = token;
      previous = token;
    }
    return first;
  }

  private static Token eof(int zeroBasedStart) {
    return token(CCJSqlParserConstants.EOF, "", zeroBasedStart);
  }

  // ---- 1 단계: 코드에 남은 JSqlParser 만의 여는 글자 ----

  @Test
  void parserOnlyOpenersInDbCodeAreFound() {
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(MARIA, view(MARIA, "SELECT 1 --1")))
        .isTrue();
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(PG, view(PG, "SELECT 1 // x"))).isTrue();
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(PG, view(PG, "SELECT `a` FROM t"))).isTrue();
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(ORA, view(ORA, "SELECT $$ a $$ FROM t")))
        .isTrue();
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(MS, view(MS, "SELECT 1 `x` FROM t")))
        .isTrue();
  }

  @Test
  void dbCommentsLiteralsAndOrdinaryOperatorsAreNotOpeners() {
    assertThat(
            ParserViewGuard.codeHasParserOnlyOpener(
                MARIA, view(MARIA, "SELECT '--', \"//\", `a` FROM t -- x")))
        .isFalse();
    assertThat(
            ParserViewGuard.codeHasParserOnlyOpener(
                PG, view(PG, "SELECT 2 - -1, 4 / 2, a[1] FROM t")))
        .isFalse();
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(PG, view(PG, "SELECT $$ -- $$, $t$ ' $t$")))
        .isFalse();
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(MS, view(MS, "SELECT [a-b] FROM [t]")))
        .isFalse();
    // 보호 구간을 사이에 둔 두 글자는 한 쌍이 아니다.
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(PG, view(PG, "SELECT 1 -'0'-1"))).isFalse();
  }

  @Test
  void aBracketIsAnOpenerOnlyForTheSqlServerSettings() {
    SqlParserView pg = view(PG, "SELECT a[1] FROM t");

    assertThat(ParserViewGuard.codeHasParserOnlyOpener(PG, pg)).isFalse();
    assertThat(ParserViewGuard.codeHasParserOnlyOpener(MS, pg)).isTrue();
  }

  // ---- 숫자에 붙은 낱말 (P2-05, D-P205-12) ----

  private static boolean glued(DatabaseType type, Token... tokens) {
    return ParserViewGuard.hasGluedNumber(type, chain(tokens));
  }

  /** 세 숫자 종류를 모두 본다. 지금의 파서는 점 없는 숫자에 붙은 글자를 이름 하나로 읽으므로 토큰을 만들어 본다. */
  @Test
  void aWordDirectlyBehindAnyKindOfNumberIsGlued() {
    int name = CCJSqlParserConstants.S_IDENTIFIER;
    for (DatabaseType type : DatabaseType.values()) {
      for (int kind :
          new int[] {
            CCJSqlParserConstants.S_LONG,
            CCJSqlParserConstants.S_DOUBLE,
            CCJSqlParserConstants.S_HEX
          }) {
        for (String word : new String[] {"a", "Z", "_a", "#a", "@a", "$a", "\u00E9"}) {
          assertThat(glued(type, token(kind, "5", 0), token(name, word, 1), eof(3)))
              .as("%s %d %s", type, kind, word)
              .isTrue();
          assertThat(glued(type, token(kind, "5", 0), token(name, word, 2), eof(4))).isFalse();
        }
        // 기호, 따옴표, 이름의 글자가 없는 연산자, 글의 끝은 낱말이 아니다.
        for (String other : new String[] {"+", ",", ")", ".", "'x'", "\"x\"", "[x]", "@>", "#>"}) {
          assertThat(glued(type, token(kind, "5", 0), token(name, other, 1), eof(4)))
              .as("%s %d %s", type, kind, other)
              .isFalse();
        }
        assertThat(glued(type, token(kind, "5", 0), eof(1))).isFalse();
      }
      // 숫자가 아닌 토큰에 붙은 낱말은 보지 않는다.
      assertThat(glued(type, token(name, ")", 0), token(name, "a", 1), eof(2))).isFalse();
      // 낱말 바로 뒤의 숫자는 MariaDB 에서만 본다.
      Token point = token(CCJSqlParserConstants.S_DOUBLE, ".5", 3);
      assertThat(glued(type, token(CCJSqlParserConstants.K_NOT, "NOT", 0), point, eof(5)))
          .as("%s NOT.5", type)
          .isEqualTo(type == MARIA);
    }
    assertThat(ParserViewGuard.hasGluedNumber(MS, new Token())).isFalse();
  }

  // ---- 2 단계: 실제로 읽은 토큰의 줄 ----

  @Test
  void parsedViewsOfOrdinarySqlMatch() throws Exception {
    assertThat(
            parsedTokensMatch(
                PG,
                view(
                    PG, "SELECT 'a', E'b', $$c$$, N'd', X'0F', \"q\" /* x */ FROM t WHERE e = :e")))
        .isTrue();
    assertThat(
            parsedTokensMatch(
                ORA, view(ORA, "SELECT q'[a]', nq'{b}', DATE '2020-01-01' FROM dual")))
        .isTrue();
    assertThat(parsedTokensMatch(MS, view(MS, "SELECT N'x', [a b], 0x1F FROM [t] -- c"))).isTrue();
    assertThat(
            parsedTokensMatch(
                MARIA, view(MARIA, "SELECT 'a' 'b', \"c\", _utf8mb4'd', b'01', `e` FROM t # c")))
        .isTrue();
  }

  @Test
  void aParserOnlyCommentInDbCodeIsCaughtWithoutTheFirstStage() throws Exception {
    // 1 단계를 건너뛰고 읽어도: JSqlParser 는 --1 을 주석으로 읽어 EOF 에 붙인다.
    assertThat(parsedTokensMatch(MARIA, view(MARIA, "SELECT 1 --1"))).isFalse();
    assertThat(parsedTokensMatch(PG, view(PG, "SELECT 1 // x"))).isFalse();
    assertThat(parsedTokensMatch(MARIA, view(MARIA, "SELECT 1 --1\n, 2"))).isFalse();
  }

  @Test
  void aParserOnlyQuoteInDbCodeIsCaughtWithoutTheFirstStage() throws Exception {
    assertThat(parsedTokensMatch(PG, view(PG, "SELECT `a` FROM t"))).isFalse();
    assertThat(parsedTokensMatch(ORA, view(ORA, "SELECT $$a$$ FROM dual"))).isFalse();
  }

  @Test
  void aNullOrBrokenChainDoesNotMatch() {
    SqlParserView view = view(PG, "SELECT 1");

    assertThat(ParserViewGuard.tokensMatch(null, view)).isFalse();
    assertThat(
            ParserViewGuard.tokensMatch(
                chain(token(CCJSqlParserConstants.K_SELECT, "SELECT", 0)), view))
        .isFalse();
  }

  @Test
  void aHandBuiltChainMatchesOnlyWhenEveryTokenSitsOnTheText() {
    SqlParserView view = view(PG, "SELECT 'a', \"b\"");
    assertThat(view.text()).isEqualTo("SELECT '0', \"b\"");
    int select = CCJSqlParserConstants.K_SELECT;
    int literal = CCJSqlParserConstants.S_CHAR_LITERAL;
    int comma = CCJSqlParserConstants.K_COMMA;
    int quoted = CCJSqlParserConstants.S_QUOTED_IDENTIFIER;

    Token good =
        chain(
            token(select, "SELECT", 0),
            token(literal, "'0'", 7),
            token(comma, ",", 10),
            token(quoted, "\"b\"", 12),
            eof(15));
    assertThat(ParserViewGuard.tokensMatch(good, view)).isTrue();

    // 글이 다른 자리.
    Token shifted =
        chain(
            token(select, "SELECT", 0),
            token(literal, "'0'", 8),
            token(comma, ",", 11),
            token(quoted, "\"b\"", 12),
            eof(15));
    assertThat(ParserViewGuard.tokensMatch(shifted, view)).isFalse();

    // 두 구간을 한 토큰이 덮는다.
    Token swallowing = chain(token(select, "SELECT", 0), token(literal, "'0', \"b\"", 7), eof(15));
    assertThat(ParserViewGuard.tokensMatch(swallowing, view)).isFalse();

    // 구간을 덮는 토큰이 없다.
    Token skipping = chain(token(select, "SELECT", 0), token(comma, ",", 10), eof(15));
    assertThat(ParserViewGuard.tokensMatch(skipping, view)).isFalse();

    // 따옴표 식별자 구간을 문자열 토큰이 덮는다.
    Token wrongKind =
        chain(
            token(select, "SELECT", 0),
            token(literal, "'0'", 7),
            token(comma, ",", 10),
            token(literal, "\"b\"", 12),
            eof(15));
    assertThat(ParserViewGuard.tokensMatch(wrongKind, view)).isFalse();

    // 겹치는 토큰.
    Token overlapping =
        chain(
            token(select, "SELECT", 0),
            token(CCJSqlParserConstants.S_IDENTIFIER, "ECT", 3),
            token(literal, "'0'", 7),
            token(comma, ",", 10),
            token(quoted, "\"b\"", 12),
            eof(15));
    assertThat(ParserViewGuard.tokensMatch(overlapping, view)).isFalse();

    // 주석이 붙은 토큰.
    Token commented =
        chain(
            token(select, "SELECT", 0),
            token(literal, "'0'", 7),
            token(comma, ",", 10),
            token(quoted, "\"b\"", 12),
            eof(15));
    Token end = commented.next.next.next.next.next;
    end.specialToken = new Token(CCJSqlParserConstants.LINE_COMMENT, "-- x");
    assertThat(ParserViewGuard.tokensMatch(commented, view)).isFalse();
  }

  /** P2-06a cycle 2 (D-P206-9): 토큰이 아닌 글은 어디에 있든 공백뿐이어야 한다. */
  @Test
  void onlySpacesMayStandBetweenTheTokens() {
    for (String c : new String[] {"\\", "\u0000", "\u2603", "\uFF1B", "\u00A0", "x", "+", ""}) {
      boolean onlySpaces = c.isEmpty();
      int at = c.length();
      assertThat(gapsFit(" " + c + " SELECT a", 2 + at, 9 + at))
          .as("첫 토큰 앞 %s", c)
          .isEqualTo(onlySpaces);
      assertThat(gapsFit("SELECT " + c + " a", 0, 8 + at)).as("토큰 사이 %s", c).isEqualTo(onlySpaces);
      assertThat(gapsFit("SELECT a" + c, 0, 7)).as("마지막 토큰 바로 뒤 %s", c).isEqualTo(onlySpaces);
      assertThat(gapsFit("SELECT a " + c, 0, 7)).as("마지막 토큰 뒤 %s", c).isEqualTo(onlySpaces);
    }
  }

  /** {@code SELECT} 와 {@code a} 두 토큰뿐인 줄이 글과 맞는가. */
  private static boolean gapsFit(String sql, int select, int a) {
    Token first =
        chain(
            token(CCJSqlParserConstants.K_SELECT, "SELECT", select),
            token(CCJSqlParserConstants.S_IDENTIFIER, "a", a),
            eof(sql.length()));
    return ParserViewGuard.tokensMatch(first, view(ORA, sql));
  }

  /** P2-06a cycle 2 (D-P206-8): {@code X'...'} 토큰은 닫는 따옴표에서 끝난다. 뒤의 공백은 자리표도 낱말도 아니다. */
  @Test
  void aHexTokenEndsAtItsClosingQuote() throws Exception {
    for (DatabaseType type : DatabaseType.values()) {
      assertThat(parsedTokensMatch(type, view(type, "SELECT X'0A' AS x, X'0B'  FROM t")))
          .as("%s", type)
          .isTrue();
      assertThat(parsedTokensMatch(type, view(type, "SELECT X'0A' "))).as("%s", type).isTrue();
      // 토큰 하나가 자리표 둘을 덮는다.
      assertThat(parsedTokensMatch(type, view(type, "SELECT X'0A' '0B' FROM t"))).isFalse();
      assertThat(parsedTokensMatch(type, view(type, "SELECT X'0A' '0B' "))).isFalse();

      int hex = CCJSqlParserConstants.S_HEX;
      int name = CCJSqlParserConstants.S_IDENTIFIER;
      assertThat(glued(type, token(hex, "X'0' ", 0), token(name, "a", 5), eof(6))).isFalse();
      assertThat(glued(type, token(hex, "X'0'   ", 0), token(name, "a", 7), eof(8))).isFalse();
      assertThat(glued(type, token(hex, "X'0'", 0), token(name, "a", 5), eof(6))).isFalse();
      assertThat(glued(type, token(hex, "X'0'", 0), token(name, "a", 4), eof(5))).isTrue();
    }
  }

  @Test
  void aLiteralTokenMayCarryOnlyAWordPrefix() {
    SqlParserView view = view(PG, "SELECT N'a'");
    assertThat(view.text()).isEqualTo("SELECT N'0'");
    int literal = CCJSqlParserConstants.S_CHAR_LITERAL;

    Token prefixed =
        chain(
            token(CCJSqlParserConstants.K_SELECT, "SELECT", 0), token(literal, "N'0'", 7), eof(11));
    Token spaced =
        chain(
            token(CCJSqlParserConstants.K_SELECT, "SELECT", 0),
            token(literal, "CT N'0'", 4),
            eof(11));

    assertThat(ParserViewGuard.tokensMatch(prefixed, view)).isTrue();
    assertThat(ParserViewGuard.tokensMatch(spaced, view)).isFalse();
  }

  /** 콜론 바로 뒤의 접두사는 렉서에게 매개변수의 이름이다 (review A2-R1). 글의 맨 앞의 접두사 앞에는 글자가 없다. */
  @Test
  void aPrefixDirectlyBehindAColonDoesNotMatch() {
    assertThat(prefixFits(":N'x'", 1)).isFalse();
    assertThat(prefixFits(": N'x'", 2)).isTrue();
    assertThat(prefixFits("N'x'", 0)).isTrue();
  }

  /** {@code N'0'} 이 {@code start} 에 있고 그 앞은 콜론뿐인 줄이 글과 맞는가. */
  private static boolean prefixFits(String sql, int start) {
    SqlParserView view = view(ORA, sql);
    Token literal = token(CCJSqlParserConstants.S_CHAR_LITERAL, "N'0'", start);
    Token end = eof(view.text().length());
    Token first =
        start == 0
            ? chain(literal, end)
            : chain(token(CCJSqlParserConstants.DOUBLE_COLON, ":", 0), literal, end);
    return ParserViewGuard.tokensMatch(first, view);
  }

  @Test
  void aCodeTokenMustNotBeAStringOrHoldAQuote() {
    SqlParserView plain = view(PG, "SELECT a");
    Token identifier =
        chain(
            token(CCJSqlParserConstants.K_SELECT, "SELECT", 0),
            token(CCJSqlParserConstants.S_IDENTIFIER, "a", 7),
            eof(8));
    Token stringInCode =
        chain(
            token(CCJSqlParserConstants.K_SELECT, "SELECT", 0),
            token(CCJSqlParserConstants.S_CHAR_LITERAL, "a", 7),
            eof(8));
    assertThat(ParserViewGuard.tokensMatch(identifier, plain)).isTrue();
    assertThat(ParserViewGuard.tokensMatch(stringInCode, plain)).isFalse();

    // PostgreSQL 의 ` 는 DB 에게 연산자 글자라 코드에 남는다. 그것을 담은 토큰은 받지 않는다.
    SqlParserView backtick = view(PG, "SELECT a`b");
    assertThat(backtick.text()).isEqualTo("SELECT a`b");
    Token quoteInIdentifier =
        chain(
            token(CCJSqlParserConstants.K_SELECT, "SELECT", 0),
            token(CCJSqlParserConstants.S_IDENTIFIER, "a`b", 7),
            eof(10));
    assertThat(ParserViewGuard.tokensMatch(quoteInIdentifier, backtick)).isFalse();
  }

  /**
   * review B R2 (cycle 3): 검사기가 파싱한 뒤에 두 번째 단계를 부른다. 파서 생성을 바꾸어 파서가 파서용 글 끝에 주석 하나를 더 읽게 하면 (첫 단계는
   * 파서용 글만 보므로 통과한다) 검사기는 LEXICAL_ERROR 로 거부한다. 같은 SQL 을 그대로 읽으면 받는다.
   */
  @Test
  void theInspectorChecksTheParsedTokensAfterParsing() {
    for (DatabaseType type : DatabaseType.values()) {
      String sql = type == ORA ? "SELECT a FROM dual WHERE b = :b" : "SELECT a FROM t WHERE b = :b";
      JSqlParserSqlInspector extraComment =
          new JSqlParserSqlInspector(
              JSqlParserSqlInspector.DEFAULT_PARSE_TIME_LIMIT_MILLIS,
              NamedParameterSql::parse,
              text -> CCJSqlParserUtil.newParser(text + " /* x */"),
              () -> {});
      JSqlParserSqlInspector plain =
          new JSqlParserSqlInspector(
              JSqlParserSqlInspector.DEFAULT_PARSE_TIME_LIMIT_MILLIS,
              NamedParameterSql::parse,
              CCJSqlParserUtil::newParser,
              () -> {});

      assertThat(extraComment.inspect(type, sql))
          .as("%s", type)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.LEXICAL_ERROR));
      assertThat(plain.inspect(type, sql).accepted()).as("%s", type).isTrue();
    }
  }
}
