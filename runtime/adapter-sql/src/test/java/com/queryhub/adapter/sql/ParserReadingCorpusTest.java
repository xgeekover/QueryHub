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
    Map<String, Set<String>> several = new TreeMap<>(ParserKeywords.spellings());
    several.values().removeIf(texts -> texts.size() == 1);
    assertThat(several)
        .isEqualTo(
            Map.of(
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
}
