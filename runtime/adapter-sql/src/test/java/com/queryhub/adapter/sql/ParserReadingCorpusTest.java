package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.domain.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.domain.sql.SqlRejectionReason.PARSE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-05 cycle 4: JSqlParser 가 DB 와 다르게 읽는 숫자(D-P205-12)와 {@code SEL}(D-P205-13). 네 DB 모두에 같은 글을
 * 넣는다.
 *
 * <ul>
 *   <li>숫자에 붙은 낱말은 LEXICAL_ERROR: {@code 1.5EDELETE} 를 SQL Server 는 숫자와 다음 문장으로 읽는다 (SQL Server
 *       2022 (16.0.4335.5) 에서 한 번 관찰했다. 되풀이하는 시험은 없다).
 *   <li>{@code SEL} 은 NOT_SELECT: 파서만 {@code SELECT} 로 읽는다.
 *   <li>알려진 잘못된 거부: 숫자에 붙여 쓴 {@code AS}·{@code FROM}·{@code AND}, Oracle 의 {@code 1.5f}·{@code
 *       1.5d}, 문자열이나 이진 글 앞뒤에 붙여 쓴 것({@code 1.5N'x'}, {@code X'AB'a}), 따옴표 없는 열 {@code t.sel}, 이름이
 *       {@code sel} 인 매개변수.
 * </ul>
 */
class ParserReadingCorpusTest {

  /** 네 DB 에서 LEXICAL_ERROR. */
  private static final List<String> GLUED_NUMBERS =
      List.of(
          "SELECT 1.5EDELETE FROM t",
          "SELECT 1.EDELETE FROM t",
          "SELECT .5EDELETE FROM t",
          "SELECT 1.5ESHUTDOWN",
          "SELECT 1.5eshutdown",
          "SELECT 1.5a",
          "SELECT 1.a",
          "SELECT .5a",
          "SELECT 1.5f",
          "SELECT 1.5d",
          "SELECT 1.5E",
          "SELECT 1.5E+5a",
          "SELECT 1.5_5",
          "SELECT 1.5é",
          "SELECT 1.5$a",
          "SELECT 1.5E'x'",
          "SELECT 1.5N'x'",
          "SELECT X'AB'a",
          "SELECT 1.5AS x",
          "SELECT 1.5FROM t",
          "SELECT a FROM t WHERE a = 1.5AND b = 2",
          "SELECT a FROM t WHERE a = 1.5FOR UPDATE",
          "SELECT 1 a UNION ALL SELECT 1.5EDELETE FROM t WHERE id IN (SELECT 1)",
          "SELECT a FROM (SELECT 1.5EDELETE) x",
          "SELECT a FROM t WHERE a IN (SELECT 1.5EDELETE FROM u)",
          "WITH c AS (SELECT 1.5EDELETE) SELECT 1 FROM c");

  /** 네 DB 에서 받는다. */
  private static final List<String> ORDINARY_NUMBERS =
      List.of(
          "SELECT 1.5E5",
          "SELECT 1.5E+5",
          "SELECT 1e-3",
          "SELECT 1.e1",
          "SELECT 0xAB",
          "SELECT 1.5 x",
          "SELECT 1.5 AS x FROM t",
          "SELECT 1.5\tx",
          "SELECT 1.5/**/x",
          "SELECT 1.5-- x",
          "SELECT 1.5\"x\"",
          "SELECT 1.5'x'",
          "SELECT 1.5, a FROM t",
          "SELECT (1.5)",
          "SELECT (1.5)a",
          "SELECT a/1.5 FROM t",
          "SELECT 1.5*a FROM t",
          "SELECT 1.5+a, 1.5-a, 1.5%a FROM t",
          "SELECT a+1 FROM t",
          "SELECT TOP 5 a FROM t",
          "SELECT a FROM t WHERE a IN (1,2)",
          "SELECT a FROM t WHERE a>1.5",
          "SELECT a1, a_1 FROM t2");

  /**
   * 숫자에 숫자나 변수가, 이름에 숫자가 붙은 꼴은 파서가 네 DB 에서 읽지 못한다. PostgreSQL 은 {@code 1..2} 를, MariaDB 는 {@code
   * t.1} 과 {@code t.1a} 를 다르게 나누지만(알려진 동작) 받는 글이 없으므로 따로 규칙이 없다. 파서를 올려 읽게 되면 여기서 실패한다.
   */
  private static final List<String> UNREADABLE_NUMBERS =
      List.of(
          "SELECT 1..2",
          "SELECT 1.5.5",
          "SELECT 0xAB.5",
          "SELECT 1_000.5",
          "SELECT 1.5@a",
          "SELECT t.1 FROM t",
          "SELECT t.1a FROM t",
          "SELECT a.1e5 FROM t",
          "SELECT a.5EDELETE FROM t",
          "SELECT \"a\".5 FROM t");

