package com.queryhub.adapter.sql;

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

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** AC11·AC12 (Oracle): 받아야 하는 구문과 거부해야 하는 문장. 「known false reject」 는 ADR-036 의 목록이다. */
class SqlInspectorOracleCorpusTest {

  private static final DatabaseType ORA = DatabaseType.ORACLE;

  static List<Case> accepts() {
    return List.of(
        accept(ORA, "CTE", "WITH c AS (SELECT a FROM t) SELECT a FROM c WHERE a = :id", "id"),
        accept(ORA, "window function", "SELECT a, rank() OVER (ORDER BY b) AS r FROM t"),
        accept(ORA, "UNION ALL", "SELECT a FROM t UNION ALL SELECT a FROM u"),
        accept(ORA, "MINUS", "SELECT a FROM t MINUS SELECT a FROM u"),
        accept(ORA, "subquery", "SELECT a FROM t WHERE b IN (SELECT b FROM u WHERE c = :c)", "c"),
        accept(ORA, "CASE", "SELECT CASE WHEN a > 0 THEN 'p' ELSE 'n' END AS s FROM t"),
        accept(
            ORA,
            ":name and IN (:ids)",
            "SELECT a FROM t WHERE b = :name AND c IN (:ids)",
            "name",
            "ids"),
        accept(
            ORA,
            "CONNECT BY/START WITH",
            "SELECT employee_id FROM employees START WITH manager_id IS NULL"
                + " CONNECT BY PRIOR employee_id = manager_id"),
        accept(
            ORA,
            "hierarchical functions",
            "SELECT level, sys_connect_by_path(a, '/') FROM t CONNECT BY PRIOR id = pid"),
        accept(
            ORA,
            "OFFSET…FETCH",
            "SELECT a FROM t ORDER BY a OFFSET 5 ROWS FETCH NEXT 10 ROWS ONLY"),
        accept(ORA, "FROM dual", "SELECT 1 FROM dual"),
        accept(ORA, "q-quote", "SELECT q'[it's]' FROM dual"),
        accept(
            ORA,
            "built-in functions",
            "SELECT sysdate, systimestamp, nvl(a, 0), decode(a, 1, 'x', 'y'), to_char(d, 'YYYY')"
                + " FROM t"),
        accept(ORA, "ROWNUM", "SELECT a FROM t WHERE ROWNUM <= 10"),
        accept(ORA, "old outer join", "SELECT a FROM t1, t2 WHERE t1.id = t2.id(+)"),
        accept(ORA, "optimizer hint", "SELECT /*+ INDEX(t i) */ a FROM t"),
        accept(ORA, "LISTAGG", "SELECT listagg(a, ',') WITHIN GROUP (ORDER BY a) FROM t"),
        accept(ORA, "TABLE() collection", "SELECT * FROM t, TABLE(f(t.a)) x"),
        accept(
            ORA,
            "uncalled columns named like forbidden names",
            "SELECT nextval, httpuritype FROM t"),
        accept(ORA, "q-quote with a ! delimiter", "SELECT q'!a'b!' FROM dual"),
        accept(
            ORA,
            "R1 control: /* /* */ is one comment",
            "SELECT a FROM t /* /* */ WHERE 1 = 1 -- */"),
        // 리뷰의 R4 입력 셋 ([ 다음의 ' 와 ] 다음의 공백): 첫 ]' 가 맨 끝에 있으므로 Oracle 에게 문자열 하나다. 그 안의 호출은 실행되지 않는다.
        // 실행되는 모양(q'[']' … q'[']')은 거부 말뭉치에 있다.
        accept(
            ORA,
            "R4 control: q'['] … q'[']' is one literal (the first ]' is the last one)",
            "SELECT q'['] || dbms_lock.sleep(5) || q'[']' FROM dual"),
        accept(
            ORA,
            "R4 control: Q'['] … Q'[']' is one literal",
            "SELECT Q'['] || utl_http.request('http://x') || Q'[']' FROM dual"),
        accept(
            ORA,
            "R4 control: nq'['] … nq'[']' is one literal",
            "SELECT nq'['] || dbms_lock.sleep(5) || nq'[']' FROM dual"),
        // P2-04 cycle 2, review A R13·R8: INTERVAL 과 형 인자.
        accept(
            ORA, "R13 INTERVAL YEAR TO MONTH", "SELECT INTERVAL '1-2' YEAR(3) TO MONTH FROM dual"),
        accept(ORA, "VARCHAR2(10 CHAR) cast", "SELECT CAST(a AS VARCHAR2(10 CHAR)) FROM t"),
        // ASCII 밖의 글자 규칙은 MariaDB 와 SQL Server 에만 쓴다 (Oracle 은 R10 의 두 꼴만 본다).
        accept(ORA, "a user function with a non-ASCII name", "SELECT café(1) FROM dual"));
  }

