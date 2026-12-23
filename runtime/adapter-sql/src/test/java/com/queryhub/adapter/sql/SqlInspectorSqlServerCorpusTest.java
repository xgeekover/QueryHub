package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.application.sql.SqlRejectionReason.EMPTY_SQL;
import static com.queryhub.application.sql.SqlRejectionReason.FORBIDDEN_FUNCTION;
import static com.queryhub.application.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.application.sql.SqlRejectionReason.LOCKING_CLAUSE;
import static com.queryhub.application.sql.SqlRejectionReason.MULTIPLE_STATEMENTS;
import static com.queryhub.application.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.application.sql.SqlRejectionReason.PARSE_FAILED;
import static com.queryhub.application.sql.SqlRejectionReason.POSITIONAL_PARAMETER;
import static com.queryhub.application.sql.SqlRejectionReason.SELECT_INTO;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AC11·AC12 (SQL Server): 받아야 하는 구문과 거부해야 하는 문장.
 *
 * <p>JSqlParser 5.4 가 WITH (...) 안에서 읽는 표 힌트는 NOLOCK 과 INDEX 뿐이다: WITH
 * (UPDLOCK)·(XLOCK)·(TABLOCKX)·(HOLDLOCK) 은 PARSE_FAILED 다. WITH 없는 옛 힌트({@code FROM t (UPDLOCK)},
 * {@code FROM t x (UPDLOCK)})와 {@code OPTION (TABLE HINT(...))} 는 파서가 읽으므로 LOCKING_CLAUSE 다 (review
 * A R6).
 *
 * <p>T-SQL 은 문장 사이에 구분자가 없어도 된다. 따옴표 없는 별칭이 T-SQL 예약어이면 다음 문장이므로 NOT_SELECT 다 (review A R7). {@link
 * #RESERVED_KEYWORDS} 는 Microsoft 의 예약어 목록을 이 시험이 따로 적어 둔 사본이다.
 */
class SqlInspectorSqlServerCorpusTest {

  private static final DatabaseType MS = DatabaseType.MSSQL;

  /**
   * Microsoft Learn "Reserved keywords (Transact-SQL)" 의 사본 ("WITHIN GROUP" 은 WITHIN). 운영 상수와 따로
   * 적었다: 한쪽만 고치면 시험이 실패한다.
   */
  private static final Set<String> RESERVED_KEYWORDS =
      Set.of(
          """
          ADD ALL ALTER AND ANY AS ASC AUTHORIZATION BACKUP BEGIN BETWEEN BREAK BROWSE BULK BY
          CASCADE CASE CHECK CHECKPOINT CLOSE CLUSTERED COALESCE COLLATE COLUMN COMMIT COMPUTE
          CONSTRAINT CONTAINS CONTAINSTABLE CONTINUE CONVERT CREATE CROSS CURRENT CURRENT_DATE
          CURRENT_TIME CURRENT_TIMESTAMP CURRENT_USER CURSOR DATABASE DBCC DEALLOCATE DECLARE
          DEFAULT DELETE DENY DESC DISK DISTINCT DISTRIBUTED DOUBLE DROP DUMP ELSE END ERRLVL
          ESCAPE EXCEPT EXEC EXECUTE EXISTS EXIT EXTERNAL FETCH FILE FILLFACTOR FOR FOREIGN
          FREETEXT FREETEXTTABLE FROM FULL FUNCTION GOTO GRANT GROUP HAVING HOLDLOCK IDENTITY
          IDENTITY_INSERT IDENTITYCOL IF IN INDEX INNER INSERT INTERSECT INTO IS JOIN KEY KILL
          LEFT LIKE LINENO LOAD MERGE NATIONAL NOCHECK NONCLUSTERED NOT NULL NULLIF OF OFF OFFSETS
          ON OPEN OPENDATASOURCE OPENQUERY OPENROWSET OPENXML OPTION OR ORDER OUTER OVER PERCENT
          PIVOT PLAN PRECISION PRIMARY PRINT PROC PROCEDURE PUBLIC RAISERROR READ READTEXT
          RECONFIGURE REFERENCES REPLICATION RESTORE RESTRICT RETURN REVERT REVOKE RIGHT ROLLBACK
          ROWCOUNT ROWGUIDCOL RULE SAVE SCHEMA SECURITYAUDIT SELECT SEMANTICKEYPHRASETABLE
          SEMANTICSIMILARITYDETAILSTABLE SEMANTICSIMILARITYTABLE SESSION_USER SET SETUSER SHUTDOWN
          SOME STATISTICS SYSTEM_USER TABLE TABLESAMPLE TEXTSIZE THEN TO TOP TRAN TRANSACTION
          TRIGGER TRUNCATE TRY_CONVERT TSEQUAL UNION UNIQUE UNPIVOT UPDATE UPDATETEXT USE USER
          VALUES VARYING VIEW WAITFOR WHEN WHERE WHILE WITH WITHIN WRITETEXT
          """
              .strip()
              .split("\\s+"));

  /** 한 낱말로 실행되는 T-SQL 문장 (review A R7 의 입력과 그 곁). */
  private static final List<String> ONE_WORD_STATEMENTS =
      List.of(
          "SHUTDOWN",
          "COMMIT",
          "ROLLBACK",
          "RECONFIGURE",
          "SETUSER",
          "REVERT",
          "CHECKPOINT",
          "BREAK",
          "RETURN",
          "CONTINUE");

  static List<Case> accepts() {
    return List.of(
        accept(MS, "CTE", "WITH c AS (SELECT a FROM t) SELECT a FROM c WHERE a = :id", "id"),
        accept(MS, "window function", "SELECT a, ROW_NUMBER() OVER (ORDER BY b) AS r FROM t"),
        accept(MS, "UNION ALL", "SELECT a FROM t UNION ALL SELECT a FROM u"),
        accept(MS, "subquery", "SELECT a FROM t WHERE b IN (SELECT b FROM u WHERE c = :c)", "c"),
        accept(MS, "CASE", "SELECT CASE WHEN a > 0 THEN 'p' ELSE 'n' END AS s FROM t"),
        accept(
            MS,
            ":name and IN (:ids)",
            "SELECT a FROM t WHERE b = :name AND c IN (:ids)",
            "name",
            "ids"),
        accept(MS, "TOP", "SELECT TOP 10 a FROM t"),
        accept(MS, "TOP parameter", "SELECT TOP (:n) a FROM t", "n"),
        accept(MS, "TOP PERCENT", "SELECT TOP 10 PERCENT a FROM t"),
        accept(
            MS, "OFFSET…FETCH", "SELECT a FROM t ORDER BY a OFFSET 5 ROWS FETCH NEXT 10 ROWS ONLY"),
        accept(
            MS,
            "CROSS APPLY",
            "SELECT t.a, x.b FROM t CROSS APPLY (SELECT TOP 1 b FROM u WHERE u.id = t.id) x"),
        accept(
            MS,
            "OUTER APPLY",
            "SELECT t.a, x.b FROM t OUTER APPLY (SELECT b FROM u WHERE u.id = t.id) x"),
        accept(
            MS,
            "CROSS APPLY table function",
            "SELECT t.a, x.value FROM t CROSS APPLY string_split(t.s, ',') x"),
        accept(MS, "[bracket] identifiers", "SELECT [a b] FROM [dbo].[t]"),
        accept(MS, "N'…'", "SELECT N'한글' AS s"),
        accept(MS, "NOLOCK hint", "SELECT a FROM t WITH (NOLOCK)"),
        accept(MS, "FOR XML", "SELECT a FROM t FOR XML PATH('')"),
        accept(MS, "FOR JSON", "SELECT a FROM t FOR JSON AUTO"),
        accept(MS, "OPTION", "SELECT a FROM t OPTION (RECOMPILE)"),
        accept(
            MS,
            "built-in functions",
            "SELECT getdate(), isnull(a, 0), convert(varchar(10), d, 120), datepart(year, d),"
                + " iif(a > 1, 1, 0) FROM t"),
        accept(MS, "four-part name", "SELECT a FROM srv.db.dbo.t"),
        accept(
            MS,
            "uncalled columns named like forbidden names",
            "SELECT xp_cmdshell, openquery FROM t"),
        // P2-04 cycle 2 (review A R6·R7): 힌트·예약어 규칙 곁의 받는 구문.
        accept(MS, "OPTION (MAXDOP 1)", "SELECT a FROM t OPTION (MAXDOP 1)"),
        accept(MS, "alias then WITH (NOLOCK)", "SELECT a FROM t AS x WITH (NOLOCK)"),
        accept(MS, "bracketed reserved word alias", "SELECT 1 AS [SHUTDOWN]"),
        accept(MS, "double-quoted reserved word alias", "SELECT 1 \"COMMIT\""),
        accept(MS, "non-reserved alias GO", "SELECT 1 GO"),
        accept(MS, "derived table column aliases", "SELECT b FROM (SELECT 1 a) x (b)"),
        accept(MS, "VALUES column aliases", "SELECT b FROM (VALUES (1)) x (b)"),
        accept(MS, "table function with a literal argument", "SELECT a FROM dbo.f(1) x"),
        accept(MS, "an uncalled column with a non-ASCII name", "SELECT größe FROM t"),
        accept(
            MS,
            "APPLY with a bare column and a literal",
            "SELECT a, x.value FROM t CROSS APPLY string_split(s, ',') x"));
  }

  static List<Case> rejects() {
    return List.of(
        reject(MS, "INSERT", "INSERT INTO t VALUES (1)", NOT_SELECT),
        reject(MS, "UPDATE", "UPDATE t SET a = 1", NOT_SELECT),
        reject(MS, "DELETE", "DELETE FROM t", NOT_SELECT),
        reject(MS, "CREATE", "CREATE TABLE x (a int)", NOT_SELECT),
        reject(MS, "ALTER", "ALTER TABLE t ADD b int", NOT_SELECT),
        reject(MS, "DROP", "DROP TABLE t", NOT_SELECT),
        reject(MS, "TRUNCATE", "TRUNCATE TABLE t", NOT_SELECT),
        reject(MS, "EXEC", "EXEC p", NOT_SELECT),
        reject(MS, "EXECUTE", "EXECUTE p", NOT_SELECT),
        reject(
            MS, "EXEC of a string (JSqlParser cannot parse it)", "EXEC('SELECT 1')", PARSE_FAILED),
        reject(MS, "USE", "USE db", NOT_SELECT),
        reject(MS, "SET (JSqlParser cannot parse it)", "SET NOCOUNT ON", PARSE_FAILED),
        reject(MS, "COMMIT", "COMMIT", NOT_SELECT),
        reject(MS, "SELECT INTO a temporary table", "SELECT a INTO #tmp FROM t", SELECT_INTO),
        reject(MS, "SELECT INTO a table", "SELECT a INTO x FROM t", SELECT_INTO),
        reject(
            MS,
            "UPDLOCK hint (JSqlParser cannot parse it)",
            "SELECT a FROM t WITH (UPDLOCK)",
            PARSE_FAILED),
        reject(
            MS,
            "XLOCK hint (JSqlParser cannot parse it)",
            "SELECT a FROM t WITH (XLOCK)",
            PARSE_FAILED),
        reject(
            MS,
            "TABLOCKX hint (JSqlParser cannot parse it)",
            "SELECT a FROM t WITH (TABLOCKX)",
            PARSE_FAILED),
        reject(
            MS,
            "HOLDLOCK hint (JSqlParser cannot parse it)",
            "SELECT a FROM t WITH (HOLDLOCK)",
            PARSE_FAILED),
        reject(MS, "positional ?", "SELECT a FROM t WHERE b = ?", POSITIONAL_PARAMETER),
        reject(MS, "two statements", "SELECT 1; SELECT 2", MULTIPLE_STATEMENTS),
        reject(MS, "trailing ;", "SELECT 1;", MULTIPLE_STATEMENTS),
        reject(MS, "unpaired surrogate", "SELECT N'\uD83D' AS s", LEXICAL_ERROR),
        reject(MS, "empty", "", EMPTY_SQL),
        reject(MS, "comment only", "-- nothing", EMPTY_SQL),
        reject(MS, "unparsable", "SELEC 1", PARSE_FAILED),
        reject(MS, "OPENQUERY", "SELECT * FROM OPENQUERY(srv, 'SELECT 1')", FORBIDDEN_FUNCTION),
        reject(
            MS,
            "OPENROWSET BULK (JSqlParser cannot parse it)",
            "SELECT * FROM OPENROWSET(BULK 'c:\\x', SINGLE_CLOB) AS x",
            PARSE_FAILED),
        reject(MS, "NEXT VALUE FOR", "SELECT NEXT VALUE FOR s", FORBIDDEN_FUNCTION),
        // P2-04 cycle 2: JSqlParser 만 주석이나 인용으로 읽는 코드 (사람의 결정 Q3).
        // P2-04 cycle 3 (D-C3-1): SQL Server 가 홀로 선 CR 에서 줄 주석을 끝내는지는 확인하지 않았다. 어느 쪽이든 거부한다.
        reject(
            MS,
            "a lone carriage return inside a line comment (server rule unconfirmed)",
            "SELECT 1 -- x\r, NEXT VALUE FOR s",
            LEXICAL_ERROR),
        reject(MS, "// is a parser-only comment", "SELECT 1 // NEXT VALUE FOR s", LEXICAL_ERROR),
        reject(
            MS,
            "a backtick is a parser-only quote",
            "SELECT 1 `, NEXT VALUE FOR s, ` FROM t",
            LEXICAL_ERROR),
        reject(
            MS,
            "known false reject: a doubled ] in a bracket identifier",
            "SELECT [a]]b] FROM t",
            LEXICAL_ERROR),
        // P2-04 cycle 2, review A R6: WITH 없는 표 힌트와 OPTION (TABLE HINT).
        reject(MS, "R6 t (UPDLOCK)", "SELECT a FROM t (UPDLOCK)", LOCKING_CLAUSE),
        reject(MS, "R6 t x (UPDLOCK)", "SELECT a FROM t x (UPDLOCK)", LOCKING_CLAUSE),
        reject(MS, "R6 t AS x (XLOCK)", "SELECT a FROM t AS x (XLOCK)", LOCKING_CLAUSE),
        reject(MS, "R6 t (TABLOCKX)", "SELECT a FROM t (TABLOCKX)", LOCKING_CLAUSE),
        reject(MS, "R6 dbo.t (UPDLOCK)", "SELECT a FROM dbo.t (UPDLOCK)", LOCKING_CLAUSE),
        reject(
            MS, "R6 hint list with INDEX()", "SELECT a FROM t (UPDLOCK, INDEX(i))", LOCKING_CLAUSE),
        reject(MS, "R6 INDEX() then a hint", "SELECT a FROM t (INDEX(i), XLOCK)", LOCKING_CLAUSE),
        reject(
            MS,
            "R6 joined table hint",
            "SELECT a FROM t JOIN u (UPDLOCK) ON u.id = t.id",
            LOCKING_CLAUSE),
        reject(
            MS,
            "R6 joined table alias hint",
            "SELECT a FROM t JOIN u x (XLOCK) ON x.id = t.id",
            LOCKING_CLAUSE),
        reject(
            MS,
            "R6 OPTION (TABLE HINT)",
            "SELECT a FROM t OPTION (TABLE HINT(t, UPDLOCK))",
            LOCKING_CLAUSE),
        reject(
            MS,
            "R6 OPTION (RECOMPILE, table hint)",
            "SELECT a FROM t OPTION (RECOMPILE, table  hint(t, XLOCK))",
            LOCKING_CLAUSE),
        reject(
            MS,
            "known false reject: the old NOLOCK form without WITH",
            "SELECT a FROM t (NOLOCK)",
            LOCKING_CLAUSE),
        reject(
            MS,
            "known false reject: a table function with only bare-column arguments",
            "SELECT a FROM t CROSS APPLY dbo.f(a) x",
            LOCKING_CLAUSE),
        // review A R7: 구분자 없이 이어진 문장을 JSqlParser 가 별칭으로 읽는다.
        reject(MS, "R7 SELECT 1 SHUTDOWN", "SELECT 1 SHUTDOWN", NOT_SELECT),
        reject(MS, "R7 table alias SHUTDOWN", "SELECT a FROM t SHUTDOWN", NOT_SELECT),
        reject(MS, "R7 subquery alias SHUTDOWN", "SELECT a FROM (SELECT 1 a) SHUTDOWN", NOT_SELECT),
        reject(MS, "R7 SELECT 1 DELETE FROM t", "SELECT 1 DELETE FROM t", NOT_SELECT),
        reject(MS, "R7 second item alias", "SELECT a, b DELETE FROM t", NOT_SELECT),
        reject(MS, "R7 AS RECONFIGURE", "SELECT 1 AS RECONFIGURE", NOT_SELECT),
        reject(MS, "R7 lower-case shutdown", "SELECT 1 shutdown", NOT_SELECT),
        reject(MS, "R7 ſhutdown (folds to SHUTDOWN)", "SELECT 1 ſhutdown", NOT_SELECT),
        reject(MS, "R7 alias column HOLDLOCK", "SELECT a FROM t AS x (HOLDLOCK)", NOT_SELECT),
        // review A R8: FOR SYSTEM_TIME 의 식은 날 글로만 남는다.
        reject(
            MS,
            "R8 FOR SYSTEM_TIME AS OF NEXT VALUE FOR",
            "SELECT a FROM t FOR SYSTEM_TIME AS OF NEXT VALUE FOR s",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: FOR SYSTEM_TIME AS OF a literal",
            "SELECT a FROM t FOR SYSTEM_TIME AS OF '2020-01-01'",
            NOT_SELECT),
        // review A R10 의 후속 결정: 악센트를 가리지 않는 정렬 규칙에서는 악센트가 든 이름이 목록의 함수에 닿을 수 있다. 함수 이름에 ASCII
        // 밖의 글자가 있으면 거부한다.
        reject(MS, "R10 xp_cmdshëll", "SELECT xp_cmdshëll('dir')", FORBIDDEN_FUNCTION),
        reject(MS, "R10 ẍp_cmdshell", "SELECT ẍp_cmdshell('dir')", FORBIDDEN_FUNCTION),
        reject(MS, "R10 openquëry", "SELECT * FROM openquëry(srv, 'SELECT 1')", FORBIDDEN_FUNCTION),
        reject(
            MS,
            "known false reject: a user function with a non-ASCII name",
            "SELECT dbo.größe(a) FROM t",
            FORBIDDEN_FUNCTION),
        // 파서용 글은 문자열을 자리표 '0' 으로 바꾸므로 JSqlParser 는 ODBC 날짜·시간 이스케이프를 읽지 못한다.
        reject(
            MS,
            "known false reject: ODBC {ts '…'} escape",
            "SELECT {ts '2020-01-01 00:00:00'}",
            PARSE_FAILED),
        reject(
            MS, "known false reject: ODBC {d '…'} escape", "SELECT {d '2020-01-01'}", PARSE_FAILED),
        reject(
            MS, "known false reject: ODBC {t '…'} escape", "SELECT {t '10:00:00'}", PARSE_FAILED));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("accepts")
  void acceptsEachReadOnlyConstruct(Case c) {
    InspectorCorpus.assertInspects(c);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rejects")
  void rejectsEachStatementWithItsPinnedReason(Case c) {
    InspectorCorpus.assertInspects(c);
  }

  @Test
  void theReservedKeywordListIsMicrosoftsListAsCopiedHere() {
    assertThat(SelectShapeRules.TSQL_RESERVED_KEYWORDS).isEqualTo(RESERVED_KEYWORDS);
    assertThat(RESERVED_KEYWORDS).containsAll(ONE_WORD_STATEMENTS);
  }

  /** review A R7: 한 낱말 문장은 열 별칭 자리에서도, 표 별칭 자리에서도 NOT_SELECT 다. 괄호로 싸면 받는다. */
  @Test
  void aOneWordStatementAfterASelectIsNotAnAlias() {
    SoftAssertions softly = new SoftAssertions();
    for (String word : ONE_WORD_STATEMENTS) {
      for (String sql :
          List.of(
              "SELECT 1 " + word,
              "SELECT 1 " + word.toLowerCase(Locale.ROOT),
              "SELECT a FROM t " + word,
              "SELECT a, b " + word)) {
        softly
            .assertThat(INSPECTOR.inspect(MS, sql))
            .as(sql)
            .isEqualTo(SqlInspection.reject(NOT_SELECT));
      }
      softly
          .assertThat(INSPECTOR.inspect(MS, "SELECT 1 [" + word + "]"))
          .as("bracketed %s", word)
          .isEqualTo(SqlInspection.accept(List.of()));
    }
    softly.assertAll();
  }

  /** 예약어 별칭은 어느 것도 받지 않는다 (파서가 못 읽으면 PARSE_FAILED, 읽으면 NOT_SELECT). */
  @Test
  void noReservedWordIsAcceptedAsAnUnquotedAlias() {
    SoftAssertions softly = new SoftAssertions();
    for (String word : RESERVED_KEYWORDS) {
      for (String sql : List.of("SELECT 1 " + word, "SELECT a FROM t " + word)) {
        softly.assertThat(INSPECTOR.inspect(MS, sql).accepted()).as(sql).isFalse();
      }
    }
    softly.assertAll();
  }

  /** 다른 DB 는 문장 사이에 구분자가 있어야 하므로 이 규칙을 쓰지 않는다. */
  @Test
  void otherDatabasesKeepAcceptingTheSameAlias() {
    for (DatabaseType type :
        List.of(DatabaseType.POSTGRESQL, DatabaseType.MARIADB, DatabaseType.ORACLE)) {
      assertThat(INSPECTOR.inspect(type, "SELECT 1 shutdown FROM t"))
          .as("%s", type)
          .isEqualTo(SqlInspection.accept(List.of()));
    }
  }
}
