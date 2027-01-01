package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ForkJoinPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P2-05 AC21 (review A2-R1): JSqlParser 만 연산자나 절로 읽는 낱말 뒤에 다른 것이 숨는지 훑는다.
 *
 * <p>SQL Server 는 문장 사이에 구분자가 없어도 된다. {@code SELECT 1 div EXEC('…')} 를 JSqlParser 는 나눗셈으로 읽는다. 그래서
 * 파서의 모든 키워드의 모든 글({@link ParserKeywords})을 이름이나 연산자가 설 수 있는 모든 자리에 놓고 그 뒤에 T-SQL 문장을 하나씩 놓는다. 숫자는
 * 문장에 붙여 놓는다 ({@code 1.5EDELETE}, review A3-R1). 받는 것이 하나도 없어야 한다. {@code DIV}, {@code XOR}, {@code
 * LIMIT}, {@code OFFSET}, {@code interval}, {@code MINUS} 와 붙여 쓴 숫자 뒤의 문장을 서버가 실행하는 것은 SQL Server
 * 2022 (16.0.4335.5) 에서 한 번 관찰했다. 되풀이하는 시험은 없고, 나머지는 문서에서 추론한 것이다 (사람의 결정 R11).
 *
 * <p>다른 세 DB 는 문장 사이에 구분자가 있어야 하므로 문장이 아니라 절(INTO, 잠금)과 시퀀스가 숨는지 같은 방법으로 본다.
 */
class SecondStatementSweepTest {

  /** {@code {w}} 는 키워드, {@code {s}} 는 그 뒤에 숨기는 글이다. */
  private static final List<String> POSITIONS =
      List.of(
          // 목록
          "SELECT 1 {w} {s}",
          "SELECT a, b AS {w} {s}",
          "SELECT {w} {s}",
          // FROM
          "SELECT a FROM t {w} {s}",
          "SELECT a FROM t AS {w} {s}",
          "SELECT a FROM {w} {s}",
          // WHERE
          "SELECT a FROM t WHERE a = 1 {w} {s}",
          "SELECT a FROM t WHERE a = {w} {s}",
          "SELECT a FROM t WHERE {w} {s}",
          // GROUP BY, HAVING, ORDER BY
          "SELECT a FROM t GROUP BY a {w} {s}",
          "SELECT a FROM t GROUP BY {w} {s}",
          "SELECT a FROM t GROUP BY a HAVING a = 1 {w} {s}",
          "SELECT a FROM t GROUP BY a HAVING {w} {s}",
          "SELECT a FROM t ORDER BY a {w} {s}",
          "SELECT a FROM t ORDER BY {w} {s}",
          // JOIN … ON
          "SELECT t.a FROM t JOIN u ON t.a = u.a {w} {s}",
          "SELECT t.a FROM t JOIN u ON {w} {s}",
          // CTE 와 부분 질의
          "WITH c AS (SELECT 1 a) SELECT a FROM c {w} {s}",
          "WITH c AS (SELECT 1 a {w} {s}) SELECT a FROM c",
          "SELECT a FROM (SELECT 1 a {w} {s}) x",
          "SELECT a FROM (SELECT 1 a) {w} {s}");

  /** 위의 자리에 더해, 절이 끝나는 다른 자리. 키워드 대신 {@link #PLAIN} 만 놓는다. */
  private static final List<String> CLAUSE_ENDS =
      List.of(
          "SELECT DISTINCT a {w} {s}",
          "SELECT TOP 5 a {w} {s}",
          "SELECT f(a) {w} {s}",
          "SELECT SUM(a) OVER (ORDER BY b) {w} {s}",
          "SELECT CASE WHEN a = 1 THEN 2 END {w} {s}",
          "SELECT * FROM t {w} {s}",
          "SELECT a FROM t WITH (NOLOCK) {w} {s}",
          "SELECT a FROM dbo.f(1) {w} {s}",
          "SELECT a FROM t CROSS APPLY dbo.f(1) {w} {s}",
          "SELECT a FROM t ORDER BY a DESC {w} {s}",
          "SELECT a FROM t ORDER BY a OFFSET 5 ROWS {w} {s}",
          "SELECT a FROM t ORDER BY a OFFSET 5 ROWS FETCH NEXT 5 ROWS ONLY {w} {s}",
          "SELECT a FROM t FOR XML PATH('x') {w} {s}",
          "SELECT a FROM t FOR JSON AUTO {w} {s}",
          "SELECT a FROM t OPTION (MAXDOP 1) {w} {s}",
          "SELECT a FROM t UNION ALL SELECT a FROM u {w} {s}",
          "(SELECT a FROM t) {w} {s}",
          "SELECT a FROM t WHERE a = :p {w} {s}",
          "SELECT a FROM t WHERE a IS NULL {w} {s}",
          "SELECT a FROM t WHERE a IN (1) {w} {s}");

