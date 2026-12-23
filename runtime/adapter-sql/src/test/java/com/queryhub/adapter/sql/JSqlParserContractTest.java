package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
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
