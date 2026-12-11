package com.queryhub.adapter.dbprovider;

/**
 * 조회 경로가 한 DB 종류에서 쓰기를 막는 방법 (P1-12b F4, ADR-004 결정 2, BACKLOG P110-1; P1-12c F8). {@link
 * JdbcProviderSpi#readOnlyMode()} 가 정한다.
 */
public enum ReadOnlyMode {
  /**
   * 조회마다 읽기 전용 트랜잭션: 자동 커밋을 끄고 되돌린 다음 {@code SET TRANSACTION READ ONLY} 를 실행하고 조회한다. 끝은 어느 경우에도
   * 되돌리기다 (커밋하지 않는다). MariaDB, PostgreSQL, Oracle.
   */
  READ_ONLY_TRANSACTION,
  /**
   * 조회마다 늘 되돌리는 트랜잭션 (P1-12c F8, AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」): 자동 커밋을 끄고 되돌린 다음 조회한다. {@code SET
   * TRANSACTION READ ONLY} 는 보내지 않는다 (그런 문장이 없는 DB 다). 끝은 어느 경우에도 되돌리기이고 {@code commit()} 과 {@code
   * setAutoCommit(true)} 는 부르지 않는다. 서버가 쓰기를 거부하지 않으므로 쓰기는 실행된 뒤 되돌려진다. 같은 호출 안의 COMMIT 이 확정한 쓰기와
   * 트랜잭션 밖의 부수 효과는 남는다 (남는 위험). SQL Server.
   */
  ROLLBACK_ONLY_TRANSACTION,
  /**
   * 이 버전은 이 종류에서 읽기 전용 실행을 하지 않는다: 조회 경로가 연결을 빌리지 않고 UNSUPPORTED_DATABASE_TYPE 으로 거부한다. P1-12c 부터 이
   * 값을 돌려주는 Provider 는 없다 (SQL Server 는 {@link #ROLLBACK_ONLY_TRANSACTION}). 새 Provider 가 방법을 정하기
   * 전까지 쓰는 값으로 남긴다 (가짜 Provider 시험이 거부를 확인한다).
   */
  NOT_AVAILABLE
}
