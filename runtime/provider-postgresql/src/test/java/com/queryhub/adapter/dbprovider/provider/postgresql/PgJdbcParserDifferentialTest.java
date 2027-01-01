package com.queryhub.adapter.dbprovider.provider.postgresql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.JdbcSql;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterOccurrence;
import com.queryhub.domain.sql.SqlLexFinding;
import com.queryhub.domain.sql.SqlLexFindingKind;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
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
 *   <li>서버 바이트 (P2-04 C3-R1): 드라이버는 SQL 을 {@code String.getBytes(UTF_8)} 로 보낸다. UTF-8 로 바꿨다 되돌린
 *       글(서버가 받는 글)은 원문과 같고, 렉서가 그 글에서 세는 문장 수도 원문과 같다. 짝이 맞지 않는 서로게이트는 {@code ?} 로 바뀌므로 렉서 오류여야
 *       한다.
 *   <li>{@code toJdbc} (P2-04 C3-R5, 발견 사항이 없는 입력에서만): 드라이버가 {@link NamedParameterSql#toJdbc()} 의
 *       글에서 바꾼 바인딩 자리표의 수는 묶을 자리의 수({@code bindSlots().size()}, 모음은 원소 1–3 개)와 같고, JDBC 이스케이프 처리는 그
 *       글을 바꾸지 않으며, 비지 않은 조각의 수는 {@code statementCount} 이하다. 붙은 자리({@code :a:b}) 도 P2-07a 부터 {@code
 *       ? ?} 가 되어 여기에 든다 ({@code ??} 를 PgJDBC 는 글자 {@code ?} 하나로 읽는다, C3-R4).
 *   <li>보낼 글 (P2-07a, Q11, 발견 사항이 없는 입력에서만): 1 과 2 를 주석을 뺀 글({@link
 *       NamedParameterSql#sqlWithoutComments()})로도 본다.
 *   <li>글 (P2-07a AC07, AC08, {@code ;} 가 없는 글): 드라이버는 그 글에서 자리표에 번호를 붙이고 빈 문장을 버리는 것 말고는 아무것도 바꾸지
 *       않는다: {@link PostgreSqlJdbcProvider#driverKeepsText} 가 {@code nativeSQL} 의 답({@link
 *       #nativeSql})을 받는다.
 * </ol>
 *
 * <p>렉서가 문장을 더 세거나 {@code ?} 를 더 보는 것은 거부로 끝나므로 괜찮다. 반대는 렉서를 믿는 단일 문장 검사(P2-04)를 지나 둘째 문장이 서버에 닿는다는
 * 뜻이다. 입력은 시험 데이터이므로 실패 메시지에 넣는다.
 */
class PgJdbcParserDifferentialTest {

  private static final long SEED = 20_261_219L;
  private static final int GENERATED_CASES = 100_000;
  private static final int MAX_FRAGMENTS = 14;
  private static final PostgreSqlJdbcProvider PROVIDER = new PostgreSqlJdbcProvider();

  /** 홀로 남은 서로게이트 조각을 섞어 만드는 입력의 수와 시드 (P2-04 C3-R1). */
  private static final long SURROGATE_SEED = 20_261_220L;

  private static final int SURROGATE_CASES = 20_000;

  /** 리뷰 cycle 3 R1 (P2-04 C3-R1)의 입력: 홀로 남은 U+D83D 뒤의 {@code E'}. */
  private static final String C3_R1 = "SELECT '{}'::jsonb \ud83dE'\\' '; DROP TABLE t; --'";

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

  /** 주석이 빽빽한 글의 조각 (P2-07a). */
  private static final String[] COMMENT_FRAGMENTS = {
    "/*c*/",
    "/*c*/",
    "/*",
    "*/",
    "/**/",
    "/*/",
    "/",
    "*",
    "//",
    "--",
    "-- ",
    "-- '\n",
    "\n",
    "\n",
    " ",
    "'",
    "''",
    "\"",
    "{",
    "}",
    "{fn ",
    "{fn *}/",
    "{d '",
    "{limit 5}",
    "'{x}'",
    ":a",
    ":b",
    "IN(:l)",
    "x",
    "(",
    ",",
    "SELECT ",
    "SELECT/*+ h */",
    "/*+ ? '?' */",
    "/* /*c*/ */",
    "/*c*/\n'b'",
    "E'",
    "E'a'",
    "$$",
    "$",
    "\r",
    "::"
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
          "SELECT data ?| array['a'] FROM t; SELECT \"a;b\" FROM t",
          // P2-04: C3-R1 의 입력, C3-R2 로 받게 된 E 문자열과 여전히 거부하는 E 문자열, toJdbc 다리의 보통 쿼리.
          C3_R1,
          "SELECT E'Don''t\\n' AS s",
          "SELECT E'a''\\n' ; DROP TABLE t; --'",
          "SELECT E'a''\\\\' ; DROP TABLE t; --'",
          "SELECT E'a''\\'' ; DROP TABLE t; --'",
          "SELECT :a, E'x''y\\t' || :b, $q$ :c ? $q$ FROM t WHERE c IN (:ids) AND d = :a",
          "SELECT :a::int, x::text, '?' FROM t -- :z ?\nWHERE b = :b");

  @Test
  void theNamedCorpusKeepsTheInvariant() throws SQLException {
    Tally tally = new Tally();
    for (String sql : CORPUS) {
      check(sql, tally);
    }

    assertThat(tally.counterexamples).as("counterexamples").isEmpty();
    // 매개변수가 있는 보통 쿼리는 toJdbc 다리까지 본다.
    assertThat(tally.toJdbcChecked).isGreaterThanOrEqualTo(3);
  }

  @Test
  void generatedInputsKeepTheInvariant() throws SQLException {
    Tally tally = generate(SEED, GENERATED_CASES, FRAGMENTS);

    assertThat(tally.counterexamples).as("counterexamples").isEmpty();
    // 렉서 오류가 없어 실제로 비교한 입력이 충분해야 한다 (시드 고정: 약 26%).
    assertThat(tally.checked).isGreaterThan(GENERATED_CASES / 5);
    // toJdbc 다리도 비어 있지 않아야 한다.
    assertThat(tally.toJdbcChecked).isGreaterThan(GENERATED_CASES / 50);
  }

  /** P2-07a: 주석을 여닫는 글자가 빽빽한 글. 주석은 빠지고 (Q11) 드라이버가 볼 주석은 힌트뿐이다. */
  @Test
  void generatedInputsFullOfCommentsKeepTheInvariant() throws SQLException {
    Tally tally = generate(SEED, GENERATED_CASES, COMMENT_FRAGMENTS);

    assertThat(tally.counterexamples).as("counterexamples").isEmpty();
    assertThat(tally.toJdbcChecked).isGreaterThan(GENERATED_CASES / 10);
  }

  /**
   * P2-04 C3-R1: 홀로 남은 상위·하위 서로게이트 조각을 섞은 입력. UTF-8 로 바꿨다 되돌리면 글이 바뀌는 입력은 모두 렉서 오류여야 한다 (아니면 서버 바이트
   * 다리의 반례가 된다). 두 조각이 이어져 짝이 된 입력과 나머지 입력은 같은 불변식을 지킨다.
   */
  @Test
  void generatedInputsWithLoneSurrogatesNeverReachTheWireUnflagged() throws SQLException {
    String[] fragments = Arrays.copyOf(FRAGMENTS, FRAGMENTS.length + 2);
    fragments[FRAGMENTS.length] = "\ud83d";
    fragments[FRAGMENTS.length + 1] = "\ude00";

    Tally tally = generate(SURROGATE_SEED, SURROGATE_CASES, fragments);

    assertThat(tally.counterexamples).as("counterexamples").isEmpty();
    // 서로게이트가 홀로 남아 서버가 받는 글이 바뀐 입력과 비교한 입력이 둘 다 충분해야 한다.
    assertThat(tally.wireChanged).isGreaterThan(SURROGATE_CASES / 10);
    assertThat(tally.checked).isGreaterThan(SURROGATE_CASES / 10);
  }

  /**
   * C3-R1 의 입력: PgJDBC 는 원문을 한 조각으로 보내지만 서버가 받는 글(UTF-8 바이트)에서는 {@code ?E'} 가 E 문자열을 열어 렉서도 문장 둘을
   * 센다. 렉서는 원문을 렉서 오류로 거부한다.
   */
  @Test
  void theC3R1InputIsOnePieceForPgJdbcButTwoStatementsOnTheWireAndALexicalError()
      throws SQLException {
    String wire = new String(C3_R1.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    NamedParameterSql lexed = NamedParameterSql.parse(DatabaseType.POSTGRESQL, C3_R1);

    assertThat(nonBlankPieces(Parser.parseJdbcSql(C3_R1, true, true, true, false, true)))
        .isEqualTo(1);
    assertThat(wire).isNotEqualTo(C3_R1).contains("?E'");
    assertThat(NamedParameterSql.parse(DatabaseType.POSTGRESQL, wire).statementCount())
        .isEqualTo(2);
    assertThat(lexed.hasLexicalErrors()).isTrue();
    assertThat(lexed.findings())
        .extracting(SqlLexFinding::kind)
        .containsExactly(SqlLexFindingKind.UNPAIRED_SURROGATE);
  }

  /**
   * {@code PgConnection.nativeSQL} 의 답: 이스케이프를 처리하지 않고 나눈 문장을 {@code ;} 로 잇는다 ({@code
   * CompositeQuery}).
   */
  private static String nativeSql(String sql) throws SQLException {
    return Parser.parseJdbcSql(sql, true, true, true, false, true).stream()
        .map(piece -> piece.nativeSql)
        .collect(Collectors.joining(";"));
  }

  /** P2-07a AC08: 훅은 자리표의 번호와 버린 빈 문장만 되돌린다. 여러 문장은 실행기의 다른 겹이 본다. */
  @Test
  void theGuardForgivesOnlyTheNumbersAndTheDroppedEmptyStatements() throws SQLException {
    for (String sql :
        List.of(
            "SELECT 1;",
            "SELECT 1 ; \n",
            ";SELECT 1;; SELECT 2",
            "SELECT 1; -- note",
            "SELECT 1; COMMIT; BEGIN READ WRITE; INSERT INTO t VALUES (1); COMMIT",
            "SELECT ?, '?;', \"?\" /* ; ? */ FROM t WHERE a = ? ;",
            "SELECT '{fn now()}'")) {
      assertThat(PROVIDER.driverKeepsText(sql, nativeSql(sql))).as(sql).isTrue();
    }
    // nativeSQL 은 이스케이프를 그대로 돌려주지만 prepareStatement 는 고쳐 쓴다. 읽지 못한 이스케이프도 거부다.
    for (String sql :
        List.of("SELECT {fn now()}", "SELECT {fn nosuch(1)}", "SELECT {d '2020-01-01'}")) {
      assertThat(nativeSql(sql)).isEqualTo(sql);
      assertThat(PROVIDER.driverKeepsText(sql, sql)).as(sql).isFalse();
    }
    assertThat(PROVIDER.driverKeepsText("SELECT ??", nativeSql("SELECT ??"))).isFalse();
    assertThat(PROVIDER.driverKeepsText("SELECT ?", "SELECT $2")).isFalse();
    assertThat(PROVIDER.driverKeepsText("SELECT 1; x", "SELECT 1")).isFalse();
    assertThat(PROVIDER.driverKeepsText("SELECT 1", "SELECT 1 ")).isFalse();
    assertThat(PROVIDER.driverKeepsText("SELECT 12", "SELECT 1")).isFalse();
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

  /** 본 입력의 수와 반례. */
  private static final class Tally {
    /** 본 입력. */
    int inputs;

    /** 렉서 오류가 없어 드라이버와 견준 입력. */
    int checked;

    /** 발견 사항이 없어 toJdbc 다리까지 본 입력. */
    int toJdbcChecked;

    /** UTF-8 로 바꿨다 되돌리면 글이 바뀌는 입력 (모두 렉서 오류여야 한다). */
    int wireChanged;

    final List<String> counterexamples = new ArrayList<>();
  }

  /**
   * {@code fragments} 에서 고른 조각 1 개에서 {@value #MAX_FRAGMENTS} 개를 이어 {@code cases} 개의 입력을 만들고 모두
   * {@link #check} 로 본다. 같은 시드와 조각이면 같은 입력이다.
   */
  private static Tally generate(long seed, int cases, String[] fragments) throws SQLException {
    SplittableRandom random = new SplittableRandom(seed);
    Tally tally = new Tally();
    for (int n = 0; n < cases; n++) {
      StringBuilder sql = new StringBuilder();
      int count = 1 + random.nextInt(MAX_FRAGMENTS);
      for (int k = 0; k < count; k++) {
        sql.append(fragments[random.nextInt(fragments.length)]);
      }
      check(sql.toString(), tally);
    }
    return tally;
  }

  /** 입력 하나를 본다: 렉서 오류가 없으면 서버 바이트 다리, 두 드라이버 입력(원문, JDBC 이스케이프 처리 뒤), 그리고 발견 사항이 없으면 toJdbc 다리. */
  private static void check(String sql, Tally tally) throws SQLException {
    tally.inputs++;
    String wire = new String(sql.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    if (!wire.equals(sql)) {
      tally.wireChanged++;
    }
    NamedParameterSql lexed = NamedParameterSql.parse(DatabaseType.POSTGRESQL, sql);
    if (lexed.hasLexicalErrors()) {
      return;
    }
    tally.checked++;
    if (!wire.equals(sql)
        || NamedParameterSql.parse(DatabaseType.POSTGRESQL, wire).statementCount()
            != lexed.statementCount()) {
      tally.counterexamples.add("wire sql=" + escape(sql) + " wire=" + escape(wire));
    }
    compare(sql, sql, lexed, tally.counterexamples);
    String escaped = replaceProcessing(sql);
    if (escaped != null) {
      compare(sql, escaped, lexed, tally.counterexamples);
    }
    if (!lexed.hasFindings()) {
      tally.toJdbcChecked++;
      compare(sql, lexed.sqlWithoutComments(), lexed, tally.counterexamples);
      for (Map<String, Integer> sizes : sizes(lexed)) {
        checkJdbc(sql, lexed, lexed.toJdbc(sizes), tally.counterexamples);
      }
    }
  }

  /** 모음 매개변수가 되지 않는 것과, 되는 것이 있으면 원소가 1, 2, 3 개인 것. */
  private static List<Map<String, Integer>> sizes(NamedParameterSql lexed) {
    List<Map<String, Integer>> sizes = new ArrayList<>(List.of(Map.of()));
    Map<String, Boolean> onlyInLists = new HashMap<>();
    for (ParameterOccurrence occurrence : lexed.occurrences()) {
      onlyInLists.merge(
          occurrence.name().value(), occurrence.soleInListItem(), Boolean::logicalAnd);
    }
    onlyInLists.values().removeIf(only -> !only);
    for (int size = 1; size <= 3 && !onlyInLists.isEmpty(); size++) {
      Map<String, Integer> lists = new HashMap<>();
      for (String name : onlyInLists.keySet()) {
        lists.put(name, size);
      }
      sizes.add(lists);
    }
    return sizes;
  }

  private static void checkJdbc(
      String sql, NamedParameterSql lexed, JdbcSql jdbcSql, List<String> counterexamples)
      throws SQLException {
    String jdbc = jdbcSql.sql();
    int binds = jdbcSql.bindSlots().size();
    // 빈 문장은 앞뒤의 공백까지 버린다. ; 가 있거나 내용이 없는 글은 검사기가 먼저 거부한다.
    boolean oneStatement = lexed.separatorCount() == 0 && !lexed.sqlWithoutComments().isBlank();
    if (oneStatement && !PROVIDER.driverKeepsText(jdbc, nativeSql(jdbc))) {
      counterexamples.add("text sql=" + escape(sql) + " native=" + escape(nativeSql(jdbc)));
    }
    compareJdbc(sql, jdbc, lexed, binds, counterexamples);
    String escapedJdbc = replaceProcessing(jdbc);
    if (!jdbc.equals(escapedJdbc)) {
      counterexamples.add("escape sql=" + escape(sql));
    }
  }

  /** {@code prepareStatement} 의 기본인 JDBC 이스케이프 처리. 드라이버가 거부하면 null (아무것도 서버에 가지 않는다). */
  private static String replaceProcessing(String sql) {
    try {
      return Parser.replaceProcessing(sql, true, true);
    } catch (SQLException rejected) {
      return null;
    }
  }

  /** toJdbc 다리: 드라이버의 바인딩 자리표 수가 매개변수 자리 수와 같고, 비지 않은 조각 수가 문장 수 이하다. */
  private static void compareJdbc(
      String sql,
      String driverSql,
      NamedParameterSql lexed,
      int slots,
      List<String> counterexamples)
      throws SQLException {
    List<NativeQuery> pieces = Parser.parseJdbcSql(driverSql, true, true, true, false, true);
    int binds = bindCount(pieces);
    int statements = nonBlankPieces(pieces);
    if (binds != slots || statements > lexed.statementCount()) {
      counterexamples.add(
          "toJdbc sql="
              + escape(sql)
              + " driverSql="
              + escape(driverSql)
              + " slots="
              + slots
              + " driverBinds="
              + binds
              + " lexerStatements="
              + lexed.statementCount()
              + " driverStatements="
              + statements);
    }
  }

  private static int bindCount(List<NativeQuery> pieces) {
    int binds = 0;
    for (NativeQuery piece : pieces) {
      binds += piece.bindPositions.length;
    }
    return binds;
  }

  private static void compare(
      String sql, String driverSql, NamedParameterSql lexed, List<String> counterexamples)
      throws SQLException {
    List<NativeQuery> pieces = Parser.parseJdbcSql(driverSql, true, true, true, false, true);
    int binds = bindCount(pieces);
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
