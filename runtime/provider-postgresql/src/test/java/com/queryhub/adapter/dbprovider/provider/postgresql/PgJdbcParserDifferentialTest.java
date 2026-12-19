package com.queryhub.adapter.dbprovider.provider.postgresql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.SqlLexFindingKind;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.postgresql.core.NativeQuery;
import org.postgresql.core.Parser;

/**
 * P2-03 리뷰 R1 (cycle 2): 이름 있는 파라미터 렉서({@link NamedParameterSql}, POSTGRESQL)와 PgJDBC 의 문장 나누기를 같은
 * 입력에 돌려 비교한다. 드라이버 쪽은 실제 {@link Parser#parseJdbcSql} 이다 (standard_conforming_strings 켬, 자리표 바꿈, 문장
 * 나누기). 원문 그대로와 JDBC 이스케이프 처리({@link Parser#replaceProcessing}, {@code prepareStatement} 의 기본) 뒤의 두
 * 번을 본다. PgJDBC 를 올리면 이 시험이 새 드라이버로 다시 돈다.
 *
 * <p>불변식 (렉서가 렉서 오류를 내지 않은 입력에서만, {@link NamedParameterSql#hasLexicalErrors()} 가 false):
 *
 * <ol>
 *   <li>드라이버가 서버로 보내는 비지 않은 조각의 수는 {@link NamedParameterSql#statementCount()} 이하다. 빈 조각은 공백({@link
 *       Character#isWhitespace(char)})과 PgJDBC 가 읽는 주석만 있는 조각이다.
 *   <li>드라이버가 모든 조각에서 바인딩 자리표로 바꾼 {@code ?} 의 수(각 조각의 {@code bindPositions} 길이의 합)는 {@link
 *       SqlLexFindingKind#POSITIONAL_QUESTION_MARK} 발견 사항의 수 이하다.
 * </ol>
 *
 * <p>렉서가 문장을 더 세거나 {@code ?} 를 더 보는 것은 거부로 끝나므로 괜찮다. 반대는 렉서를 믿는 단일 문장 검사(P2-04)를 지나 둘째 문장이 서버에 닿는다는
 * 뜻이다. 입력은 시험 데이터이므로 실패 메시지에 넣는다.
 */
class PgJdbcParserDifferentialTest {

  private static final long SEED = 20_261_219L;
  private static final int GENERATED_CASES = 100_000;
  private static final int MAX_FRAGMENTS = 14;

  /** 생성기의 조각: 인용·주석·구분자, 서버와 드라이버가 다르게 보는 글자(ASCII 밖, 제어 문자), JDBC 이스케이프. */
  private static final String[] FRAGMENTS = {
    "$",
    "$$",
    "$a$",
    "$b$",
    "$·$",
    "$ $",
    "$a\u0001$",
    "$€$",
    "$1",
    "E'",
    "e'",
    "'",
    "''",
    "\"",
    "--",
    "/*",
    "*/",
    "/*/",
    "*",
    "/",
    "-",
    "\n",
    "\r",
    "\t",
    "\f",
    " ",
    " ",
    ";",
    ";",
    "?",
    "??",
    ":x",
    ":",
    "\\",
    "x",
    "1",
    "E",
    "a",
    "_",
    "0x1F",
    "SELECT ",
    "DROP TABLE t",
    "(",
    ")",
    ",",
    "&",
    "`",
    "#",
    "{",
    "}",
    "{fn ",
    "{d '",
    "{escape '",
    "U&'",
    "N'",
    "B'",
    "·",
    " ",
    " ",
    "©",
    "€",
    "é",
    "한",
    "\u0001",
    "\u000b",
    "\u001c",
    "\u007f",
    "́",
    "😀"
  };

  /** 리뷰 입력, cycle 1·2 의 입력, 보통의 쿼리. */
  private static final List<String> CORPUS =
      List.of(
          "SELECT 1 AS x·$a$ -- $a$ ; DROP TABLE t",
          "SELECT 1 AS x $a$ -- $a$ ; DROP TABLE t",
          "SELECT 1 AS x©$a$ -- $a$ ; DROP TABLE t",
          "SELECT $·$ ' $·$ -- ' ; DROP TABLE t",
          "SELECT $ $ ' $ $ -- ' ; DROP TABLE t",
          "SELECT x·$a$ -- $a$ , ?",
          "SELECT 1 AS €$a$ ; DROP TABLE t; SELECT $a$ x$a$",
          "SELECT 1 AS é$a$ ; DROP TABLE t; SELECT $a$ x$a$",
          "SELECT x·$a$ ; DELETE FROM t; SELECT $a$ x$a$",
          "SELECT 1 AS  $$ ; DROP TABLE t; SELECT $$ x$$",
          "SELECT 1, $a$ ; DROP TABLE t; SELECT $a$ x$a$",
          "SELECT €E'\\' ; DROP TABLE t; SELECT 'a' --'",
          "SELECT 1, E'\\' ; DROP TABLE t; SELECT 'a' --'",
          "SELECT €$$ ? :x $$ x$$",
          "SELECT ($a$ ; ? :x $a$), (E'\\' ; ? :y'),\tE'\\' ; :z'",
          "SELECT 1; ",
          "SELECT 1; ",
          "SELECT 'a'E'\\' ; DROP TABLE t; --'",
          "SELECT 1 /*/ ; DROP TABLE t; */",
          "SELECT 1 {fn \"; DROP TABLE t; --\"",
          "SELECT E'a''\\' ; DROP TABLE t; --'",
          "SELECT E'a'\n'\\' ; ' ; DROP TABLE t; SELECT 1 --'",
          "SELECT 0x1F$a$ -- $a$ ; DROP TABLE t",
          "SELECT $1$a$ -- $a$ ; DROP TABLE t",
          "SELECT * FROM t WHERE a = :a AND b IN (:ids) AND c = $tag$ :x ; ? $tag$",
          "SELECT 한$a$, 데이터 FROM t WHERE e = E'x' AND n = :n",
          "SELECT E'it''s', E'a\\'b' || 'c', 'x' /**/ /* / */ FROM t -- ; ?",
          "SELECT /* /* ; */ ? */ 1; SELECT 2",
          "SELECT data ?| array['a'] FROM t; SELECT \"a;b\" FROM t");

