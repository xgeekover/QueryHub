package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.adapter.sql.InspectorCorpus.withoutText;
import static com.queryhub.domain.sql.SqlRejectionReason.DATA_MODIFYING_CTE;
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
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-06a (D-P206-4, D-P206-5): 코드의 줄 바꿈은 문장을 나누지 않고, 줄 바꿈과 탭은 공백과 같다.
 *
 * <p>JSqlParser 5.4 는 이어진 LF 셋과, 앞뒤가 LF 인 {@code GO} 와 {@code /} 를 {@code ;} 와 같은 구분자로 읽는다 ({@code
 * JSqlParserContractTest}). 네 DB 의 서버에는 그런 구분자가 없다. {@code GO} 와 줄 하나의 {@code /} 는 클라이언트 도구의 명령이다.
 * 파서용 글은 코드의 LF, CR, 탭을 공백으로 바꾸므로, 검사기의 답은 한 줄에 공백으로 쓴 같은 글의 답과 같다. 파서용 글은 실행하지 않는다.
 */
class LineBreakCorpusTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  /** 네 DB 에서 받는다. 한 줄로 쓰면 모두 보통의 SELECT 하나다. */
  private static final List<String> ACCEPTED =
      List.of(
          // 빈 줄: 이어진 LF 셋 이상, CRLF, 홀로 선 CR
          "SELECT a\n\n\nFROM t",
          "SELECT a\n\n\n\nFROM t",
          "SELECT a\n\n\n\n\n\n\nFROM t",
          "SELECT a\r\n\r\n\r\nFROM t",
          "SELECT a\r\n\r\n\r\n\r\nFROM t",
          "SELECT a\r\r\rFROM t",
          "SELECT a\n\t\n\n\nFROM t",
          "SELECT a,\n\n\nb\n\n\nFROM t\n\n\nWHERE a = 1\n\n\n\nORDER BY a",
          "SELECT a FROM t\n\n\nUNION ALL\n\n\nSELECT b FROM u",
          // GO 만 있는 줄: 별칭 go
          "SELECT a\nGO\nFROM t",
          "SELECT a\ngo\nFROM t",
          "SELECT a\nGo\nFROM t",
          "SELECT a\r\nGO\r\nFROM t",
          "SELECT a\nGO\n\n\nFROM t",
          "SELECT a FROM go\nGO\nWHERE a = 1",
          "WITH c AS (\n\n\nSELECT a\nGO\nFROM t\n\n\n)\n\n\nSELECT GO FROM c",
          // / 만 있는 줄: 나누기
          "SELECT 4\n/\n2",
          "SELECT 4\r\n/\r\n2",
          "SELECT 4\n/\n\n\n2",
          "SELECT 1.5\n/\n2.5 FROM t",
          // 주석이 사이에 있는 빈 줄
          "SELECT a\n\n\n-- x\n\n\nFROM t",
          "SELECT a -- x\n\n\nFROM t",
          "SELECT a\n/* x */\n\n\nFROM t",
          "SELECT a\n\n/* x\n\n\ny */\n\nFROM t",
          "SELECT a -- x\nGO\nFROM t",
          "SELECT a\nGO -- x\nFROM t",
          "SELECT 4 -- x\n/\n2",
          // 글의 처음과 끝
          "\n\n\nSELECT a FROM t",
          "\r\n\r\n\r\nSELECT a FROM t",
          "-- x\n\n\n\nSELECT a FROM t",
          "SELECT a FROM t\n\n\n",
          "SELECT a FROM t\r\n\r\n\r\n",
          "SELECT a FROM t\n\n\n-- x",
          "SELECT a FROM t\nGO",
          "SELECT a FROM t\nGO\n",
          "SELECT a FROM t\r\nGO\r\n",
          // 문자열의 내용은 자리표가 된다
          "SELECT 'a\n\n\nb', '\nGO\n', '\n/\n' FROM t");

  /**
   * 네 DB 에서 PARSE_FAILED: 홀로 선 줄의 {@code GO} 나 {@code /} 가 이름이나 연산자로도 읽히지 않는 자리. 서버도 구문 오류로 본다. 전에는
   * 처음과 끝의 것이 구분자로 읽혀 받는 글이 있었다.
   */
  private static final List<String> CLIENT_COMMANDS =
      List.of(
          "\nGO\nSELECT a FROM t",
          "\n/\nSELECT a FROM t",
          "SELECT a FROM t x\nGO\n",
          "SELECT a FROM t WHERE a = 1\nGO\n",
          "SELECT a FROM t\n/\n",
          "SELECT a FROM t\n/",
          "SELECT a FROM t\r\n/\r\n");

  /** 네 DB 에서 PARSE_FAILED: 줄 바꿈 뒤의 둘째 문장. */
  private static final List<String> SECOND_STATEMENTS =
      List.of(
          "SELECT a FROM t\n\n\nDELETE FROM t",
          "SELECT a FROM t\nGO\nDELETE FROM t",
          "SELECT a FROM t\r\nGO\r\nDELETE FROM t",
          "SELECT a FROM t\n/\nDELETE FROM t",
          "SELECT a FROM t\nGO\nEXEC sp_who",
          "SELECT a FROM t\n\n\nSELECT 2",
          "SELECT a FROM t\nGO\nSELECT 2");

  /** 네 DB 에서 MULTIPLE_STATEMENTS: 진짜 {@code ;} 의 답은 그대로다. */
  private static final List<String> SEMICOLONS =
      List.of(
          "SELECT a FROM t\n;\nDELETE FROM t",
          "SELECT a FROM t\n\n\n;\n\n\nDELETE FROM t",
          "SELECT a\nGO\nFROM t;\nDELETE FROM t",
          "SELECT a FROM t;\n\n\n",
          "SELECT a FROM t\n;",
          "\n\n\n;\nSELECT a FROM t");

  static List<Case> cases() {
    List<Case> cases = new ArrayList<>();
    for (DatabaseType type : DatabaseType.values()) {
      ACCEPTED.forEach(sql -> cases.add(accept(type, visible(sql), sql)));
      CLIENT_COMMANDS.forEach(sql -> cases.add(reject(type, visible(sql), sql, PARSE_FAILED)));
      SECOND_STATEMENTS.forEach(sql -> cases.add(reject(type, visible(sql), sql, PARSE_FAILED)));
      SEMICOLONS.forEach(sql -> cases.add(reject(type, visible(sql), sql, MULTIPLE_STATEMENTS)));
      String in = "SELECT a\n\n\nFROM t\nWHERE a IN (\n:ids\n)\n\n\nAND b = :b";
      cases.add(accept(type, visible(in), in, "ids", "b"));
      add(cases, type, "SELECT a\n\n\nINTO\n\n\nx\n\n\nFROM t", SELECT_INTO);
      add(cases, type, "SELECT a FROM t\n\n\nFOR\n\n\nUPDATE", LOCKING_CLAUSE);
      add(cases, type, "SELECT a FROM t\r\nFOR\r\n\r\n\r\nUPDATE", LOCKING_CLAUSE);
      add(cases, type, "SELECT NEXT\nVALUE\nFOR\ns", FORBIDDEN_FUNCTION);
      add(cases, type, "SELECT NEXT\r\nVALUE\r\nFOR\r\ns", FORBIDDEN_FUNCTION);
      add(cases, type, "SELECT NEXT\n\n\nVALUE\n\n\nFOR\n\n\ns", FORBIDDEN_FUNCTION);
      add(
          cases,
          type,
          "WITH d AS (\n\n\nDELETE FROM t RETURNING a\n\n\n)\nSELECT a FROM d",
          DATA_MODIFYING_CTE);
    }
    // 구분자 없이 이어지는 둘째 문장을 읽는 것은 SQL Server 뿐이다.
    add(cases, MS, "SELECT 1\n\n\nDELETE FROM t", NOT_SELECT);
    add(cases, MS, "SELECT 1\nDELETE\n\n\nFROM t", NOT_SELECT);
    add(cases, MS, "SELECT 1\n\n\nSHUTDOWN", NOT_SELECT);
    add(cases, MS, "SELECT 1\r\nSHUTDOWN\r\n", NOT_SELECT);
    add(cases, MS, "SELECT 1 div\n\n\nEXEC\n('COMMIT')", NOT_SELECT);
    // 쓰는 INTO
    add(cases, MARIA, "SELECT a FROM t\n\n\nINTO\n\n\nOUTFILE\n\n\n'/tmp/x'", SELECT_INTO);
    add(cases, MARIA, "SELECT a FROM t\nINTO\nDUMPFILE\n'/tmp/x'", SELECT_INTO);
    // 잠금 절
    add(cases, PG, "SELECT a FROM t FOR\nNO\nKEY\n\n\nUPDATE", LOCKING_CLAUSE);
    add(cases, PG, "SELECT a FROM t\n\n\nFOR\nSHARE", LOCKING_CLAUSE);
    add(cases, MARIA, "SELECT a FROM value\n\n\nLOCK\nIN\n\n\nSHARE\nMODE", LOCKING_CLAUSE);
    // 금지 함수: 이름과 괄호, 점 사이의 줄 바꿈
    add(cases, PG, "SELECT pg_sleep\n\n\n(1)", FORBIDDEN_FUNCTION);
    add(cases, PG, "SELECT pg_catalog\n.\n\n\npg_sleep\n(\n1)", FORBIDDEN_FUNCTION);
    add(cases, PG, "SELECT nextval\n\n\n('s')", FORBIDDEN_FUNCTION);
    add(cases, MARIA, "SELECT a\n\n\nFROM t\nWHERE sleep\n\n\n(5) = 0", FORBIDDEN_FUNCTION);
    add(cases, ORA, "SELECT dbms_lock\n.\nsleep\n\n\n(5) FROM dual", FORBIDDEN_FUNCTION);
    add(cases, ORA, "SELECT dbms_random\n\n\n.\nvalue FROM dual", FORBIDDEN_FUNCTION);
    add(cases, ORA, "SELECT s\n\n\n.\nNEXTVAL FROM dual", FORBIDDEN_FUNCTION);
    add(cases, MS, "SELECT master\n.\ndbo\n.\n\n\nxp_cmdshell\n('dir')", FORBIDDEN_FUNCTION);
    add(cases, MS, "SELECT a FROM OPENROWSET\n\n\n('x', 'y', 'z')", FORBIDDEN_FUNCTION);
    // 따옴표 식별자 안의 줄 바꿈은 바꾸지 않는다: 전과 같이 거부한다.
    add(cases, PG, "SELECT \"a\n\n\nb\" FROM t", LEXICAL_ERROR);
    add(cases, ORA, "SELECT \"a\nGO\nb\" FROM t", LEXICAL_ERROR);
    add(cases, MS, "SELECT [a\nGO\nb] FROM t", LEXICAL_ERROR);
    add(cases, MARIA, "SELECT `a\r\nb` FROM t", LEXICAL_ERROR);
    return cases;
  }

  private static void add(
      List<Case> cases, DatabaseType type, String sql, SqlRejectionReason reason) {
    cases.add(reject(type, visible(sql), sql, reason));
  }

  /** 시험 보고서에 보이는 이름: 줄 바꿈과 탭을 이스케이프로 적는다. */
  private static String visible(String sql) {
    return sql.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void eachTextIsInspectedWithItsPinnedResult(Case c) {
    InspectorCorpus.assertInspects(c);
  }

  /**
   * 파서가 읽은 문장의 수를 보는 겹 (ADR-036 의 「한눈에 보기」 8). 구분자가 없는 글에서 파서가 문장을 둘 이상 읽는 것은 첫 문장이 {@code IF} 일
   * 때뿐이고 (JSqlParser 5.4 의 문법에서 한 번 읽은 것이다. 이 시험은 {@code IF} 가 그렇다는 것만 고정한다), 렉서는 그 글을 문장 하나로 센다.
   * 둘째 문장이 없으면 같은 글은 구조 규칙의 NOT_SELECT 다.
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void twoStatementsWithoutASeparatorAreCountedByTheParser(DatabaseType type) {
    for (String sql :
        List.of(
            "IF 1 = 1 SELECT 1 SELECT 2",
            "IF 1 = 1\nSELECT 1\n\n\nSELECT 2",
            "IF 1 = 1 SELECT 1 ELSE SELECT 2 SELECT 3")) {
      NamedParameterSql lexed = NamedParameterSql.parse(type, sql);
      assertThat(lexed.separatorCount()).as(sql).isZero();
      assertThat(lexed.statementCount()).as(sql).isEqualTo(1);
      assertThat(INSPECTOR.inspect(type, sql))
          .as(sql)
          .isEqualTo(SqlInspection.reject(MULTIPLE_STATEMENTS));
    }
    assertThat(INSPECTOR.inspect(type, "IF 1 = 1 SELECT 1"))
        .isEqualTo(SqlInspection.reject(NOT_SELECT));
  }

  /**
   * T-SQL 의 문법으로 {@code NEXT VALUE FOR json PATH} 는 시퀀스 {@code json} 의 다음 값과 별칭 {@code PATH} 다 (서버로
   * 확인하지 않았다). 파서는 낱말 사이에 LF, CR, 탭이 있으면 {@code NEXT VALUE} 를 열과 별칭으로, 나머지를 {@code FOR JSON} 절로
   * 읽는다. 그런 글도 공백으로 쓴 글처럼 거부한다 (P2-06a 전에는 받았다).
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aSequenceValueWithLineBreaksOrTabsIsNotAColumnWithAForClause(DatabaseType type) {
    List<String> gaps =
        List.of(
            " ",
            "\n",
            "\r",
            "\r\n",
            "\n\n\n",
            " -- x\n",
            "/* x */\n",
            "\t",
            "\t\t",
            " \t",
            "\t ",
            "\n\t",
            "/* x */\t");
    for (String gap : gaps) {
      for (String words : List.of("NEXT{gap}VALUE{gap}FOR", "NEXTVAL{gap}FOR")) {
        for (String clause : List.of("json{gap}PATH", "JSON{gap}AUTO", "xml{gap}AUTO", "browse")) {
          String sql = ("SELECT " + words + "{gap}" + clause).replace("{gap}", gap);
          assertThat(INSPECTOR.inspect(type, sql))
              .as(visible(sql))
              .isEqualTo(SqlInspection.reject(FORBIDDEN_FUNCTION));
        }
      }
    }
    // 탭이 한 자리에만 있어도 같다.
    for (String sql :
        List.of(
            "SELECT NEXT\tVALUE FOR json PATH",
            "SELECT NEXT VALUE\tFOR json PATH",
            "SELECT 1, NEXT\tVALUE\tFOR json PATH",
            "SELECT f(NEXT\tVALUE\tFOR s)",
            "SELECT NEXT\tVALUE\tFOR s")) {
      assertThat(INSPECTOR.inspect(type, sql))
          .as(visible(sql))
          .isEqualTo(SqlInspection.reject(FORBIDDEN_FUNCTION));
    }
  }

  /**
   * 다른 공백·제어·서식 글자는 시퀀스의 다음 값을 열로 보이게 하지 못한다. JSqlParser 는 공백, 탭, LF, CR 만 건너뛴다 ({@code
   * JSqlParserContractTest}). U+0001 은 이 파서에게 줄 주석을 여는 글자라 {@code LEXICAL_ERROR} 이고, 서식 문자는 이름의 글자,
   * 나머지는 읽지 못하는 글자라 {@code PARSE_FAILED} 다.
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void noOtherSpaceControlOrFormatCharacterHidesASequenceValue(DatabaseType type) {
    int seen = 0;
    for (int c = 0; c <= Character.MAX_VALUE; c++) {
      if (!JSqlParserContractTest.isSpaceControlOrFormat(c) || " \t\n\r".indexOf(c) >= 0) {
        continue;
      }
      seen++;
      SqlRejectionReason reason = c == 1 ? LEXICAL_ERROR : PARSE_FAILED;
      for (String words :
          List.of("NEXT{gap}VALUE{gap}FOR", "NEXT VALUE{gap}FOR", "NEXTVAL{gap}FOR")) {
        String sql = "SELECT " + words.replace("{gap}", Character.toString(c)) + " json PATH";
        assertThat(INSPECTOR.inspect(type, sql))
            .as("U+%04X %s", c, words)
            .isEqualTo(SqlInspection.reject(reason));
      }
    }
    assertThat(seen).isGreaterThan(100);
  }

  // ---- 성질: 코드의 공백을 줄 바꿈이나 탭으로 바꾸어도 답이 같다 ----

  /** 코드의 공백, 탭, 줄 바꿈 하나를 대신하는 글. */
  private static final List<String> GAPS =
      List.of("\n", "\r\n", "\n\n\n", "\n\t", "\t", "\t\t", " ");

  /**
   * 답이 달라지는 글. {@code WITH TIES} 는 공백이 정확히 하나일 때만 파서의 토큰이다. LF 나 탭 하나는 되고 CRLF, 빈 줄, 탭 둘은 안 된다 (알려진
   * 잘못된 거부). 줄 바꿈이나 탭이 아니라 공백의 수의 문제다 (한 줄로 써도 같다). 전문 검색의 구절({@code IN BOOLEAN MODE} 등)도 같다. 이
   * 말뭉치에서 달라진 답은 모두 PARSE_FAILED 다.
   */
  private static final List<Pattern> EXCEPTIONS = List.of(Pattern.compile("WITH\\s{2,}TIES"));

  /**
   * 줄 바꿈이 있는지에 답이 달린 자리: PostgreSQL 의 서버는 줄 바꿈을 넘어 두 문자열을 하나로 잇는다. 사이에 블록 주석이 있으면 줄 바꿈이 있는 글만
   * {@code LEXICAL_ERROR} 다 (P2-07a, review A3-R1, {@code COMMENT_NOT_REMOVABLE}).
   */
  private static final Pattern STRINGS_AROUND_A_BLOCK_COMMENT =
      Pattern.compile("'(\\s*/\\*[^*]*\\*/\\s*)'");

  /**
   * 말뭉치의 모든 글(받는 것과 거부하는 것)에서 코드의 공백 하나하나를 줄 바꿈이나 탭으로 바꾼 글의 답이 원래 글의 답과 같다. 줄 바꿈이나 탭이 이미 든 글은 반대로
   * 공백으로도 바꾼다. 문자열, 주석, 따옴표 식별자 안의 것과 줄 주석을 여닫는 것은 바꾸지 않는다 ({@link #isInCode}). 예외는 {@link
   * #EXCEPTIONS} 와 {@link #STRINGS_AROUND_A_BLOCK_COMMENT} 뿐이다.
   */
  @Test
  void lineBreaksAndTabsBetweenTokensNeverChangeTheAnswer() {
    int compared = 0;
    int accepted = 0;
    List<String> different = new ArrayList<>();
    Set<Pattern> exceptionsSeen = new HashSet<>();
    int joinedStrings = 0;
    for (Text text : corpus()) {
      SqlInspection expected = withoutText(INSPECTOR.inspect(text.type(), text.sql()));
      boolean[] inCode = isInCode(text.type(), text.sql());
      for (String gap : GAPS) {
        String other = withGaps(text.sql(), inCode, gap);
        if (other.equals(text.sql())) {
          continue;
        }
        compared++;
        SqlInspection actual = withoutText(INSPECTOR.inspect(text.type(), other));
        accepted += actual.accepted() ? 1 : 0;
        if (actual.equals(expected)) {
          continue;
        }
        Optional<Pattern> exception =
            EXCEPTIONS.stream().filter(pattern -> pattern.matcher(other).find()).findFirst();
        if (exception.isPresent() && actual.equals(SqlInspection.reject(PARSE_FAILED))) {
          exceptionsSeen.add(exception.get());
        } else if (text.type() == PG
            && isRefusedOnlyForJoinedStrings(text.sql(), expected)
            && isRefusedOnlyForJoinedStrings(other, actual)) {
          joinedStrings++;
        } else {
          different.add(text.type() + " " + visible(other) + ": " + expected + " -> " + actual);
        }
      }
    }
    assertThat(different).isEmpty();
    assertThat(exceptionsSeen).containsExactlyInAnyOrderElementsOf(EXCEPTIONS);
    assertThat(joinedStrings).isPositive();
    assertThat(compared).isGreaterThan(8_000);
    assertThat(accepted).isGreaterThan(2_000);
  }

  /** 두 문자열 사이의 블록 주석 곁에 줄 바꿈이 있으면 LEXICAL_ERROR 이고 없으면 받은 글이면 true. */
  private static boolean isRefusedOnlyForJoinedStrings(String sql, SqlInspection inspection) {
    Matcher strings = STRINGS_AROUND_A_BLOCK_COMMENT.matcher(sql);
    return strings.find()
        && (strings.group(1).matches("(?s).*[\n\r].*")
            ? inspection.equals(SqlInspection.reject(LEXICAL_ERROR))
            : inspection.accepted());
  }

  /** {@link #EXCEPTIONS} 의 글: 한 줄로 쓴 것과 줄을 바꾼 것. */
  @Test
  void wordTokensWithFixedSpacesAreTheOnlyExceptions() {
    String ties = "SELECT TOP 5 WITH{gap}TIES a FROM t ORDER BY a";
    for (String gap : List.of(" ", "\n", "\r", "\t")) {
      assertThat(INSPECTOR.inspect(MS, ties.replace("{gap}", gap)))
          .as(visible(gap))
          .isEqualTo(SqlInspection.accept(List.of(), ties.replace("{gap}", gap)));
    }
    for (String gap : List.of("  ", "\t\t", "\r\n", "\n\n\n")) {
      assertThat(INSPECTOR.inspect(MS, ties.replace("{gap}", gap)))
          .as(visible(gap))
          .isEqualTo(SqlInspection.reject(PARSE_FAILED));
    }
  }

  private record Text(DatabaseType type, String sql) {}

  private static Set<Text> corpus() {
    Set<Text> texts = new LinkedHashSet<>();
    InspectorCorpus.allCases().forEach(c -> texts.add(new Text(c.type(), c.sql())));
    Stream.of(
            ForbiddenFunctionCorpusTest.foldedNames(),
            ForbiddenFunctionCorpusTest.p205Calls(),
            ForbiddenFunctionCorpusTest.p205Neighbours())
        .flatMap(arguments -> arguments)
        .map(Arguments::get)
        .forEach(a -> texts.add(new Text((DatabaseType) a[0], (String) a[1])));
    ForbiddenFunctionCorpusTest.sqlTextRunners().forEach(sql -> texts.add(new Text(PG, sql)));
    return texts;
  }

  /**
   * 자리마다 그 글자가 코드의 공백, 탭, LF, CR 이면 true. 렉서에게 묻는다: 그 글자를 {@code ;} 로 바꾸면 구분자가 하나 느는 자리가 코드다. 줄 주석을
   * 끝내는 LF 는 바꾸면 주석이 이어지므로 코드가 아니다. {@code --} 바로 뒤의 글자는 MariaDB 에서 주석을 여는 데 드는 글자라 뺀다.
   */
  private static boolean[] isInCode(DatabaseType type, String sql) {
    boolean[] inCode = new boolean[sql.length()];
    int separators = NamedParameterSql.parse(type, sql).separatorCount();
    StringBuilder changed = new StringBuilder(sql);
    for (int i = 0; i < sql.length(); i++) {
      char c = sql.charAt(i);
      if ((c == ' ' || c == '\t' || c == '\n' || c == '\r') && !sql.startsWith("--", i - 2)) {
        changed.setCharAt(i, ';');
        int count = NamedParameterSql.parse(type, changed.toString()).separatorCount();
        inCode[i] = count == separators + 1;
        changed.setCharAt(i, c);
      }
    }
    return inCode;
  }

  private static String withGaps(String sql, boolean[] inCode, String gap) {
    StringBuilder out = new StringBuilder(sql.length() * 2);
    for (int i = 0; i < sql.length(); i++) {
      if (inCode[i]) {
        out.append(gap);
      } else {
        out.append(sql.charAt(i));
      }
    }
    return out.toString();
  }
}
