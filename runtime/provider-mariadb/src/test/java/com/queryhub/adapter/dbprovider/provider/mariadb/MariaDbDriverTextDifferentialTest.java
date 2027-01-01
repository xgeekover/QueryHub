package com.queryhub.adapter.dbprovider.provider.mariadb;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.JdbcSql;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterOccurrence;
import com.queryhub.domain.sql.SqlLexFinding;
import com.queryhub.domain.sql.SqlLexFindingKind;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.mariadb.jdbc.client.Context;
import org.mariadb.jdbc.util.ClientParser;
import org.mariadb.jdbc.util.NativeSql;

/**
 * P2-07a AC07: 렉서({@link NamedParameterSql}, MARIADB)와 MariaDB Connector/J 3.5.11 이 같은 글을 같게 읽는지 실제
 * 드라이버의 읽기로 견준다. {@link NativeSql#parse} 는 {@code Connection.nativeSQL} 과 {@code prepareStatement}
 * 가 함께 쓰는 이스케이프 처리이고, {@link ClientParser} 는 값을 글에 넣을 자리({@code ?})를 찾는다 (서버 준비를 쓰지 않는 기본). 드라이버를
 * 올리면 새 드라이버로 다시 돈다.
 *
 * <p>불변식: 발견 사항이 없는 글의 {@link NamedParameterSql#toJdbc()} 를 드라이버는 한 글자도 바꾸지 않고, 드라이버가 찾은 자리표의 자리가
 * 매개변수의 자리와 모두 같다. 예외는 없다.
 */
class MariaDbDriverTextDifferentialTest {

  private static final DatabaseType TYPE = DatabaseType.MARIADB;
  private static final long SEED = 20_261_227L;
  private static final int GENERATED_CASES = 150_000;
  private static final int MAX_FRAGMENTS = 12;

  private static final String[] FRAGMENTS = {
    "'",
    "''",
    "\"",
    "`",
    "\\",
    "\\'",
    "\\\\",
    "--",
    "-- ",
    "#",
    "/*",
    "*/",
    "/*/",
    "/**/",
    "/*c*/*",
    "//",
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
    "_utf8'",
    "X'0A'",
    "'x'",
    "\"q\"",
    "`q`",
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
    "|",
    "@",
    "$",
    "{",
    "}",
    "{fn ",
    "{d '",
    "'{x}'",
    "/* { */",
    "{call ",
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
    "/*+ ? '?' */",
    "#",
    "# '\n",
    "`",
    "\\",
    "1--",
    "\r"
  };

  /** 이스케이프도 서버의 상태도 묻지 않는 문맥 (백슬래시 이스케이프가 켜진 기본 세션). */
  private static final Context CONTEXT =
      (Context)
          Proxy.newProxyInstance(
              MariaDbDriverTextDifferentialTest.class.getClassLoader(),
              new Class<?>[] {Context.class},
              (self, method, args) -> {
                Class<?> type = method.getReturnType();
                if (type == int.class) {
                  return 0;
                }
                if (type == long.class) {
                  return 0L;
                }
                return type == boolean.class ? Boolean.FALSE : null;
              });