  static List<Case> rejects() {
    return List.of(
        reject(ORA, "INSERT", "INSERT INTO t VALUES (1)", NOT_SELECT),
        reject(ORA, "UPDATE", "UPDATE t SET a = 1", NOT_SELECT),
        reject(ORA, "DELETE", "DELETE FROM t", NOT_SELECT),
        reject(
            ORA,
            "MERGE",
            "MERGE INTO t USING u ON (t.id = u.id) WHEN MATCHED THEN UPDATE SET a = 1",
            NOT_SELECT),
        reject(ORA, "CREATE", "CREATE TABLE x (a NUMBER)", NOT_SELECT),
        reject(ORA, "DROP", "DROP TABLE t", NOT_SELECT),
        reject(ORA, "TRUNCATE", "TRUNCATE TABLE t", NOT_SELECT),
        reject(ORA, "CALL", "CALL p()", NOT_SELECT),
        reject(ORA, "EXEC", "EXEC p", NOT_SELECT),
        reject(ORA, "PL/SQL block BEGIN…END", "BEGIN NULL; END;", MULTIPLE_STATEMENTS),
        reject(
            ORA,
            "PL/SQL block DECLARE…",
            "DECLARE x NUMBER; BEGIN NULL; END;",
            MULTIPLE_STATEMENTS),
        reject(
            ORA,
            "PL/SQL block without ; (JSqlParser cannot parse it)",
            "BEGIN NULL END",
            PARSE_FAILED),
        reject(ORA, "LOCK TABLE", "LOCK TABLE t IN EXCLUSIVE MODE", NOT_SELECT),
        reject(ORA, "COMMIT", "COMMIT", NOT_SELECT),
        reject(ORA, "ROLLBACK", "ROLLBACK", NOT_SELECT),
        reject(ORA, "FOR UPDATE", "SELECT a FROM t FOR UPDATE", LOCKING_CLAUSE),
        reject(
            ORA, "FOR UPDATE OF … WAIT", "SELECT a FROM t FOR UPDATE OF a WAIT 5", LOCKING_CLAUSE),
        reject(ORA, "FOR UPDATE NOWAIT", "SELECT a FROM t FOR UPDATE NOWAIT", LOCKING_CLAUSE),
        reject(ORA, "positional :1", "SELECT a FROM t WHERE b = :1", POSITIONAL_PARAMETER),
        reject(ORA, "positional ?", "SELECT a FROM t WHERE b = ?", POSITIONAL_PARAMETER),
        reject(
            ORA, "two statements", "SELECT 1 FROM dual; SELECT 2 FROM dual", MULTIPLE_STATEMENTS),
        reject(ORA, "trailing ;", "SELECT 1 FROM dual;", MULTIPLE_STATEMENTS),
        reject(ORA, "unpaired surrogate", "SELECT '\uDC00' FROM dual", LEXICAL_ERROR),
        reject(ORA, "empty", "", EMPTY_SQL),
        reject(ORA, "comment only", "/* nothing */", EMPTY_SQL),
        reject(ORA, "unparsable", "SELECT FROM WHERE", PARSE_FAILED),
        reject(
            ORA,
            "forbidden package function",
            "SELECT DBMS_LOCK.SLEEP(1) FROM dual",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "forbidden function called without parentheses",
            "SELECT DBMS_RANDOM.VALUE FROM dual",
            FORBIDDEN_FUNCTION),
        reject(ORA, "sequence NEXTVAL", "SELECT s.NEXTVAL FROM dual", FORBIDDEN_FUNCTION),
        // P2-04 리뷰 R1·R4 (cycle 1 에서 ACCEPT): Oracle 의 블록 주석은 중첩되지 않고 q-quote 는 첫 닫는 글자에서 끝난다.
        // JSqlParser 는
        // 주석을 중첩해 읽고 q-quote 를 마지막 닫는 글자까지 읽는다. 파서는 렉서가 만든 파서용 글을 읽는다 (사람의 결정 Q3).
        reject(
            ORA,
            "R1 nested comment hides FOR UPDATE from the parser",
            "SELECT a FROM t /* /* */ FOR UPDATE -- */",
            LOCKING_CLAUSE),
        reject(
            ORA,
            "R1 nested comment hides dbms_lock.sleep from the parser",
            "SELECT 1 /* /* */ , dbms_lock.sleep(1) -- */\nFROM dual",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R4 q-quote closer in a comment hides FOR UPDATE",
            "SELECT q'[a]' FROM t FOR UPDATE --]'",
            LOCKING_CLAUSE),
        reject(
            ORA,
            "R4 q-quote closer in a comment hides FOR UPDATE NOWAIT",
            "SELECT q'[a]' a FROM t WHERE 1 = 1 FOR UPDATE NOWAIT --]'",
            LOCKING_CLAUSE),
        reject(
            ORA,
            "R4 q-quote closer in a comment hides a sequence NEXTVAL",
            "SELECT q'[a]', t.x.nextval FROM t --]'",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R4 q-quote closer in a comment hides TABLE(dbms_xplan.display)",
            "SELECT q'[a]' FROM t, TABLE(dbms_xplan.display) --]'",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R4 two q-quotes {} around dbms_lock.sleep",
            "SELECT q'{'}' || dbms_lock.sleep(5) || q'{'}' FROM dual",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R4 two q-quotes () around dbms_lock.sleep",
            "SELECT q'(')' || dbms_lock.sleep(5) || q'(')' FROM dual",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R4 two q-quotes [] around dbms_lock.sleep",
            "SELECT q'[']' || dbms_lock.sleep(5) || q'[']' FROM dual",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R4 two Q-quotes [] around utl_http.request",
            "SELECT Q'[']' || utl_http.request('http://x') || Q'[']' FROM dual",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R4 two nq-quotes [] around dbms_lock.sleep",
            "SELECT nq'[']' || dbms_lock.sleep(5) || nq'[']' FROM dual",
            FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "$$ is a parser-only string",
            "SELECT $$ , dbms_lock.sleep(1), $$ FROM dual",
            LEXICAL_ERROR),
        reject(
            ORA,
            "known false reject: JSON_TABLE (unknown node, fail closed)",
            "SELECT * FROM json_table('{}', '$' COLUMNS (a NUMBER PATH '$.a'))",
            NOT_SELECT),
        reject(
            ORA,
            "known false reject: a column whose name starts with DBMS_",
            "SELECT dbms_flag FROM t",
            FORBIDDEN_FUNCTION),
        // P2-04 cycle 2, review A R10: 대문자가 ASCII 인 글자.
        reject(
            ORA, "R10 dbmſ_lock.sleep", "SELECT dbmſ_lock.sleep(5) FROM dual", FORBIDDEN_FUNCTION),
        reject(
            ORA,
            "R10 dbmſ_random.value as a column",
            "SELECT a FROM t WHERE dbmſ_random.value > 0",
            FORBIDDEN_FUNCTION));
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
