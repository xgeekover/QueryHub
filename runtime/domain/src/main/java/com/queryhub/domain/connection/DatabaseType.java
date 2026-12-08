package com.queryhub.domain.connection;

/**
 * 업무 DB 종류 (REQUIREMENTS 4장의 필수 지원 4종).
 *
 * <p>실제로 접속할 수 있는 종류는 등록된 DatabaseProvider 가 정한다: MariaDB 와 PostgreSQL 은 P1-07, Oracle 은 P1-10,
 * MSSQL(SQL Server)은 P1-11 부터 앱에 등록된다. 그래서 P1-11 부터 앱에는 Provider 가 없는 종류가 없다. 그 전에는 Provider 가 없는
 * 종류가 UNSUPPORTED_DATABASE_TYPE 이었다 (ORACLE 은 P1-10 전까지, MSSQL 은 P1-11 전까지).
 */
public enum DatabaseType {
  POSTGRESQL,
  MARIADB,
  ORACLE,
  MSSQL
}
