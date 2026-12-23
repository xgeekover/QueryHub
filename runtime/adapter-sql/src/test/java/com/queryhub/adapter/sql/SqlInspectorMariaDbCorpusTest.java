package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.application.sql.SqlRejectionReason.EMPTY_SQL;
import static com.queryhub.application.sql.SqlRejectionReason.EXECUTABLE_COMMENT;
import static com.queryhub.application.sql.SqlRejectionReason.FORBIDDEN_FUNCTION;
import static com.queryhub.application.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.application.sql.SqlRejectionReason.LOCKING_CLAUSE;
import static com.queryhub.application.sql.SqlRejectionReason.MULTIPLE_STATEMENTS;
import static com.queryhub.application.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.application.sql.SqlRejectionReason.PARSE_FAILED;
import static com.queryhub.application.sql.SqlRejectionReason.POSITIONAL_PARAMETER;
import static com.queryhub.application.sql.SqlRejectionReason.SELECT_INTO;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AC11·AC12 (MariaDB): 받아야 하는 구문과 거부해야 하는 문장.
 *
 * <p>JSqlParser 5.4 는 MariaDB 의 사용자 변수({@code @v})가 든 SELECT 를 읽지 못한다: INTO @v 와 {@code @v := 1} 은
 * PARSE_FAILED 다. LOCK IN SHARE MODE 도 PARSE_FAILED 다. 둘 다 거부이므로 받아들이는 일은 없다.
 */
class SqlInspectorMariaDbCorpusTest {

  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  static List<Case> accepts() {
    return List.of(
        accept(MARIA, "CTE", "WITH c AS (SELECT a FROM t) SELECT a FROM c WHERE a = :id", "id"),
        accept(MARIA, "window function", "SELECT a, ROW_NUMBER() OVER (ORDER BY b) AS r FROM t"),
        accept(MARIA, "UNION ALL", "SELECT a FROM t UNION ALL SELECT a FROM u"),
        accept(MARIA, "subquery", "SELECT a FROM t WHERE b IN (SELECT b FROM u WHERE c = :c)", "c"),
        accept(MARIA, "CASE", "SELECT CASE WHEN a > 0 THEN 'p' ELSE 'n' END AS s FROM t"),
        accept(
            MARIA,
            ":name and IN (:ids)",
            "SELECT a FROM t WHERE b = :name AND c IN (:ids)",
            "name",
            "ids"),
        accept(MARIA, "LIMIT", "SELECT a FROM t LIMIT 10"),
        accept(MARIA, "LIMIT offset, count", "SELECT a FROM t LIMIT 5, 10"),
        accept(MARIA, "LIMIT parameter", "SELECT a FROM t LIMIT :n", "n"),
        accept(MARIA, "backtick identifiers", "SELECT `a` FROM `t`"),
        accept(MARIA, "backslash-escaped quote", "SELECT 'it\\'s' AS s"),
        accept(MARIA, "backslash-escaped backslash", "SELECT 'a\\\\b' AS s"),
        accept(MARIA, "backslash escape hides a ;", "SELECT 'x\\'; DROP TABLE t; -- ' AS s"),
        accept(MARIA, "GROUP_CONCAT", "SELECT group_concat(a SEPARATOR ',') FROM t"),
        accept(MARIA, "index hint", "SELECT a FROM t USE INDEX (i)"),
        accept(
            MARIA,
            "built-in functions",
            "SELECT date_format(d, '%Y'), ifnull(a, 0), concat(a, b) FROM t"),
        accept(MARIA, "an uncalled column named like a forbidden function", "SELECT sleep FROM t"),
        accept(MARIA, "a table named like a forbidden function", "SELECT a FROM sleep"),
        accept(
            MARIA, "R1 control: /* /* */ is one comment", "SELECT a FROM t /* /* */ WHERE 1 = 1"),
        accept(MARIA, "R2 control: -- and a space is a comment", "SELECT 1 -- sleep(5)"),
        accept(MARIA, "# is a comment", "SELECT 1 # sleep(5)"),
        // P2-04 cycle 2, review A R13: 숫자 INTERVAL (IntervalQualifier 를 순회가 안다).
        accept(MARIA, "R13 INTERVAL 1 DAY", "SELECT NOW() + INTERVAL 1 DAY"),
        accept(MARIA, "an uncalled column with a non-ASCII name", "SELECT größe FROM t"),
        accept(MARIA, "GROUP_CONCAT SEPARATOR", "SELECT GROUP_CONCAT(a SEPARATOR ',') FROM t"));
  }