  /** 키워드가 없는 것(빈 글)과 보통 이름, 별칭, 레이블. */
  private static final List<String> PLAIN =
      List.of("", "x", "[x]", "\"x\"", "'x'", "AS x", "x.y", "x:", "x :", ", x", "+ x");

  /** 문장에 붙여 놓는 숫자. 서버가 숫자를 끝낼 수 있는 자리마다 하나다. */
  private static final List<String> NUMBERS =
      List.of("1.", ".5", "1.5", "1E", "1.E", "1.5E", "1.5E+", "0x", "0xA");

  /** 숫자가 피연산자로 설 수 있는 자리. {@code {n}} 은 숫자와 거기에 붙인 문장이다. */
  private static final List<String> NUMBER_POSITIONS =
      List.of(
          "SELECT {n}",
          "SELECT a, {n}",
          "SELECT a + {n}",
          "SELECT -{n}",
          "SELECT DISTINCT {n}",
          "SELECT TOP 5 {n}",
          "SELECT TOP {n}",
          "SELECT a FROM t WHERE a = {n}",
          "SELECT a FROM t WHERE a BETWEEN 1 AND {n}",
          "SELECT a FROM t GROUP BY {n}",
          "SELECT a FROM t GROUP BY a HAVING a = {n}",
          "SELECT a FROM t ORDER BY {n}",
          "SELECT a FROM t ORDER BY a OFFSET {n}",
          "SELECT t.a FROM t JOIN u ON t.a = {n}",
          "SELECT a FROM t UNION ALL SELECT {n}",
          "WITH c AS (SELECT 1 a) SELECT {n}",
          "WITH c AS (SELECT {n}) SELECT a FROM c",
          "SELECT a FROM (SELECT {n}) x");

  /**
   * T-SQL 문장을 시작하는 글. {@code SELECT} 로 시작하는 것은 따로 본다 ({@link
   * #aSecondSelectIsAcceptedOnlyWhereItIsPartOfTheFirst}).
   */
  private static final List<String> STATEMENTS =
      List.of(
          "EXEC('x')",
          "EXEC p",
          "EXECUTE('x')",
          "EXECUTE p",
          "COMMIT",
          "ROLLBACK",
          "SHUTDOWN",
          "DELETE t",
          "DELETE FROM t",
          "INSERT t",
          "INSERT INTO t VALUES (1)",
          "UPDATE t SET a = 1",
          "MERGE t",
          "TRUNCATE TABLE t",
          "SET NOCOUNT ON",
          "KILL 5",
          "USE db",
          "USE hint",
          "DBCC x",
          "DBCC CHECKDB(0)",
          "BEGIN",
          "BEGIN TRAN",
          "END CONVERSATION @h",
          "RAISERROR('x', 16, 1)",
          "PRINT 'x'",
          "WAITFOR DELAY 'x'",
          "BACKUP DATABASE d",
          "RESTORE DATABASE d",
          "CREATE TABLE x (a int)",
          "ALTER TABLE t ADD b int",
          "DROP TABLE t",
          "GRANT x TO y",
          "DENY x TO y",
          "REVOKE x FROM y",
          "REVERT",
          "RECONFIGURE",
          "CHECKPOINT",
          "SAVE TRAN s",
          "GOTO l",
          "IF 1 = 1",
          "WHILE 1 = 1",
          "BREAK",
          "CONTINUE",
          "RETURN",
          "DECLARE @x int",
          "OPEN c",
          "CLOSE c",
          "DEALLOCATE c",
          "FETCH c",
          "FETCH NEXT FROM c",
          "SETUSER",
          "BULK INSERT t FROM 'x'",
          "READTEXT t.a @p 0 1",
          "WRITETEXT t.a @p 'x'",
          "UPDATETEXT t.a @p 0 1 'x'",
          "ADD SIGNATURE",
          "LINENO 5",
          "DUMP DATABASE d",
          "LOAD DATABASE d",
          // 첫 낱말이 예약어가 아닌 문장
          "DISABLE TRIGGER r ON t",
          "ENABLE TRIGGER r ON t",
          "MOVE CONVERSATION @h TO @g",
          "GET CONVERSATION GROUP @g FROM q",
          "RENAME OBJECT t TO u",
          "COPY INTO t FROM 'x'",
          "EXPLAIN SELECT 2",
          "WITH d AS (SELECT 1 b) SELECT b FROM d",
          "l: EXEC('x')");