  @Test
  void theNamedCorpusKeepsTheInvariant() throws SQLException {
    List<String> counterexamples = new ArrayList<>();
    for (String sql : CORPUS) {
      check(sql, counterexamples);
    }

    assertThat(counterexamples).as("counterexamples").isEmpty();
  }

  @Test
  void generatedInputsKeepTheInvariant() throws SQLException {
    SplittableRandom random = new SplittableRandom(SEED);
    List<String> counterexamples = new ArrayList<>();
    int checked = 0;
    for (int n = 0; n < GENERATED_CASES; n++) {
      StringBuilder sql = new StringBuilder();
      int fragments = 1 + random.nextInt(MAX_FRAGMENTS);
      for (int k = 0; k < fragments; k++) {
        sql.append(FRAGMENTS[random.nextInt(FRAGMENTS.length)]);
      }
      if (check(sql.toString(), counterexamples)) {
        checked++;
      }
    }

    assertThat(counterexamples).as("counterexamples").isEmpty();
    // 렉서 오류가 없어 실제로 비교한 입력이 충분해야 한다 (시드 고정: 약 26%).
    assertThat(checked).isGreaterThan(GENERATED_CASES / 5);
  }

  /** 리뷰 입력은 드라이버가 실제로 두 조각으로 나누고 렉서는 렉서 오류로 거부한다. */
  @Test
  void theReviewerInputsSplitInPgJdbcAndAreLexicalErrors() throws SQLException {
    for (String sql : CORPUS.subList(0, 5)) {
      assertThat(nonBlankPieces(Parser.parseJdbcSql(sql, true, true, true, false, true)))
          .as(escape(sql))
          .isEqualTo(2);
      assertThat(NamedParameterSql.parse(DatabaseType.POSTGRESQL, sql).hasLexicalErrors())
          .as(escape(sql))
          .isTrue();
    }
  }

  /** 입력 하나를 두 드라이버 입력(원문, JDBC 이스케이프 처리 뒤)으로 본다. 렉서 오류가 없어 비교했으면 true. */
  private static boolean check(String sql, List<String> counterexamples) throws SQLException {
    NamedParameterSql lexed = NamedParameterSql.parse(DatabaseType.POSTGRESQL, sql);
    if (lexed.hasLexicalErrors()) {
      return false;
    }
    compare(sql, sql, lexed, counterexamples);
    String escaped;
    try {
      escaped = Parser.replaceProcessing(sql, true, true);
    } catch (SQLException rejected) {
      return true; // 드라이버가 거부하면 아무것도 서버에 가지 않는다.
    }
    compare(sql, escaped, lexed, counterexamples);
    return true;
  }

  private static void compare(
      String sql, String driverSql, NamedParameterSql lexed, List<String> counterexamples)
      throws SQLException {
    List<NativeQuery> pieces = Parser.parseJdbcSql(driverSql, true, true, true, false, true);
    int binds = 0;
    for (NativeQuery piece : pieces) {
      binds += piece.bindPositions.length;
    }
    long questionMarks =
        lexed.findings().stream()
            .filter(finding -> finding.kind() == SqlLexFindingKind.POSITIONAL_QUESTION_MARK)
            .count();
    int statements = nonBlankPieces(pieces);
    if (statements > lexed.statementCount() || binds > questionMarks) {
      counterexamples.add(
          "sql="
              + escape(sql)
              + " driverSql="
              + escape(driverSql)
              + " lexerStatements="
              + lexed.statementCount()
              + " driverStatements="
              + statements
              + " lexerQuestionMarks="
              + questionMarks
              + " driverBinds="
              + binds);
    }
  }

  private static int nonBlankPieces(List<NativeQuery> pieces) {
    int count = 0;
    for (NativeQuery piece : pieces) {
      if (!isBlank(piece.nativeSql.toCharArray())) {
        count++;
      }
    }
    return count;
  }

  /** 공백과 PgJDBC 가 읽는 주석({@link Parser#parseLineComment}, {@link Parser#parseBlockComment})만 있는지. */
  private static boolean isBlank(char[] sql) {
    for (int i = 0; i < sql.length; i++) {
      char c = sql[i];
      char next = i + 1 < sql.length ? sql[i + 1] : '\0';
      if (c == '-' && next == '-') {
        i = Parser.parseLineComment(sql, i);
      } else if (c == '/' && next == '*') {
        i = Parser.parseBlockComment(sql, i);
      } else if (!Character.isWhitespace(c)) {
        return false;
      }
    }
    return true;
  }

  /** 실패 메시지용: ASCII 인쇄 글자 밖은 {@code \}{@code uXXXX} 로 쓴다. */
  private static String escape(String sql) {
    StringBuilder out = new StringBuilder(sql.length() + 16);
    for (int i = 0; i < sql.length(); i++) {
      char c = sql.charAt(i);
      if (c < 0x20 || c > 0x7e) {
        out.append(String.format("\\u%04x", (int) c));
      } else {
        out.append(c);
      }
    }
    return out.toString();
  }
}