  static List<Case> rejects() {
    return List.of(
        reject(MARIA, "INSERT", "INSERT INTO t VALUES (1)", NOT_SELECT),
        reject(MARIA, "UPDATE", "UPDATE t SET a = 1", NOT_SELECT),
        reject(MARIA, "DELETE", "DELETE FROM t", NOT_SELECT),
        reject(MARIA, "CREATE", "CREATE TABLE x (a int)", NOT_SELECT),
        reject(MARIA, "DROP", "DROP TABLE t", NOT_SELECT),
        reject(MARIA, "TRUNCATE", "TRUNCATE TABLE t", NOT_SELECT),
        reject(MARIA, "CALL", "CALL p()", NOT_SELECT),
        reject(MARIA, "USE", "USE db", NOT_SELECT),
        reject(MARIA, "SET", "SET @a = 1", NOT_SELECT),
        reject(MARIA, "GRANT", "GRANT SELECT ON t TO u", NOT_SELECT),
        reject(MARIA, "COMMIT", "COMMIT", NOT_SELECT),
        reject(MARIA, "ROLLBACK", "ROLLBACK", NOT_SELECT),
        reject(
            MARIA, "LOCK TABLES (JSqlParser cannot parse it)", "LOCK TABLES t READ", PARSE_FAILED),
        reject(MARIA, "HANDLER (JSqlParser cannot parse it)", "HANDLER t OPEN", PARSE_FAILED),
        reject(MARIA, "INTO OUTFILE (end)", "SELECT a FROM t INTO OUTFILE '/tmp/x'", SELECT_INTO),
        reject(
            MARIA, "INTO OUTFILE (middle)", "SELECT a INTO OUTFILE '/tmp/x' FROM t", SELECT_INTO),
        reject(MARIA, "INTO DUMPFILE", "SELECT a FROM t INTO DUMPFILE '/tmp/x'", SELECT_INTO),
        reject(
            MARIA,
            "INTO OUTFILE in a subquery branch",
            "SELECT a FROM t UNION SELECT a FROM u INTO OUTFILE '/tmp/x'",
            SELECT_INTO),
        reject(
            MARIA,
            "INTO @var (JSqlParser cannot parse it)",
            "SELECT a INTO @v FROM t",
            PARSE_FAILED),
        reject(MARIA, "@var := (JSqlParser cannot parse it)", "SELECT @v := 1", PARSE_FAILED),
        reject(
            MARIA,
            "known false reject: reading a user variable (JSqlParser cannot parse it)",
            "SELECT @v",
            PARSE_FAILED),
        reject(MARIA, "FOR UPDATE", "SELECT a FROM t FOR UPDATE", LOCKING_CLAUSE),
        reject(MARIA, "FOR SHARE", "SELECT a FROM t FOR SHARE", LOCKING_CLAUSE),
        reject(
            MARIA,
            "LOCK IN SHARE MODE (JSqlParser cannot parse it)",
            "SELECT a FROM t LOCK IN SHARE MODE",
            PARSE_FAILED),
        reject(MARIA, "executable comment", "SELECT /*!50000 1 */", EXECUTABLE_COMMENT),
        reject(
            MARIA,
            "executable comment hiding a statement",
            "SELECT 1 /*!50000 ; DROP TABLE t */",
            EXECUTABLE_COMMENT),
        reject(MARIA, "positional ?", "SELECT a FROM t WHERE b = ?", POSITIONAL_PARAMETER),
        reject(MARIA, "two statements", "SELECT 1; SELECT 2", MULTIPLE_STATEMENTS),
        reject(MARIA, "trailing ;", "SELECT 1;", MULTIPLE_STATEMENTS),
        reject(MARIA, "unpaired surrogate", "SELECT '\uD800x' AS s", LEXICAL_ERROR),
        reject(MARIA, "empty", "", EMPTY_SQL),
        reject(MARIA, "comment only", "# a hash comment", EMPTY_SQL),
        reject(MARIA, "unparsable", "SELECT FROM WHERE", PARSE_FAILED),
        reject(MARIA, "forbidden function", "SELECT SLEEP(1)", FORBIDDEN_FUNCTION),
        // P2-04 리뷰 R1·R2 (cycle 1 에서 ACCEPT): MariaDB 의 블록 주석은 중첩되지 않고, -- 는 뒤에 공백·제어 문자가 올 때만
        // 주석이다.
        // JSqlParser 는 둘 다 다르게 읽는다. 파서는 렉서가 만든 파서용 글을 읽고, 코드에 남은 -- 는 거부한다 (사람의 결정 Q3).
        reject(
            MARIA,
            "R1 nested comment hides INTO OUTFILE from the parser",
            "SELECT a FROM t /* /* */ INTO OUTFILE '/tmp/x' -- */",
            SELECT_INTO),
        reject(
            MARIA,
            "R1 nested comment hides sleep from the parser",
            "SELECT 1 /* /* */ , sleep(1) -- */",
            FORBIDDEN_FUNCTION),
        reject(
            MARIA,
            "R2 --1 then INTO OUTFILE",
            "SELECT a FROM t WHERE 1 --1 INTO OUTFILE '/tmp/x'",
            LEXICAL_ERROR),
        reject(
            MARIA,
            "R2 --1 then INTO DUMPFILE",
            "SELECT a FROM t WHERE 1 --1 INTO DUMPFILE '/tmp/x'",
            LEXICAL_ERROR),
        reject(
            MARIA,
            "R2 --1 then FOR UPDATE",
            "SELECT a FROM t WHERE 1 --1 FOR UPDATE",
            LEXICAL_ERROR),
        reject(
            MARIA,
            "R2 --1 then FOR UPDATE SKIP LOCKED",
            "SELECT a FROM t WHERE 1 --1 FOR UPDATE SKIP LOCKED",
            LEXICAL_ERROR),
        reject(
            MARIA,
            "R2 --1 then LOCK IN SHARE MODE",
            "SELECT a FROM t WHERE 1 --1 LOCK IN SHARE MODE",
            LEXICAL_ERROR),
        reject(MARIA, "R2 --sleep", "SELECT 1 --sleep(5)", LEXICAL_ERROR),
        reject(MARIA, "R2 --get_lock", "SELECT 1 --get_lock('x', 10)", LEXICAL_ERROR),
        reject(MARIA, "R2 --load_file", "SELECT 1 --load_file('/etc/passwd')", LEXICAL_ERROR),
        reject(MARIA, "R2 --nextval", "SELECT 1 --nextval(s)", LEXICAL_ERROR),
        reject(
            MARIA,
            "R2 -- and a no-break space is not a comment",
            "SELECT 1 -- sleep(5)",
            LEXICAL_ERROR),
        reject(MARIA, "known false reject: R2 1 --1 (arithmetic)", "SELECT 1 --1", LEXICAL_ERROR),
        reject(
            MARIA,
            "known false reject: R2 1 --x (arithmetic)",
            "SELECT 1 --x\nFROM dual",
            LEXICAL_ERROR),
        reject(
            MARIA,
            "PROCEDURE ANALYSE (unknown node, fail closed)",
            "SELECT a FROM t PROCEDURE ANALYSE()",
            NOT_SELECT),
        // P2-04 cycle 2, review A R8: FOR SYSTEM_TIME 의 식은 날 글로만 남는다.
        reject(
            MARIA,
            "R8 FOR SYSTEM_TIME AS OF sleep()",
            "SELECT a FROM t FOR SYSTEM_TIME AS OF sleep(5)",
            NOT_SELECT),
        reject(
            MARIA,
            "R8 FOR SYSTEM_TIME AS OF get_lock()",
            "SELECT a FROM t FOR SYSTEM_TIME AS OF get_lock('x', 0)",
            NOT_SELECT),
        reject(
            MARIA,
            "R8 aliased FOR SYSTEM_TIME AS OF sleep()",
            "SELECT a FROM t x FOR SYSTEM_TIME AS OF sleep(5)",
            NOT_SELECT),
        reject(
            MARIA,
            "known false reject: FOR SYSTEM_TIME AS OF TIMESTAMP literal",
            "SELECT a FROM t FOR SYSTEM_TIME AS OF TIMESTAMP '2020-01-01'",
            NOT_SELECT),
        reject(
            MARIA,
            "R8 a call hidden in a type argument",
            "SELECT CAST(a AS CHAR(sleep(1))) FROM t",
            NOT_SELECT),
        reject(
            MARIA,
            "R13 an INTERVAL whose value is a call",
            "SELECT NOW() + INTERVAL sleep(1) SECOND",
            FORBIDDEN_FUNCTION),
        // review A R10: 대문자가 ASCII 인 글자.
        reject(MARIA, "R10 ſleep", "SELECT ſleep(5)", FORBIDDEN_FUNCTION),
        reject(MARIA, "R10 load_fıle", "SELECT load_fıle('/etc/passwd')", FORBIDDEN_FUNCTION),
        // review A R10 의 후속 결정: 악센트를 가리지 않는 정렬 규칙에서는 ë 가 e 와, ß 가 s 와 같을 수 있다. 함수 이름의 어느 부분에든
        // ASCII 밖의 글자가 있으면 거부한다.
        reject(MARIA, "R10 slëep", "SELECT slëep(5)", FORBIDDEN_FUNCTION),
        reject(MARIA, "R10 ßleep", "SELECT ßleep(5)", FORBIDDEN_FUNCTION),
        reject(MARIA, "R10 quoted `slëep`", "SELECT `slëep`(5)", FORBIDDEN_FUNCTION),
        reject(MARIA, "R10 schema-qualified slëep", "SELECT mysql.slëep(5)", FORBIDDEN_FUNCTION),
        reject(
            MARIA,
            "R10 slëep as a window function",
            "SELECT slëep(1) OVER () FROM t",
            FORBIDDEN_FUNCTION),
        reject(
            MARIA,
            "known false reject: a user function with a non-ASCII name",
            "SELECT café(1)",
            FORBIDDEN_FUNCTION),
        // review B R8: F7 은 실행되는 주석을 빈 SQL 보다 먼저 본다.
        reject(
            MARIA,
            "an executable comment with no statement is EXECUTABLE_COMMENT, not EMPTY_SQL",
            "/*!50000 */",
            EXECUTABLE_COMMENT));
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