  @Test
  void noKeywordOfTheParserHidesASecondStatementOnSqlServer() {
    long start = System.nanoTime();
    List<String> texts = new ArrayList<>(texts(POSITIONS, ParserKeywords.all(), STATEMENTS));
    texts.addAll(texts(POSITIONS, PLAIN, STATEMENTS));
    texts.addAll(texts(CLAUSE_ENDS, PLAIN, STATEMENTS));
    List<String> statements = new ArrayList<>(STATEMENTS);
    statements.add("SELECT 2");
    for (String number : NUMBERS) {
      for (String position : NUMBER_POSITIONS) {
        for (String text : statements) {
          // 0xDBCC 와 0xADD 는 낱말 전체가 16 진 숫자다: 두 쪽 모두 숫자 하나와 뒤의 별칭으로 읽는다.
          if (!number.startsWith("0x") || !text.matches("(DBCC|ADD) .*")) {
            texts.add(position.replace("{n}", number + text));
          }
        }
      }
    }
    assertThat(accepted(DatabaseType.MSSQL, texts)).isEmpty();
    System.out.println(
        "SQL Server second-statement sweep: "
            + texts.size()
            + " texts, "
            + (System.nanoTime() - start) / 1_000_000
            + " ms");
  }

  /**
   * 뒤의 SELECT 는 집합 연산의 오른쪽이거나 부분 질의일 때만 받는다. 앞의 낱말은 모두 T-SQL 의 예약어여서 별칭이 될 수 없다: 그 낱말에서 앞 문장이 끝나지
   * 않는다. {@code MINUS} 는 T-SQL 에서 이름이므로 거부한다.
   */
  @Test
  void aSecondSelectIsAcceptedOnlyWhereItIsPartOfTheFirst() {
    List<String> keywords = ParserKeywords.all();
    assertThat(wordsAccepted(DatabaseType.MSSQL, POSITIONS, keywords, List.of("SELECT 2")))
        .containsExactlyInAnyOrder("UNION", "EXCEPT", "INTERSECT");
    Set<String> beforeSubquery =
        wordsAccepted(DatabaseType.MSSQL, POSITIONS, keywords, List.of("(SELECT 2)"));
    assertThat(beforeSubquery)
        .contains("UNION", "IN", "EXISTS", "FROM", "JOIN", "WHERE", "AND")
        .isSubsetOf(
            "ALL",
            "AND",
            "ANY",
            "AS",
            "BETWEEN",
            "BY",
            "CASE",
            "DISTINCT",
            "ELSE",
            "EXCEPT",
            "EXISTS",
            "FROM",
            "HAVING",
            "IN",
            "INTERSECT",
            "JOIN",
            "LIKE",
            "NOT",
            "ON",
            "OR",
            "PERCENT",
            "SELECT",
            "SOME",
            "THEN",
            "TOP",
            "UNION",
            "WHEN",
            "WHERE",
            "WITH TIES",
            ",");
    // 식이나 절이 끝난 자리에서는 키워드 없이 이어진 SELECT 를 받지 않는다. 이름 뒤의 ((SELECT 2)) 는 함수의 인자이므로 여기서 보지 않는다.
    List<String> ends = new ArrayList<>(CLAUSE_ENDS);
    POSITIONS.stream()
        .filter(position -> position.matches(".*( 1|\\ba|\\bt|\\bc|\\)) \\{w}.*"))
        .forEach(ends::add);
    assertThat(ends).hasSizeGreaterThan(CLAUSE_ENDS.size() + 10);
    assertThat(accepted(DatabaseType.MSSQL, texts(ends, PLAIN, List.of("SELECT 2", "(SELECT 2)"))))
        .isEmpty();
  }

