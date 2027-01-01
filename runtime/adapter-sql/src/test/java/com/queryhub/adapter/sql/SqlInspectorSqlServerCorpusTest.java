package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.domain.sql.SqlRejectionReason.EMPTY_SQL;
import static com.queryhub.domain.sql.SqlRejectionReason.FORBIDDEN_FUNCTION;
import static com.queryhub.domain.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.domain.sql.SqlRejectionReason.LOCKING_CLAUSE;
import static com.queryhub.domain.sql.SqlRejectionReason.MULTIPLE_STATEMENTS;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.domain.sql.SqlRejectionReason.PARSE_FAILED;
import static com.queryhub.domain.sql.SqlRejectionReason.POSITIONAL_PARAMETER;
import static com.queryhub.domain.sql.SqlRejectionReason.SELECT_INTO;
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
 * #RESERVED_KEYWORDS} 는 Microsoft 의 예약어 목록을 이 시험이 따로 적어 둔 사본이다. JSqlParser 가 다음 문장을 피연산자로 읽는 글은
 * {@link SecondStatementSweepTest} 가, 그것을 막는 두 겹은 {@link SqlServerSelectRulesTest} 가 본다 (P2-05
 * cycle 3).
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
            "SELECT xp_cmdshell, [openquery] FROM t"),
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
            "SELECT a, x.value FROM t CROSS APPLY string_split(s, ',') x"),
        // P2-05 cycle 3, AC22: 낱말의 겹과 모양의 겹 곁의 받는 구문.
        accept(
            MS,
            "parameters named like reserved words",
            "SELECT a FROM t WHERE a = :end AND b BETWEEN :from AND :to AND c IN (:select)",
            "end",
            "from",
            "to",
            "select"),
        accept(MS, "DISTINCT and TOP", "SELECT DISTINCT TOP (5) a FROM t"),
        accept(MS, "TOP WITH TIES", "SELECT TOP 5 WITH TIES a FROM t ORDER BY a"),
        accept(MS, "TOP then a subquery", "SELECT TOP 5 (SELECT MAX(b) FROM u) AS m, a FROM t"),
        accept(MS, "INNER MERGE JOIN", "SELECT t.a FROM t INNER MERGE JOIN u ON t.a = u.a"),
        accept(
            MS,
            "join hints LOOP and HASH",
            "SELECT t.a FROM t INNER LOOP JOIN u ON t.a = u.a LEFT OUTER HASH JOIN v ON v.a "
                + "= t.a"),
        accept(
            MS,
            "all kinds of joins",
            "SELECT * FROM t LEFT JOIN u ON t.a = u.a RIGHT OUTER JOIN v ON v.a = t.a FULL "
                + "JOIN w ON w.a = t.a CROSS JOIN x"),
        accept(
            MS,
            "two CTEs with columns",
            "WITH c (a) AS (SELECT 1), d (b) AS (SELECT a FROM c) SELECT a, b FROM c, d"),
        accept(MS, "CTE, then a parenthesized SELECT", "WITH c AS (SELECT 1 a) (SELECT a FROM c)"),
        accept(
            MS,
            "UNION, EXCEPT, INTERSECT",
            "SELECT a FROM t UNION SELECT a FROM u EXCEPT SELECT a FROM v INTERSECT SELECT "
                + "a FROM w"),
        accept(
            MS, "parenthesized UNION", "(SELECT a FROM t) UNION ALL (SELECT a FROM u) ORDER BY a"),
        accept(
            MS,
            "nested CASE",
            "SELECT CASE a WHEN 1 THEN CASE WHEN b = 1 THEN 2 END ELSE CASE c WHEN 1 THEN 3 "
                + "END END AS s FROM t"),
        accept(
            MS,
            "window frame",
            "SELECT SUM(a) OVER (PARTITION BY b ORDER BY c ROWS BETWEEN UNBOUNDED PRECEDING "
                + "AND CURRENT ROW) FROM t"),
        accept(
            MS,
            "named window, IGNORE NULLS",
            "SELECT LAST_VALUE(a) IGNORE NULLS OVER w FROM t WINDOW w AS (PARTITION BY b "
                + "ORDER BY c)"),
        accept(
            MS,
            "OFFSET…FETCH of a UNION",
            "SELECT a FROM t UNION SELECT a FROM u ORDER BY a OFFSET 0 ROWS FETCH FIRST 1 "
                + "ROW ONLY"),
        accept(
            MS,
            "OFFSET and FETCH subqueries",
            "SELECT a FROM t ORDER BY a OFFSET (SELECT 5) ROWS FETCH NEXT (SELECT 5) ROWS "
                + "ONLY"),
        accept(
            MS,
            "PIVOT",
            "SELECT * FROM (SELECT a, b FROM t) s PIVOT (SUM(a) FOR b IN ([1], [2])) AS p"),
        accept(MS, "UNPIVOT", "SELECT * FROM t UNPIVOT (v FOR c IN (x, y)) AS u"),
        accept(MS, "TABLESAMPLE", "SELECT a FROM t TABLESAMPLE SYSTEM (10 PERCENT) REPEATABLE (5)"),
        accept(
            MS,
            "WITH (NOLOCK, INDEX) on two tables",
            "SELECT t.a FROM t WITH (NOLOCK, INDEX(i)) JOIN u WITH (NOLOCK) ON t.a = u.a"),
        accept(
            MS,
            "OPTION (MERGE JOIN, HASH UNION)",
            "SELECT a FROM t OPTION (MERGE JOIN, HASH UNION)"),
        accept(
            MS,
            "OPTION (USE HINT)",
            "SELECT a FROM t OPTION (USE HINT('FORCE_LEGACY_CARDINALITY_ESTIMATION'))"),
        accept(
            MS,
            "OPTION (MAXDOP, USE HINT)",
            "SELECT a FROM t OPTION (MAXDOP 1, USE HINT('A', 'B'))"),
        accept(MS, "OPTION (USE PLAN)", "SELECT a FROM t OPTION (USE PLAN N'x')"),
        accept(
            MS,
            "OPTION with plan words",
            "SELECT a FROM t OPTION (KEEP PLAN, FORCE ORDER, OPTIMIZE FOR UNKNOWN)"),
        accept(MS, "FOR XML with directives", "SELECT a FROM t FOR XML PATH('r'), ROOT('x'), TYPE"),
        accept(
            MS, "FOR JSON PATH", "SELECT a FROM t FOR JSON PATH, ROOT('x'), INCLUDE_NULL_VALUES"),
        accept(
            MS,
            "CAST, CONVERT, TRY_CONVERT",
            "SELECT CAST(a AS decimal(10, 2)), TRY_CAST(a AS nvarchar(max)), "
                + "CONVERT(varchar(10), d, 120), TRY_CONVERT(int, a) FROM t"),
        accept(
            MS,
            "CAST to two-word types",
            "SELECT CAST(a AS double precision), CAST(b AS national char varying(10)) FROM " + "t"),
        accept(
            MS,
            "STRING_AGG WITHIN GROUP",
            "SELECT STRING_AGG(a, ',') WITHIN GROUP (ORDER BY a) FROM t GROUP BY b"),
        accept(
            MS,
            "PERCENTILE_CONT WITHIN GROUP OVER",
            "SELECT PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY a) OVER (PARTITION BY b) "
                + "FROM t"),
        accept(
            MS,
            "GROUP BY WITH ROLLUP, GROUPING SETS",
            "SELECT a FROM t GROUP BY GROUPING SETS ((a), ()) UNION ALL SELECT a FROM t "
                + "GROUP BY a WITH ROLLUP"),
        accept(
            MS,
            "quoted reserved words as names",
            "SELECT [exec], \"exec\", [select] AS [merge] FROM [order] AS [use]"),
        accept(
            MS,
            "columns named interval, limit and offset",
            "SELECT a, interval FROM t WHERE limit > 1 AND offset < 3 AND interval = 1 "
                + "GROUP BY limit"),
        accept(
            MS,
            "qualified columns named interval, limit and offset",
            "SELECT t.interval, t.limit, t.offset FROM t ORDER BY t.limit, offset, interval"),
        accept(
            MS,
            "aliases interval, offset and nextval",
            "SELECT a AS interval, b AS offset, c AS nextval FROM t"),
        accept(MS, "a quoted name prior", "SELECT a AS [prior], [prior].b FROM t AS [prior]"),
        accept(
            MS,
            "date unit words as aliases",
            "SELECT YEAR(d) year, MONTH(d) AS month, day.k FROM t JOIN dates day ON day.d = "
                + "t.d"),
        accept(MS, "a table and a column named value", "SELECT value FROM value v"),
        accept(
            MS,
            "niladic functions",
            "SELECT CURRENT_TIMESTAMP, CURRENT_USER, SESSION_USER, SYSTEM_USER, USER, "
                + "@@VERSION, @@IDENTITY"),
        accept(MS, "IDENTITYCOL and ROWGUIDCOL", "SELECT IDENTITYCOL, ROWGUIDCOL FROM t"),
        accept(
            MS,
            "full-text predicates and functions",
            "SELECT k.rank FROM CONTAINSTABLE(t, *, 'x') k JOIN t ON CONTAINS(t.a, 'y') OR "
                + "FREETEXT(t.b, 'z')"),
        accept(
            MS,
            "a table function with DEFAULT",
            "SELECT * FROM sys.dm_db_index_physical_stats(DB_ID(), DEFAULT, DEFAULT, "
                + "DEFAULT, DEFAULT) s"),
        accept(
            MS,
            "ALL, ANY, SOME, EXISTS",
            "SELECT ALL a FROM t WHERE a > ALL (SELECT 1) OR a = ANY (SELECT 2) OR a = SOME "
                + "(SELECT 3) OR NOT EXISTS (SELECT 4)"),
        accept(
            MS,
            "LIKE ESCAPE, BETWEEN, IS NOT NULL, COLLATE",
            "SELECT a FROM t WHERE a LIKE 'x!%' ESCAPE '!' AND b BETWEEN 1 AND 2 AND c IS "
                + "NOT NULL AND d = e COLLATE Latin1_General_CI_AS"),
        accept(
            MS,
            "IS DISTINCT FROM, AT TIME ZONE",
            "SELECT d AT TIME ZONE 'UTC' FROM t WHERE a IS NOT DISTINCT FROM b"),
        accept(
            MS,
            "xml and JSON functions",
            "SELECT x.value('(/a)[1]', 'int'), JSON_VALUE(j, '$.a'), JSON_OBJECT('k': a) "
                + "FROM t CROSS APPLY t.x.nodes('/a') n(c)"),
        accept(MS, "FOR BROWSE", "SELECT a FROM t FOR BROWSE"));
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
        // P2-04 cycle 3 (D-C3-1): SQL Server 는 홀로 선 CR 에서 줄 주석을 끝낸다 (2022, 16.0.4335.5 에서 한 번
        // 관찰했다).
        // 렉서는 끝나는 자리를 정하지 않고 거부한다.
        reject(
            MS,
            "a lone carriage return inside a line comment",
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
        // P2-07a: 코드의 { 는 드라이버가 고쳐 쓰는 이스케이프라 렉서가 먼저 거부한다 (전에는 파서가 읽지 못해 PARSE_FAILED).
        reject(
            MS,
            "known false reject: ODBC {ts '…'} escape",
            "SELECT {ts '2020-01-01 00:00:00'}",
            LEXICAL_ERROR),
        reject(
            MS,
            "known false reject: ODBC {d '…'} escape",
            "SELECT {d '2020-01-01'}",
            LEXICAL_ERROR),
        reject(
            MS, "known false reject: ODBC {t '…'} escape", "SELECT {t '10:00:00'}", LEXICAL_ERROR),
        // P2-05 cycle 3: JSqlParser 가 이름을 다른 DB 의 연산자나 절로 읽으면 T-SQL 에서 맞는 SELECT 도 거부한다.
        reject(
            MS,
            "known false reject: ORDER BY interval DESC (way out: [interval])",
            "SELECT a FROM t ORDER BY interval DESC",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: arithmetic on a column named prior (way out: [prior])",
            "SELECT prior + 1 FROM t",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: a table alias FINAL (way out: [final])",
            "SELECT a FROM t final",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: a table named ONLY (way out: [only])",
            "SELECT a FROM only x",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: an alias ISNULL without AS (way out: AS isnull)",
            "SELECT a isnull FROM t",
            NOT_SELECT),
        // JSqlParser 는 조인 힌트 앞의 LEFT·RIGHT 를 표의 별칭으로 읽는다 (review B3-R3).
        reject(
            MS,
            "known false reject: LEFT MERGE JOIN on a table without an alias",
            "SELECT t.a FROM t LEFT MERGE JOIN u ON t.a = u.a",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: LEFT HASH JOIN on a table without an alias",
            "SELECT t.a FROM t LEFT HASH JOIN u ON t.a = u.a",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: LEFT LOOP JOIN on a table without an alias",
            "SELECT t.a FROM t LEFT LOOP JOIN u ON t.a = u.a",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: RIGHT MERGE JOIN on a table without an alias",
            "SELECT t.a FROM t RIGHT MERGE JOIN u ON t.a = u.a",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: RIGHT HASH JOIN on a table without an alias",
            "SELECT t.a FROM t RIGHT HASH JOIN u ON t.a = u.a",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: RIGHT LOOP JOIN on a table without an alias",
            "SELECT t.a FROM t RIGHT LOOP JOIN u ON t.a = u.a",
            NOT_SELECT),
        // P2-06b (review B2-R7): 파서는 이름과 붙여 쓴 문자열 별칭을 접두사가 있는 글로 읽는다.
        reject(
            MS,
            "known false reject: a string alias glued to a column named x",
            "SELECT x'a' FROM t",
            NOT_SELECT),
        reject(
            MS,
            "known false reject: a string alias behind a column named date",
            "SELECT date 'a' FROM t",
            NOT_SELECT),
        // P2-05 cycle 4 (review A3-R1): 숫자에 붙은 낱말은 서버에게 다음 문장일 수 있다.
        reject(MS, "A3-R1 1.EDELETE", "SELECT 1.EDELETE FROM t", LEXICAL_ERROR),
        reject(MS, "A3-R1 .5EDELETE", "SELECT .5EDELETE FROM t", LEXICAL_ERROR),
        reject(MS, "A3-R1 1.5DELETE", "SELECT 1.5DELETE FROM t", LEXICAL_ERROR),
        reject(MS, "A3-R1 1.5KILL", "SELECT 1.5KILL", LEXICAL_ERROR),
        reject(MS, "A3-R1 0xDELETE", "SELECT 0xDELETE FROM t", LEXICAL_ERROR),
        // review B3-R1: 서버는 sel 이라는 프로시저를 실행한다.
        reject(MS, "B3-R1 SEL [x]", "SEL [x]", NOT_SELECT),
        reject(MS, "B3-R1 SEL 1, 2", "SEL 1, 2", NOT_SELECT),
        reject(MS, "a reserved word as an unquoted column", "SELECT openquery FROM t", NOT_SELECT));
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

  /** 위의 알려진 거짓 거부마다 사용자가 피하는 길: 대괄호로 싸거나 AS 를 쓴다. 조인 힌트는 OUTER 나 표의 별칭을 쓴다. */
  @Test
  void theWaysOutOfTheKnownFalseRejectsAreAccepted() {
    for (String sql :
        List.of(
            "SELECT a FROM t ORDER BY [interval] DESC",
            "SELECT [prior] + 1 FROM t",
            "SELECT a FROM t [final]",
            "SELECT a FROM [only] x",
            "SELECT a AS isnull FROM t",
            "SELECT x AS 'a' FROM t",
            "SELECT x 'a' FROM t",
            "SELECT date AS 'a' FROM t",
            "SELECT [date] 'a' FROM t",
            "SELECT [openquery], [key] FROM t",
            "SELECT t.a FROM t LEFT OUTER MERGE JOIN u ON t.a = u.a",
            "SELECT x.a FROM t x LEFT MERGE JOIN u ON x.a = u.a",
            "SELECT t.a FROM t LEFT OUTER HASH JOIN u ON t.a = u.a",
            "SELECT x.a FROM t x LEFT HASH JOIN u ON x.a = u.a",
            "SELECT t.a FROM t LEFT OUTER LOOP JOIN u ON t.a = u.a",
            "SELECT x.a FROM t x LEFT LOOP JOIN u ON x.a = u.a",
            "SELECT t.a FROM t RIGHT OUTER MERGE JOIN u ON t.a = u.a",
            "SELECT x.a FROM t x RIGHT MERGE JOIN u ON x.a = u.a",
            "SELECT t.a FROM t RIGHT OUTER HASH JOIN u ON t.a = u.a",
            "SELECT x.a FROM t x RIGHT HASH JOIN u ON x.a = u.a",
            "SELECT t.a FROM t RIGHT OUTER LOOP JOIN u ON t.a = u.a",
            "SELECT x.a FROM t x RIGHT LOOP JOIN u ON x.a = u.a",
            "SELECT f((SELECT 1))",
            "SELECT DATEPART(year, d), CAST(a AS int) FROM t")) {
      assertThat(INSPECTOR.inspect(MS, sql))
          .as(sql)
          .isEqualTo(SqlInspection.accept(List.of(), sql));
    }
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
          .isEqualTo(SqlInspection.accept(List.of(), "SELECT 1 [" + word + "]"));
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
          .isEqualTo(SqlInspection.accept(List.of(), "SELECT 1 shutdown FROM t"));
    }
  }
}