  private final MariaDbJdbcProvider provider = new MariaDbJdbcProvider();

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
    try {
      String nativeSql = NativeSql.parse(text, CONTEXT);
      if (!provider.driverKeepsText(text, nativeSql)) {
        return "changed " + escape(text) + " to " + escape(nativeSql);
      }
    } catch (SQLException refused) {
      return "refused " + escape(text);
    }
    List<Integer> bytes = new ArrayList<>();
    for (int marker : markers(jdbc, sql)) {
      bytes.add(text.substring(0, marker).getBytes(StandardCharsets.UTF_8).length);
    }
    List<Integer> driver = ClientParser.parameterParts(text, false).getParamPositions();
    return driver.equals(bytes) ? "" : "markers " + driver + " not " + bytes + " " + escape(text);
  }

  @Test
  void ordinaryTextsAreReadTheSame() {
    for (String sql :
        List.of(
            "SELECT 'a\\'?', :a FROM t",
            "SELECT `a?`, \"it's ?\", :a FROM t # ? '\n WHERE b = :b",
            "SELECT 1--:a, 1-:b FROM t",
            "SELECT '{fn a}', `{x}`, :a /* {b} ' ? */, :b FROM t -- {c ?",
            "SELECT a FROM t WHERE a LIKE:p AND b IN (:ids) LIMIT :n",
            "SELECT '\ud55c?', :a, '\ud83d\ude00' || :b FROM t",
            "SELECT x'0A', _utf8mb4'?', N'?', :a FROM t;")) {
      assertThat(difference(sql)).as(escape(sql)).isEmpty();
    }
  }

  @Test
  void generatedTextsAreReadTheSame() {
    assertReadTheSame(FRAGMENTS, GENERATED_CASES / 25);
  }

  /**
   * 주석을 여닫는 글자가 빽빽한 글 (둘째 리뷰의 A2-R2: 닫은 주석 바로 뒤의 주석). 렉서는 주석을 빼고 보내므로 드라이버가 볼 주석은 힌트뿐이다: 드라이버의 주석
   * 읽기가 서버와 달라도 남은 글은 같게 읽는다.
   */
  @Test
  void generatedTextsFullOfCommentsAreReadTheSame() {
    assertReadTheSame(COMMENT_FRAGMENTS, GENERATED_CASES / 25);
  }

  private void assertReadTheSame(String[] fragments, int leastWithParameters) {
    SplittableRandom random = new SplittableRandom(SEED);
    List<String> differences = new ArrayList<>();
    int compared = 0;
    int withParameters = 0;
    for (int n = 0; n < GENERATED_CASES; n++) {
      String sql = generated(random, fragments);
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
    assertThat(withParameters).isGreaterThan(leastWithParameters);
  }

  /** 드라이버가 정말로 다르게 읽는 글이다. 렉서는 코드의 것을 거부하고 주석은 빼고 보낸다. */
  @Test
  void theDriverReallyMisreadsTheRefusedFormsAndTheComments() throws SQLException {
    assertThat(NativeSql.parse("SELECT {fn now()}", CONTEXT)).isEqualTo("SELECT now()");
    assertThat(changed("SELECT 1//'\n{fn a}'")).isTrue();
    // 남긴 힌트 바로 뒤의 * 와 / 에서 새 주석을 연다.
    assertThat(changed("SELECT /*+ h */*, '*/ {d ''x''}'")).isTrue();
    assertThat(changed("SELECT /*+ h *//2, '\n {d ''x''}'")).isTrue();
    for (String sql :
        List.of(
            "SELECT {fn now()}",
            "SELECT 1//'\n{fn a}'",
            "SELECT /*+ h */*, '*/ {d ''x''}'",
            "SELECT /*+ h *//2, '\n {d ''x''}'")) {
      assertThat(NamedParameterSql.parse(TYPE, sql).hasLexicalErrors()).as(sql).isTrue();
    }

    // /*/ 를 닫힌 주석으로 읽는다: 서버의 주석 안에 있는 ? 를 자리표로 본다.
    assertThat(
            ClientParser.parameterParts("SELECT 1 /*/ ? ' */, ? /* ' */", false)
                .getParamPositions())
        .containsExactly(13);
    // 닫은 주석 바로 뒤의 * 와 / 에서 새 주석을 열어, 뒤의 이스케이프를 고쳐 쓴다.
    String star = "SELECT a/*c*/*b, '*/ {d ''x''}'";
    String slash = "SELECT 1 /*c*//*\n{fn *}/ , LOAD_FILE('/etc/passwd') /*x*/";
    assertThat(changed(star)).isTrue();
    assertThat(NativeSql.parse(slash, CONTEXT))
        .isEqualTo("SELECT 1 /*c*//*\n*/ , LOAD_FILE('/etc/passwd') /*x*/");
    for (String sql : List.of("SELECT 1 /*/ :b ' */, :a /* ' */", star, slash)) {
      assertThat(difference(sql)).as(sql).isEmpty();
    }
  }

  private boolean changed(String sql) throws SQLException {
    return !provider.driverKeepsText(sql, NativeSql.parse(sql, CONTEXT));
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