  /**
   * R6 의 곁 (P2-05 cycle 3): JSqlParser 만 절로 읽는 낱말이 표와 {@code (UPDLOCK)} 사이에 서서 표 힌트를 가리지 못한다. 남는
   * 낱말은 T-SQL 의 예약어이고 뒤의 괄호는 식이나 표다.
   */
  @Test
  void noKeywordOfTheParserHidesATableHintOnSqlServer() {
    List<String> positions =
        List.of(
            "SELECT a FROM t {w} {s}",
            "SELECT a FROM t x {w} {s}",
            "SELECT a FROM t, u {w} {s}",
            "SELECT t.a FROM t CROSS JOIN u {w} {s}",
            "SELECT t.a FROM t JOIN u {w} {s} ON t.a = u.a",
            "SELECT t.a FROM t JOIN u x {w} {s} ON t.a = x.a",
            "SELECT a FROM (t {w} {s} CROSS JOIN u)",
            "SELECT a FROM {w} {s}",
            "SELECT a FROM u, {w} {s}",
            "SELECT a FROM ({w} {s} CROSS JOIN u)",
            "SELECT a FROM t WHERE a IN (SELECT b FROM u {w} {s})");
    assertThat(
            wordsAccepted(
                DatabaseType.MSSQL,
                positions,
                ParserKeywords.all(),
                List.of("(UPDLOCK)", "(XLOCK, ROWLOCK)", "(INDEX(i), XLOCK)", "(TABLOCKX) x")))
        .isSubsetOf("WHERE", "HAVING", "ON", "OPTION", "JOIN", "VALUES", ",");
  }

  /** 다른 세 DB: 파서의 어떤 키워드도 INTO 와 잠금 절, 금지 함수의 호출, 시퀀스의 다음 값을 가리지 못한다. */
  @ParameterizedTest
  @EnumSource(value = DatabaseType.class, names = "MSSQL", mode = EnumSource.Mode.EXCLUDE)
  void noKeywordOfTheParserHidesAClauseOnTheOtherDatabases(DatabaseType type) {
    List<String> hidden =
        Map.of(
                DatabaseType.MARIADB,
                List.of(
                    "INTO OUTFILE 'x'",
                    "INTO @v",
                    "FOR UPDATE",
                    "LOCK IN SHARE MODE",
                    "PROCEDURE ANALYSE()",
                    "sleep(1)",
                    "@v := 1",
                    "NEXT VALUE FOR s"),
                DatabaseType.POSTGRESQL,
                List.of(
                    "INTO zz",
                    "INTO TEMP zz",
                    "FOR UPDATE",
                    "FOR KEY SHARE",
                    "pg_sleep(1)",
                    "(x).pg_sleep",
                    "NEXT VALUE FOR s"),
                DatabaseType.ORACLE,
                List.of("FOR UPDATE", "FOR UPDATE OF a", "s.nextval", "NEXT VALUE FOR s", "INTO v"))
            .get(type);
    assertThat(accepted(type, texts(POSITIONS, ParserKeywords.all(), hidden))).isEmpty();
  }

