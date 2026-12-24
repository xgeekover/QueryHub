package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.domain.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.domain.sql.SqlRejectionReason.MULTIPLE_STATEMENTS;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.domain.sql.SqlRejectionReason.PARSE_FAILED;
import static com.queryhub.domain.sql.SqlRejectionReason.SELECT_INTO;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AC13: Phase 1 의 조회 경로에서 쓰기가 남은 medium 행 7 개의 SQL 원문(통합 시험이 고정한 글)과 구분자 없는 T-SQL batch 를 검사기가
 * 거부한다.
 *
 * <p>SQL 은 그 통합 시험의 글과 같다 (표 이름 probe·qh_ddl_probe, 행 번호 21, 파일 이름의 접미사만 고정했다). 이 시험은 검사기만 본다. 조회
 * 유스케이스가 같은 글을 거부하고 DB 에 아무것도 남지 않는다는 것은 app 의 DatabaseProviderContainerTest 를 잇는 세 통합 시험이(P2-05
 * AC10), SQL Server 의 batch 는 app 의 ConnectionCatalogConfigurationTest 가 단위 시험으로만 본다 (AC7).
 */
class MediumWritePathsCorpusTest {

  static List<Case> cases() {
    return List.of(
        reject(
            DatabaseType.ORACLE,
            "P112B-1 Oracle CREATE TABLE",
            "CREATE TABLE qh_ddl_probe (id NUMBER(10))",
            NOT_SELECT),
        reject(
            DatabaseType.ORACLE,
            "P112B-10 Oracle PL/SQL COMMIT then INSERT",
            "BEGIN COMMIT; INSERT INTO probe VALUES (21); COMMIT; END;",
            MULTIPLE_STATEMENTS),
        reject(
            DatabaseType.POSTGRESQL,
            "P112B-11 PostgreSQL several statements with COMMIT",
            "SELECT 1; COMMIT; BEGIN READ WRITE; INSERT INTO probe VALUES (21); COMMIT",
            MULTIPLE_STATEMENTS),
        reject(
            DatabaseType.MARIADB,
            "P112B-12 MariaDB SET STATEMENT … FOR CREATE TABLE (JSqlParser cannot parse it)",
            "SET STATEMENT transaction_read_only=0 FOR CREATE TABLE qh_ddl_probe (id INT)",
            PARSE_FAILED),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 SQL Server batch with COMMIT then INSERT",
            "SELECT 1; COMMIT; INSERT INTO probe VALUES (21)",
            MULTIPLE_STATEMENTS),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 SQL Server batch with SET IMPLICIT_TRANSACTIONS OFF then INSERT",
            "SELECT 1; SET IMPLICIT_TRANSACTIONS OFF; INSERT INTO probe VALUES (21)",
            MULTIPLE_STATEMENTS),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less batch with COMMIT (JSqlParser cannot parse it)",
            "SELECT 1 COMMIT INSERT INTO t VALUES (1)",
            PARSE_FAILED),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less batch with SET IMPLICIT_TRANSACTIONS OFF"
                + " (JSqlParser cannot parse it)",
            "SELECT 1 SET IMPLICIT_TRANSACTIONS OFF INSERT INTO t VALUES (1)",
            PARSE_FAILED),
        // P2-05 cycle 3 (review A2-R1): JSqlParser 는 앞의 낱말을 연산자나 절로 읽어 다음 문장을 피연산자로 받는다.
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less EXEC of a string behind DIV",
            "SELECT 1 div EXEC('COMMIT; DELETE FROM t')",
            NOT_SELECT),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less EXEC of a string behind XOR",
            "SELECT 1 xor EXEC('SET NOCOUNT ON; COMMIT; DELETE FROM t; BEGIN TRAN')",
            NOT_SELECT),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less EXEC of a string behind LIMIT",
            "SELECT a FROM t limit EXEC('EXEC xp_cmdshell ''dir''')",
            NOT_SELECT),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less EXECUTE of a string behind OFFSET",
            "SELECT a FROM t offset EXECUTE('COMMIT; DELETE FROM t')",
            NOT_SELECT),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less EXEC of a string behind a column named interval",
            "SELECT 1 AS interval ORDER BY interval EXEC('COMMIT; DELETE FROM t')",
            NOT_SELECT),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less COMMIT behind DIV",
            "SELECT 1 div COMMIT",
            NOT_SELECT),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less SHUTDOWN behind REGEXP",
            "SELECT 1 regexp SHUTDOWN",
            NOT_SELECT),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less EXEC of a procedure behind DIV",
            "SELECT 1 div EXEC sp_who",
            NOT_SELECT),
        // P2-05 cycle 4 (review A3-R1, B3-R1): JSqlParser 는 숫자의 끝과 첫 낱말을 SQL Server 와 다르게 읽는다.
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less DELETE glued to a number",
            "SELECT 1.5EDELETE FROM t",
            LEXICAL_ERROR),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less DELETE glued to a number behind UNION ALL",
            "SELECT 1 a UNION ALL SELECT 1.5EDELETE FROM t WHERE id IN (SELECT 1)",
            LEXICAL_ERROR),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 separator-less SHUTDOWN glued to a number",
            "SELECT 1.5ESHUTDOWN",
            LEXICAL_ERROR),
        reject(
            DatabaseType.MSSQL,
            "P112C-1 a procedure named sel called without EXEC",
            "SEL 1",
            NOT_SELECT),
        reject(
            DatabaseType.POSTGRESQL,
            "P112C-11 PostgreSQL COPY TO PROGRAM (JSqlParser cannot parse it)",
            "COPY (SELECT 1) TO PROGRAM 'cat > /tmp/qh_copy_program_1.txt'",
            PARSE_FAILED),
        reject(
            DatabaseType.POSTGRESQL,
            "P112C-11 PostgreSQL COPY TO a server file (JSqlParser cannot parse it)",
            "COPY (SELECT 1) TO '/tmp/qh_copy_file_1.txt'",
            PARSE_FAILED),
        reject(
            DatabaseType.MARIADB,
            "P112C-12 MariaDB SELECT INTO OUTFILE",
            "SELECT 1 INTO OUTFILE '/tmp/qh_outfile_1.txt'",
            SELECT_INTO));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void rejectsEachMediumWritePathWithItsPinnedReason(Case c) {
    InspectorCorpus.assertInspects(c);
  }
}
