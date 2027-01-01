package com.queryhub.adapter.dbprovider.provider.mssql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.JdbcSql;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterOccurrence;
import com.queryhub.domain.sql.SqlLexFinding;
import com.queryhub.domain.sql.SqlLexFindingKind;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/**
 * P2-07a AC07: 렉서({@link NamedParameterSql}, MSSQL)와 mssql-jdbc 13.4.0 이 같은 글을 같게 읽는지 실제 드라이버의 읽기로
 * 견준다. {@code prepareStatement} 는 {@code JDBCSyntaxTranslator.translate} 가 고친 글에서 {@code
 * ParameterUtils.scanSQLForChar} 로 자리표를 찾는다. 두 클래스는 공개되지 않아 리플렉션으로 부른다 (제품 코드는 부르지 않는다). 드라이버를 올리면
 * 새 드라이버로 다시 돈다.
 *
 * <p>불변식: 발견 사항이 없는 글의 {@link NamedParameterSql#toJdbc()} 를 드라이버는 한 글자도 바꾸지 않고, 드라이버가 찾은 자리표의 자리가
 * 매개변수의 자리와 모두 같다. 예외는 없다. 그리고 {@link SqlServerJdbcProvider#driverKeepsText} 는 번역기가 고치는 모든 글을 거부한다.
 */
class SqlServerDriverTextDifferentialTest {

  private static final DatabaseType TYPE = DatabaseType.MSSQL;
  private static final long SEED = 20_261_227L;
  private static final int GENERATED_CASES = 150_000;
  private static final int MAX_FRAGMENTS = 12;

  /** 받던 글 (P2-05): 드라이버가 주석의 끝을 지워 뒤의 문장이 코드가 된다. */
  private static final String BYPASS = "SELECT 1 AS a /* x**{limit 5}/ ; COMMIT; DROP TABLE t --*/";

  private static final String[] FRAGMENTS = {
    "'",
    "''",
    "\"",
    "[",
    "]",
    "]]",
    "--",
    "-- ",
    "/*",
    "*/",
    "/*/",
    "/**/",
    "*",
    "/",
    "-",
    "+",
    "\n",
    "\r\n",
    "\r",
    "\t",
    " ",
    " ",
    ";",
    ":a",
    ":b",
    ":a",
    ":p1",
    ":",
    "::",
    "x",
    "1",
    "1.5",
    "N'x'",
    "'x'",
    "\"q\"",
    "[q]",
    "SELECT ",
    "FROM t",
    "LIKE",
    "IN(",
    ":a)",
    "(",
    ")",
    ",",
    "=",
    "<",
    "@",
    "#",
    "$",
    "{",
    "}",
    "{fn ",
    "{call ",
    "{limit 5}",
    "{limit ",
    "{ limit\t:a}",
    "limit ",
    "offset ",
    "{\n",
    "{\u000b",
    "'{x}'",
    "/* { */",
    "OPENQUERY(a, '",
    "OPENROWSET(a, b, '",
    "SELECT\n",
    "EXEC ",
    "TOP ",
    "\u00a0",
    "\u3000",
    "\u00e9",
    "\ud55c",
    "\u0001",
    "\u000b",
    "\u0000",
    "\ud83d\ude00"
  };

