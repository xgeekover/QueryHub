package com.queryhub.adapter.dbprovider.provider.oracle;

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
 * P2-07a AC07: 렉서({@link NamedParameterSql}, ORACLE)와 ojdbc 23.26.3 이 같은 글을 같게 읽는지 실제 드라이버의 읽기로
 * 견준다. {@code oracle.jdbc.driver.OracleSql} 은 {@code nativeSQL} 과 {@code prepareStatement} 가 함께 쓰며,
 * 자리표를 세고 {@code ?} 를 {@code :1 } 로 바꾼 글을 만든다. 공개된 클래스가 아니어서 리플렉션으로 부른다 (제품 코드는 부르지 않는다). 드라이버를 올리면
 * 새 드라이버로 다시 돈다.
 *
 * <p>불변식: 발견 사항이 없는 글의 {@link NamedParameterSql#toJdbc()} 에서 드라이버가 센 자리표의 수가 매개변수의 수와 같고, 매개변수의
 * 자리마다 번호가 차례로 들어가며(뒤의 공백 글자들은 하나로 준다), 나머지는 한 글자도 바뀌지 않는다.
 *
 * <p>예외는 없다. 보내는 글에는 주석이 없고 (사람의 결정 Q11), 드라이버가 낱말 {@code JSON} 뒤의 자리표와 콜론을 읽는 따로 된 상태를 렉서({@code
 * OracleDriverReading})가 따라가며 다르게 읽는 글을 모두 거부한다. 무작위 글로는 그 상태에 거의 닿지 않아서 (첫 리뷰의 A1-R2) 둘을 더 둔다:
 * JSON 의 자리마다 조각을 빠짐없이 늘어놓는 견줌({@link #everyShortTextInsideJsonIsReadTheSame})과, 괄호의 짝이 맞는 SQL 을
 * 만드는 견줌({@link #generatedSqlWithNestedJsonIsReadTheSame}, 둘째 리뷰의 A2-R1 은 JSON 안의 JSON 에만 있었다).
 */
class OracleDriverTextDifferentialTest {

  private static final DatabaseType TYPE = DatabaseType.ORACLE;
  private static final long SEED = 20_261_227L;
  private static final int GENERATED_CASES = 200_000;
  private static final int MAX_FRAGMENTS = 12;
  private static final int GRAMMAR_CASES = 60_000;

  /** 빠짐없이 늘어놓는 조각의 수와, {@code ~} 에 그것을 넣는 자리. JSON 이 겹친 자리는 글이 길어서 하나 적게 넣는다. */
  private static final int EXHAUSTIVE_LENGTH = 4;

  private static final int NESTED_LENGTH = 3;

  private static final String[] JSON_CONTEXTS = {
    "JSON(~)",
    "JSON_OBJECT(~)",
    "json, (~)",
    "json ~",
    "JSON_ARRAY(JSON(~))",
    "SELECT JSON_OBJECT('a': :v), ~ FROM t",
    "SELECT JSON_OBJECT('a' VALUE \"f\"~) FROM t",
    "SELECT f(~) FROM t"
  };

  private static final String[] NESTED_CONTEXTS = {
    // 값의 괄호 안에 다시 JSON 과 그 값의 괄호: 구멍은 가장 안쪽과, 닫는 괄호마다 바로 뒤.
    "JSON_OBJECT('a' VALUE f(JSON_OBJECT('b' VALUE g(~)))) = :a -- c\n  AND b = :b",
    "JSON_OBJECT('a' VALUE f(JSON_OBJECT('b' VALUE g(x)~))) = :a -- c\n  AND b = :b",
    "JSON_OBJECT('a' VALUE f(JSON_OBJECT('b' VALUE g(x))~)) = :a -- c\n  AND b = :b",
    "JSON_OBJECT('a' VALUE f(JSON_OBJECT('b' VALUE g(x)))~) = :a -- c\n  AND b = :b",
    "JSON_OBJECT('a' VALUE f(JSON_OBJECT('b' VALUE g(x))))~ = :a -- c\n  AND b = :b",
    "JSON(f(JSON(g(JSON(h(~)))))) = :a -- c\n  AND b = :b"
  };

  private static final String[] JSON_FRAGMENTS = {
    "(",
    ")",
    ", ",
    "'k'",
    "N'k'",
    " :p",
    ":p ",
    "x",
    "||",
    " VALUE ",
    "JSON",
    "'k': ",
    " -- f(1)\n  ",
    " j ",
    "\"f\"",
    "analyze",
    "IN (:l)",
    "[",
    "]"
  };

  private static final String[] FRAGMENTS = {
    "'",
    "''",
    "\"",
    "N'",
    "n'",
    "U'",
    "q'[",
    "]'",
    "q'!",
    "!'",
    "nq'{",
    "}'",
    "q''",
    "N'x'",
    "U'x'",
    "q'[x]'",
    "'x'",
    "\"q\"",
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
    ": ",
    "::",
    ":=",
    "x",
    "1",
    "1.5",
    "N",
    "q",
    "nq",
    "SELECT ",
    "FROM t",
    "LIKE",
    "IN(",
    ":a)",
    "BEGIN ",
    "RETURNING ",
    "INTO ",
    "JSON_OBJECT(",
    "JSON_OBJECT('k'",
    "JSON ",
    "JSON(",
    "json, (",
    "'k': ",
    " j ",
    "json_",
    " -- f(1)\n  ",
    "SELECT /*+ ? '?' */",
    "IN (:l)",
    "analyze ",
    "[",
    "]",
    "KEY ",
    "VALUE ",
    "(",
    ")",
    ",",
    "=",
    "<",
    "|",
    "@",
    "#",
    "$",
    ".",
    "{",
    "}",
    "{fn ",
    "'{x}'",
    "/* { */",
    "\u00a0",
    "\u3000",
    "\u200b",
    "\u00e9",
    "\ud55c",
    "\u0001",
    "\u000b",
    "\u001c",
    "\ud83d\ude00",
    "\ud840\udc00"
  };

  private static final Object ORACLE_SQL;
  private static final Method INITIALIZE;
  private static final Method PARAMETER_COUNT;
  private static final Method GET_SQL;

  static {
    try {
      Class<?> type = Class.forName("oracle.jdbc.driver.OracleSql");
      Constructor<?> constructor =
          type.getDeclaredConstructor(Class.forName("oracle.jdbc.driver.DBConversion"));
      constructor.setAccessible(true);
      ORACLE_SQL = constructor.newInstance((Object) null);
      INITIALIZE = type.getDeclaredMethod("initialize", String.class);
      PARAMETER_COUNT = type.getDeclaredMethod("getParameterCount");
      GET_SQL = type.getDeclaredMethod("getSql", boolean.class, boolean.class);
      INITIALIZE.setAccessible(true);
      PARAMETER_COUNT.setAccessible(true);
      GET_SQL.setAccessible(true);
    } catch (ReflectiveOperationException moved) {
      throw new ExceptionInInitializerError(moved);
    }
  }

  private final OracleJdbcProvider provider = new OracleJdbcProvider();

  /** 드라이버의 읽기: 센 자리표의 수와 서버에 보낼 글. */
  private record Reading(int count, String nativeSql) {}

  /** 드라이버가 거부하면 null. */
  private static Reading read(String sql) {
    try {
      INITIALIZE.invoke(ORACLE_SQL, sql);
      String nativeSql = (String) GET_SQL.invoke(ORACLE_SQL, true, false);
      return new Reading((Integer) PARAMETER_COUNT.invoke(ORACLE_SQL), nativeSql);
    } catch (InvocationTargetException refused) {
      return null;
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError(failure);
    }
  }

  /** 자리표마다 {@code :번호} 와 공백 하나를 넣고 뒤의 공백 글자들을 뺀 글과 같은지. 드라이버가 남긴 공백 글자는 있어도 된다. */
  private static boolean numbersOnlyTheMarkers(
      String sql, String nativeSql, List<Integer> markers) {
    int from = 0;
    int at = 0;
    for (int n = 0; n < markers.size(); n++) {
      String part = sql.substring(from, markers.get(n)) + ":" + (n + 1) + " ";
      if (!nativeSql.startsWith(part, at)) {
        return false;
      }
      at += part.length();
      from = markers.get(n) + 1;
      while (from < sql.length()
          && (Character.isWhitespace(sql.charAt(from)) || Character.isSpaceChar(sql.charAt(from)))
          && (at >= nativeSql.length() || nativeSql.charAt(at) != sql.charAt(from))) {
        from++;
      }
    }
    return nativeSql.substring(at).equals(sql.substring(from));
  }

  /** 렉서가 거부한 글이면 null, 드라이버와 같으면 빈 글, 아니면 다른 점. */
  private String difference(String sql) {
    return difference(sql, NamedParameterSql.parse(TYPE, sql));
  }

  private String difference(String sql, NamedParameterSql lexed) {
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
    List<Integer> expected = markers(jdbc, sql);
    Reading reading = read(text);
    if (reading == null) {
      return "refused " + escape(text);
    }
    if (reading.count() != expected.size()) {
      return "count " + reading.count() + " not " + expected.size() + " " + escape(text);
    }
    if (!numbersOnlyTheMarkers(text, reading.nativeSql(), expected)) {
      return (reading.nativeSql().contains("?") ? "left " : "changed ")
          + escape(text)
          + " to "
          + escape(reading.nativeSql());
    }
    return provider.driverKeepsText(text, reading.nativeSql()) ? "" : "guard " + escape(text);
  }

  @Test
  void ordinaryTextsAreReadTheSame() {
    for (String sql :
        List.of(
            "SELECT q'[it's ?]', q'{it's ?}', nq'!it's {?!', N'it''s ?', :a FROM dual",
            "SELECT :a /* it's ? */, :b -- it's {?\n, \"it's?\" FROM dual",
            "SELECT x$y#q, '\\', :a, '?' FROM t WHERE x LIKE:b ESCAPE '{'",
            "SELECT a FROM t WHERE a = N'\ud55c' AND b = :b AND c IN (N'x',N'y') AND d||N'z' = :d",
            "SELECT JSON_OBJECT('k' VALUE :v), JSON_OBJECT('k': v, 'm' : :w), :x FROM t",
            "SELECT JSON_OBJECT('id' VALUE id, -- c?\n 'n' VALUE n), a.json FROM a WHERE j IS JSON AND b = :b",
            "SELECT JSON_OBJECT('a': N'x', -- c?\n 'k': UPPER(:v)) FROM t WHERE a = :a -- c?\n  AND b = :b",
            "SELECT JSON_OBJECT('k' VALUE :v) FROM t WHERE a = :a /* c? */ AND b IN (:b) AND c = :c",
            "SELECT JSON_VALUE(j, '$.a?(@ > 1)') FROM t WHERE JSON_EXISTS(j, '$.c' PASSING :a AS \"x\")",
            "SELECT level FROM dual CONNECT BY level <= :n\n  OFFSET :o\tROWS\u3000FETCH NEXT :n ROWS ONLY;")) {
      assertThat(difference(sql)).as(escape(sql)).isEmpty();
    }
  }

  /** 견준 글을 세고, 다르게 읽은 글을 모은다. */
  private final class Comparison {
    private final List<String> differences = new ArrayList<>();
    private int compared;
    private int withParameters;

    void add(String sql) {
      NamedParameterSql lexed = NamedParameterSql.parse(TYPE, sql);
      String difference = difference(sql, lexed);
      if (difference == null) {
        return;
      }
      compared++;
      withParameters += lexed.occurrences().isEmpty() ? 0 : 1;
      if (!difference.isEmpty()) {
        differences.add(difference);
      }
    }
  }

  @Test
  void generatedTextsAreReadTheSame() {
    SplittableRandom random = new SplittableRandom(SEED);
    Comparison comparison = new Comparison();
    for (int n = 0; n < GENERATED_CASES; n++) {
      comparison.add(generated(random));
    }

    assertThat(comparison.differences).isEmpty();
    assertThat(comparison.compared).isGreaterThan(GENERATED_CASES / 5);
    assertThat(comparison.withParameters).isGreaterThan(GENERATED_CASES / 40);
  }

  /** JSON 의 자리마다 조각 {@value #EXHAUSTIVE_LENGTH} 개까지 (겹친 자리는 {@value #NESTED_LENGTH} 개까지)의 모든 줄. */
  @Test
  void everyShortTextInsideJsonIsReadTheSame() {
    Comparison comparison = new Comparison();
    addAll(comparison, JSON_CONTEXTS, EXHAUSTIVE_LENGTH);
    addAll(comparison, NESTED_CONTEXTS, NESTED_LENGTH);

    assertThat(comparison.differences).isEmpty();
    assertThat(comparison.compared).isGreaterThan(800_000);
    assertThat(comparison.withParameters).isGreaterThan(500_000);
  }

  private static void addAll(Comparison comparison, String[] contexts, int length) {
    for (String context : contexts) {
      int hole = context.indexOf('~');
      addAll(comparison, context.substring(0, hole), context.substring(hole + 1), length);
    }
  }

  private static void addAll(Comparison comparison, String before, String after, int length) {
    for (String fragment : JSON_FRAGMENTS) {
      comparison.add(before + fragment + after);
      if (length > 1) {
        addAll(comparison, before + fragment, after, length - 1);
      }
    }
  }

  /** 괄호의 짝이 맞는 SQL 을 만드는 견줌. 두 겹 이상의 JSON 이 충분히 있어야 한다. */
  @Test
  void generatedSqlWithNestedJsonIsReadTheSame() {
    Comparison comparison = new Comparison();
    int nested = 0;
    for (int n = 0; n < GRAMMAR_CASES; n++) {
      OracleSqlGrammar grammar = new OracleSqlGrammar(SEED + n);
      int before = comparison.compared;
      comparison.add(grammar.select());
      nested += comparison.compared > before && grammar.deepestJson() >= 2 ? 1 : 0;
    }

    assertThat(comparison.differences).isEmpty();
    assertThat(comparison.compared).isGreaterThan(GRAMMAR_CASES / 2);
    assertThat(comparison.withParameters).isGreaterThan(GRAMMAR_CASES / 2);
    assertThat(nested).as("JSON 이 두 겹 이상인 글").isGreaterThan(GRAMMAR_CASES / 12);
  }

  /** 드라이버가 정말로 다르게 읽는 글이고, 렉서가 그것을 거부한다. */
  @Test
  void theDriverReallyMisreadsTheRefusedForms() {
    // N'..' 에 붙은 글자 뒤의 자리표는 세고도 바꾸지 않는다. 바로 뒤의 따옴표는 여는 따옴표로 읽지 않는다.
    assertThat(read("N'a'=? ")).isEqualTo(new Reading(1, "N'a'=? "));
    assertThat(read("N'a'\"b? \" ? ")).isEqualTo(new Reading(1, "N'a'\"b:1 \" ? "));
    assertThat(read("SELECT a : b FROM t").count()).isEqualTo(1);
    assertThat(read("SELECT {fn now()}").nativeSql()).doesNotContain("{");
    // JSON 의 괄호 안: 별칭 j 가 사라지고, 낱말 j 뒤의 자리표는 바뀌지 않는다. 밖에서는 둘 다 바르다.
    assertThat(read("SELECT JSON(b = ? j ) FROM t").nativeSql())
        .isEqualTo("SELECT JSON(b = :1  ) FROM t");
    assertThat(read("SELECT JSON(j, ? ) FROM t"))
        .isEqualTo(new Reading(1, "SELECT JSON(j, ? ) FROM t"));
    assertThat(read("SELECT f(j, ? j ) FROM t").nativeSql()).isEqualTo("SELECT f(j, :1 j ) FROM t");
    // 값의 괄호를 연 안쪽 JSON_OBJECT 때문에 바깥의 JSON 이 닫히지 않는다 (A2-R1). 셋째 키의 콜론은 자리표로 센다.
    String nested = "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(n)), '{}')";
    assertThat(read(nested + "), ? j FROM t").nativeSql()).isEqualTo(nested + "), :1  FROM t");
    assertThat(read(nested + ", 'k' VALUE k, 'm': m) FROM t").count()).isEqualTo(1);
    // 부른 안의 첫 낱말이 DDL 의 낱말이면 그 안의 자리표를 세지 않는다 (A2-R5).
    assertThat(read("JSON_OBJECT('k' VALUE NVL(analyze, ? )) = ? ").count()).isEqualTo(1);
    for (String sql :
        List.of(
            "N'a'=:a",
            "N'a'\"b\"",
            "SELECT a : b FROM t",
            "SELECT {fn now()}",
            "SELECT JSON(b = :a j ) FROM t",
            "SELECT JSON(j, :a) FROM t",
            nested + "), :a j FROM t",
            nested + ", 'k' VALUE k, 'm': m) FROM t",
            "JSON_OBJECT('k' VALUE NVL(analyze, :a)) = :b")) {
      assertThat(NamedParameterSql.parse(TYPE, sql).hasLexicalErrors()).as(sql).isTrue();
    }
  }

  /**
   * {@code JSON_OBJECT} 안의 콜론은 모양에 따라 갈린다. 렉서는 드라이버가 바르게 읽는 것({@code k : v})도 함께 거부한다: 따옴표로 싼 키나
   * 매개변수인 키 뒤의 것만 받는 규칙 하나가 단순하고 닫힌 쪽이다.
   */
  @Test
  void theDriverMisreadsOnlySomeOfTheRefusedColonsInsideJsonObject() {
    for (String right : List.of("k : v", "N'k' : v")) {
      String sql = "JSON_OBJECT(" + right + ")";
      assertThat(read(sql)).isEqualTo(new Reading(0, sql));
      assertThat(NamedParameterSql.parse(TYPE, sql).hasLexicalErrors()).as(sql).isTrue();
    }
    assertThat(read("JSON_OBJECT(k: v)").count()).isEqualTo(1);
    assertThat(read("JSON_OBJECTAGG(k : v)").count()).isEqualTo(1);
    assertThat(read("JSON_OBJECT(k : ? )")).isEqualTo(new Reading(1, "JSON_OBJECT(k : ? )"));
    for (String sql :
        List.of("JSON_OBJECT(k: v)", "JSON_OBJECTAGG(k : v)", "JSON_OBJECT(k : :p)")) {
      assertThat(NamedParameterSql.parse(TYPE, sql).hasLexicalErrors()).as(sql).isTrue();
    }
    assertThat(difference("JSON_OBJECT(:k : v, 'm': :w)")).isEmpty();
  }

  /**
   * 주석을 빼고 보내는 까닭 (Q11): JSON 의 괄호 안에서 드라이버는 자리표 뒤의 줄 주석에서 다음 줄의 앞 공백 수만큼 글자를 지워 주석의 글을 코드로 만든다.
   * 렉서가 만드는 글에는 주석이 없어서 바르게 읽는다. 주석이 있는 글이 거기까지 오면 Provider 가 거부한다.
   */
  @Test
  void theDriverTurnsACommentInsideJsonIntoCodeSoCommentsAreNotSent() {
    String head = "SELECT JSON_OBJECT('k' VALUE ";
    assertCommentBecomesCode(head + "? -- f(1)\n ) FROM t", head + ":1 - f(1)\n ) FROM t");
    assertCommentBecomesCode(head + "? -- f(1)\n  ) FROM t", head + ":1  f(1)\n  ) FROM t");
    assertCommentBecomesCode(
        "SELECT JSON(b || ? -- || f(1)\n  ) FROM t", "SELECT JSON(b || :1  || f(1)\n  ) FROM t");
    assertCommentBecomesCode(
        "SELECT json, (b || ? -- || f(1)\n  ) FROM t",
        "SELECT json, (b || :1  || f(1)\n  ) FROM t");
    assertCommentBecomesCode(
        "SELECT N'x'xjson, (a = ? -- , f(1)\n  ) FROM t",
        "SELECT N'x'xjson, (a = :1  , f(1)\n  ) FROM t");
    String nested = "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(n)), '{}'))";
    assertCommentBecomesCode(
        nested + " FROM t WHERE a = ? -- c\n  AND b = 1",
        nested + " FROM t WHERE a = :1  c\n  AND b = 1");
    assertCommentBecomesCode(
        "SELECT JSON(\"f\"(x), ? )[x || ? -- || f(1)\n  ] FROM t",
        "SELECT JSON(\"f\"(x), :1 )[x || :2  || f(1)\n  ] FROM t");
  }

  private void assertCommentBecomesCode(String sql, String sent) {
    assertThat(read(sql).nativeSql()).isEqualTo(sent);
    assertThat(provider.driverKeepsText(sql, sent)).as(sql).isFalse();
    String named = sql.replace("?", ":a");
    assertThat(difference(named)).as(sql).isEmpty();
    assertThat(NamedParameterSql.parse(TYPE, named).toJdbc().sql()).doesNotContain("--", "f(1)");
  }

  /** Provider 의 훅은 번호와 자리표 뒤의 공백만 되돌린다. */
  @Test
  void theGuardForgivesOnlyTheNumbersAndTheBlanksBehindThem() {
    assertThat(provider.driverKeepsText("a = ?\n\tAND b = ? ", "a = :1 AND b = :2 ")).isTrue();
    assertThat(provider.driverKeepsText("BEGIN x := 1; END;", "BEGIN x := 1; END;")).isTrue();
    assertThat(provider.driverKeepsText("a = ?", "a = :2 ")).isFalse();
    assertThat(provider.driverKeepsText("a = ? x", "a = :1 y")).isFalse();
    assertThat(provider.driverKeepsText("a = ? \u200bx", "a = :1 x")).isFalse();
    assertThat(provider.driverKeepsText("a  b", "a b")).isFalse();
    assertThat(provider.driverKeepsText("a", "a ")).isFalse();
    assertThat(provider.driverKeepsText("a ?", "a ")).isFalse();
  }

  private static String generated(SplittableRandom random) {
    StringBuilder sql = new StringBuilder();
    int count = 1 + random.nextInt(MAX_FRAGMENTS);
    for (int k = 0; k < count; k++) {
      sql.append(FRAGMENTS[random.nextInt(FRAGMENTS.length)]);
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
