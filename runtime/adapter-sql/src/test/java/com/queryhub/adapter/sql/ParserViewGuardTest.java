package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.SqlParserView;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.ParseException;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.TokenMgrException;
import net.sf.jsqlparser.statement.Statement;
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
    SqlParserView view = view(PG, sql);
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

  // ---- 매개변수 맞대기 (P2-07a) ----

  /** 검사기의 설정으로 읽은 글 하나: 파서용 글, 토큰의 줄, 파서가 매개변수로 읽은 노드. */
  private record Read(SqlParserView view, Token first, List<JdbcNamedParameter> found) {

    boolean parametersMatch() {
      return ParserViewGuard.parametersMatch(first, view, found);
    }

    List<String> namesOfTheLexer() {
      return view.parameters().stream().map(p -> p.name().value()).sorted().toList();
    }

    List<String> namesOfTheParser() {
      return found.stream().map(JdbcNamedParameter::getName).sorted().toList();
    }
  }

  /** 글 전체를 문장 하나로 읽지 못하면 null. */
  private static Read read(DatabaseType type, String sql) {
    SqlParserView view = view(type, sql);
    CCJSqlParser parser =
        JSqlParserSqlInspector.configure(type, CCJSqlParserUtil.newParser(view.text()), 5_000);
    Token first = parser.token;
    Statement statement;
    try {
      statement = parser.Statement();
    } catch (ParseException | TokenMgrException e) {
      return null;
    }
    return parser.getToken(1).kind == CCJSqlParserConstants.EOF
        ? new Read(view, first, SelectShapeRules.namedParameters(type, statement))
        : null;
  }

  /**
   * review B3-R1: {@code JSON_OBJECT(} 바로 안에서 문자열 바로 뒤의 콜론은 키와 값의 사이다. 뒤의 열이 다른 자리의 매개변수와 이름이 같아도
   * 된다.
   */
  @Test
  void aColumnBehindAKeyMayHaveTheNameOfAParameter() {
    for (DatabaseType type : List.of(PG, MARIA, MS)) {
      for (String sql :
          List.of(
              "SELECT JSON_OBJECT('a': a, 'b' : b) FROM t WHERE a = :a AND b = :b",
              "SELECT JSON_OBJECT(KEY 'a' : a, KEY 'b' : b) FROM t WHERE a = :a",
              "SELECT JSON_OBJECT(N'a': a, 'b': :a) FROM t",
              "SELECT JSON_OBJECT('b': (b), 'a': a) FROM t WHERE a = :a",
              "SELECT JSON_ARRAY(JSON_OBJECT('a': a)) FROM t WHERE a = :a",
              "SELECT JSON_OBJECTAGG('a': a) FROM t WHERE a = :a")) {
        assertThat(read(type, sql).parametersMatch()).as("%s %s", type, sql).isTrue();
      }
      // 이름과 매개변수는 문자열이 아니다. MariaDB 의 큰따옴표는 문자열이다.
      for (String key : List.of("k", "t.k", ":k", "\"k\"")) {
        String sql = "SELECT JSON_OBJECT(" + key + " : a) FROM t WHERE a = :a";
        assertThat(read(type, sql).parametersMatch())
            .as("%s %s", type, sql)
            .isEqualTo(type == MARIA && key.startsWith("\""));
      }
    }
  }

  /** 파서가 읽은 매개변수의 이름과 수는 렉서의 것과 같고 자리만 다른 글. 자리를 보는 규칙만 이것을 찾는다. */
  @Test
  void aParameterOnlyTheParserReadsIsFoundByItsPlace() {
    for (DatabaseType type : List.of(PG, MARIA)) {
      for (String sql :
          List.of(
              "SELECT x:a, : a FROM t",
              "SELECT x:a, &a FROM t",
              "SELECT 'x':a, : a FROM t",
              "SELECT 'x':a, &a FROM t",
              "SELECT TOP 5 : a, x:a FROM t",
              "SELECT TOP :n : a, x:a FROM t",
              "SELECT TOP (5) : a, x:a FROM t",
              "SELECT LIMIT 5 : a, x:a FROM t",
              "SELECT TOP 5 : a, 'x':a FROM t",
              "SELECT TOP 5 : a, JSON_OBJECT('k':a, 'a': a) FROM t",
              "SELECT JSON_ARRAY(a LIKE b ESCAPE '!' : zz), x:zz FROM t",
              "SELECT JSON_ARRAY(a LIKE b ESCAPE '!' : zz) FROM t:zz",
              "SELECT JSON_ARRAY('s' : from) FROM t:from",
              "SELECT JSON_OBJECT('a': JSON_ARRAY('s' : from)) FROM t:from")) {
        Read read = read(type, sql);
        assertThat(read.namesOfTheParser())
            .as("%s %s", type, sql)
            .isEqualTo(read.namesOfTheLexer());
        assertThat(read.parametersMatch()).as("%s %s", type, sql).isFalse();
      }
    }
  }

  /** {@code {f}} 의 괄호 바로 안에서 콜론 앞의 피연산자({@code {o}}) 앞에 파서의 키워드({@code {w}})를 놓는 자리. */
  private static final List<String> WORD_BEFORE_THE_OPERAND =
      List.of(
          "SELECT {f}({w} {o} : zz) FROM t",
          "SELECT {f}(KEY {w} {o} : zz) FROM t",
          "SELECT {f}('k' : {w} {o} : zz) FROM t",
          "SELECT {f}('k' : a, {w} {o} : zz) FROM t",
          "SELECT {f}(a {w} {o} : zz) FROM t",
          "SELECT {f}(a LIKE b {w} {o} : zz) FROM t",
          "SELECT {f}(a LIKE b ESCAPE {w} {o} : zz) FROM t",
          "SELECT {f}('k' : a LIKE b ESCAPE {w} {o} : zz) FROM t");

  /** {@code {f}} 의 괄호 바로 안에서 파서의 키워드가 콜론 뒤의 낱말인 자리. */
  private static final List<String> WORD_BEHIND_THE_COLON =
      List.of(
          "SELECT {f}({o} : {w}) FROM t",
          "SELECT {f}(KEY {o} : {w}) FROM t",
          "SELECT {f}('k' : {o} : {w}) FROM t",
          "SELECT {f}('k' : a, {o} : {w}) FROM t",
          "SELECT {f}(a LIKE b ESCAPE {o} : {w}) FROM t",
          "SELECT {f}('k' : a LIKE b ESCAPE {o} : {w}) FROM t");

  /** 파서가 {@code context} 에서 매개변수로 읽은 이름들. 글을 읽지 못하면 null. */
  private static List<String> parserNames(
      String context, String function, String word, String operand) {
    Read read =
        read(PG, context.replace("{f}", function).replace("{w}", word).replace("{o}", operand));
    return read == null ? null : read.namesOfTheParser();
  }

  /**
   * {@link ParserViewGuard#parametersMatch} 의 예외가 기대는 것: {@code JSON_OBJECT(} 와 {@code
   * JSON_OBJECTAGG(} 의 괄호 바로 안에서 파서는 문자열 바로 뒤의 {@code : zz} 를 매개변수로 읽지 않는다. 앞이나 뒤의 낱말이 파서의 어떤 키워드여도
   * 그렇다. 파서를 올려 달라지면 여기서 실패한다.
   *
   * <p>같은 훑기가 그런 자리를 찾을 수 있다는 것은 두 가지로 본다. 괄호 밖의 숫자 뒤에서는 읽는 낱말이 있고 ({@code SELECT TOP 5 : zz}),
   * {@code JSON_ARRAY(} 안에서는 문자열 뒤에서도 읽는다 (review A4-R1: 처음의 예외는 괄호를 보지 않아 이것을 놓쳤다).
   */
  @Test
  void directlyInsideJsonObjectTheParserStartsNoParameterBehindAString() {
    List<String> words = new ArrayList<>(ParserKeywords.all());
    words.addAll(List.of("", "a", "a,", "a +", "-", "TOP 5", "TOP (5)", "LIMIT 5,"));
    List<String> contexts = new ArrayList<>(WORD_BEFORE_THE_OPERAND);
    contexts.addAll(WORD_BEHIND_THE_COLON);
    int readBehindAString = 0;
    Set<String> behindANumber = new TreeSet<>();
    Set<String> insideJsonArray = new TreeSet<>();
    for (String word : words) {
      for (String context : contexts) {
        for (String function : List.of("JSON_OBJECT", "JSON_OBJECTAGG")) {
          for (String literal : List.of("'s'", "N's'")) {
            List<String> names = parserNames(context, function, word, literal);
            if (names != null) {
              readBehindAString++;
              assertThat(names).as("%s %s %s %s", context, function, word, literal).isEmpty();
            }
          }
        }
        List<String> names = parserNames(context, "JSON_ARRAY", word, "'s'");
        if (names != null && !names.isEmpty()) {
          insideJsonArray.add(word);
        }
      }
      List<String> names = parserNames("SELECT {w} {o} : zz FROM t", "", word, "5");
      if (names != null && !names.isEmpty()) {
        behindANumber.add(word);
      }
    }
    assertThat(readBehindAString).isGreaterThan(1_000);
    assertThat(behindANumber).contains("TOP", "LIMIT", "FIRST", "SKIP");
    assertThat(insideJsonArray).contains("ESCAPE", "FROM", "SELECT");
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
