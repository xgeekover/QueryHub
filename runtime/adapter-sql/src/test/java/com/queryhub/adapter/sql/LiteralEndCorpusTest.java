package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.adapter.sql.InspectorCorpus.withoutText;
import static com.queryhub.domain.sql.SqlRejectionReason.FORBIDDEN_FUNCTION;
import static com.queryhub.domain.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.domain.sql.SqlRejectionReason.LOCKING_CLAUSE;
import static com.queryhub.domain.sql.SqlRejectionReason.MULTIPLE_STATEMENTS;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.domain.sql.SqlRejectionReason.PARSE_FAILED;
import static com.queryhub.domain.sql.SqlRejectionReason.SELECT_INTO;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.ArrayList;
import java.util.List;
import net.sf.jsqlparser.parser.TokenMgrException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-06a cycle 2: 접두사가 있는 글 뒤에 오는 것(D-P206-8)과 파서가 읽지 못하는 글의 마지막 글자(D-P206-9). P2-06b: 접두사가 콜론 바로
 * 뒤에 있는 글(review A2-R1).
 *
 * <ul>
 *   <li>JSqlParser 의 {@code X'...'} 토큰은 닫는 따옴표 뒤의 공백까지 담는다. 그래서 전에는 {@code X'0A' AND b = 1} 을 숫자에
 *       낱말이 붙은 것으로 보아 거부했다. 전의 말뭉치에는 {@code X'...'} 가 쉼표, 낱말, 글의 끝 바로 앞에만 있었다. 여기서는 접두사가 있는 모든 글을
 *       공백, 줄 바꿈, 탭, 주석, 쉼표, 괄호, 글의 끝 앞에 둔다.
 *   <li>이름이나 {@code *} 뒤에서 글이 파서가 읽지 못하는 글자 하나로 끝나면 파서는 그 글자를 말없이 버린다. DB 는 그 글자를 읽으므로 거부한다.
 *   <li>{@code a:X'0A'} 를 렉서는 매개변수 {@code X} 와 문자열로, 파서는 16 진 글 하나로 읽는다. 두 읽기가 다르므로 거부한다.
 * </ul>
 */
class LiteralEndCorpusTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  /** {@code {f}} 는 접두사가 있는 글이다. 그 뒤가 공백, 줄 바꿈, 탭, 주석, 괄호, 글의 끝인 자리. */
  private static final List<String> PLACES =
      List.of(
          "SELECT {f} AS x FROM t",
          "SELECT {f}\nAS x FROM t",
          "SELECT {f}\r\nAS x FROM t",
          "SELECT {f}\tAS x FROM t",
          "SELECT a FROM t WHERE id = {f} AND b = 1",
          "SELECT a FROM t WHERE id = {f}\nAND b = 1",
          "SELECT a FROM t WHERE id = {f}\r\n\r\nORDER BY a",
          "SELECT a FROM t WHERE id = {f}\tORDER BY a",
          "SELECT a FROM t WHERE id = {f}/* c */AND b = 1",
          "SELECT a FROM t WHERE id = {f} -- c\nAND b = 1",
          "SELECT a FROM t WHERE id IN ({f})",
          "SELECT a FROM t WHERE id IN ({f} )",
          "SELECT a FROM t WHERE id = {f}",
          "SELECT a FROM t WHERE id = {f} ",
          "SELECT a FROM t WHERE id = {f}\n");

  /** 그 뒤가 쉼표인 자리. */
  private static final String BEFORE_A_COMMA = "SELECT {f}, b FROM t";

  /** 네 DB 의 검사기가 받는 글. */
  private static final List<String> EVERYWHERE = List.of("N'a'", "n'a'", "0x0A");

  /** SQL Server 에서만 NOT_SELECT: T-SQL 의 접두사는 {@code N} 뿐이다. */
  private static final List<String> NOT_IN_T_SQL =
      List.of(
          "B'01'",
          "X'0A'",
          "x'0a'",
          "X''",
          "E'a'",
          "_utf8mb4'a'",
          "_utf8mb4 'a'",
          "RB'01'",
          "DATE '2020-01-01'",
          "DATE'2020-01-01'",
          "TIMESTAMP '2020-01-01 00:00:00'",
          "INTERVAL '1' DAY",
          "INTERVAL '1 day'");

  /** Oracle 의 q-quote. 다른 DB 에서는 이름 {@code q} 와 문자열이다. */
  private static final List<String> Q_QUOTES = List.of("q'[a]'", "nq'[a]'");

  /** {@code X'...'} 뒤의 공백 다음에 무엇이 와도 문장은 하나다. SQL Server 에서만 NOT_SELECT. */
  private static final List<String> ONE_SELECT =
      List.of(
          "SELECT a FROM t WHERE id = X'0A' OR id = X'0B' ORDER BY a",
          "SELECT a FROM t WHERE id IN (X'0A' , X'0B' )",
          "SELECT X'0A' UNION ALL SELECT X'0B' ",
          "SELECT f(X'0A' ) FROM t",
          "SELECT X'0A' x FROM t",
          // DELETE 는 별칭이다. 구분자 없이 이어지는 둘째 문장을 읽는 것은 SQL Server 뿐이다.
          "SELECT X'0A' DELETE FROM t",
          "SELECT X'0A' SHUTDOWN");

  /** 네 DB 에서 LEXICAL_ERROR: 붙여 쓴 낱말, 그리고 파서가 토큰 하나로 읽는 이어진 두 글. */
  private static final List<String> GLUED_OR_JOINED =
      List.of(
          "SELECT a FROM t WHERE id = X'0A'AND b = 1",
          "SELECT X'0A'AS x FROM t",
          "SELECT X'0A'a FROM t",
          "SELECT X'0A'DELETE FROM t",
          "SELECT X'0A'é FROM t",
          "SELECT X'0A' '0B' FROM t",
          "SELECT X'0A'\n'0B' FROM t",
          "SELECT X'0A'/* c */'0B' FROM t",
          "SELECT X'0A' '0B' '0C' FROM t",
          "SELECT X'0A' '0B' DELETE FROM t");

  /**
   * 파서가 문장 객체에 남기지 않는 자리의 {@code X'...'}. SQL Server 는 뒤에 공백이 있든 없든 토큰에서 거부한다 (NOT_SELECT,
   * D-P206-11). 같은 자리의 {@code 0x0A} 는 네 DB 모두 받는다.
   */
  private static final List<String> DROPPED_BY_THE_PARSER =
      List.of(
          "SELECT f(1).g(X'0A') OVER () FROM t",
          "SELECT substring(X'0A',1) OVER () FROM t",
          "SELECT substring(a FROM X'0A') OVER () FROM t",
          "SELECT a FROM t ORDER BY X'0A',b ORDER BY a",
          "SELECT f(1).g(X'0A' ) OVER () FROM t",
          "SELECT f(1).g(X'0A'\nIS NULL) OVER () FROM t",
          "SELECT substring(X'0A' FROM 1) OVER () FROM t",
          "SELECT a FROM t ORDER BY X'0A' ORDER BY a");

  /**
   * 파서가 읽지 못하는 글자: 역슬래시, NUL, U+2603, 전각 세미콜론, NBSP, VT, FF, 전각 공백, DEL. 몇은 DB 가 공백이나 이름의 글자로 읽는다.
   */
  private static final List<Integer> UNREADABLE =
      List.of(0x5C, 0x00, 0x2603, 0xFF1B, 0xA0, 0x0B, 0x0C, 0x3000, 0x7F);

  /** {@code {c}} 가 이름이나 {@code *} 뒤이고 글의 맨 끝인 자리: 파서가 버린다. 네 DB 에서 LEXICAL_ERROR. */
  private static final List<String> DROPPED_CHARACTER =
      List.of(
          "SELECT a FROM t{c}",
          "SELECT a FROM t {c}",
          "SELECT a FROM t\n{c}",
          "SELECT a {c}",
          "SELECT * {c}",
          "SELECT a FROM t WHERE b = c {c}",
          "SELECT a FROM t WHERE b = X'0A' AND c = d{c}",
          "SELECT a FROM t ORDER BY a {c}");

  /** 다른 자리이거나 둘이면 파서가 예외를 던진다. 네 DB 에서 PARSE_FAILED. */
  private static final List<String> UNREADABLE_CHARACTER =
      List.of(
          "SELECT 'a'{c}",
          "SELECT a FROM t WHERE b = 1{c}",
          "SELECT a FROM t WHERE b = X'0A' {c}",
          "SELECT f(a) {c}",
          "{c}SELECT a FROM t",
          "SELECT {c}a FROM t",
          "SELECT a {c} FROM t",
          "SELECT a FROM t {c} ",
          "SELECT a FROM t {c}\n",
          "SELECT a FROM t {c}{c}",
          "SELECT a FROM t {c}-- c");

  /** 파서가 뒤의 따옴표와 함께 토큰 하나로 읽는 접두사. 콜론 바로 뒤에서는 렉서에게 매개변수의 이름이다. */
  private static final List<String> JOINED_PREFIXES =
      List.of(
          "X", "x", "N", "n", "B", "b", "E", "e", "R", "r", "U", "u", "RB", "rb", "_utf8", "_UTF8");

  /** {@code {f}} 는 콜론, 접두사, 문자열이다. 앞에 식이 있어 파서가 문장을 받는 자리: 네 DB 에서 LEXICAL_ERROR. */
  private static final List<String> COLON_BEHIND_AN_EXPRESSION =
      List.of(
          "SELECT a{f} FROM t",
          "SELECT a {f} AS b FROM t",
          "SELECT a{f}, b FROM t",
          "SELECT t.a{f} FROM t",
          "SELECT 'a'{f} FROM t",
          "SELECT f(a{f}) FROM t",
          "SELECT json_object('a'{f}) FROM t",
          "SELECT f(1).g(a{f}) OVER () FROM t",
          "SELECT a FROM t WHERE b = c{f} AND d = 1",
          "SELECT a FROM t ORDER BY a{f}");

  /** 앞에 식이 없으면 파서가 읽지 못한다: 네 DB 에서 PARSE_FAILED. */
  private static final List<String> COLON_WITHOUT_AN_EXPRESSION =
      List.of(
          "SELECT {f} FROM t", "SELECT a FROM t WHERE b = {f}", "SELECT a FROM t WHERE b IN ({f})");

  /**
   * 두 렉서가 토큰을 같은 자리에서 나누지만, 식 바로 뒤의 {@code :이름} 이 파서에게는 JSON 의 경로이고 렉서에게는 매개변수인 글. P2-07a 부터 네 DB
   * 에서 거부한다 (SQL Server 는 NOT_SELECT 가 먼저다). {@code DATE} 와 {@code _utf8mb4} 는 파서에게 따로 선 낱말이다.
   */
  private static final List<String> PARAMETER_BEHIND_AN_EXPRESSION =
      List.of(
          "SELECT a:X FROM t",
          "SELECT a:p FROM t",
          "SELECT a:p 'x' FROM t",
          "SELECT a:X '0A' FROM t",
          "SELECT a:X\n'0A' FROM t",
          "SELECT a:N/* c */'x' FROM t",
          "SELECT a:DATE'2020-01-01' FROM t",
          "SELECT a:_utf8mb4'x' FROM t");

  /** 콜론 뒤에 이름이 없어 매개변수가 아닌 글. Oracle 에서는 드라이버가 홀로 선 콜론을 다르게 읽을 수 있어 거부한다 (P2-07a). */
  private static final List<String> BARE_COLON =
      List.of("SELECT a:'x' FROM t", "SELECT a: X'0A' FROM t", "SELECT a: N'x' FROM t");

  /** 보통의 매개변수와, 콜론 뒤를 띄운 JSON 의 값: 네 DB 가 받는다. */
  private static final List<List<String>> PARAMETERS =
      List.of(
          List.of("SELECT :p 'x' FROM t", "p"),
          List.of("SELECT :p'x' FROM t", "p"),
          List.of("SELECT :X '0A' FROM t", "X"),
          List.of("SELECT :N 'x' FROM t", "N"),
          List.of("SELECT :X, N'x' FROM t", "X"),
          List.of("SELECT a FROM t WHERE b = :N AND c = N'x'", "N"),
          List.of("SELECT a FROM t WHERE b IN (:X)", "X"),
          List.of("SELECT json_object('a': N'x') FROM t"));

  /** PostgreSQL 의 형 변환. */
  private static final List<List<String>> CASTS =
      List.of(
          List.of("SELECT a::text FROM t"),
          List.of("SELECT a::text 'x' FROM t"),
          List.of("SELECT N'x'::text FROM t"),
          List.of("SELECT :p::text FROM t", "p"),
          List.of("SELECT a::date, :X, N'x' FROM t", "X"));

  static List<Case> cases() {
    List<Case> cases = new ArrayList<>();
    for (DatabaseType type : DatabaseType.values()) {
      boolean ms = type == MS;
      for (String place : with(PLACES, BEFORE_A_COMMA)) {
        for (String form : EVERYWHERE) {
          cases.add(accepted(type, place.replace("{f}", form)));
        }
        for (String form : NOT_IN_T_SQL) {
          String sql = place.replace("{f}", form);
          cases.add(ms ? rejected(type, sql, NOT_SELECT) : accepted(type, sql));
        }
        for (String form : Q_QUOTES) {
          // 다른 DB 의 SELECT q'[a]', b 는 열 q 와 별칭이다. 다른 자리에서는 읽지 못한다.
          String sql = place.replace("{f}", form);
          boolean fits = type == ORA || place.equals(BEFORE_A_COMMA);
          cases.add(fits ? accepted(type, sql) : rejected(type, sql, PARSE_FAILED));
        }
      }
      ONE_SELECT.forEach(
          sql -> cases.add(ms ? rejected(type, sql, NOT_SELECT) : accepted(type, sql)));
      GLUED_OR_JOINED.forEach(sql -> cases.add(rejected(type, sql, LEXICAL_ERROR)));
      // 바로 뒤가 따옴표 식별자인 별칭: 파서용 글이 두 보호 구간 사이에 공백을 넣는다. 다른 글(N'a'"x")과 같다.
      String quoted = type == MARIA ? "`x`" : "\"x\"";
      String alias = "SELECT X'0A'" + quoted + " FROM t";
      cases.add(ms ? rejected(type, alias, NOT_SELECT) : accepted(type, alias));
      String national = alias.replace("X'0A'", "N'a'");
      // P2-07a: ojdbc 는 N'..' 바로 뒤의 따옴표를 여는 따옴표로 읽지 않는다.
      cases.add(type == ORA ? rejected(type, national, LEXICAL_ERROR) : accepted(type, national));
      for (String sql : DROPPED_BY_THE_PARSER) {
        cases.add(ms ? rejected(type, sql, NOT_SELECT) : accepted(type, sql));
        cases.add(accepted(type, sql.replace("X'0A'", "0x0A")));
      }
      // 문자열의 내용은 토큰이 아니다.
      cases.add(accepted(type, "SELECT 'X''0A''' FROM t"));
      cases.add(rejected(type, "SELECT X'0A'X'0B' FROM t", PARSE_FAILED));
      cases.add(rejected(type, "SELECT X'0A' ; DELETE FROM t", MULTIPLE_STATEMENTS));
      cases.add(rejected(type, "SELECT X'0A' INTO x FROM t", SELECT_INTO));
      cases.add(rejected(type, "SELECT a FROM t WHERE id = X'0A' FOR UPDATE", LOCKING_CLAUSE));
      cases.add(rejected(type, "SELECT X'0A' , NEXT VALUE FOR s", FORBIDDEN_FUNCTION));
      for (String prefix : JOINED_PREFIXES) {
        for (String sql : COLON_BEHIND_AN_EXPRESSION) {
          cases.add(rejected(type, sql.replace("{f}", ":" + prefix + "'0A'"), LEXICAL_ERROR));
        }
        for (String sql : COLON_WITHOUT_AN_EXPRESSION) {
          // PostgreSQL 의 E'..': 렉서가 매개변수 이름 뒤의 E 를 먼저 거부한다.
          boolean escape = type == PG && prefix.equalsIgnoreCase("E");
          cases.add(
              rejected(
                  type,
                  sql.replace("{f}", ":" + prefix + "'0A'"),
                  escape ? LEXICAL_ERROR : PARSE_FAILED));
        }
      }
      PARAMETER_BEHIND_AN_EXPRESSION.forEach(
          sql -> cases.add(rejected(type, sql, ms ? NOT_SELECT : LEXICAL_ERROR)));
      for (String sql : BARE_COLON) {
        cases.add(
            switch (type) {
              case MSSQL -> rejected(type, sql, NOT_SELECT);
              case ORACLE -> rejected(type, sql, LEXICAL_ERROR);
              case POSTGRESQL, MARIADB -> accepted(type, sql);
            });
      }
      PARAMETERS.forEach(row -> cases.add(acceptedWithNames(type, row)));
      // 알려진 잘못된 거부: 파서가 문자 집합 이름 뒤의 16 진 글을 읽지 못한다.
      cases.add(rejected(type, "SELECT _utf8mb4 X'0A' , b FROM t", PARSE_FAILED));
      for (int c : UNREADABLE) {
        String text = Character.toString(c);
        DROPPED_CHARACTER.forEach(
            sql -> cases.add(rejected(type, sql.replace("{c}", text), LEXICAL_ERROR)));
        UNREADABLE_CHARACTER.forEach(
            sql -> cases.add(rejected(type, sql.replace("{c}", text), PARSE_FAILED)));
        cases.add(accepted(type, "SELECT 'x" + (c == '\\' ? "" : text) + "' FROM t"));
      }
    }
    CASTS.forEach(row -> cases.add(acceptedWithNames(PG, row)));
    String call = "SELECT a FROM t WHERE id = X'0A' OR ";
    cases.add(rejected(PG, call + "pg_sleep(1) IS NULL", FORBIDDEN_FUNCTION));
    cases.add(
        rejected(PG, "SELECT substring(X'0A' + pg_sleep(1) FROM 1) OVER ()", FORBIDDEN_FUNCTION));
    cases.add(rejected(MARIA, call + "sleep(1) = 0", FORBIDDEN_FUNCTION));
    cases.add(rejected(ORA, call + "dbms_lock.sleep(1) = 0", FORBIDDEN_FUNCTION));
    cases.add(rejected(ORA, "SELECT f(X'0A' , dbms_random.value) FROM dual", FORBIDDEN_FUNCTION));
    return cases;
  }

  private static List<String> with(List<String> places, String another) {
    List<String> all = new ArrayList<>(places);
    all.add(another);
    return all;
  }

  private static Case accepted(DatabaseType type, String sql) {
    return accept(type, visible(sql), sql);
  }

  /** {@code row}: 글과, 그 글의 매개변수 이름들. */
  private static Case acceptedWithNames(DatabaseType type, List<String> row) {
    String sql = row.get(0);
    return accept(type, visible(sql), sql, row.subList(1, row.size()).toArray(new String[0]));
  }

  private static Case rejected(DatabaseType type, String sql, SqlRejectionReason reason) {
    return reject(type, visible(sql), sql, reason);
  }

  /** 시험 보고서에 보이는 이름: ASCII 밖의 글자와 제어 문자는 번호로 적는다. */
  private static String visible(String sql) {
    StringBuilder out = new StringBuilder();
    for (char c : sql.toCharArray()) {
      if (c >= ' ' && c < 0x7F) {
        out.append(c);
      } else {
        out.append(String.format("<U+%04X>", (int) c));
      }
    }
    return out.toString();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void eachTextIsInspectedWithItsPinnedResult(Case c) {
    InspectorCorpus.assertInspects(c);
  }

  // ---- 성질: X'..' 뒤의 공백은 다른 16 진 글 0x.. 뒤의 공백과 같다 ----

  private static final List<String> BEHIND =
      List.of(
          "",
          "DELETE FROM t",
          "EXEC sp_who",
          "EXEC ('x')",
          "SHUTDOWN",
          "COMMIT",
          "UPDATE t SET a = 1",
          "INSERT INTO t VALUES (1)",
          "SELECT 2",
          "a",
          "AS a",
          "AND b = 1",
          "OR a IN (SELECT 1)",
          "UNION SELECT 1",
          "INTO x FROM t",
          "INTO OUTFILE 'x'",
          "FOR UPDATE",
          "LOCK IN SHARE MODE",
          "+ pg_sleep(1)",
          "OR sleep(1) = 0",
          "sleep(1)",
          "N'b'",
          "\"a\"",
          "[a]",
          "`a`",
          ".a",
          ".5",
          "1",
          "::text",
          ":p",
          "COLLATE x",
          "WAITFOR DELAY '1'",
          "DECLARE @a int",
          "x: DELETE FROM t",
          "GO",
          "/",
          ", NEXT VALUE FOR s",
          "ORDER BY a",
          "FROM t",
          "IS NULL",
          "BETWEEN 1 AND 2");

  private static final List<String> AROUND =
      List.of(
          "SELECT {f}",
          "SELECT {f} FROM t",
          "SELECT a FROM t WHERE id = {f}",
          "SELECT a FROM t WHERE id IN ({f})",
          "SELECT f({f}) FROM t",
          "SELECT f(1).g({f}) OVER () FROM t",
          "SELECT substring({f} FROM 1) OVER () FROM t",
          "SELECT a FROM t ORDER BY {f}",
          "SELECT a FROM t LIMIT {f}",
          "SELECT TOP {f} a FROM t",
          "SELECT a FROM t {f}",
          "SELECT a FROM (SELECT {f}) x",
          "WITH c AS (SELECT {f}) SELECT 1 FROM c");

  /**
   * {@code X'0A'} 와 공백 뒤에 문장의 시작, 별칭, 둘째 글, 금지된 호출을 숨겨 본다. SQL Server 는 공백 없이 붙여 쓴 것까지 하나도 받지 않는다.
   * 다른 DB 의 답은 {@code 0x0A} 로 쓴 같은 글의 답과 같으므로, 새로 받는 꼴이 없다. MariaDB 의 {@code "a"} 는 문자열이라 {@code
   * X'0A' "a"} 는 토큰 하나다.
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void nothingHidesBehindAHexLiteralAndASpace(DatabaseType type) {
    int accepted = 0;
    for (String around : AROUND) {
      for (String behind : BEHIND) {
        if (type == MS) {
          String glued = around.replace("{f}", "X'0A'" + behind);
          assertThat(INSPECTOR.inspect(type, glued).accepted()).as(visible(glued)).isFalse();
        }
        for (String gap : List.of(" ", "\n", "\t", "/* c */", " -- c\n")) {
          String sql = around.replace("{f}", "{x}" + gap + behind);
          SqlInspection hex = INSPECTOR.inspect(type, sql.replace("{x}", "X'0A'"));
          if (type == MS) {
            assertThat(hex.accepted()).as(visible(sql)).isFalse();
          } else if (type == MARIA && behind.startsWith("\"")) {
            assertThat(hex.accepted()).as(visible(sql)).isFalse();
          } else {
            assertThat(withoutText(hex))
                .as(visible(sql))
                .isEqualTo(withoutText(INSPECTOR.inspect(type, sql.replace("{x}", "0x0A"))));
          }
          accepted += hex.accepted() ? 1 : 0;
        }
      }
    }
    assertThat(accepted).isGreaterThanOrEqualTo(type == MS ? 0 : 300);
  }

  /** 파서의 렉서가 읽지 못하는 글자는 하나만 글의 맨 끝에 있어도 받지 않는다. U+3000 까지와, 공백·제어·서식 글자 모두를 본다. */
  @Test
  void noCharacterThatTheParserCannotReadIsAcceptedAtTheEnd() {
    int seen = 0;
    for (int c = 0; c <= Character.MAX_VALUE; c++) {
      if (c > 0x3000 && !JSqlParserContractTest.isSpaceControlOrFormat(c)) {
        continue;
      }
      for (DatabaseType type : DatabaseType.values()) {
        try {
          ParserKeywords.tokens(type, "t " + (char) c + " ");
        } catch (TokenMgrException e) {
          seen++;
          assertThat(INSPECTOR.inspect(type, "SELECT a FROM t " + (char) c).accepted())
              .as("%s U+%04X", type, c)
              .isFalse();
        }
      }
    }
    assertThat(seen).isGreaterThan(20_000);
  }
}
