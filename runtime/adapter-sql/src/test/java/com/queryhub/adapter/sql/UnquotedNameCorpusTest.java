package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.domain.sql.SqlRejectionReason.FORBIDDEN_FUNCTION;
import static com.queryhub.domain.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.domain.sql.SqlRejectionReason.PARSE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-04 cycle 4 (리뷰 A F2·F3, Queen 의 결정 D-C4-1): 따옴표 없는 이름의 글자.
 *
 * <ul>
 *   <li>F2 (POSTGRESQL): JSqlParser 는 {@code #}·{@code @} 를 이름의 글자로 읽지만 서버(scan.l)에게는 연산자 글자다. 붙여 쓴
 *       {@code a#<금지 함수>(…)} 는 LEXICAL_ERROR. MARIADB 의 {@code a@<금지 함수>(…)} 도 같다 (서버에게 {@code @} 는
 *       이름의 글자가 아니다). 띄어 쓴 꼴은 예전처럼 거부한다.
 *   <li>F3 (ORACLE, MSSQL): 이름 안의 서식 문자(U+00AD, U+180E, U+200B–U+200E, U+2060, U+FEFF, U+FFF9)는
 *       LEXICAL_ERROR. POSTGRESQL·MARIADB 는 서버도 이름의 글자로 읽으므로 같은 입력의 판정이 그대로다.
 *   <li>숫자로 시작하는 이름 토큰: SQL Server·Oracle·PostgreSQL 은 {@code 1SHUTDOWN} 을 숫자와 낱말로 읽는다. MARIADB 는
 *       숫자로 시작하는 이름을 받지만 {@code 1e5x} 는 지수 숫자와 낱말로 읽는다.
 *   <li>ASCII 밖의 숫자로 시작하는 이름 토큰 (P2-05, C4A-1): ORACLE·MSSQL 은 유니코드의 모든 십진 숫자(U+0661, U+FF11)를 첫
 *       글자로 받지 않는다. 두 서버의 이름은 글자로 시작한다. 보조 평면의 숫자(U+1D7CF)는 JSqlParser 가 먼저 PARSE_FAILED 로 거부한다.
 *   <li>그 DB 의 이름 글자만 쓴 이름은 받는다: Oracle 의 {@code a#b}, SQL Server 의 {@code #temp}·{@code @v},
 *       MariaDB 의 {@code @v}·{@code @@version}, PostgreSQL 의 {@code a$b}, ASCII 밖의 글자.
 *   <li>알려진 잘못된 거부 (fail closed): Oracle 의 DB 링크 {@code t@lnk}, PostgreSQL 에서 이름에 붙여 쓴 {@code
 *       #>}·{@code @>}, SQL Server 의 {@code $IDENTITY}, Oracle 의 {@code 1d}. 이름만 보는 금지 함수 목록의 잘못된
 *       거부(SQL 글이 없는 {@code ts_rewrite}, 확장과 같은 이름의 사용자 함수)도 여기에 함께 고정한다 (P2-04 cycle 4 리뷰 B R1).
 * </ul>
 */
class UnquotedNameCorpusTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  /** 리뷰 A F3 의 서식 문자. 이름은 시험 보고서에 쓴다. */
  static final List<String[]> FORMAT_CHARACTERS =
      List.of(
          new String[] {"U+00AD", "\u00AD"},
          new String[] {"U+180E", "\u180E"},
          new String[] {"U+200B", "\u200B"},
          new String[] {"U+200C", "\u200C"},
          new String[] {"U+200D", "\u200D"},
          new String[] {"U+200E", "\u200E"},
          new String[] {"U+2060", "\u2060"},
          new String[] {"U+FEFF", "\uFEFF"},
          new String[] {"U+FFF9", "\uFFF9"});

  /** ASCII 밖의 십진 숫자 (P2-05, C4A-1): 아라비아 숫자 1 과 전각 1. */
  static final List<String[]> BMP_DIGITS =
      List.of(new String[] {"U+0661", "\u0661"}, new String[] {"U+FF11", "\uFF11"});

  /** 보조 평면의 십진 숫자 U+1D7CF (굵은 수학 숫자 1). 두 char 이므로 코드 포인트로 보아야 숫자다. */
  static final String SUPPLEMENTARY_DIGIT = "\uD835\uDFCF";

  /** 목록 항목마다 부르는 식 하나: {@code *} 를 {@code x} 로 채운다. 시퀀스 식은 뺀다. */
  static List<String> listedCalls(DatabaseType type) {
    List<String> calls = new ArrayList<>();
    for (String entry : ForbiddenFunctions.LISTS.get(type)) {
      if (entry.equals(ForbiddenFunctions.NEXT_VALUE_FOR)
          || entry.equals(ForbiddenFunctions.SEQUENCE_NEXTVAL)) {
        continue;
      }
      calls.add(entry.replace("*", "x") + "(1)");
    }
    return calls;
  }

  static List<Case> cases() {
    List<Case> cases = new ArrayList<>();
    // F2: PostgreSQL 의 목록 항목마다 붙여 쓴 # 와 @ (리뷰 A 의 꼴), 띄어 쓴 꼴은 예전의 이유.
    for (String call : listedCalls(PG)) {
      cases.add(reject(PG, "F2 a#" + call, "SELECT a#" + call + "::int FROM t", LEXICAL_ERROR));
      cases.add(reject(PG, "F2 a@" + call, "SELECT a@" + call + " FROM t", LEXICAL_ERROR));
      cases.add(reject(PG, "F2 1#" + call, "SELECT 1#" + call, LEXICAL_ERROR));
      cases.add(
          reject(
              PG,
              "F2 WHERE b#" + call,
              "SELECT a FROM t WHERE b#" + call + " IS NULL",
              LEXICAL_ERROR));
      cases.add(
          reject(
              PG,
              "F2 a@pg_catalog." + call,
              "SELECT a@pg_catalog." + call + " FROM t",
              LEXICAL_ERROR));
      cases.add(reject(PG, "F2 spaced a # " + call, "SELECT a # " + call + " FROM t", NOT_SELECT));
      cases.add(
          reject(PG, "F2 spaced a @ " + call, "SELECT a @ " + call + " FROM t", PARSE_FAILED));
    }
    cases.add(
        reject(
            PG,
            "F2 review A a#pg_terminate_backend",
            "SELECT a#pg_terminate_backend(1)::int FROM t",
            LEXICAL_ERROR));
    cases.add(
        reject(
            PG,
            "F2 review A b#pg_sleep_for",
            "SELECT a FROM t WHERE b#pg_sleep_for('5 s') IS NULL",
            LEXICAL_ERROR));
    cases.add(reject(PG, "F2 a##pg_sleep", "SELECT a##pg_sleep(1) FROM t", LEXICAL_ERROR));
    cases.add(reject(PG, "F2 a#nextval", "SELECT a#nextval('s') FROM t", LEXICAL_ERROR));
    cases.add(reject(PG, "F2 c#d", "SELECT a FROM t WHERE b = c#d", LEXICAL_ERROR));
    // MariaDB: @ 는 이름의 글자가 아니다 (서버는 a@sleep(5) 를 구문 오류로 본다). 닫힌 쪽으로 거부한다.
    for (String call : listedCalls(MARIA)) {
      cases.add(reject(MARIA, "F2 a@" + call, "SELECT a@" + call + " FROM t", LEXICAL_ERROR));
      cases.add(
          reject(MARIA, "F2 spaced a @ " + call, "SELECT a @ " + call + " FROM t", PARSE_FAILED));
    }
    cases.add(reject(MARIA, "F2 a@mysql.sleep", "SELECT a@mysql.sleep(5) FROM t", LEXICAL_ERROR));
    // Oracle: @ 는 DB 링크다. 원격 함수 호출과 링크 너머의 표를 모두 거부한다. 금지 함수가 아닌 원격 함수와 링크 너머의 표는
    // 알려진 잘못된 거부다 (ADR-036 의 분류와 같다).
    cases.add(
        reject(
            ORA,
            "@ remote dbms_lock.sleep@lnk",
            "SELECT dbms_lock.sleep@lnk(5) FROM dual",
            LEXICAL_ERROR));
    cases.add(
        reject(ORA, "false reject: remote f@lnk", "SELECT f@lnk(1) FROM dual", LEXICAL_ERROR));
    cases.add(reject(ORA, "false reject: db link t@lnk", "SELECT a FROM t@lnk", LEXICAL_ERROR));
    cases.add(
        reject(
            ORA,
            "false reject: db link s.t@lnk.example.com",
            "SELECT a FROM s.t@lnk.example.com",
            LEXICAL_ERROR));
    // SQL Server·Oracle 에서 # (와 SQL Server 의 @) 는 이름의 글자: 서버도 이름 하나로 읽는다 (없는 함수라 서버 오류).
    cases.add(accept(MS, "# inside a name a#xp_cmdshell", "SELECT a#xp_cmdshell('x') FROM t"));
    cases.add(accept(MS, "@ inside a name a@xp_cmdshell", "SELECT a@xp_cmdshell('x') FROM t"));
    cases.add(accept(MS, "# inside a name a#openquery", "SELECT a#openquery(s, 'x') FROM t"));
    cases.add(accept(ORA, "# inside a name a#dbms_lock", "SELECT a#dbms_lock.sleep(1) FROM dual"));
    cases.add(
        reject(MS, "spaced a # xp_cmdshell", "SELECT a # xp_cmdshell('x') FROM t", NOT_SELECT));
    // PostgreSQL: $ 는 이름의 글자다 (scan.l ident_cont).
    cases.add(accept(PG, "$ inside a name", "SELECT a$pg_terminate_backend(1) FROM t"));

    // F3: 서식 문자.
    for (String[] f : FORMAT_CHARACTERS) {
      String name = f[0];
      String c = f[1];
      String shutdown = "SELECT 1 AS x" + c + "SHUTDOWN";
      String delete = "SELECT 1 AS x" + c + "DELETE FROM t";
      String lock = "SELECT a FROM t x" + c + "FOR" + c + "UPDATE";
      String plain = "SELECT 1 AS x" + c + "y FROM t";
      cases.add(reject(MS, "F3 " + name + " SHUTDOWN", shutdown, LEXICAL_ERROR));
      cases.add(reject(MS, "F3 " + name + " DELETE", delete, LEXICAL_ERROR));
      cases.add(reject(MS, "F3 " + name + " in a name", plain, LEXICAL_ERROR));
      cases.add(reject(ORA, "F3 " + name + " FOR UPDATE", lock, LEXICAL_ERROR));
      cases.add(reject(ORA, "F3 " + name + " in a name", plain, LEXICAL_ERROR));
      cases.add(
          reject(
              ORA,
              "F3 " + name + " in dbms_lock",
              "SELECT dbms" + c + "_lock.sleep(5) FROM dual",
              LEXICAL_ERROR));
      // PostgreSQL 과 MariaDB 는 서버도 이 글자를 이름의 글자로 읽는다: 판정이 그대로다 (cycle 3 과 같다).
      for (DatabaseType same : List.of(PG, MARIA)) {
        cases.add(accept(same, "F3 " + name + " SHUTDOWN is one name", shutdown));
        cases.add(accept(same, "F3 " + name + " FOR UPDATE is one name", lock));
        cases.add(accept(same, "F3 " + name + " in a name", plain));
      }
    }

    // 숫자로 시작하는 이름 토큰.
    cases.add(reject(MS, "digit 1SHUTDOWN", "SELECT 1SHUTDOWN", LEXICAL_ERROR));
    cases.add(reject(MS, "digit 1DELETE", "SELECT 1DELETE FROM t", LEXICAL_ERROR));
    cases.add(
        reject(MS, "digit WHERE 1=1shutdown", "SELECT a FROM t WHERE 1=1shutdown", LEXICAL_ERROR));
    cases.add(reject(MS, "digit 0x1Fshutdown", "SELECT 0x1Fshutdown", LEXICAL_ERROR));
    cases.add(reject(MS, "digit 1e5shutdown", "SELECT 1e5shutdown", LEXICAL_ERROR));
    cases.add(reject(MS, "money $1shutdown", "SELECT $1shutdown", LEXICAL_ERROR));
    cases.add(reject(MS, "false reject: $IDENTITY", "SELECT $IDENTITY FROM t", LEXICAL_ERROR));
    cases.add(reject(MS, "false reject: $ROWGUID", "SELECT $ROWGUID FROM t", LEXICAL_ERROR));
    cases.add(reject(MS, "false reject: $action", "SELECT $action FROM t", LEXICAL_ERROR));
    cases.add(reject(MS, "false reject: money $1", "SELECT $1", LEXICAL_ERROR));
    cases.add(reject(ORA, "digit 1from", "SELECT 1from dual", LEXICAL_ERROR));
    cases.add(reject(ORA, "digit 1n'x'", "SELECT 1n'x' FROM dual", LEXICAL_ERROR));
    cases.add(reject(ORA, "false reject: 1d", "SELECT 1d FROM dual", LEXICAL_ERROR));
    cases.add(reject(ORA, "false reject: 1f", "SELECT 1f FROM dual", LEXICAL_ERROR));
    cases.add(reject(PG, "digit 1abc", "SELECT 1abc", LEXICAL_ERROR));
    cases.add(reject(MARIA, "digit 1e5x", "SELECT 1e5x FROM t", LEXICAL_ERROR));
    cases.add(accept(MARIA, "digit-led name 1abc", "SELECT 1abc FROM t"));
    cases.add(accept(MARIA, "digit-led name 0x1Fg", "SELECT 0x1Fg FROM t"));

    // P2-05 C4A-1: ORACLE·MSSQL 은 유니코드의 어떤 십진 숫자로도 이름이 시작하지 않는다.
    for (String[] d : BMP_DIGITS) {
      String name = d[0];
      String digit = d[1];
      cases.add(
          reject(
              MS, "C4A-1 " + name + " DELETE", "SELECT " + digit + "DELETE FROM t", LEXICAL_ERROR));
      cases.add(
          reject(MS, "C4A-1 " + name + " SHUTDOWN", "SELECT " + digit + "SHUTDOWN", LEXICAL_ERROR));
      cases.add(
          reject(ORA, "C4A-1 " + name + "x", "SELECT " + digit + "x FROM dual", LEXICAL_ERROR));
      for (DatabaseType type : List.of(MS, ORA)) {
        cases.add(
            reject(
                type,
                "C4A-1 " + name + " after a dot",
                "SELECT t." + digit + "x FROM t",
                LEXICAL_ERROR));
        cases.add(accept(type, "C4A-1 " + name + " inside a name", "SELECT a" + digit + " FROM t"));
      }
      // PostgreSQL 과 MariaDB 는 서버도 U+0080 이상의 글자로 이름을 시작한다: 판정이 그대로다.
      for (DatabaseType same : List.of(PG, MARIA)) {
        cases.add(accept(same, "C4A-1 " + name + "x is one name", "SELECT " + digit + "x FROM t"));
      }
    }
    // 보조 평면의 글자는 JSqlParser 5.4 의 토큰 규칙이 읽지 못한다: 이름 글자를 보기 전에 PARSE_FAILED 로 거부한다. 파서가 이 글자를
    // 읽게 되어도 막히는지는 tokenKindsFollowTheirRules 가 본다. 서버가 이름으로 읽는 DB 에서는 알려진 잘못된 거부다.
    String bold = SUPPLEMENTARY_DIGIT;
    cases.add(reject(MS, "C4A-1 U+1D7CF DELETE", "SELECT " + bold + "DELETE FROM t", PARSE_FAILED));
    cases.add(reject(MS, "C4A-1 U+1D7CF SHUTDOWN", "SELECT " + bold + "SHUTDOWN", PARSE_FAILED));
    cases.add(reject(ORA, "C4A-1 U+1D7CFx", "SELECT " + bold + "x FROM dual", PARSE_FAILED));
    for (DatabaseType type : List.of(PG, MARIA)) {
      cases.add(
          reject(
              type,
              "false reject: supplementary-plane name U+1D7CFx",
              "SELECT " + bold + "x FROM t",
              PARSE_FAILED));
    }

    // 알려진 잘못된 거부: PostgreSQL 에서 이름에 붙여 쓴 # 나 @ 로 시작하는 연산자.
    cases.add(reject(PG, "false reject: a#>'{x}'", "SELECT a#>'{x}' FROM t", LEXICAL_ERROR));
    cases.add(reject(PG, "false reject: a@>b", "SELECT a FROM t WHERE a@>b", LEXICAL_ERROR));
    cases.add(reject(PG, "false reject: a#>>'{x}'", "SELECT a#>>'{x}' FROM t", LEXICAL_ERROR));
    cases.add(reject(PG, "false reject: a#-'{x}'", "SELECT a#-'{x}' FROM t", LEXICAL_ERROR));
    cases.add(reject(PG, "false reject: a@@b", "SELECT a FROM t WHERE a@@b", LEXICAL_ERROR));
    cases.add(reject(PG, "false reject: @x", "SELECT @x FROM t", LEXICAL_ERROR));
    cases.add(accept(PG, "spaced a #> and a #>>", "SELECT a #> '{x}', a #>> '{x}' FROM t"));
    cases.add(accept(PG, "spaced a @> b", "SELECT a FROM t WHERE a @> b"));
    cases.add(reject(ORA, "false reject: combining mark", "SELECT e\u0301 FROM t", LEXICAL_ERROR));
    cases.add(reject(MS, "false reject: combining mark", "SELECT e\u0301 FROM t", LEXICAL_ERROR));
    cases.add(accept(PG, "combining mark is a name char", "SELECT e\u0301 FROM t"));

    // 알려진 잘못된 거부: 금지 함수는 이름만 본다. SQL 글을 받지 않는 ts_rewrite 꼴과 확장이 아닌 같은 이름의 사용자 함수.
    cases.add(
        reject(
            PG,
            "false reject: ts_rewrite(query, target, substitute)",
            "SELECT ts_rewrite(q, to_tsquery('a'), to_tsquery('b')) FROM t",
            FORBIDDEN_FUNCTION));
    for (String userCall :
        List.of("app.crosstab(a)", "app.connectby(a, b)", "app.xpath_table(a, '/x')")) {
      cases.add(
          reject(
              PG,
              "false reject: user function " + userCall,
              "SELECT " + userCall + " FROM t",
              FORBIDDEN_FUNCTION));
    }

    // 그 DB 의 이름 글자만 쓴 이름은 받는다.
    String nonAscii = "\u00F1ame, \u540D\u524D, caf\u00E9";
    cases.add(accept(ORA, "Oracle # and $ names", "SELECT a#b, a$b FROM t"));
    cases.add(accept(ORA, "Oracle non-ASCII names", "SELECT " + nonAscii + " FROM t"));
    cases.add(accept(MS, "MSSQL #temp, @v, @@ROWCOUNT", "SELECT @x, @@ROWCOUNT, #t.a FROM #temp"));
    cases.add(accept(MS, "MSSQL ##global", "SELECT a FROM ##g"));
    cases.add(accept(MS, "MSSQL a@b and non-ASCII", "SELECT a@b, " + nonAscii + " FROM t"));
    cases.add(accept(MS, "MSSQL @p", "SELECT a FROM t WHERE b = @p"));
    cases.add(accept(PG, "PostgreSQL a$b and non-ASCII", "SELECT a$b, " + nonAscii + " FROM t"));
    cases.add(
        accept(
            PG,
            "PostgreSQL multi-word type and :name",
            "SELECT x::double precision FROM t WHERE c = :p AND d IN (:ids)",
            "p",
            "ids"));
    cases.add(
        accept(
            MARIA,
            "MariaDB @v, @@version, @@session.x",
            "SELECT @x, @@version, @@session.sql_mode, @$a FROM t"));
    cases.add(accept(MARIA, "MariaDB a$b and non-ASCII", "SELECT a$b, " + nonAscii + " FROM t"));
    return cases;
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void eachUnquotedNameIsInspectedWithItsPinnedResult(Case c) {
    InspectorCorpus.assertInspects(c);
  }

  @Test
  void everyListedFunctionHasTheUnspacedFormsOnPostgreSqlAndMariaDb() {
    List<Case> all = cases();
    for (String call : listedCalls(PG)) {
      assertThat(all)
          .as(call)
          .anyMatch(c -> c.type() == PG && c.sql().equals("SELECT a#" + call + "::int FROM t"))
          .anyMatch(c -> c.type() == PG && c.sql().equals("SELECT a@" + call + " FROM t"));
    }
    for (String call : listedCalls(MARIA)) {
      assertThat(all)
          .as(call)
          .anyMatch(c -> c.type() == MARIA && c.sql().equals("SELECT a@" + call + " FROM t"));
    }
    assertThat(listedCalls(PG)).contains("ts_stat(1)", "ts_rewrite(1)");
  }

  /** {@link ParserViewGuard#isNameChar} 의 네 글자 집합 (D-C4-1). */
  @Test
  void theNameCharacterSetsFollowDecisionDC41() {
    for (DatabaseType type : DatabaseType.values()) {
      for (int cp : "azAZ09_$".codePoints().toArray()) {
        assertThat(ParserViewGuard.isNameChar(type, cp)).as("%s %c", type, cp).isTrue();
      }
      for (int cp : " .,;:()'\"`[]-+*/<>=!?%^&|~\\{}".codePoints().toArray()) {
        assertThat(ParserViewGuard.isNameChar(type, cp)).as("%s %c", type, cp).isFalse();
      }
    }
    assertThat(ParserViewGuard.isNameChar(PG, '#')).isFalse();
    assertThat(ParserViewGuard.isNameChar(PG, '@')).isFalse();
    assertThat(ParserViewGuard.isNameChar(MARIA, '#')).isFalse();
    assertThat(ParserViewGuard.isNameChar(MARIA, '@')).isFalse();
    assertThat(ParserViewGuard.isNameChar(ORA, '#')).isTrue();
    assertThat(ParserViewGuard.isNameChar(ORA, '@')).isFalse();
    assertThat(ParserViewGuard.isNameChar(MS, '#')).isTrue();
    assertThat(ParserViewGuard.isNameChar(MS, '@')).isTrue();
    for (String[] f : FORMAT_CHARACTERS) {
      int cp = f[1].codePointAt(0);
      assertThat(ParserViewGuard.isNameChar(PG, cp)).as(f[0]).isTrue();
      assertThat(ParserViewGuard.isNameChar(MARIA, cp)).as(f[0]).isTrue();
      assertThat(ParserViewGuard.isNameChar(ORA, cp)).as(f[0]).isFalse();
      assertThat(ParserViewGuard.isNameChar(MS, cp)).as(f[0]).isFalse();
    }
    // ASCII 밖의 글자와 숫자 (보조 평면 글자는 코드 포인트로 본다).
    for (int cp : new int[] {0x00E9, 0x540D, 0x0660, 0x20000}) {
      for (DatabaseType type : DatabaseType.values()) {
        assertThat(ParserViewGuard.isNameChar(type, cp)).as("%s U+%04X", type, cp).isTrue();
      }
    }
    // 글자가 아닌 ASCII 밖의 글자: PostgreSQL·MariaDB 만 받는다.
    for (int cp : new int[] {0x00A3, 0x20AC, 0x1F600}) {
      assertThat(ParserViewGuard.isNameChar(PG, cp)).isTrue();
      assertThat(ParserViewGuard.isNameChar(MARIA, cp)).isTrue();
      assertThat(ParserViewGuard.isNameChar(ORA, cp)).isFalse();
      assertThat(ParserViewGuard.isNameChar(MS, cp)).isFalse();
    }
  }

  /** {@link ParserViewGuard#tokenFits} 의 토큰 종류 규칙. */
  @Test
  void tokenKindsFollowTheirRules() {
    int identifier = net.sf.jsqlparser.parser.CCJSqlParserConstants.S_IDENTIFIER;
    int atIdentifier = net.sf.jsqlparser.parser.CCJSqlParserConstants.S_AT_IDENTIFIER;
    int nextval = net.sf.jsqlparser.parser.CCJSqlParserConstants.K_NEXTVAL;
    int longKind = net.sf.jsqlparser.parser.CCJSqlParserConstants.S_LONG;
    int hashOperator = net.sf.jsqlparser.parser.CCJSqlParserConstants.S_HASH_OPERATOR;
    // 낱말 토큰 안의 공백은 받고, 이름 토큰 안의 공백은 받지 않는다.
    assertThat(ParserViewGuard.tokenFits(ORA, nextval, "NEXTVAL FOR")).isTrue();
    assertThat(ParserViewGuard.tokenFits(ORA, identifier, "a b")).isFalse();
    // 파서용 글의 코드에는 줄 바꿈과 탭이 없으므로(P2-06a) 낱말 토큰 안에서도 받지 않는다.
    int zone = net.sf.jsqlparser.parser.CCJSqlParserConstants.DT_ZONE;
    assertThat(ParserViewGuard.tokenFits(PG, zone, "TIMESTAMP WITH TIME ZONE")).isTrue();
    assertThat(ParserViewGuard.tokenFits(PG, zone, "TIMESTAMP\tWITH TIME ZONE")).isFalse();
    assertThat(ParserViewGuard.tokenFits(PG, zone, "TIMESTAMP\nWITH TIME ZONE")).isFalse();
    assertThat(ParserViewGuard.tokenFits(PG, zone, "TIMESTAMP\rWITH TIME ZONE")).isFalse();
    // 이름 글자가 없는 연산자 토큰은 보지 않는다. 이름 종류의 토큰은 글자가 없어도 본다.
    assertThat(ParserViewGuard.tokenFits(PG, hashOperator, "#")).isTrue();
    assertThat(ParserViewGuard.tokenFits(PG, identifier, "##")).isFalse();
    assertThat(ParserViewGuard.tokenFits(MS, identifier, "##")).isTrue();
    // MariaDB 의 @·@@ 변수 표시는 S_AT_IDENTIFIER 의 앞에서만 뗀다.
    assertThat(ParserViewGuard.tokenFits(MARIA, atIdentifier, "@@version")).isTrue();
    assertThat(ParserViewGuard.tokenFits(MARIA, atIdentifier, "@@@x")).isFalse();
    assertThat(ParserViewGuard.tokenFits(MARIA, atIdentifier, "@")).isFalse();
    assertThat(ParserViewGuard.tokenFits(MARIA, identifier, "@x")).isFalse();
    assertThat(ParserViewGuard.tokenFits(PG, atIdentifier, "@x")).isFalse();
    // 숫자 토큰은 ASCII 만.
    assertThat(ParserViewGuard.tokenFits(MS, longKind, "12")).isTrue();
    assertThat(ParserViewGuard.tokenFits(MS, longKind, "1\u200B2")).isFalse();
    // 첫 글자.
    assertThat(ParserViewGuard.tokenFits(MARIA, identifier, "1e5x")).isFalse();
    assertThat(ParserViewGuard.tokenFits(MARIA, identifier, "1ex")).isTrue();
    assertThat(ParserViewGuard.tokenFits(MARIA, identifier, "1E9")).isFalse();
    assertThat(ParserViewGuard.tokenFits(MS, identifier, "$a")).isFalse();
    assertThat(ParserViewGuard.tokenFits(PG, identifier, "a$")).isTrue();
    // P2-05 C4A-1: 첫 글자의 십진 숫자는 코드 포인트로 본다. 숫자가 아닌 보조 평면의 글자(U+1D400)는 받는다.
    for (String digit : List.of(BMP_DIGITS.get(0)[1], BMP_DIGITS.get(1)[1], SUPPLEMENTARY_DIGIT)) {
      assertThat(ParserViewGuard.tokenFits(MS, identifier, digit + "x")).as(digit).isFalse();
      assertThat(ParserViewGuard.tokenFits(ORA, identifier, digit + "x")).as(digit).isFalse();
      assertThat(ParserViewGuard.tokenFits(PG, identifier, digit + "x")).as(digit).isTrue();
      assertThat(ParserViewGuard.tokenFits(MARIA, identifier, digit + "x")).as(digit).isTrue();
    }
    assertThat(ParserViewGuard.tokenFits(MS, identifier, "\uD835\uDC00x")).isTrue();
    assertThat(ParserViewGuard.tokenFits(ORA, identifier, "\uD835\uDC00x")).isTrue();
    assertThat(ParserViewGuard.tokenFits(ORA, identifier, "A#B$C")).isTrue();
    assertThat(ParserViewGuard.tokenFits(ORA, identifier, "A@B")).isFalse();
  }

  /** 첫 토큰이 없으면(파싱하지 않은 파서) 닫힌 쪽으로 false. */
  @Test
  void aMissingTokenChainDoesNotFit() {
    com.queryhub.domain.sql.SqlParserView view =
        com.queryhub.domain.sql.NamedParameterSql.parse(PG, "SELECT 1").parserView();
    assertThat(ParserViewGuard.unquotedNamesFit(PG, null, view)).isFalse();
    net.sf.jsqlparser.parser.Token first = new net.sf.jsqlparser.parser.Token();
    assertThat(ParserViewGuard.unquotedNamesFit(PG, first, view)).isFalse();
  }
}