  /** 주석이 빽빽한 글의 조각. */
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
    "/*+ ? ' */",
    "/* /*c*/ */",
    "[",
    "]",
    "[x?]",
    "{call ",
    "limit "
  };

  private static final Constructor<?> TRANSLATOR;
  private static final Method TRANSLATE;
  private static final Method SCAN;

  static {
    try {
      Class<?> translator = Class.forName("com.microsoft.sqlserver.jdbc.JDBCSyntaxTranslator");
      TRANSLATOR = translator.getDeclaredConstructor();
      TRANSLATOR.setAccessible(true);
      TRANSLATE = translator.getDeclaredMethod("translate", String.class);
      TRANSLATE.setAccessible(true);
      SCAN =
          Class.forName("com.microsoft.sqlserver.jdbc.ParameterUtils")
              .getDeclaredMethod("scanSQLForChar", char.class, String.class, int.class);
      SCAN.setAccessible(true);
    } catch (ReflectiveOperationException moved) {
      throw new ExceptionInInitializerError(moved);
    }
  }

  private final SqlServerJdbcProvider provider = new SqlServerJdbcProvider();

  /** 드라이버가 서버에 보낼 글. 드라이버가 거부하면 null. */
  private static String translated(String sql) {
    try {
      return (String) TRANSLATE.invoke(TRANSLATOR.newInstance(), sql);
    } catch (InvocationTargetException refused) {
      return null;
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError(failure);
    }
  }

  private static List<Integer> driverMarkers(String sql) {
    try {
      List<Integer> markers = new ArrayList<>();
      int at = -1;
      while ((at = (Integer) SCAN.invoke(null, '?', sql, at + 1)) < sql.length()) {
        markers.add(at);
      }
      return markers;
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError(failure);
    }
  }

  /** 렉서가 거부한 글이면 null, 드라이버와 같으면 빈 글, 아니면 다른 점. */
  private String difference(String sql) {
    NamedParameterSql lexed = NamedParameterSql.parse(TYPE, sql);
    if (lexed.hasFindings()) {
      return null;
    }
    for (Map<String, Integer> sizes : sizes(lexed)) {
      String difference = difference(sql, lexed.toJdbc(sizes));
      if (!difference.isEmpty()) {
        return difference;
      }
    }
    return "";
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

  private String difference(String sql, JdbcSql jdbc) {
    String text = jdbc.sql();
    String sent = translated(text);
    if (!text.equals(sent) || !provider.driverKeepsText(text, text)) {
      return "changed " + escape(text) + " to " + (sent == null ? "nothing" : escape(sent));
    }
    List<Integer> expected = markers(jdbc, sql);
    List<Integer> driver = driverMarkers(text);
    return driver.equals(expected)
        ? ""
        : "markers " + driver + " not " + expected + " " + escape(text);
  }

  @Test
  void ordinaryTextsAreReadTheSame() {
    for (String sql :
        List.of(
            "SELECT [a?], [a]]?], N'it''s ?', :a FROM t",
            "SELECT '{fn x}', [{], '{\"limit\": 5}', :a FROM t",
            "SELECT TOP (:n) a FROM t WHERE a LIKE:p -- it's ?\n AND b = :b /* ? */",
            "SELECT '\\', :a, '?' FROM t;",
            "SELECT a FROM t WHERE 'limit' = :a OPTION (MAXDOP 1)")) {
      assertThat(difference(sql)).as(escape(sql)).isEmpty();
    }
  }

  /** 번역기의 정규식(SELECT, OPENQUERY, OPENROWSET, LIMIT)이 실제로 고치는 글이 생성기에 충분히 있고, Provider 가 모두 거부한다. */
  @Test
  void generatedTextsAreReadTheSame() {
    assertReadTheSame(FRAGMENTS);
  }

  /**
   * 주석을 여닫는 글자가 빽빽한 글 (둘째 리뷰의 A2-R2: 닫은 주석 바로 뒤의 주석). 렉서는 주석을 빼고 보내므로 드라이버가 볼 주석은 힌트뿐이다: 드라이버의 주석
   * 읽기가 서버와 달라도 남은 글은 같게 읽는다.
   */
  @Test
  void generatedTextsFullOfCommentsAreReadTheSame() {
    assertReadTheSame(COMMENT_FRAGMENTS);
  }

  private void assertReadTheSame(String[] fragments) {
    SplittableRandom random = new SplittableRandom(SEED);
    List<String> differences = new ArrayList<>();
    int compared = 0;
    int withParameters = 0;
    int rewritten = 0;
    for (int n = 0; n < GENERATED_CASES; n++) {
      String sql = generated(random, fragments);
      if (!sql.equals(translated(sql))) {
        rewritten++;
        assertThat(provider.driverKeepsText(sql, sql)).as(escape(sql)).isFalse();
      }
      String difference = difference(sql);
      if (difference == null) {
        continue;
      }
      compared++;
      withParameters += NamedParameterSql.parse(TYPE, sql).occurrences().isEmpty() ? 0 : 1;
      if (!difference.isEmpty()) {
        differences.add(difference);
      }
    }

    assertThat(differences).isEmpty();
    assertThat(compared).isGreaterThan(GENERATED_CASES / 5);
    assertThat(withParameters).isGreaterThan(GENERATED_CASES / 25);
    assertThat(rewritten).isGreaterThan(GENERATED_CASES / 300);
  }

  /** 드라이버가 정말로 다르게 읽는 글이다. 렉서와 Provider 는 코드의 것을 거부하고, 주석은 빼고 보낸다. */
  @Test
  void theDriverReallyMisreadsTheRefusedFormsAndTheComments() {
    assertThat(translated(BYPASS))
        .isEqualTo("SELECT TOP 5 1 AS a /* x*/ ; COMMIT; DROP TABLE t --*/");
    // nativeSQL 은 받은 글을 그대로 돌려주므로 Provider 가 원문을 본다.
    assertThat(provider.driverKeepsText(BYPASS, BYPASS)).isFalse();
    assertThat(difference(BYPASS)).isEmpty();
    assertThat(NamedParameterSql.parse(TYPE, BYPASS).toJdbc().sql())
        .isEqualTo("SELECT 1 AS a " + " ".repeat(BYPASS.length() - "SELECT 1 AS a ".length()));

    String nested = "/* /* */ ? */ ?";
    assertThat(driverMarkers(nested)).containsExactly(9, 14);
    assertThat(difference("/* /* */ :a */ :b")).isEmpty();

    String call = " {call p(1)}";
    assertThat(translated(call)).isEqualTo("EXEC p 1");
    String limit = "SELECT \"{limit 5}\"";
    assertThat(translated(limit)).isNotEqualTo(limit);
    for (String sql : List.of(call, limit)) {
      assertThat(provider.driverKeepsText(sql, sql)).isFalse();
      assertThat(NamedParameterSql.parse(TYPE, sql).hasLexicalErrors()).isTrue();
    }
    assertThat(provider.driverKeepsText("SELECT 1", "SELECT 2")).isFalse();
  }

  private static String generated(SplittableRandom random, String[] fragments) {
    StringBuilder sql = new StringBuilder();
    int count = 1 + random.nextInt(MAX_FRAGMENTS);
    for (int k = 0; k < count; k++) {
      sql.append(fragments[random.nextInt(fragments.length)]);
    }
    return sql.toString();
  }

  /** 렉서가 읽은 JDBC 문장의 {@code ?} 자리. 매개변수마다 하나여야 한다. */
  private static List<Integer> markers(JdbcSql jdbc, String sql) {
    List<Integer> markers =
        NamedParameterSql.parse(TYPE, jdbc.sql()).findings().stream()
            .filter(finding -> finding.kind() == SqlLexFindingKind.POSITIONAL_QUESTION_MARK)
            .map(SqlLexFinding::start)
            .toList();
    assertThat(markers).as(escape(sql)).hasSameSizeAs(jdbc.bindSlots());
    return markers;
  }

  /** 실패 메시지용: ASCII 인쇄 글자 밖은 번호로 쓴다. */
  private static String escape(String sql) {
    StringBuilder out = new StringBuilder(sql.length() + 16);
    for (char c : sql.toCharArray()) {
      out.append(c < 0x20 || c > 0x7e ? String.format("<%04x>", (int) c) : String.valueOf(c));
    }
    return out.toString();
  }
}
