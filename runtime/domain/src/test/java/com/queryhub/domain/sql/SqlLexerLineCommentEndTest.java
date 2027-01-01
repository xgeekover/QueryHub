package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.findingStarts;
import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P2-04 cycle 3 (리뷰 A R-C2-1–R-C2-3, Queen 의 정함 D-C3-1·D-C3-2): 줄 주석이 끝나는 자리와 MariaDB 의 {@code --}.
 *
 * <ul>
 *   <li>POSTGRESQL: 서버(scan.l)와 같이 {@code \n} 이나 {@code \r} 에서 끝난다. 다른 글자는 주석의 글이다.
 *   <li>MARIADB, ORACLE, MSSQL: {@code \n} 이나 CRLF 에서 끝난다. 그 안의 홀로 선 CR, VT, FF, NEL, LS, PS, NUL 은
 *       글자마다 {@code AMBIGUOUS_COMMENT_END} 다 (서버의 규칙은 셋이 다르다: MariaDB 는 {@code \n} 과 NUL, Oracle 은
 *       {@code \n}, SQL Server 는 {@code \n} 과 {@code \r}. SQL Server 는 한 번 관찰했다). 여는 {@code
 *       --}·{@code #} 바로 뒤의 NUL 도 그렇다 (D-C3-1 의 보탬).
 *   <li>MARIADB 의 {@code --}: 바로 뒤가 입력 끝, U+0000–U+0020, U+007F 일 때만 주석이다. 그 밖의 글자(ASCII 밖의 모든 글자)
 *       앞에서는 코드다.
 * </ul>
 */
class SqlLexerLineCommentEndTest {

  /** 홀로 선 CR, VT, FF, NEL, LS, PS, NUL. */
  private static final List<String> AMBIGUOUS_ENDS =
      List.of("\r", "\u000B", "\f", "\u0085", "\u2028", "\u2029", "\u0000");

  private static List<String> openers(DatabaseType type) {
    return type == DatabaseType.MARIADB ? List.of("-- ", "#") : List.of("-- ");
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"MARIADB", "ORACLE", "MSSQL"})
  void eachAmbiguousCharacterInsideALineCommentIsOneLexicalErrorAtItsIndex(DatabaseType type) {
    for (String opener : openers(type)) {
      for (String end : AMBIGUOUS_ENDS) {
        String sql =
            "SELECT a FROM t WHERE b = :p " + opener + "x" + end + "1 FOR UPDATE\nORDER BY a";
        NamedParameterSql parsed = parse(type, sql);
        String label = type + " " + opener + " U+" + Integer.toHexString(end.charAt(0));

        assertThat(kinds(parsed))
            .as(label)
            .containsExactly(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
        assertThat(findingStarts(parsed)).as(label).containsExactly(sql.indexOf(end));
        assertThat(parsed.findings().get(0).kind().isLexicalError()).isTrue();
        assertThat(parsed.hasLexicalErrors()).as(label).isTrue();
        assertThatThrownBy(parsed::toJdbc)
            .as(label)
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasMessage(NamedParameterSql.HAS_FINDINGS);
        assertThatThrownBy(parsed::parserView)
            .as(label)
            .isExactlyInstanceOf(IllegalStateException.class);
      }
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"MARIADB", "ORACLE", "MSSQL"})
  void reviewAQuoteFormIsALexicalErrorAndNotAString(DatabaseType type) {
    for (String opener : openers(type)) {
      // R-C2-1: MariaDB 는 CR 뒤도 주석으로 읽고 다음 줄의 FOR UPDATE 를 실행한다.
      String closer = type == DatabaseType.MARIADB ? " #'" : " --'";
      String sql = "SELECT a FROM t WHERE 1 = " + opener + "\r'\n1 FOR UPDATE" + closer;
      NamedParameterSql parsed = parse(type, sql);

      assertThat(kinds(parsed))
          .as("%s %s", type, opener)
          .containsExactly(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
      assertThat(findingStarts(parsed))
          .as("%s %s", type, opener)
          .containsExactly(sql.indexOf('\r'));
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"MARIADB", "ORACLE", "MSSQL"})
  void severalAmbiguousCharactersGiveOneFindingEachInPositionOrder(DatabaseType type) {
    String sql = "SELECT ? -- a\rb\u2028c\u000Bd\n, :1 FROM t";
    NamedParameterSql parsed = parse(type, sql);

    assertThat(kinds(parsed))
        .containsExactly(
            SqlLexFindingKind.POSITIONAL_QUESTION_MARK,
            SqlLexFindingKind.AMBIGUOUS_COMMENT_END,
            SqlLexFindingKind.AMBIGUOUS_COMMENT_END,
            SqlLexFindingKind.AMBIGUOUS_COMMENT_END,
            SqlLexFindingKind.NUMBERED_COLON_PLACEHOLDER);
    assertThat(findingStarts(parsed))
        .containsExactly(
            sql.indexOf('?'),
            sql.indexOf('\r'),
            sql.indexOf('\u2028'),
            sql.indexOf('\u000B'),
            sql.indexOf(":1"));
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aNulDirectlyAfterTheOpenerIsAFindingOutsidePostgreSql(DatabaseType type) {
    // D-C3-1 의 보탬: MariaDB 의 줄 주석 고리는 NUL 에서도 끝난다 (sql_lex.cc). Oracle 과 SQL Server 에서는 끝나지 않는다
    // (Oracle 은 통합 시험, SQL Server 는 2022 에서 한 번 관찰). 세 DB 모두 거부한다.
    for (String opener : type == DatabaseType.MARIADB ? List.of("--", "#") : List.of("--")) {
      String sql = "SELECT 1 " + opener + "\u0000:x FOR UPDATE\nFROM t";
      NamedParameterSql parsed = parse(type, sql);
      String label = type + " " + opener;

      // 여는 글자 바로 뒤의 NUL 도 주석을 연다: 이름은 주석 안이다.
      assertThat(parsed.occurrences()).as(label).isEmpty();
      if (type == DatabaseType.POSTGRESQL) {
        assertThat(parsed.findings()).as(label).isEmpty();
        // 주석은 같은 길이의 공백, 그 뒤의 LF 는 공백 하나다.
        String blanks = " ".repeat(sql.indexOf('\n') + 1 - "SELECT 1 ".length());
        assertThat(parsed.parserView().text()).as(label).isEqualTo("SELECT 1 " + blanks + "FROM t");
      } else {
        assertThat(kinds(parsed))
            .as(label)
            .containsExactly(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
        assertThat(findingStarts(parsed)).as(label).containsExactly(sql.indexOf('\u0000'));
        assertThat(parsed.hasLexicalErrors()).as(label).isTrue();
        assertThatThrownBy(parsed::toJdbc)
            .as(label)
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasMessage(NamedParameterSql.HAS_FINDINGS);
      }
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"MARIADB", "ORACLE", "MSSQL"})
  void aLoneCarriageReturnAtTheEndOfInputIsAlsoAFinding(DatabaseType type) {
    assertThat(kinds(parse(type, "SELECT 1 -- x\r")))
        .containsExactly(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
    assertThat(findingStarts(parse(type, "SELECT 1 -- x\r\r\n"))).containsExactly(13);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void crLfAndLfEndALineCommentInEveryDialect(DatabaseType type) {
    for (String opener : openers(type)) {
      for (String sql :
          List.of(
              "SELECT 1 " + opener + "x\r\n, :p FROM t",
              "SELECT 1 " + opener + "x\n, :p FROM t",
              "SELECT 1 " + opener + "x\r\n\r\n, :p FROM t")) {
        NamedParameterSql parsed = parse(type, sql);

        assertThat(parsed.findings()).as("%s %s", type, sql).isEmpty();
        assertThat(names(parsed)).as("%s %s", type, sql).containsExactly("p");
      }
    }
    assertThat(parse(type, "SELECT 1 -- x\r\n, f(1)").parserView().text())
        .isEqualTo("SELECT 1       , f(1)");
  }

  @Test
  void postgreSqlEndsALineCommentAtACarriageReturnAndKeepsTheOtherCharactersAsCommentText() {
    DatabaseType pg = DatabaseType.POSTGRESQL;
    NamedParameterSql afterCr = parse(pg, "SELECT 1 -- x\r, :p FROM t");

    assertThat(afterCr.findings()).isEmpty();
    assertThat(names(afterCr)).containsExactly("p");
    for (String end : AMBIGUOUS_ENDS.subList(1, AMBIGUOUS_ENDS.size())) {
      NamedParameterSql parsed = parse(pg, "SELECT 1 -- x" + end + ", :p\nFROM t");

      assertThat(parsed.findings()).as("U+%04X", (int) end.charAt(0)).isEmpty();
      assertThat(parsed.occurrences()).as("U+%04X", (int) end.charAt(0)).isEmpty();
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void theCharactersAreFineOutsideLineComments(DatabaseType type) {
    for (String end : AMBIGUOUS_ENDS) {
      String quote = type == DatabaseType.MSSQL ? "[" : "\"";
      String close = type == DatabaseType.MSSQL ? "]" : "\"";
      for (String sql :
          List.of(
              "SELECT 'a" + end + "b' FROM t",
              "SELECT 1 /* a" + end + "b */ FROM t",
              "SELECT 1 AS " + quote + "a" + end + "b" + close + " FROM t")) {
        assertThat(kinds(parse(type, sql)))
            .as("%s U+%04X %s", type, (int) end.charAt(0), sql)
            .doesNotContain(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
      }
    }
    assertThat(parse(type, "SELECT 1\rFROM t\u000B").findings()).isEmpty();
  }

  // ---- MariaDB 의 -- (D-C3-2) ----

  @Test
  void onMariaDbDoubleDashBeforeANonAsciiCharacterStaysCode() {
    for (String after :
        List.of("\u2028", "\u2029", "\u0085", "\u3000", "\u00A0", "\uFEFF", "\u00E9")) {
      String sql = "SELECT a FROM t WHERE 1 = 1 --" + after + " FOR UPDATE";
      NamedParameterSql parsed = parse(DatabaseType.MARIADB, sql);
      String label = String.format("U+%04X", (int) after.charAt(0));

      assertThat(parsed.findings()).as(label).isEmpty();
      // 주석이 없다: 파서용 글이 원문 그대로다 (코드의 -- 는 검사기가 거부한다).
      assertThat(parsed.parserView().text()).as(label).isEqualTo(sql);
      assertThat(names(parse(DatabaseType.MARIADB, "SELECT 1 --" + after + " :x FROM t")))
          .as(label)
          .containsExactly("x");
    }
  }

  @Test
  void onMariaDbDoubleDashBeforeTheEndAnAsciiSpaceOrAControlCharacterIsAComment() {
    for (String after : List.of(" ", "\t", "\n", "\u0000", "\u0001", "\u001F", "\u007F")) {
      String sql = "SELECT 1 --" + after + ":x";
      NamedParameterSql parsed = parse(DatabaseType.MARIADB, sql);
      String label = String.format("U+%04X", (int) after.charAt(0));

      if (after.equals("\u0000")) {
        // NUL 은 주석을 연다(D-C3-2). 그 NUL 은 주석 안의 글자라 렉서 오류다(D-C3-1 의 보탬).
        assertThat(kinds(parsed))
            .as(label)
            .containsExactly(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
        assertThat(findingStarts(parsed)).as(label).containsExactly(sql.indexOf('\u0000'));
      } else {
        assertThat(parsed.findings()).as(label).isEmpty();
      }
      if (after.equals("\n")) {
        assertThat(names(parsed)).as(label).containsExactly("x");
      } else {
        assertThat(parsed.occurrences()).as(label).isEmpty();
      }
    }
    assertThat(parse(DatabaseType.MARIADB, "SELECT 1 --").findings()).isEmpty();
    assertThat(parse(DatabaseType.MARIADB, "SELECT 1 --").parserView().text())
        .isEqualTo("SELECT 1   ");
    // 그 밖의 ASCII 글자 앞의 -- 는 코드다.
    assertThat(names(parse(DatabaseType.MARIADB, "SELECT 1 --:x"))).containsExactly("x");
    // CR 도 주석을 연다. 그 CR 은 주석 안의 홀로 선 CR 이다.
    assertThat(kinds(parse(DatabaseType.MARIADB, "SELECT 1 --\rFROM t")))
        .containsExactly(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"POSTGRESQL", "ORACLE", "MSSQL"})
  void onTheOtherDialectsDoubleDashIsAlwaysAComment(DatabaseType type) {
    for (String after : List.of("\u3000", "\u00A0", "\u00E9", "x", "1")) {
      NamedParameterSql parsed = parse(type, "SELECT 1 --" + after + " :x\nFROM t");

      assertThat(parsed.findings()).as("%s %s", type, after).isEmpty();
      assertThat(parsed.occurrences()).as("%s %s", type, after).isEmpty();
    }
    // 바로 뒤의 LS 는 주석의 글이다: POSTGRESQL 은 받고, ORACLE·MSSQL 은 홀로 선 줄 끝 글자로 본다.
    List<SqlLexFindingKind> lineSeparator = kinds(parse(type, "SELECT 1 --\u2028x\nFROM t"));
    if (type == DatabaseType.POSTGRESQL) {
      assertThat(lineSeparator).isEmpty();
    } else {
      assertThat(lineSeparator).containsExactly(SqlLexFindingKind.AMBIGUOUS_COMMENT_END);
    }
  }
}
