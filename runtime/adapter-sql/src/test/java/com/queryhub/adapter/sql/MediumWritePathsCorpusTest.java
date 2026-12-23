package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.application.sql.SqlRejectionReason.MULTIPLE_STATEMENTS;
import static com.queryhub.application.sql.SqlRejectionReason.NOT_SELECT;
import static com.queryhub.application.sql.SqlRejectionReason.PARSE_FAILED;
import static com.queryhub.application.sql.SqlRejectionReason.SELECT_INTO;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AC13: Phase 1 의 조회 경로에서 쓰기가 남은 medium 행 7 개의 SQL 원문(통합 시험이 고정한 글)과 구분자 없는 T-SQL batch 를 검사기가
 * 거부한다.
 *
 * <p>SQL 은 그 통합 시험의 글과 같다 (표 이름 probe·qh_ddl_probe, 행 번호 21, 파일 이름의 접미사만 고정했다). 검사기를 조회 경로에 잇는 일과
 * 실제 DB 의 증명은 P2-05 다.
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