  /** MariaDB 만 {@code 이름.이름} 으로 읽는 꼴: 낱말 바로 뒤의 {@code .5}. */
  private static final List<String> NUMBERS_BEHIND_A_WORD =
      List.of(
          "SELECT.5",
          "SELECT NOT.5",
          "SELECT f(DISTINCT.5) FROM t",
          "SELECT a FROM t WHERE a = 1 AND.5 = b",
          "SELECT CASE.5 WHEN 1 THEN 2 END");

  /** 네 DB 에서 NOT_SELECT. */
  private static final List<String> SEL =
      List.of(
          "SEL 1",
          "sel 'x'",
          "Sel a FROM t",
          "(SEL 1)",
          "SELECT f((SEL 1))",
          "SELECT 1 UNION SEL 1",
          "SEL 1 UNION SELECT 1",
          "SELECT a FROM (SEL 1 a) x",
          "SELECT a FROM t WHERE a IN (SEL b FROM u)",
          "WITH c AS (SEL 1 a) SELECT a FROM c",
          "WITH c AS (SELECT 1 a) SEL a FROM c",
          // 다른 이유가 함께 있어도 같다.
          "SEL a INTO x FROM t",
          "SEL a FROM t FOR UPDATE",
          // 알려진 잘못된 거부
          "SELECT t.sel FROM t",
          "SELECT a FROM t WHERE a = :sel");

