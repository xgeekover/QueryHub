package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.domain.sql.SqlRejectionReason.DATA_MODIFYING_CTE;
import static com.queryhub.domain.sql.SqlRejectionReason.EMPTY_SQL;
import static com.queryhub.domain.sql.SqlRejectionReason.FORBIDDEN_FUNCTION;
import static com.queryhub.domain.sql.SqlRejectionReason.INVALID_PARAMETER_NAME;
import static com.queryhub.domain.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.domain.sql.SqlRejectionReason.LOCKING_CLAUSE;
import static com.queryhub.domain.sql.SqlRejectionReason.MULTIPLE_STATEMENTS;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.domain.sql.SqlRejectionReason.PARSE_FAILED;
import static com.queryhub.domain.sql.SqlRejectionReason.POSITIONAL_PARAMETER;
import static com.queryhub.domain.sql.SqlRejectionReason.SELECT_INTO;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AC11·AC12 (PostgreSQL): 받아야 하는 구문은 ACCEPT 와 매개변수 이름, 거부해야 하는 문장은 고정한 이유 하나.
 *
 * <p>「known false reject」 이름표의 사례는 읽기만 하는 SQL 이지만 검사기가 거부하는 것이다 (JSqlParser 5.4 가 읽지 못하거나, 검사기가 모르는
 * 노드라 닫힌 쪽으로 실패한다). ADR-036 이 이 목록을 적는다.
 */
class SqlInspectorPostgreSqlCorpusTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;

  static List<Case> accepts() {
    return List.of(
        accept(PG, "CTE", "WITH c AS (SELECT a FROM t) SELECT a FROM c WHERE a = :id", "id"),
        accept(
            PG,
            "recursive CTE",
            "WITH RECURSIVE r(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r WHERE n < 5)"
                + " SELECT n FROM r"),
        accept(
            PG,
            "window function",
            "SELECT a, row_number() OVER (PARTITION BY b ORDER BY c) AS rn FROM t"),
        accept(
            PG,
            "named window",
            "SELECT sum(a) OVER w FROM t"
                + " WINDOW w AS (PARTITION BY b ORDER BY c ROWS BETWEEN 1 PRECEDING AND CURRENT ROW)"),
        accept(PG, "UNION ALL", "SELECT a FROM t UNION ALL SELECT a FROM u"),
        accept(
            PG,
            "INTERSECT and EXCEPT",
            "SELECT a FROM t INTERSECT SELECT a FROM u EXCEPT SELECT a FROM v"),
        accept(PG, "subquery", "SELECT a FROM t WHERE b IN (SELECT b FROM u WHERE c = :c)", "c"),
        accept(PG, "CASE", "SELECT CASE WHEN a > 0 THEN 'p' ELSE 'n' END AS s FROM t"),
        accept(
            PG,
            ":name and IN (:ids)",
            "SELECT a FROM t WHERE b = :name AND c IN (:ids) AND d = :name",
            "name",
            "ids"),
        accept(PG, ":: cast", "SELECT a::text, :p::int FROM t", "p"),
        accept(PG, "LATERAL", "SELECT * FROM t, LATERAL (SELECT * FROM u WHERE u.id = t.id) l"),
        accept(
            PG,
            "LATERAL table function",
            "SELECT * FROM t CROSS JOIN LATERAL generate_series(1, 3) g"),
        accept(PG, "LIMIT/OFFSET", "SELECT a FROM t LIMIT 10 OFFSET 5"),
        accept(PG, "LIMIT/OFFSET parameters", "SELECT a FROM t LIMIT :n OFFSET :o", "n", "o"),
        accept(PG, "OFFSET…FETCH", "SELECT a FROM t OFFSET 5 ROWS FETCH NEXT 10 ROWS ONLY"),
        accept(PG, "parenthesed SELECT", "(SELECT 1)"),
        accept(PG, "VALUES in FROM", "SELECT * FROM (VALUES (1, 2)) AS v(a, b)"),
        accept(PG, "escape string", "SELECT E'x\\n' AS s"),
        accept(PG, "dollar quote", "SELECT $$x$$ AS s"),
        accept(
            PG,
            "aggregates",
            "SELECT count(*) FILTER (WHERE a > 1), array_agg(b ORDER BY b), string_agg(c, ',')"
                + " FROM t GROUP BY d HAVING count(*) > 1"),
        accept(
            PG,
            "built-in functions",
            "SELECT now(), current_date, coalesce(a, 0), date_trunc('day', ts),"
                + " extract(year FROM ts), cast(a AS bigint) FROM t"),
        accept(PG, "JSON and arrays", "SELECT j->>'k', j #> '{a}', ARRAY[1, 2], a[1] FROM t"),
        accept(
            PG, "DISTINCT ON", "SELECT DISTINCT ON (a) a, b FROM t ORDER BY a, b DESC NULLS LAST"),
        accept(
            PG,
            "EXISTS and BETWEEN",
            "SELECT a FROM t WHERE EXISTS (SELECT 1 FROM u WHERE u.a = t.a) AND b BETWEEN 1 AND 2"),
        accept(PG, "joins", "SELECT a FROM t1 JOIN t2 USING (a) LEFT JOIN t3 ON t3.b = t1.b"),
        accept(PG, "TABLESAMPLE", "SELECT a FROM t TABLESAMPLE SYSTEM (10)"),
        accept(PG, "AT TIME ZONE", "SELECT ts AT TIME ZONE 'UTC' FROM t"),
        accept(
            PG, "WITH ORDINALITY", "SELECT * FROM unnest(ARRAY[1, 2]) WITH ORDINALITY AS x(v, n)"),
        accept(PG, "an uncalled column named like a forbidden function", "SELECT pg_sleep FROM t"),
        accept(
            PG,
            "R3 control: E-string with an escaped quote, then a comment",
            "SELECT E'\\'' AS a FROM t --'"),
        accept(PG, "a line comment ended by a carriage return", "SELECT 1 -- x\rFROM t"),
        // P2-04 cycle 2, review A R13: 자리표 '0' 의 INTERVAL 은 안전하다 (IntervalQualifier 를 순회가 안다).
        accept(PG, "R13 INTERVAL '1' DAY", "SELECT now() + INTERVAL '1' DAY"),
        accept(PG, "INTERVAL ... TO SECOND(3)", "SELECT INTERVAL '1' DAY TO SECOND(3)"),
        accept(PG, "numeric(10, 2) cast", "SELECT CAST(a AS numeric(10, 2)) FROM t"),
        accept(
            PG,
            "a read-only view next to the R9 names",
            "SELECT slot_name FROM pg_replication_slots"),
        accept(
            PG,
            "read-only functions next to the older R9 names",
            "SELECT pg_is_in_backup(), pg_is_wal_replay_paused(), pg_last_wal_replay_lsn()"),
        // ASCII 밖의 글자 규칙은 MariaDB 와 SQL Server 에만 쓴다 (PostgreSQL 은 R10 의 두 꼴만 본다).
        accept(PG, "a user function with a non-ASCII name", "SELECT café(1)"));
  }

  static List<Case> rejects() {
    return List.of(
        reject(PG, "INSERT", "INSERT INTO t VALUES (1)", NOT_SELECT),
        reject(PG, "UPDATE", "UPDATE t SET a = 1", NOT_SELECT),
        reject(PG, "DELETE", "DELETE FROM t", NOT_SELECT),
        reject(
            PG,
            "MERGE",
            "MERGE INTO t USING u ON t.id = u.id WHEN MATCHED THEN UPDATE SET a = 1",
            NOT_SELECT),
        reject(PG, "CREATE", "CREATE TABLE x (a int)", NOT_SELECT),
        reject(PG, "ALTER", "ALTER TABLE t ADD COLUMN b int", NOT_SELECT),
        reject(PG, "DROP", "DROP TABLE t", NOT_SELECT),
        reject(PG, "TRUNCATE", "TRUNCATE TABLE t", NOT_SELECT),
        reject(PG, "CALL", "CALL p()", NOT_SELECT),
        reject(
            PG, "DO (JSqlParser cannot parse it)", "DO $$ BEGIN PERFORM 1; END $$", PARSE_FAILED),
        reject(PG, "COPY (JSqlParser cannot parse it)", "COPY t TO '/tmp/x'", PARSE_FAILED),
        reject(PG, "SET", "SET search_path = x", NOT_SELECT),
        reject(PG, "GRANT", "GRANT SELECT ON t TO u", NOT_SELECT),
        reject(PG, "REVOKE", "REVOKE SELECT ON t FROM u", NOT_SELECT),
        reject(PG, "EXPLAIN ANALYZE", "EXPLAIN ANALYZE SELECT 1", NOT_SELECT),
        reject(PG, "LOCK TABLE", "LOCK TABLE t IN EXCLUSIVE MODE", NOT_SELECT),
        reject(PG, "COMMIT", "COMMIT", NOT_SELECT),
        reject(PG, "ROLLBACK", "ROLLBACK", NOT_SELECT),
        reject(PG, "BEGIN (JSqlParser cannot parse it)", "BEGIN", PARSE_FAILED),
        reject(PG, "TABLE t (not a SELECT form)", "TABLE t", NOT_SELECT),
        reject(PG, "top-level VALUES", "VALUES (1)", NOT_SELECT),
        reject(PG, "SELECT INTO a table", "SELECT a INTO b FROM t", SELECT_INTO),
        reject(
            PG,
            "SELECT INTO TEMP (JSqlParser cannot parse it)",
            "SELECT a INTO TEMP b FROM t",
            PARSE_FAILED),
        reject(
            PG,
            "SELECT INTO in a set operation",
            "SELECT a FROM t UNION SELECT a INTO b FROM u",
            SELECT_INTO),
        reject(PG, "FOR UPDATE", "SELECT a FROM t FOR UPDATE", LOCKING_CLAUSE),
        reject(PG, "FOR SHARE", "SELECT a FROM t FOR SHARE", LOCKING_CLAUSE),
        reject(PG, "FOR NO KEY UPDATE", "SELECT a FROM t FOR NO KEY UPDATE", LOCKING_CLAUSE),
        reject(PG, "FOR KEY SHARE", "SELECT a FROM t FOR KEY SHARE", LOCKING_CLAUSE),
        reject(
            PG, "FOR UPDATE SKIP LOCKED", "SELECT a FROM t FOR UPDATE SKIP LOCKED", LOCKING_CLAUSE),
        reject(PG, "FOR UPDATE NOWAIT", "SELECT a FROM t FOR UPDATE NOWAIT", LOCKING_CLAUSE),
        reject(PG, "FOR UPDATE OF", "SELECT a FROM t FOR UPDATE OF t", LOCKING_CLAUSE),
        reject(
            PG,
            "FOR UPDATE in a subquery",
            "SELECT * FROM (SELECT a FROM t FOR UPDATE) x",
            LOCKING_CLAUSE),
        reject(
            PG,
            "FOR UPDATE in a CTE",
            "WITH c AS (SELECT a FROM t FOR UPDATE) SELECT a FROM c",
            LOCKING_CLAUSE),
        reject(
            PG,
            "FOR SHARE in a WHERE subquery",
            "SELECT a FROM t WHERE b IN (SELECT b FROM u FOR SHARE)",
            LOCKING_CLAUSE),
        reject(
            PG,
            "data-modifying CTE (DELETE)",
            "WITH d AS (DELETE FROM t RETURNING *) SELECT * FROM d",
            DATA_MODIFYING_CTE),
        reject(
            PG,
            "data-modifying CTE (INSERT)",
            "WITH d AS (INSERT INTO t VALUES (1) RETURNING *) SELECT * FROM d",
            DATA_MODIFYING_CTE),
        reject(
            PG,
            "data-modifying CTE (UPDATE)",
            "WITH d AS (UPDATE t SET a = 1 RETURNING *) SELECT * FROM d",
            DATA_MODIFYING_CTE),
        reject(
            PG,
            "data-modifying CTE nested in a FROM subquery",
            "SELECT * FROM (WITH d AS (DELETE FROM t RETURNING *) SELECT * FROM d) x",
            DATA_MODIFYING_CTE),
        reject(
            PG,
            "data-modifying CTE nested in a CTE",
            "WITH a AS (WITH d AS (DELETE FROM t RETURNING *) SELECT * FROM d) SELECT * FROM a",
            DATA_MODIFYING_CTE),
        reject(
            PG,
            "data-modifying CTE nested in a WHERE subquery",
            "SELECT a FROM t WHERE a IN (WITH d AS (DELETE FROM u RETURNING a) SELECT a FROM d)",
            DATA_MODIFYING_CTE),
        reject(PG, "positional ?", "SELECT a FROM t WHERE b = ?", POSITIONAL_PARAMETER),
        reject(PG, "positional $1", "SELECT a FROM t WHERE b = $1", POSITIONAL_PARAMETER),
        reject(PG, "positional :1", "SELECT a FROM t WHERE b = :1", POSITIONAL_PARAMETER),
        reject(
            PG, "invalid parameter name", "SELECT a FROM t WHERE b = :é", INVALID_PARAMETER_NAME),
        reject(PG, "two statements", "SELECT 1; SELECT 2", MULTIPLE_STATEMENTS),
        reject(PG, "trailing ;", "SELECT 1;", MULTIPLE_STATEMENTS),
        reject(PG, "unpaired surrogate", "SELECT '\uD800' AS s", LEXICAL_ERROR),
        reject(PG, "unterminated string", "SELECT 'x", LEXICAL_ERROR),
        reject(PG, "empty", "", EMPTY_SQL),
        reject(PG, "blank", " \n\t ", EMPTY_SQL),
        reject(PG, "comment only", "-- only a comment\n/* and another */", EMPTY_SQL),
        reject(PG, "unparsable", "SELEC 1", PARSE_FAILED),
        reject(PG, "unparsable SELECT", "SELECT FROM WHERE", PARSE_FAILED),
        reject(PG, "forbidden function", "SELECT pg_sleep(1)", FORBIDDEN_FUNCTION),
        // P2-04 리뷰 R3·R5 (cycle 1 에서 ACCEPT): JSqlParser 가 주석·문자열을 DB 와 다르게 읽어 코드가 숨었다. 이제 파서는 렉서가
        // 만든
        // 파서용 글을 읽는다 (사람의 결정 Q3).
        reject(
            PG,
            "R3 E'\\'' hides SELECT INTO from the parser",
            "SELECT E'\\'' INTO newtab FROM t --'",
            SELECT_INTO),
        reject(
            PG,
            "R3 E'\\'' hides FOR UPDATE from the parser",
            "SELECT E'\\'' FROM t FOR UPDATE --'",
            LOCKING_CLAUSE),
        reject(
            PG,
            "R3 E'\\'' hides pg_sleep from the parser",
            "SELECT E'\\'' , pg_sleep(5) --'",
            FORBIDDEN_FUNCTION),
        reject(
            PG,
            "R3 E'a\\'' hides pg_sleep from the parser",
            "SELECT E'a\\'' , pg_sleep(5) --'",
            FORBIDDEN_FUNCTION),
        reject(PG, "R5 U&\"…\" spells pg_sleep", "SELECT U&\"pg_sl\\0065ep\"(5)", LEXICAL_ERROR),
        reject(
            PG,
            "R5 U&\"…\" spells pg_read_file",
            "SELECT U&\"\\0070g_read_file\"('/etc/passwd')",
            LEXICAL_ERROR),
        reject(
            PG,
            "R5 U&\"…\" spells set_config",
            "SELECT U&\"set_confi\\0067\"('a.b','x',false)",
            LEXICAL_ERROR),
        reject(
            PG,
            "R5 schema-qualified U&\"…\"",
            "SELECT pg_catalog.U&\"pg_sl\\0065ep\"(1)",
            LEXICAL_ERROR),
        reject(
            PG,
            "known false reject: a U&'…' string (unicode escapes are not decoded)",
            "SELECT U&'\\0041' AS s",
            LEXICAL_ERROR),
        reject(PG, "// is a parser-only comment", "SELECT 1 // pg_sleep(1)", LEXICAL_ERROR),
        reject(
            PG,
            "a carriage return ends a line comment for the server",
            "SELECT 1 -- x\r, pg_sleep(1)",
            FORBIDDEN_FUNCTION),
        reject(
            PG,
            "known false reject: a doubled quote in a quoted identifier",
            "SELECT \"a\"\"b\" FROM t",
            LEXICAL_ERROR),
        // 규칙의 순서: 앞의 규칙이 이긴다 (SqlInspector 의 Javadoc).
        reject(PG, "order: lexical error before ;", "SELECT 1; SELECT 'x", LEXICAL_ERROR),
        reject(PG, "order: ; before ?", "SELECT ?; SELECT 2", MULTIPLE_STATEMENTS),
        reject(PG, "order: ? before an invalid name", "SELECT ?, :é", POSITIONAL_PARAMETER),
        reject(PG, "order: parse failure after the lexer", "SELEC :a", PARSE_FAILED),
        reject(
            PG,
            "order: data-modifying CTE before FOR UPDATE",
            "WITH d AS (DELETE FROM t RETURNING *) SELECT * FROM d FOR UPDATE",
            DATA_MODIFYING_CTE),
        reject(
            PG,
            "order: SELECT INTO before FOR UPDATE",
            "SELECT a INTO b FROM t FOR UPDATE",
            SELECT_INTO),
        reject(
            PG,
            "order: FOR UPDATE before a forbidden function",
            "SELECT pg_sleep(1) FROM t FOR UPDATE",
            LOCKING_CLAUSE),
        // P2-04 cycle 2, review A R8: 날 글 필드 (식이 순회에 보이지 않는다).
        reject(
            PG,
            "R8 AT (TIMESTAMP => call)",
            "SELECT a FROM t AT (TIMESTAMP => pg_sleep(1))",
            NOT_SELECT),
        reject(
            PG,
            "R8 a call hidden in a type argument",
            "SELECT CAST(a AS varchar(pg_sleep(1))) FROM t",
            NOT_SELECT),
        reject(
            PG,
            "R8 a call hidden in a :: type argument",
            "SELECT a::numeric(pg_sleep(1), 2) FROM t",
            NOT_SELECT),
        reject(PG, "R8 COMMENT after a column", "SELECT a COMMENT 'x' FROM t", NOT_SELECT),
        reject(
            PG,
            "R13 an INTERVAL next to a call",
            "SELECT INTERVAL '1' || pg_sleep(1) DAY",
            FORBIDDEN_FUNCTION),
        // review A R9: 목록에 더한 함수.
        reject(PG, "R9 pg_try_advisory_lock", "SELECT pg_try_advisory_lock(1)", FORBIDDEN_FUNCTION),
        reject(
            PG,
            "R9 pg_try_advisory_xact_lock",
            "SELECT pg_try_advisory_xact_lock(1)",
            FORBIDDEN_FUNCTION),
        reject(PG, "R9 txid_current", "SELECT txid_current()", FORBIDDEN_FUNCTION),
        reject(
            PG,
            "A-R1 x.ts_stat",
            "SELECT x.ts_stat FROM concat('SELECT to_tsvector(''a'')') x",
            FORBIDDEN_FUNCTION),
        reject(
            PG,
            "A-R1 (식).pg_read_file",
            "SELECT ('/etc/passwd'::text).pg_read_file",
            FORBIDDEN_FUNCTION),
        reject(
            PG,
            "A-R1 (x).ts_stat.word",
            "SELECT (x).ts_stat.word FROM concat('SELECT 1') x",
            FORBIDDEN_FUNCTION),
        reject(PG, "A-R1 :p.pg_sleep", "SELECT :p.pg_sleep", FORBIDDEN_FUNCTION),
        reject(PG, "R9 pg_stat_reset", "SELECT pg_stat_reset()", FORBIDDEN_FUNCTION),
        reject(
            PG,
            "R9 pg_create_logical_replication_slot",
            "SELECT pg_create_logical_replication_slot('s', 'pgoutput')",
            FORBIDDEN_FUNCTION),
        reject(
            PG,
            "R9 pg_logical_slot_get_changes",
            "SELECT * FROM pg_logical_slot_get_changes('s', NULL, NULL)",
            FORBIDDEN_FUNCTION),
        reject(PG, "R9 pg_current_xact_id", "SELECT pg_current_xact_id()", FORBIDDEN_FUNCTION),
        reject(PG, "R9 pg_backup_start", "SELECT pg_backup_start('x')", FORBIDDEN_FUNCTION),
        reject(
            PG,
            "R9 pg_replication_origin_create",
            "SELECT pg_replication_origin_create('o')",
            FORBIDDEN_FUNCTION),
        // review A R10: 대문자가 ASCII 인 글자.
        reject(PG, "R10 pg_ſleep", "SELECT pg_ſleep(1)", FORBIDDEN_FUNCTION),
        // review A R9 의 후속 결정: 옛 버전 이름의 같은 함수.
        reject(PG, "R9 pg_start_backup", "SELECT pg_start_backup('x')", FORBIDDEN_FUNCTION),
        reject(PG, "R9 pg_stop_backup", "SELECT pg_stop_backup()", FORBIDDEN_FUNCTION),
        reject(PG, "R9 pg_switch_xlog", "SELECT pg_switch_xlog()", FORBIDDEN_FUNCTION),
        reject(PG, "R9 pg_wal_replay_pause", "SELECT pg_wal_replay_pause()", FORBIDDEN_FUNCTION),
        reject(
            PG, "R9 pg_xlog_replay_resume", "SELECT pg_xlog_replay_resume()", FORBIDDEN_FUNCTION));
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
}
