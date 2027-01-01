package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P2-07a: JDBC 드라이버가 서버와 다르게 읽거나 고쳐 쓰는 자리에 렉서가 {@code AMBIGUOUS_QUOTE} 를 남긴다 (ADR-036 결정 13). 드라이버와
 * 직접 견주는 것은 provider-* 의 {@code *DriverTextDifferentialTest} 다. 여기서는 자리와 받는 이웃을 고정한다.
 */
class SqlLexerDriverTextTest {

  private static void assertAmbiguous(DatabaseType type, String sql, int... starts) {
    assertThat(parse(type, sql).findings())
        .as("%s %s", type, sql)
        .containsExactly(
            java.util.Arrays.stream(starts)
                .mapToObj(at -> new SqlLexFinding(SqlLexFindingKind.AMBIGUOUS_QUOTE, at))
                .toArray(SqlLexFinding[]::new));
  }

  private static void assertClean(DatabaseType type, List<String> sqls) {
    for (String sql : sqls) {
      assertThat(parse(type, sql).findings()).as("%s %s", type, sql).isEmpty();
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anOpeningBraceInCodeIsAmbiguousOnAllFour(DatabaseType type) {
    assertAmbiguous(type, "SELECT {fn now()}", 7);
    assertAmbiguous(type, "SELECT {d '2020-01-01'}, { x", 7, 25);
    assertClean(type, List.of("SELECT '{fn now()}', \"{x}\" /* {fn x} */ -- {d 'x'}\n FROM t }"));
  }

  @Test
  void theLimitEscapeIsAmbiguousEverywhereOnSqlServer() {
    DatabaseType ms = DatabaseType.MSSQL;
    assertAmbiguous(ms, "'{LiMiT 5}'", 1);
    assertAmbiguous(ms, "'{limit 5}', \"{limit 5}\", [{limit 5}], {limit 5}", 1, 14, 27, 39);
    // 드라이버의 정규식이 공백으로 보는 여섯 글자.
    assertAmbiguous(ms, "'{ \t\n\u000b\f\r limit'", 1);
    assertClean(
        ms,
        List.of(
            "'{\"limit\": 5}'",
            "'{x limit 5}'",
            "'{\u00a0limit 5}'",
            "'{lim it}'",
            "'{limi'",
            "'limit {'",
            "'{lımit 5}'",
            // 주석 안의 것은 주석과 함께 빠진다 (Q11).
            "/* x**{limit 5}/ */ 1",
            "1 -- {LiMiT 5}\n",
            "1 -- {\nlimit 5}"));
    for (DatabaseType other :
        List.of(DatabaseType.MARIADB, DatabaseType.POSTGRESQL, DatabaseType.ORACLE)) {
      assertClean(other, List.of("'{limit 5}' /* {limit 5} */"));
    }
  }

  /** 드라이버가 서버와 다르게 읽던 주석은 빠지므로 (Q11) 남지 않는다: 중첩, {@code /*}{@code /}, 이어진 주석, 글에 중괄호가 있을 때도. */
  @Test
  void commentsThatADriverReadsDifferentlyAreGone() {
    for (String sql :
        List.of(
            "/* a /* b /* c */ */ */ 1",
            "/* a / * b */ 1",
            "1 /* {limit 5} /* } */ */",
            "SELECT 1 /*c*/ /* {fn x} */")) {
      assertClean(DatabaseType.MSSQL, List.of(sql));
    }
    assertClean(
        DatabaseType.MARIADB,
        List.of(
            "1 /*/ ? ' */, :a",
            "1 /*c*/* 2",
            "a/*c*/*b, '*/ {d ''x''}'",
            "1 /*c*//*\n{fn *}/ , 2 /*x*/",
            "1 /*c*//2, '{x}'"));
    // PostgreSQL 은 받은 글에서 /*/ 를 거부한다 (P2-03): 주석이 빠져도 받지 않는다.
    assertAmbiguous(DatabaseType.POSTGRESQL, "1 /*/ ? */, :a", 2);
  }

  /** {@code NativeSql} 은 글에 { 가 있을 때만 글을 읽고, 서버에게는 코드인 {@code --x} 와 {@code //} 를 줄 주석으로 읽는다. */
  @Test
  void theMariaDbCodeThatConnectorJReadsAsAComment() {
    DatabaseType maria = DatabaseType.MARIADB;
    assertAmbiguous(maria, "1--'\n{'", 1);
    assertAmbiguous(maria, "1//'\n{'", 1);
    assertClean(maria, List.of("1--:b", "1//2", "a / *b, '{x}'", "1--2 /* {x} */", "1//2 # {\n"));
  }

  /** 남긴 힌트는 드라이버도 읽는다: {@code NativeSql} 은 닫는 / 를 다시 써서 뒤의 * 와 / 로 새 주석을 연다. */
  @Test
  void whatFollowsAKeptMariaDbHintDirectly() {
    DatabaseType maria = DatabaseType.MARIADB;
    assertAmbiguous(maria, "SELECT /*+ h */*, '{x}'", 14);
    assertAmbiguous(maria, "SELECT /*+ h *//2, '{x}'", 14);
    assertClean(
        maria,
        List.of(
            "SELECT /*+ h */*, 'x'",
            "SELECT /*+ h *//2, 'x'",
            "SELECT /*+ h */ *, '{x}'",
            "SELECT /*+ h *//*c*/*, '{x}'"));
    assertClean(DatabaseType.ORACLE, List.of("SELECT /*+ h */*, '{x}'"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"N", "n", "U", "u"})
  void whatFollowsAnOracleNationalLiteralDirectly(String prefix) {
    DatabaseType ora = DatabaseType.ORACLE;
    for (String next : List.of("\"x\"", "::x")) {
      assertAmbiguous(ora, prefix + "'a'" + next, 4);
    }
    // 붙은 글자 하나 뒤의 매개변수: 드라이버는 ? 를 세고도 바꾸지 않는다.
    for (String glued : List.of("=:p", "+:p", "=( :p)", "x, :p", "j :p", "<\n:p")) {
      String sql = prefix + "'a'" + glued;
      assertAmbiguous(ora, sql, sql.indexOf(":p"));
    }
    assertClean(
        ora,
        List.of(
            prefix + "'a'/* c */=:p",
            prefix + "'a'-- c\n",
            prefix + "'a'/* c */\"x\"",
            prefix + "'a' = :p",
            prefix + "'a'||:p",
            prefix + "'a',:p",
            prefix + "'a')AND b = :p",
            prefix + "'a'=b AND c = :p",
            prefix + "'a'AND :p"));
    assertClean(ora, List.of("nq'[a]'/* c */=:p", "'a'/* c */=:p"));
    assertClean(DatabaseType.MSSQL, List.of(prefix + "'a'/* c */=:p"));
  }

  /** 콜론은 드라이버가 키로 읽은 {@code '...'} 바로 뒤에서만 키와 값을 나눈다. 다른 자리에서는 이름 붙은 자리표의 시작이다. */
  @Test
  void anOracleColonThatTheDriverCountsAsAMarker() {
    DatabaseType ora = DatabaseType.ORACLE;
    assertAmbiguous(ora, "a : b", 2);
    assertAmbiguous(ora, "x[1 : 2]", 4);
    assertAmbiguous(ora, "JSON_OBJECTAGG('k': v)", 18);
    assertAmbiguous(ora, "p.JSON_OBJECT('k': v)", 17);
    assertAmbiguous(ora, "JSON_OBJECT('k': v), a : b", 23);
    for (String key : List.of("k", "N'k'", "q'[k]'", "f(x)", "'k'||x", "x||'k'", "'k' AND :k||x")) {
      assertAmbiguous(ora, "JSON_OBJECT(" + key + " : v)", 13 + key.length());
    }
    assertAmbiguous(ora, "JSON_OBJECT(x'ab': v)", 17);
    // 값 자리의 괄호 안은 JSON 밖이고, "f"( 의 닫는 괄호는 드라이버에게 JSON 의 괄호를 닫는 것이다: 다음 키까지만 키로 읽는다.
    assertAmbiguous(ora, "JSON_OBJECT('k' VALUE ('m': v))", 26);
    assertAmbiguous(ora, "JSON_OBJECT('k' VALUE \"f\"(x), 'm': v, 'n': w)", 41);
    assertClean(
        ora,
        List.of(
            "JSON_OBJECT('k': v, 'm' : :w, 'n': 5) || :x",
            "JSON_OBJECT(KEY 'k' : v, \"m\": w)",
            "JSON_OBJECT(:k : v, :m: w)",
            "JSON_OBJECT('k'/* c */: v)",
            // 다시 부른 안에서 돌아온 뒤도 값의 자리이고, 낱말에 붙은 문자열은 겹친 따옴표에서 다시 열린다.
            "JSON(x)(y) 'k': v",
            "JSON_OBJECT(x'a''b': v)",
            "json_object ('k': JSON_OBJECT('m': f(a, :b)))",
            "JSON_OBJECT('k' VALUE :v, KEY :k VALUE v)",
            "JSON_OBJECT('k' VALUE f(x), 'm': v)",
            "JSON_OBJECT('k' VALUE \"f\"(x), 'm': v)",
            "JSON_OBJECT('k' VALUE \"p\".\"f\"(x), 'm': v)",
            "x := 1, :a::int"));
    for (DatabaseType other :
        List.of(DatabaseType.MARIADB, DatabaseType.POSTGRESQL, DatabaseType.MSSQL)) {
      assertClean(other, List.of("JSON_OBJECT(k : v), a : b"));
    }
  }

  /** {@code N'...'} 이 앞에 있어도 드라이버는 뒤의 키와 콜론을 바르게 읽는다 (첫 리뷰의 B1-R1). */
  @Test
  void anOracleKeyBehindANationalLiteralIsRead() {
    assertClean(
        DatabaseType.ORACLE,
        List.of(
            "JSON_OBJECT('a': N'x', 'k': w)",
            "JSON_OBJECT('a': N'x', 'k': :w)",
            "JSON_OBJECT('a' VALUE N'x', 'k': w)",
            "JSON_OBJECT(N'a' VALUE v, 'k': w)",
            "JSON_OBJECT('a': UPPER(N'x'), 'k': w)",
            "JSON_OBJECT('a': N'x'||v, 'k': w)"));
  }

  /**
   * JSON 의 괄호 안이라는 표시: 드라이버는 거기서 낱말 {@code j} 의 끝을 적지 않아 자리표 바로 뒤의 것을 지운다. 밖에서는 보통의 별칭이다. 전에는 여기에 줄
   * 주석을 두었다: 같은 까닭으로 주석이 코드가 되었다 (A1-R1, A2-R1). 이제 주석은 빠진다.
   */
  private static void assertInsideJson(String before, String after) {
    assertAmbiguous(DatabaseType.ORACLE, before + " j " + after, before.length() + 1);
  }

  private static void assertOutsideJson(String before, String after) {
    assertClean(DatabaseType.ORACLE, List.of(before + " j " + after));
  }

  @Test
  void whereTheOracleDriverReadsTheParenthesesOfJson() {
    assertInsideJson("JSON_OBJECT('k' VALUE :a", ")");
    assertInsideJson("JSON(b || :p", ")");
    assertInsideJson("json_objectjson(b = :p", ")");
    assertInsideJson("json, (b || :p", ")");
    assertInsideJson("\"t\".json, (b || :p", ")");
    assertInsideJson("json.json, (b || :p", ")");
    assertInsideJson("json /* c */, (b || :p", ")");
    // 자리표 뒤의 점은 앞의 이름을 잇지 않는다.
    assertInsideJson("x.:p.json, (b || :p", ")");
    // 다른 낱말 뒤의 괄호, 값 자리의 괄호, 닫은 JSON 의 뒤, 자리표 바로 뒤가 아닌 낱말.
    assertOutsideJson("JSON_ARRAY(b || :p", ")");
    assertOutsideJson("xjson, (b || :p", ")");
    assertOutsideJson("t.json, (b || :p", ")");
    assertOutsideJson("s.t.json, (b || :p", ")");
    assertOutsideJson("t@json, (b || :p", ")");
    assertOutsideJson("json AND (b = :p", ")");
    assertOutsideJson("json; (b || :p", ")");
    assertOutsideJson("json = :a", "");
    assertOutsideJson("JSON_OBJECT('k' VALUE (SELECT x FROM t WHERE a = :a", "))");
    assertOutsideJson("JSON_OBJECT('k' VALUE v), (b = :p", ")");
    assertOutsideJson("JSON_OBJECT('k' VALUE 'x'), (b = :p", ")");
    assertOutsideJson("JSON(x) :p, (b = :q", ")");
    assertOutsideJson("JSON_VALUE(a, '$.b') = :a", "");
    assertOutsideJson("x IS JSON AND b = :b", "");
    assertOutsideJson("JSON(b = :p, c", ")");
  }

  /** 자리표 뒤의 공백 하나 때문에 드라이버가 닫는 괄호를 닫는 것으로 읽는다 (B2-R5). 전에는 괄호가 글의 끝까지 열려 있었다. */
  @Test
  void aParenthesisBehindAnOracleParameterClosesTheJson() {
    assertOutsideJson("JSON_OBJECT('k' VALUE :v), x FROM t WHERE a = :a", "AND b = 1");
    assertOutsideJson("JSON_OBJECT('k': :v), (b = :a", ")");
    assertOutsideJson("JSON_OBJECT('k' VALUE :v ) FROM t WHERE a = :a", "AND b = 1");
    assertOutsideJson("JSON_OBJECT('k' VALUE :v\n) FROM t WHERE a = :a", "AND b = 1");
    assertOutsideJson("JSON_OBJECT('k' VALUE b||:v) FROM t WHERE a = :a", "AND b = 1");
    assertOutsideJson("JSON_OBJECT('k' VALUE f(:v)) FROM t WHERE a = :a", "AND b = 1");
    assertOutsideJson("JSON_OBJECT(:k VALUE v) FROM t WHERE a = :a", "AND b = 1");
    assertOutsideJson("f(JSON_OBJECT('k' VALUE :v)) = 'x' AND a = :a", "AND b = 1");
    assertInsideJson("JSON_ARRAY(JSON(x = :v), (JSON(b = :a", ")), c = :c)");
    assertInsideJson("JSON_OBJECT('k' VALUE (:v), 'm' VALUE :a", ")");
  }

  /**
   * 값 자리의 괄호는 드라이버가 자기를 다시 부르는 것이고, 부른 쪽은 그 괄호를 센 수를 되돌리지 않는다 (A2-R1). 안에서 그런 괄호를 다시 열면 그 부름은 자기의
   * 괄호에서 끝나지 않아 바깥의 JSON 이 글의 끝까지 이어진다.
   */
  @Test
  void aValueParenthesisInsideAnotherKeepsTheOuterOracleJsonOpen() {
    assertInsideJson(
        "JSON_OBJECT('a' VALUE (SELECT JSON_OBJECT('b' VALUE (x)) FROM u)) FROM t WHERE a = :p",
        "AND b = 1");
    assertInsideJson(
        "JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(name)), '{}')) FROM t WHERE id = :id",
        "AND b = 1");
    // 안의 괄호가 하나뿐이거나 JSON 이 아니면 제자리에서 끝난다.
    assertOutsideJson(
        "JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE name), '{}')) FROM t WHERE id = :id",
        "AND b = 1");
    assertOutsideJson("JSON_OBJECT('a' VALUE NVL(UPPER(TRIM(x)), '{}')) = :id", "");
    assertOutsideJson("JSON_ARRAYAGG(JSON_OBJECT('a' VALUE UPPER(x))) = :id", "");
    // 셋이면 남은 수가 밖의 괄호까지 삼켜 그 뒤는 안쪽 부름의 JSON 밖이다.
    assertOutsideJson(
        "JSON_OBJECT('a' VALUE f(JSON_OBJECT('b' VALUE g(JSON_OBJECT('c' VALUE h(x)))))) = :p", "");
    // 열려 있어도 보통의 글은 그대로 읽는다.
    assertClean(
        DatabaseType.ORACLE,
        List.of(
            "JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(:v)), '{}')) AS doc, :l AS l, :p || 'x', :p||'x'",
            "JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(:v)), '{}'), 'k': :k)"));
    // 안쪽 부름에 남아 있으므로 바깥의 셋째 키는 키로 읽지 않는다: 콜론을 자리표로 센다.
    assertAmbiguous(
        DatabaseType.ORACLE,
        "JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(x)), '{}'), 'k' VALUE :k, 'm': m)",
        83);
  }

  /** 따옴표로 싼 함수의 괄호는 드라이버가 세기만 하고 JSON 의 괄호로 적지 않는다 (A2-R3): 그 닫는 괄호가 바깥의 JSON 을 닫는다. */
  @Test
  void theParenthesesOfAQuotedFunctionCloseTheOracleJson() {
    assertOutsideJson("JSON(\"f\"(x), :p", ")");
    assertInsideJson("JSON(\"f\"(:p", "))");
    assertInsideJson("JSON(f(x), :p", ")");
    assertClean(DatabaseType.ORACLE, List.of("JSON(\"f\"(), [:p||1])"));
  }

  @Test
  void theOracleSquareBracketsInsideTheParenthesesOfJson() {
    assertOutsideJson("JSON_OBJECT('k' VALUE a[0]) FROM t WHERE a = :a", "AND b = 1");
    assertOutsideJson("JSON([x, (b = :a", ")])");
    assertOutsideJson("JSON(a[x = :p]) FROM t WHERE a = :a", "AND b = 1");
    assertInsideJson("JSON([x = :a", "])");
    // 드라이버는 따옴표 뒤의 ] 로 닫지 않는다: 그 뒤는 끝까지 안이다.
    assertInsideJson("JSON(a['x']) = :a", "");
    assertClean(DatabaseType.ORACLE, List.of("JSON([x, :p||y])", "a['x'] = :a"));
  }

  /** JSON 의 괄호 안에서 드라이버가 끝을 적지 않는 낱말(j 부터 json_objec 까지) 바로 뒤의 자리표는 세고도 바꾸지 않는다. */
  @Test
  void anOracleParameterBehindAWordThatTheDriverDoesNotRecord() {
    DatabaseType ora = DatabaseType.ORACLE;
    assertAmbiguous(ora, "JSON(j, :p)", 8);
    assertAmbiguous(ora, "JSON(x :p.j, :q)", 13);
    assertAmbiguous(ora, "JSON(jsonj, :p)", 12);
    for (String word : List.of("js", "jso", "json_", "json_o", "json_objec", "J")) {
      assertAmbiguous(ora, "JSON(x = :p " + word + " )", 12);
    }
    assertClean(
        ora,
        List.of(
            "JSON(j = :p)",
            "JSON(f(j), :p)",
            "JSON(j (), :p)",
            "JSON(j.a, :p)",
            "JSON(jx, :p)",
            "JSON(x = :p jsonx )",
            "f(j, :p) j",
            // 주석은 드라이버에 가지 않는다: 자리표의 앞이든 뒤든, JSON 의 안이든 밖이든.
            "JSON(b || :p -- f(1)\n  )",
            "JSON(x -- c\n , :p)",
            "JSON(x = :p\n -- c\n )",
            "JSON(x = :p/* c */)",
            "JSON_OBJECT('id' VALUE id, -- c\n 'n' VALUE :n /* c */, 'm': :m) -- c\n"));
  }

  /** 자리표의 뒤에는 언제나 공백이 있으므로 붙여 쓴 연산자, 괄호, 줄 바꿈이 드라이버의 상태를 바꾸지 않는다. */
  @Test
  void whatFollowsAnOracleParameterInTheStatesOfJson() {
    DatabaseType ora = DatabaseType.ORACLE;
    assertAmbiguous(ora, "JSON_OBJECT('k'::z)", 15);
    assertAmbiguous(ora, "JSON_OBJECT(:k::z)", 14);
    assertAmbiguous(ora, "JSON(:::a)", 5);
    assertAmbiguous(ora, "JSON(x = y::z)", 10);
    assertClean(
        ora,
        List.of(
            "JSON_OBJECT(:k||'x' VALUE v)",
            "json, :a||'x'",
            "json :a",
            "JSON(x, :p||y)",
            "JSON(x'k''k' :p||y)",
            "JSON(x = :p@y)",
            "JSON(x = :p\n'k': v)",
            "JSON(x = :p })",
            "JSON(x), y::z"));
  }

  /**
   * 다시 부른 안의 첫 낱말이 DDL 의 낱말이면 드라이버는 그 안의 자리표를 세지 않는다 (A2-R5). 뒤에 연산자가 붙은 낱말은 첫 낱말로 적지 않으므로, 적은 것이
   * 확실한 낱말이 나올 때까지는 모두 첫 낱말로 본다.
   */
  @Test
  void anOracleParameterBehindADdlWordAtTheStartOfAValueParenthesis() {
    DatabaseType ora = DatabaseType.ORACLE;
    for (String word :
        List.of("create", "alter", "drop", "grant", "revoke", "analyze", "audit", "COMMENT")) {
      String sql = "JSON_OBJECT('k' VALUE NVL(" + word + ", :p)) = :q";
      assertAmbiguous(ora, sql, sql.indexOf(":p"));
    }
    for (String open : List.of("(x||analyze, :p))", "(N'x'f(analyze, :p)))", "(t.analyze, :p))")) {
      String sql = "JSON_OBJECT('k' VALUE NVL" + open;
      assertAmbiguous(ora, sql, sql.indexOf(":p"));
    }
    assertClean(
        ora,
        List.of(
            "SELECT analyze, :p",
            "NVL(analyze, :p)",
            "JSON_OBJECT('k' VALUE NVL(x, analyze), 'm' VALUE :p)",
            "JSON_OBJECT('k' VALUE NVL(x, analyze, :p))",
            // 주석이 빠진 글에서는 x 뒤가 공백이다: 드라이버의 규칙은 원문이 아니라 보낼 글에 댄다.
            "JSON_OBJECT('k' VALUE NVL(x/* c */, analyze, :p))",
            "JSON_OBJECT('k' VALUE (SELECT analyze FROM t WHERE a = :p))",
            "JSON_OBJECT('k' VALUE NVL(analyzed, :p))",
            "JSON_OBJECT('k' VALUE analyze, 'm' VALUE :p)"));
  }

  /** 드라이버는 보조 평면의 글자와 글자·숫자가 아닌 ASCII 밖의 글자를 공백으로, VT 와 FF 를 연산자로 읽는다. */
  @Test
  void whereTheOracleDriverSeesTheEndOfAWord() {
    for (String json :
        List.of(
            "json \ud840\udc00",
            "json\ud840\udc00",
            "x\ud840\udc00json",
            "json\u00a0",
            "json\u20ac",
            "N'x'xjson")) {
      assertInsideJson(json + ", (b || :p", ")");
    }
    for (String other :
        List.of("json\ud840\udc00x", "json\uac00", "json\u000b", "json\f", "N'x'json", "json_")) {
      assertOutsideJson(other + ", (b || :p", ")");
    }
  }

  @Test
  void otherOracleTextThatTheDriverReadsDifferently() {
    DatabaseType ora = DatabaseType.ORACLE;
    // 따옴표를 구분자로 쓴 q-quote, 공백 뒤의 글자를 지우는 자리표, 점과 @ 뒤의 q'.
    assertAmbiguous(ora, "q''a''", 1);
    assertAmbiguous(ora, ":a \ud840\udc00", 0);
    assertAmbiguous(ora, ":a \u200b", 0);
    assertAmbiguous(ora, "t.q'[x]'", 2);
    assertAmbiguous(ora, "t@q'[x]'", 2);
    // json 뒤에서는 낱말을 처음부터 다시 읽으므로 접두사가 된다.
    assertAmbiguous(ora, "jsonq'a'", 0);
    assertAmbiguous(ora, "jsonnq'a'", 0);
    assertAmbiguous(ora, "json_objectN'a'", 0);
    assertClean(ora, List.of(":a 한", ":a\u3000x", "q'[ '' ]' :a", "jsonxq'(a)'", "xN'a'\"x\""));
  }
}