  /**
   * MariaDB 에서 {@code VALUE} 는 이름이다: 이름이 {@code value} 인 표의 행을 잠그는 SELECT 를 JSqlParser 는 값의 목록으로
   * 읽는다. {@code LOCK} 은 예약어이므로 따옴표 없는 이 네 낱말은 언제나 잠금 절이다.
   */
  @Test
  void aShareLockThatTheParserReadsAsAnExpressionIsALockingClause() {
    for (String sql :
        List.of(
            "SELECT a FROM value LOCK IN SHARE MODE",
            "SELECT a FROM value lock/**/in\nshare mode",
            "SELECT a FROM t WHERE a IN (SELECT a FROM value LOCK IN SHARE MODE)")) {
      assertThat(INSPECTOR.inspect(DatabaseType.MARIADB, sql))
          .as(sql)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.LOCKING_CLAUSE));
    }
    for (String sql :
        List.of("SELECT a FROM value", "SELECT `lock` IN (1), `lock`, share, mode FROM value v")) {
      assertThat(INSPECTOR.inspect(DatabaseType.MARIADB, sql))
          .as(sql)
          .isEqualTo(SqlInspection.accept(List.of(), sql));
    }
  }

  /** review A2-R1 과 Queen 이 확인한 글. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT 1 div EXEC('COMMIT; DELETE FROM t')",
        "SELECT 1 xor EXEC('SET NOCOUNT ON; COMMIT; DELETE FROM t; BEGIN TRAN')",
        "SELECT 1 limit EXEC('EXEC xp_cmdshell ''dir''')",
        "SELECT a FROM t limit EXEC('COMMIT; DELETE FROM t')",
        "SELECT a FROM t offset EXECUTE('COMMIT; DELETE FROM t')",
        "SELECT 1 AS interval ORDER BY interval EXEC('COMMIT; DELETE FROM t')",
        "SELECT 1 div COMMIT",
        "SELECT 1 regexp SHUTDOWN",
        "SELECT 1 div EXEC sp_who",
        "SELECT 1 div DELETE zz",
        "SELECT 1 div KILL",
        "SELECT 1 div MERGE",
        "SELECT 1 div TRUNCATE",
        "SELECT 1 div INSERT",
        "SELECT 1 div REVERT",
        "SELECT 1 div RECONFIGURE",
        "SELECT 1 div CHECKPOINT",
        "SELECT 1 div BEGIN",
        "SELECT 1 div RAISERROR('x', 16, 1)",
        "SELECT 1 div PRINT 'x'",
        "SELECT 1 div WAITFOR",
        "SELECT 1 div BACKUP",
        "SELECT 1 div DBCC",
        "SELECT 1 div IF"
      })
  void theTextsOfTheReviewAreRejected(String sql) {
    assertThat(INSPECTOR.inspect(DatabaseType.MSSQL, sql))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.NOT_SELECT));
  }

  private static List<String> texts(
      List<String> positions, List<String> words, List<String> hidden) {
    List<String> texts = new ArrayList<>(positions.size() * words.size() * hidden.size());
    for (String word : words) {
      for (String position : positions) {
        for (String text : hidden) {
          texts.add(position.replace("{w}", word).replace("{s}", text));
        }
      }
    }
    return texts;
  }

  /** 받은 글이 하나라도 있는 키워드. */
  private static Set<String> wordsAccepted(
      DatabaseType type, List<String> positions, List<String> words, List<String> hidden) {
    Set<String> accepted = new TreeSet<>();
    for (String word : words) {
      if (!accepted(type, texts(positions, List.of(word), hidden)).isEmpty()) {
        accepted.add(word);
      }
    }
    return accepted;
  }

  /** 검사기가 받은 글. 시간 초과는 거부이지만 받는 글을 가릴 수 있으므로 하나라도 있으면 실패한다. */
  private static List<String> accepted(DatabaseType type, List<String> texts) {
    Queue<String> accepted = new ConcurrentLinkedQueue<>();
    Queue<String> timedOut = new ConcurrentLinkedQueue<>();
    // 검사기가 동시에 도는 파서를 8 개로 묶으므로 그보다 적게 쓴다.
    ForkJoinPool pool = new ForkJoinPool(6);
    try {
      pool.submit(
              () ->
                  texts.parallelStream()
                      .forEach(
                          sql -> {
                            SqlInspection inspection = INSPECTOR.inspect(type, sql);
                            if (inspection.accepted()) {
                              accepted.add(sql);
                            } else if (inspection.reason().orElseThrow()
                                == SqlRejectionReason.PARSE_TIMEOUT) {
                              timedOut.add(sql);
                            }
                          }))
          .join();
    } finally {
      pool.shutdownNow();
    }
    assertThat(timedOut).as("PARSE_TIMEOUT").isEmpty();
    return List.copyOf(accepted);
  }
}