  static List<Case> cases() {
    List<Case> cases = new ArrayList<>();
    for (DatabaseType type : DatabaseType.values()) {
      GLUED_NUMBERS.forEach(sql -> cases.add(reject(type, sql, sql, LEXICAL_ERROR)));
      ORDINARY_NUMBERS.forEach(sql -> cases.add(accept(type, sql, sql)));
      UNREADABLE_NUMBERS.forEach(sql -> cases.add(reject(type, sql, sql, PARSE_FAILED)));
      boolean maria = type == DatabaseType.MARIADB;
      for (String sql : NUMBERS_BEHIND_A_WORD) {
        cases.add(maria ? reject(type, sql, sql, LEXICAL_ERROR) : accept(type, sql, sql));
        String spaced = sql.replace(".5", " .5");
        cases.add(accept(type, spaced, spaced));
      }
      // MariaDB 에게 # 는 주석의 시작이다.
      String hash = "SELECT 1.5#a";
      cases.add(maria ? accept(type, hash, hash) : reject(type, hash, hash, LEXICAL_ERROR));
      SEL.forEach(sql -> cases.add(reject(type, sql, sql, NOT_SELECT)));
      String quoted =
          switch (type) {
            case MSSQL -> "SELECT t.[sel] FROM t";
            case MARIADB -> "SELECT t.`sel` FROM t";
            case POSTGRESQL, ORACLE -> "SELECT t.\"sel\" FROM t";
          };
      cases.add(accept(type, quoted, quoted));
      cases.add(accept(type, "any case of SELECT", "sElEcT 1 UNION select 2"));
      cases.add(accept(type, "a parameter :selected", "SELECT :selected, selx FROM t", "selected"));
      // 숫자로 시작하는 이름: MariaDB 만 받는다. 점 없는 숫자에 붙은 글자는 이름 하나로 읽는다.
      for (String sql : List.of("SELECT 1a FROM t", "SELECT 1a.b FROM 1a", "SELECT 0x, 1_000")) {
        cases.add(maria ? accept(type, sql, sql) : reject(type, sql, sql, LEXICAL_ERROR));
      }
    }
    return cases;
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void eachTextIsInspectedWithItsPinnedResult(Case c) {
    InspectorCorpus.assertInspects(c);
  }

  /**
   * 글이 둘 이상인 키워드 토큰의 사본. 토큰의 종류를 보는 규칙은 {@code SELECT}({@link
   * ParserViewGuard#hasOtherWordForSelect})와 {@code NEXTVAL}({@link
   * ParserViewGuard#hasCallWithoutParentheses})뿐이고, T-SQL 의 낱말 규칙은 종류가 아니라 글을 본다. 파서를 올려 글이 늘면 여기서
   * 실패한다: 새 글을 네 DB 가 어떻게 읽는지 보고 사본을 고친다.
   */
  @Test
  void everyKeywordWithMoreThanOneSpellingHasBeenReviewed() {
    Set<String> typesWithZone = new TreeSet<>();
    for (String type : List.of("DATE", "DATETIME", "TIME", "TIMESTAMP", "TIMESTAMPTZ")) {
      // 렉서는 형과 WITH 사이의 공백 없이도(DATEWITH TIME ZONE) 토큰 하나로 읽는다.
      for (String precision : List.of("", " ", "(0)", "(0) ", " (0)", " (0) ")) {
        for (String zone : List.of("TIME ZONE", "LOCAL TIME ZONE")) {
          typesWithZone.add(type + precision + "WITH " + zone);
          typesWithZone.add(type + precision + "WITHOUT " + zone);
        }
      }
    }
    Map<String, Set<String>> several = new TreeMap<>(ParserKeywords.spellings());
    several.values().removeIf(texts -> texts.size() == 1);
    assertThat(several)
        .isEqualTo(
            Map.of(
                "DATA_TYPE",
                Set.of(
                    "BIGINT",
                    "BISTRING",
                    "BLOB",
                    "BOOL",
                    "BPCHAR",
                    "BYTEA",
                    "DECIMAL",
                    "DOUBLE",
                    "ENUM",
                    "FLOAT",
                    "FLOAT4",
                    "FLOAT64",
                    "FLOAT8",
                    "HUGEINT",
                    "INT",
                    "INT1",
                    "INT2",
                    "INT4",
                    "INT8",
                    "INTEGER",
                    "LONG",
                    "MAP",
                    "NCHAR",
                    "NUMBER",
                    "NUMERIC",
                    "NVARCHAR",
                    "PRECISION",
                    "REAL",
                    "SHORT",
                    "SMALLINT",
                    "TIMESTAMP_MS",
                    "TIMESTAMP_NS",
                    "TIMESTAMP_S",
                    "TIMETZ",
                    "TINYINT",
                    "UBIGINT",
                    "UHUGEINT",
                    "UINTEGER",
                    "USMALLINT",
                    "UTINYINT",
                    "UUID",
                    "VARBINARY",
                    "VARCHAR",
                    "VARYING"),
                "DT_ZONE",
                typesWithZone,
                "K_SELECT",
                Set.of("SELECT", "SEL"),
                "K_NEXTVAL",
                Set.of("NEXTVAL", "NEXTVAL FOR", "NEXT VALUE FOR"),
                "K_ISOLATION",
                Set.of("UR", "RS", "RR", "CS"),
                "K_STRING_FUNCTION_NAME",
                Set.of("SUBSTR", "SUBSTRING", "POSITION", "OVERLAY"),
                "K_TEXT_LITERAL",
                Set.of("TEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT"),
                "K_DATETIMELITERAL",
                Set.of("DATE", "DATETIME", "TIME", "TIMESTAMP", "TIMESTAMPTZ"),
                "K_DATE_LITERAL",
                Set.of("YEAR", "MONTH", "DAY", "HOUR", "MINUTE", "SECOND"),
                "K_TIME_KEY_EXPR",
                Set.of(
                    "CURRENT DATE",
                    "CURRENT DATE()",
                    "CURRENT TIME",
                    "CURRENT TIME()",
                    "CURRENT TIMESTAMP",
                    "CURRENT TIMESTAMP()",
                    "CURRENT TIMEZONE",
                    "CURRENT TIMEZONE()",
                    "CURRENT_DATE",
                    "CURRENT_DATE()",
                    "CURRENT_TIME",
                    "CURRENT_TIME()",
                    "CURRENT_TIMESTAMP",
                    "CURRENT_TIMESTAMP()",
                    "CURRENT_TIMEZONE",
                    "CURRENT_TIMEZONE()")));
  }

  /**
   * {@link ParserKeywords} 가 훑지 않는 토큰 종류의 사본 (P2-06a, review B4-R2). 렉서가 내지 않는 종류(문법의 조각과 표시), 공백과
   * 주석, 이름·숫자·문자열·매개변수, 기호뿐이고 낱말은 없다. 파서를 올려 {@code K_} 로 시작하지 않는 종류가 생기면 여기서 실패한다: 글이 낱말이면 {@link
   * ParserKeywords#OTHER_WORD_KINDS} 에, 아니면 이 사본에 넣는다.
   */
  @Test
  void everyTokenKindThatIsNotSweptHasBeenReviewed() {
    List<String> notSwept = new ArrayList<>(ParserKeywords.kinds());
    notSwept.removeIf(ParserKeywords::isWordKind);
    List<String> reviewed = new ArrayList<>();
    // 렉서가 내지 않는다: 글의 끝, 도달하지 않는 상태의 표시 둘, 다른 토큰을 이루는 조각.
    reviewed.addAll(List.of("EOF", "MIN_NON_RESERVED_WORD", "MAX_NON_RESERVED_WORD"));
    reviewed.addAll(
        List.of(
            "TYPE_BIT",
            "TYPE_BLOB",
            "TYPE_BOOLEAN",
            "TYPE_CLOB",
            "TYPE_ENUM",
            "TYPE_MAP",
            "TYPE_DECIMAL",
            "TYPE_TINYINT",
            "TYPE_SMALLINT",
            "TYPE_INTEGER",
            "TYPE_BIGINT",
            "TYPE_HUGEINT",
            "TYPE_UTINYINT",
            "TYPE_USMALLINT",
            "TYPE_UINTEGER",
            "TYPE_UBIGINT",
            "TYPE_UHUGEINT",
            "TYPE_REAL",
            "TYPE_DOUBLE",
            "TYPE_VARCHAR",
            "TYPE_TIME",
            "TYPE_TIMESTAMP",
            "TYPE_UUID"));
    reviewed.addAll(List.of("DIGIT", "HEX_VALUE", "HEX_DIGIT", "SPECIAL_ESC", "ESC"));
    reviewed.addAll(List.of("LETTER", "PART_LETTER_NO_DOLLAR", "PART_LETTER", "CJK"));
    reviewed.addAll(List.of("UnicodeIdentifierStart", "UnicodeIdentifierExtend"));
    reviewed.addAll(List.of("Ll", "Lm", "Lo", "Lt", "Lu", "Nl", "Cf", "Mc", "Mn", "Nd", "Pc"));
    // 공백과 주석.
    reviewed.addAll(
        List.of("WHITESPACE", "LINE_COMMENT", "HASH_LINE_COMMENT", "/*", "MULTI_LINE_COMMENT"));
    // 이름, 숫자, 문자열, 매개변수.
    reviewed.addAll(List.of("S_IDENTIFIER", "S_AT_IDENTIFIER", "S_QUOTED_IDENTIFIER"));
    reviewed.addAll(List.of("S_DOUBLE", "S_LONG", "S_HEX", "S_PARAMETER"));
    reviewed.addAll(List.of("S_CHAR_LITERAL", "S_DOLLAR_QUOTED_STRING"));
    // 기호. ST_SEMICOLON 은 ; 말고도 홀로 선 줄의 GO 와 /, 이어진 LF 셋이다. 파서용 글의 코드에는 LF 가 없으므로 ; 만 남는다
    // (LineBreakCorpusTest).
    reviewed.addAll(List.of("ST_SEMICOLON", "DOUBLE_COLON", "S_HASH_OPERATOR"));
    reviewed.addAll(
        List.of(
            "OPENING_BRACKET",
            "CLOSING_BRACKET",
            "OPENING_CURLY_BRACKET",
            "CLOSING_CURLY_BRACKET",
            "OP_GREATERTHANEQUALS",
            "OP_COSINESIMILARITY",
            "OP_MINORTHANEQUALS",
            "OP_NOTEQUALSSTANDARD",
            "OP_NOTEQUALSBANG",
            "OP_NOTEQUALSHAT",
            "OP_CONCAT",
            "OP_PIPE",
            "OP_CARET",
            "OP_SLASH",
            "OP_LSHIFT",
            "OP_RSHIFT",
            "OP_DOUBLEAND",
            "OP_CONTAINS",
            "OP_CONTAINEDBY"));
    reviewed.addAll(List.of("=", "..", ".", "...", "%", "|>", "<", ">", "*", "[", "]", "?", "!"));
    reviewed.addAll(List.of("+", "*=", "=*", "@@", "~", "~*", "!~", "!~*", "@>", "<@", "?|", "?&"));
    reviewed.addAll(List.of("-", "-#", "<->", "<#>", "->", "&", "::", "->>", "#>", "#>>"));
    // JDBC 이스케이프의 여는 글.
    reviewed.addAll(List.of("{d", "{t", "{ts"));
    assertThat(notSwept).containsExactlyInAnyOrderElementsOf(reviewed);
  }
}
