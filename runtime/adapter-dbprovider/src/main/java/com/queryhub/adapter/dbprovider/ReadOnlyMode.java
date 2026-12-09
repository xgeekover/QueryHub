package com.queryhub.adapter.dbprovider;

/**
 * 조회 경로가 한 DB 종류에서 쓰기를 막는 방법 (P1-12b F4, ADR-004 결정 2, BACKLOG P110-1). {@link
 * JdbcProviderSpi#readOnlyMode()} 가 정한다.
 */
public enum ReadOnlyMode {
  /**
   * 조회마다 읽기 전용 트랜잭션: 자동 커밋을 끄고 되돌린 다음 {@code SET TRANSACTION READ ONLY} 를 실행하고 조회한다. 끝은 어느 경우에도
   * 되돌리기다 (커밋하지 않는다). MariaDB, PostgreSQL, Oracle.
   */
  READ_ONLY_TRANSACTION,
  /**
   * 이 버전은 이 종류에서 읽기 전용 실행을 하지 않는다: 조회 경로가 연결을 빌리지 않고 UNSUPPORTED_DATABASE_TYPE 으로 거부한다. SQL Server
   * 는 늘 되돌리는 트랜잭션(AR-8 Q2)이 들어오는 P1-12c 까지 이 값이다.
   */
  NOT_AVAILABLE
}
