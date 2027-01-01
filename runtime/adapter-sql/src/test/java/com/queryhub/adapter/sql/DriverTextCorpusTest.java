package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.domain.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.domain.sql.SqlRejectionReason.PARSE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-07a: 검사기가 본 글과 JDBC 드라이버가 읽거나 보내는 글이 다를 수 있으면 거부한다 (ADR-036 결정 13). 드라이버가 실제로 무엇을 하는지는
 * provider-* 의 {@code *DriverTextDifferentialTest} 가 본다.
 *
 * <p>주석은 빼고 보낸다 (사람의 결정 Q11): 드라이버가 주석의 경계를 다르게 읽어 주석의 글을 코드로 만들던 글({@link #COMMENTED})을 이제 받고,
 * 드라이버에는 주석 자리에 공백이 있는 글이 간다. 첫 사례의 {@code {limit 5}} 를 mssql-jdbc 13.4.0 은 앞의 {@code *} 를 지우며 고쳐
 * 써서 {@code SELECT TOP 5 1 AS a /* x*}{@code / ; COMMIT; DROP TABLE t --*}{@code /} 를 보냈다.
 */
class DriverTextCorpusTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  /** 네 DB 에서 거부: 코드의 JDBC 이스케이프. */
  private static final List<String> ESCAPES_IN_CODE =
      List.of(
          "SELECT {fn now()} AS a",
          "SELECT {d '2020-01-01'} AS a",
          "SELECT {t '10:00:00'} AS a",
          "SELECT {ts '2020-01-01 00:00:00'} AS a",
          "SELECT a FROM t WHERE a LIKE 'x!%' {escape '!'}",
          "SELECT * FROM {oj t LEFT OUTER JOIN u ON t.a = u.a}",
          "SELECT { fn now() } AS a");

  /** 네 DB 에서 받는다: 문자열, 따옴표 식별자, 주석 안의 중괄호. */
  private static final List<String> BRACES_OUTSIDE_CODE =
      List.of(
          "SELECT '{fn now()}' AS a FROM t",
          "SELECT '{\"limit\": 5}' AS a FROM t",
          "SELECT '{\"a\": {\"limit\": 5}, \"b\": [1]}' AS a FROM t",
          "SELECT a FROM t WHERE j = '{ x }' /* {a} */ -- {fn b}\n");

  /** SQL Server 에서만 거부: 드라이버가 문자열과 따옴표 식별자 안에서도 찾는 limit 이스케이프. */
  private static final List<String> LIMIT_ESCAPES =
      List.of(
          "SELECT \"{limit 5}\" FROM t",
          "SELECT '{limit 5}' AS a",
          "SELECT 'if (x) { limit = 3 }' AS a",
          "SELECT '{limits: 5}' AS a");

  /** 매개변수가 다른 것에 붙은 글. 모든 DB 에서 거부한다. SQL Server 는 JSON 접근이 없어 NOT_SELECT 가 먼저다. */
  private static final List<String> GLUED_PARAMETERS =
      List.of(
          "SELECT x:a FROM t",
          "SELECT t.x:a FROM t",
          "SELECT :a:b FROM t",
          "SELECT 1:a FROM t",
          "SELECT 'x':a FROM t",
          "SELECT (1):a FROM t",
          "SELECT N:a FROM t",
          "SELECT a FROM t WHERE b = c:a");

  /** 모든 DB 에서 LEXICAL_ERROR: 한쪽만 매개변수로 읽거나, 매개변수의 이름이 다르다. */
  private static final List<String> ONE_SIDED_PARAMETERS =
      List.of(
          "SELECT a FROM t:a",
          "SELECT :a.f FROM t",
          "SELECT :a . f FROM t",
          "SELECT : a FROM t",
          "SELECT &a FROM t",
          "SELECT JSON_OBJECT('k':v) FROM t");

  /** 네 DB 에서 받는 매개변수의 자리와 그 이름. */
  private static final List<List<String>> PARAMETERS =
      List.of(
          List.of("SELECT a FROM t WHERE a LIKE:p", "p"),
          List.of("SELECT a FROM t WHERE a = 1 AND:q = b", "q"),
          List.of("SELECT a FROM t WHERE a BETWEEN:a AND:b", "a", "b"),
          List.of("SELECT a FROM t WHERE a IN (:ids) OR (:p IS NULL OR b=:p)", "ids", "p"),
          List.of("SELECT (:a), -:a, 1-:a, b||:c, f(:a,:b) FROM t", "a", "c", "b"),
          List.of("SELECT CASE WHEN:a = 1 THEN:b ELSE:c END FROM t", "a", "b", "c"),
          List.of("SELECT:a FROM t", "a"),
          List.of("SELECT /* c */:a FROM t WHERE a = :a/* c */", "a"),
          List.of("SELECT JSON_OBJECT('k': :v) FROM t", "v"));

  /**
   * 콜론 자리의 열이 다른 자리의 매개변수와 이름이 같다. 콜론 바로 앞이 문자열이고 {@code JSON_OBJECT(} 나 {@code JSON_OBJECTAGG(} 의
   * 괄호 바로 안이면 받는다 (review B3-R1). 사이에 다른 괄호가 열렸다 닫혀도, 안에 {@code JSON_OBJECT} 가 또 있어도 같다.
   */
  private static final List<List<String>> COLUMN_BEHIND_A_KEY_NAMED_LIKE_A_PARAMETER =
      List.of(
          List.of("SELECT JSON_OBJECT('id': id, 'name': name) FROM emp WHERE id = :id", "id"),
          List.of(
              "SELECT JSON_OBJECT('id' : id, 'name': name) FROM emp WHERE id = :id AND name = :name",
              "id",
              "name"),
          List.of("SELECT JSON_OBJECT('id': id, 'other': :id, 'again': id) FROM emp", "id"),
          List.of("SELECT json_object ('id' : id) FROM emp WHERE id = :id", "id"),
          List.of("SELECT JSON_OBJECT('x': JSON_OBJECT('id': id)) FROM emp WHERE id = :id", "id"),
          List.of(
              "SELECT JSON_OBJECT('a': (SELECT f(x) FROM u), 'id': id) FROM t WHERE b = :id", "id"),
          List.of(
              "SELECT JSON_OBJECT('a': JSON_ARRAY(JSON_OBJECT('id': id), b), 'id': id) FROM t WHERE b = :id",
              "id"));

  /** 위와 같다. {@code KEY} 는 T-SQL 의 낱말이 아니어서 SQL Server 는 NOT_SELECT 다. */
  private static final List<List<String>> COLUMN_BEHIND_THE_WORD_KEY_NAMED_LIKE_A_PARAMETER =
      List.of(
          List.of("SELECT JSON_OBJECT(KEY 'id' : id) FROM emp WHERE id = :id", "id"),
          List.of(
              "SELECT JSON_OBJECT(KEY 'id' : id, KEY 'n' : n) FROM emp WHERE id = :id AND n = :n",
              "id",
              "n"));

  /**
   * 네 DB 에서 거부: 콜론 바로 앞이 문자열이지만 {@code JSON_ARRAY(} 의 괄호 바로 안이다 (review A4-R1). 파서는 {@code
   * JSON_ARRAY(} 안에서 쉼표 없이 다음 값을 시작하므로 {@code : zz} 를 매개변수로 읽고, 글의 끝의 {@code t:zz} 는 표의 부분으로 읽는다.
   * 렉서는 거꾸로다. 이름과 수는 맞으므로 자리를 보는 규칙만 찾는다.
   */
  private static final List<String> PARAMETER_BEHIND_A_STRING_IN_JSON_ARRAY =
      List.of(
          "SELECT JSON_ARRAY(a LIKE b ESCAPE '!' : zz) FROM t:zz",
          "SELECT JSON_ARRAY('s' : from) FROM t:from",
          "SELECT JSON_OBJECT('a': JSON_ARRAY(a LIKE b ESCAPE '!' : zz)) FROM t:zz",
          "SELECT JSON_OBJECT('a': JSON_ARRAY('s' : from)) FROM t:from");

  /**
   * SQL Server 밖에서 거부 (SQL Server 는 다른 규칙이 거부한다): 콜론 바로 앞이 문자열이고 {@code JSON_OBJECT(} 나 {@code
   * JSON_OBJECTAGG(} 의 괄호 바로 안이 아니다. 앞의 둘은 위와 같이 자리가 다르다. 뒤의 글은 파서가 바르게 읽지만 함께 거부한다.
   */
  private static final List<String> SAME_NAME_BEHIND_A_STRING_OUTSIDE_JSON_OBJECT =
      List.of(
          "SELECT JSON_ARRAY(a LIKE b ESCAPE '!' : zz), x:zz FROM t",
          "SELECT JSON_OBJECT('a': JSON_ARRAY(a LIKE b ESCAPE '!' : zz)), x:zz FROM t",
          "SELECT JSON_ARRAY('s' : a) FROM t WHERE b = :a",
          "SELECT 's' : id FROM t WHERE id = :id",
          "SELECT a['1' : hi] FROM t WHERE b = :hi",
          "SELECT JSON_OBJECT('a': c['1' : hi]) FROM t WHERE b = :hi",
          "SELECT JSON_OBJECT('a': f('s' : id)) FROM t WHERE b = :id");

  /**
   * SQL Server 밖에서 거부: 콜론 바로 앞이 문자열이 아니고, 뒤의 낱말이 다른 자리의 매개변수와 이름이 같다. 앞의 여덟은 파서가 {@code : a} 나
   * {@code &a} 를 매개변수로 읽으므로 이름의 수만 보면 맞는 글이다. 뒤의 일곱은 파서가 바르게 읽지만 함께 거부한다.
   */
  private static final List<String> SAME_NAME_BEHIND_ANOTHER_COLON =
      List.of(
          "SELECT x:a, : a FROM t",
          "SELECT x:a, &a FROM t",
          "SELECT 'x':a, : a FROM t",
          "SELECT 'x':a, &a FROM t",
          "SELECT TOP 5 : a, x:a FROM t",
          "SELECT TOP :n : a, x:a FROM t",
          "SELECT TOP (5) : a, x:a FROM t",
          "SELECT LIMIT 5 : a, x:a FROM t",
          "SELECT a[lo : hi] FROM t WHERE b = :hi",
          "SELECT JSON_OBJECT(k : id) FROM t WHERE b = :id",
          "SELECT JSON_OBJECT(:k : id) FROM t WHERE b = :id",
          "SELECT JSON_OBJECT(b[2] : id) FROM t WHERE c = :id",
          "SELECT JSON_OBJECT(1.5 : id) FROM t WHERE c = :id",
          "SELECT JSON_OBJECT(5 : id) FROM t WHERE c = :id",
          "SELECT JSON_OBJECT((k) : id) FROM t WHERE c = :id");

  /**
   * {@code SAME_NAME_BEHIND_ANOTHER_COLON} 의 열쇠 {@code k} 와 배열의 구간을 고쳐 쓴 글. 모든 DB 에서 받는 것과 아닌 것이 섞여
   * 있어 DB 를 함께 적는다.
   */
  private static final List<Map.Entry<String, Set<DatabaseType>>> WAYS_OUT_OF_THE_SAME_NAME =
      List.of(
          Map.entry(
              "SELECT JSON_OBJECT(k VALUE id) FROM t WHERE b = :p",
              EnumSet.allOf(DatabaseType.class)),
          Map.entry("SELECT JSON_OBJECT(k : e.p) FROM t e WHERE b = :p", EnumSet.of(PG, MARIA, MS)),
          Map.entry("SELECT JSON_OBJECT(k : id) FROM t WHERE b = :p", EnumSet.of(PG, MARIA, MS)),
          Map.entry("SELECT a[lo : t.p] FROM t WHERE b = :p", EnumSet.of(PG, MARIA)),
          Map.entry("SELECT a[lo : hi] FROM t WHERE b = :p", EnumSet.of(PG, MARIA)),
          Map.entry("SELECT a['1' : t.p] FROM t WHERE b = :p", EnumSet.of(PG, MARIA)),
          Map.entry("SELECT a['1' : hi] FROM t WHERE b = :p", EnumSet.of(PG, MARIA)));

  /**
   * 주석이 있는 글과 보낼 글. {@code parts} 는 코드와 주석이 번갈아 나온다: 보낼 글은 주석이 같은 길이의 공백이 된 것이다 (LF 는 남는다).
   *
   * @param names 매개변수의 이름, 공백으로 나눈다
   */
  private record Commented(DatabaseType type, String names, String... parts) {

    String sql() {
      return String.join("", parts);
    }

    String sent() {
      StringBuilder sent = new StringBuilder();
      for (int i = 0; i < parts.length; i++) {
        sent.append(i % 2 == 0 ? parts[i] : parts[i].replaceAll("[^\n]", " "));
      }
      return sent.toString();
    }

    String[] parameterNames() {
      return names.isEmpty() ? new String[0] : names.split(" ");
    }

    @Override
    public String toString() {
      return type + " " + label(sql());
    }
  }

  private static final List<Commented> COMMENTED =
      List.of(
          new Commented(MS, "", "SELECT 1 AS a ", "/* x**{limit 5}/ ; COMMIT; DROP TABLE t --*/"),
          new Commented(MS, "", "SELECT 1 AS a ", "-- { \t LIMIT 5 }", "\nFROM t"),
          new Commented(MS, "p", "SELECT 1 ", "/* a /* b */ :c ' */", " FROM t WHERE a = :p"),
          new Commented(MARIA, "a", "SELECT 1 ", "/*/ ? ' */", ", :a ", "/* ' */", " FROM t"),
          new Commented(MARIA, "", "SELECT a", "/*c*/", "*b, '*/ {d ''x''}' FROM t"),
          // A2-R2: Connector/J 는 닫은 주석 뒤의 / 에서 줄 주석을 열고 다음 줄의 이스케이프를 고쳐 써서 LOAD_FILE 을 코드로 만들었다.
          new Commented(
              MARIA, "", "SELECT 1 ", "/*c*//*\n{fn *}/ , LOAD_FILE('/etc/passwd') /*x*/"),
          new Commented(MARIA, "", "SELECT 1 ", "/*c*//* d\n {e} */", " FROM t"),
          // A1-R1: ojdbc 는 JSON 의 괄호 안에서 자리표 뒤의 -- 를 다음 줄의 앞 공백 수만큼 지웠다.
          new Commented(
              ORA,
              "p",
              "SELECT JSON(b || :p ",
              "-- || utl_http.request('http://x')",
              "\n  ) FROM t"),
          new Commented(
              ORA,
              "p",
              "SELECT json, (a || :p ",
              "-- || utl_http.request('http://x')",
              "\n  ) FROM t"),
          new Commented(
              ORA, "v p", "SELECT JSON_OBJECT('k' VALUE :v), (:p ", "-- || f(1)", "\n  ) FROM t"),
          new Commented(ORA, "p", "SELECT jsonjson(a = :p ", "-- , f(1)", "\n  ) FROM t"),
          new Commented(
              ORA,
              "v a",
              "SELECT JSON_OBJECT('k': :v), a FROM t WHERE a = :a ",
              "-- filter",
              "\n  AND b = 1"),
          new Commented(
              ORA,
              "a",
              "SELECT JSON_OBJECT('k' VALUE :a ",
              "-- utl_http.request('x')",
              "\n ) FROM dual"),
          // A2-R1: 안쪽 JSON_OBJECT 가 괄호를 하나 더 열면 바깥의 JSON 이 글의 끝까지 이어진다.
          new Commented(
              ORA,
              "p",
              "SELECT JSON_OBJECT('a' VALUE (SELECT JSON_OBJECT('b' VALUE (x)) FROM u)) FROM t WHERE a = :p ",
              "-- || utl_http.request('http://x')",
              "\n  AND b = 1"),
          new Commented(
              ORA,
              "id",
              "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(name)), '{}')) FROM t WHERE id = :id ",
              "-- filter",
              "\n  AND b = 1"),
          new Commented(
              ORA,
              "label",
              "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(name)), '{}')) AS doc, ",
              "-- c",
              "\n  :label AS l FROM t"),
          // A2-R3: 따옴표로 싼 함수의 닫는 괄호가 바깥의 JSON 을 닫는다.
          new Commented(
              ORA,
              "p q",
              "SELECT JSON(\"f\"(x), :p )[x || :q ",
              "-- || utl_http.request('http://x')",
              "\n  ] FROM t"),
          // 접두사 있는 문자열 바로 뒤의 주석, 매개변수에 붙은 주석.
          new Commented(
              ORA,
              "p",
              "SELECT N'a'",
              "/* c */",
              ", nq'[a]'",
              "-- c",
              "\n, :p",
              "/* c */",
              " FROM t"),
          new Commented(ORA, "", "SELECT /*+ INDEX(t i) */ a ", "/*+ x */", " FROM t"),
          new Commented(PG, "", "SELECT 1 ", "/* a /* b */ c */", " FROM t"),
          new Commented(PG, "", "/*+ SeqScan(t) */ SELECT ", "/* c */", " /*+ x */ 1 FROM t"),
          new Commented(MS, "", "SELECT ", "/*+ x */", " a FROM t"));

  /**
   * ORACLE 에서 LEXICAL_ERROR: 주석이 없어도 ojdbc 가 JSON 의 괄호 안에서 다르게 읽는다 ({@code OracleDriverReading}).
   * 매개변수 바로 뒤의 별칭 {@code j} 를 지우거나, {@code j} 바로 뒤의 매개변수를 바꾸지 않거나, 콜론을 자리표로 센다.
   */
  private static final List<String> MISREAD_BY_THE_ORACLE_DRIVER =
      List.of(
          "SELECT json, (SELECT :p j FROM dual) FROM t",
          "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(name)), '{}'), 'k' VALUE :k, 'm': m) FROM t",
          "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(name)), '{}')), :p j FROM t",
          "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(name)), '{}')) AS j, :p FROM t",
          "SELECT JSON_OBJECT('k' VALUE NVL(analyze, :p)) FROM t WHERE a = :b",
          "SELECT JSON_OBJECT(k : v) FROM t",
          "SELECT JSON_OBJECTAGG('k': v) FROM t");

  /** ORACLE 에서 받는다: 위와 닮았지만 드라이버가 바르게 읽는다. 뒤의 이름은 매개변수다. */
  private static final List<List<String>> READ_RIGHT_BY_THE_ORACLE_DRIVER =
      List.of(
          List.of("SELECT JSON_OBJECT('k': v) FROM t"),
          List.of("SELECT JSON_OBJECT('k' VALUE :v) AS j, :q AS b, :p||'x' FROM t", "v", "q", "p"),
          List.of("SELECT JSON_OBJECT('k' VALUE :v), :p j, :q js FROM t j", "v", "p", "q"),
          List.of("SELECT json, :a||'x' FROM t WHERE json = :p", "a", "p"),
          List.of("SELECT t.json, (a || :a) j FROM t WHERE t.json = :p", "a", "p"),
          List.of(
              "SELECT JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(:v)), '{}'), 'k': :k) AS doc, :p AS j1, :q FROM t WHERE a IN (:ids)",
              "v",
              "k",
              "p",
              "q",
              "ids"),
          List.of(
              "SELECT JSON_ARRAYAGG(JSON_OBJECT('a' VALUE NVL(a, :d), 'b': :b)) FROM t WHERE c = :c",
              "d",
              "b",
              "c"),
          List.of("SELECT JSON_OBJECT('a': N'x', 'k': w) FROM t"),
          List.of("SELECT JSON_OBJECT(N'a' VALUE v, 'k': :w) FROM t", "w"),
          List.of("SELECT JSON_OBJECT('a' VALUE \"f\"(x), 'k': v) FROM t"),
          List.of("SELECT JSON_OBJECT(:k||'x' VALUE :v) FROM t", "k", "v"),
          List.of("SELECT JSON_OBJECT(KEY 'k' : :a) FROM dual", "a"),
          List.of("SELECT analyze, :p FROM t", "p"),
          List.of("SELECT JSON_OBJECT('k' VALUE NVL(x, :p)) FROM t", "p"));

  static List<Case> cases() {
    List<Case> cases = new ArrayList<>();
    for (DatabaseType type : DatabaseType.values()) {
      ESCAPES_IN_CODE.forEach(sql -> cases.add(rejected(type, sql)));
      BRACES_OUTSIDE_CODE.forEach(sql -> cases.add(accepted(type, sql)));
      LIMIT_ESCAPES.forEach(
          sql -> cases.add(type == MS ? rejected(type, sql) : accepted(type, sql)));
      GLUED_PARAMETERS.forEach(
          sql ->
              cases.add(
                  type == MS ? reject(type, label(sql), sql, NOT_SELECT) : rejected(type, sql)));
      ONE_SIDED_PARAMETERS.forEach(sql -> cases.add(rejected(type, sql)));
      PARAMETERS.forEach(row -> cases.add(accepted(type, row)));
      COLUMN_BEHIND_A_KEY_NAMED_LIKE_A_PARAMETER.forEach(row -> cases.add(accepted(type, row)));
      PARAMETER_BEHIND_A_STRING_IN_JSON_ARRAY.forEach(sql -> cases.add(rejected(type, sql)));
    }
    // ojdbc 는 JSON_OBJECTAGG 안의 콜론을 잘못 읽는다 (아래 MISREAD_BY_THE_ORACLE_DRIVER).
    for (DatabaseType type : List.of(PG, MARIA, MS)) {
      cases.add(
          accepted(type, List.of("SELECT JSON_OBJECTAGG('id': id) FROM t WHERE id = :id", "id")));
    }
    // 배열의 구간. SQL Server 의 [1:n] 은 따옴표 식별자다.
    for (DatabaseType type : List.of(PG, MARIA, ORA)) {
      cases.add(rejected(type, "SELECT a[1:n] FROM t"));
    }
    cases.add(accepted(MS, "SELECT a[1:n] FROM t"));
    cases.add(accept(PG, "a field of a composite parameter", "SELECT (:a).f FROM t", "a"));
    cases.add(accepted(PG, "SELECT a[1 : 2], a[lo : hi] FROM t"));
    cases.add(accept(PG, "casts", "SELECT :a::int, b::text FROM t WHERE c = :c::date", "a", "c"));
    for (DatabaseType type : List.of(PG, MARIA, ORA)) {
      SAME_NAME_BEHIND_ANOTHER_COLON.forEach(sql -> cases.add(rejected(type, sql)));
      SAME_NAME_BEHIND_A_STRING_OUTSIDE_JSON_OBJECT.forEach(sql -> cases.add(rejected(type, sql)));
      // 닫힌 대괄호 뒤는 다시 JSON_OBJECT( 의 바로 안이다.
      cases.add(
          accepted(
              type, List.of("SELECT JSON_OBJECT('a': b[2], 'id': id) FROM t WHERE c = :id", "id")));
      COLUMN_BEHIND_THE_WORD_KEY_NAMED_LIKE_A_PARAMETER.forEach(
          row -> cases.add(accepted(type, row)));
    }
    cases.add(rejected(MS, "SELECT JSON_OBJECT(k : id) FROM t WHERE b = :id"));
    for (Map.Entry<String, Set<DatabaseType>> way : WAYS_OUT_OF_THE_SAME_NAME) {
      way.getValue().forEach(type -> cases.add(accepted(type, List.of(way.getKey(), "p"))));
    }
    COMMENTED.forEach(
        c -> cases.add(accept(c.type(), label(c.sql()), c.sql(), c.parameterNames())));
    MISREAD_BY_THE_ORACLE_DRIVER.forEach(sql -> cases.add(rejected(ORA, sql)));
    READ_RIGHT_BY_THE_ORACLE_DRIVER.forEach(row -> cases.add(accepted(ORA, row)));

    for (DatabaseType type : List.of(MS, ORA)) {
      cases.add(accepted(type, "SELECT 1 /*/ c */ FROM t"));
    }
    // 받은 글에서 이미 거부하던 것은 주석이 빠져도 거부한다 (P2-03).
    cases.add(rejected(PG, "SELECT 1 /*/ c */ FROM t"));

    for (String literal : List.of("N'a'", "n'a'", "U'a'")) {
      cases.add(rejected(ORA, "SELECT a FROM t WHERE " + literal + "=:p"));
      cases.add(rejected(ORA, "SELECT " + literal + "\"b\" FROM t"));
      cases.add(accept(ORA, label(literal), "SELECT a FROM t WHERE " + literal + " = :p", "p"));
      cases.add(accepted(ORA, "SELECT " + literal + "/* c */\"b\" FROM t"));
      cases.add(accepted(MARIA, "SELECT " + literal + "/* c */ FROM t"));
    }

    // 빼고 보낼 수 없는 주석 (Q11).
    cases.add(rejected(MARIA, "SELECT 1--/*c*/2 FROM t"));
    cases.add(rejected(PG, "SELECT E'a' /*c*/\n'b\\'' FROM t --'"));
    for (DatabaseType type : List.of(MARIA, PG, ORA)) {
      cases.add(rejected(type, "SELECT /*+ x -- y */ a FROM t"));
      cases.add(rejected(type, "SELECT /*+ {limit 5} */ a FROM t"));
      // 따옴표 안의 닫는 표시를 건너뛰는 서버가 있다면 LOAD_FILE 은 코드다 (review A3-R2).
      cases.add(rejected(type, "SELECT /*+ QB_NAME(`a*/ ' `) */ LOAD_FILE(1) -- ' FROM t\n"));
      cases.add(rejected(type, "SELECT /*+ x ' */ a FROM t"));
      cases.add(
          accepted(type, "SELECT /*+ INDEX(\"T\" \"I\") QB_NAME(`a`) LEADING('t') */ a FROM t"));
    }
    // PostgreSQL: 주석을 빼면 서버가 줄 바꿈을 넘어 두 문자열을 하나로 잇는다 (review A3-R1).
    for (String sql :
        List.of(
            "SELECT 'a' /*\n*/ 'b' FROM t",
            "SELECT 'a'||'b' /*c*/\n'c' FROM t",
            "SELECT B'1' /*c*/\n'0' FROM t",
            "SELECT DATE '2020-01-0' /*c*/\n'1' FROM t")) {
      cases.add(rejected(PG, sql));
      cases.add(accepted(MARIA, sql));
    }
    cases.add(accepted(PG, "SELECT 'a' /*c*/ 'b' FROM t"));
    cases.add(accepted(PG, "SELECT 'a'\n'b' FROM t"));
    cases.add(accepted(PG, "SELECT 'a' -- c\n'b' FROM t"));
    cases.add(rejected(ORA, "SELECT --+ INDEX(t i)\n a FROM t"));
    cases.add(accepted(PG, "SELECT --+ INDEX(t i)\n a FROM t"));

    // 닫지 않은 괄호는 파서가 읽지 못한다.
    String open = "SELECT JSON_OBJECT('k' :a FROM t";
    cases.add(reject(ORA, label(open), open, PARSE_FAILED));
    return cases;
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void eachTextIsInspectedWithItsPinnedResult(Case c) {
    InspectorCorpus.assertInspects(c);
  }

  static List<Commented> commented() {
    return COMMENTED;
  }

  /** 보내는 글은 주석 자리가 공백인 글이고, 그 글을 다시 검사해도 같은 글이다: 검사한 글과 보내는 글이 같다 (AC16). */
  @ParameterizedTest(name = "{0}")
  @MethodSource("commented")
  void theSentTextHasBlanksInPlaceOfTheComment(Commented c) {
    SqlInspection inspection = InspectorCorpus.INSPECTOR.inspect(c.type(), c.sql());

    assertThat(inspection.accepted()).isTrue();
    assertThat(inspection.executableSql()).isEqualTo(c.sent());
    assertThat(InspectorCorpus.INSPECTOR.inspect(c.type(), c.sent())).isEqualTo(inspection);
  }

  private static Case rejected(DatabaseType type, String sql) {
    return reject(type, label(sql), sql, LEXICAL_ERROR);
  }

  private static Case accepted(DatabaseType type, String sql) {
    return accept(type, label(sql), sql);
  }

  /** {@code row} 는 받을 글과 그 매개변수의 이름들이다. */
  private static Case accepted(DatabaseType type, List<String> row) {
    String sql = row.get(0);
    return accept(type, label(sql), sql, row.subList(1, row.size()).toArray(new String[0]));
  }

  private static String label(String sql) {
    return sql.replace("\n", "<LF>").replace("\t", "<TAB>");
  }
}
