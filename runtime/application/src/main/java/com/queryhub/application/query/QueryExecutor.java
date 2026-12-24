package com.queryhub.application.query;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.ReadOnlyQuery;

/**
 * 출력 포트: 열린 풀에서 읽기 전용 조회 하나를 실행한다 (P1-12b F2, F4, F5, F8; 구현: adapter-dbprovider 의
 * JdbcQueryExecutor).
 *
 * <p>JDBC 타입을 쓰지 않는다 (ArchUnit R4). 행은 {@link RowConsumer} 로 하나씩 주고 목록에 모으지 않는다 (ADR-005). 조회마다 읽기
 * 전용 트랜잭션을 열고 어느 경우에도 되돌린다 (커밋하지 않는다, ADR-004 결정 2). 풀은 호출한 쪽이 먼저 연다 ({@code
 * ConnectionCatalog.openPoolForQuery}).
 *
 * <p>이 포트는 SQL 을 검사하지 않는다. 검사(P2-05)는 {@link RunReadOnlyQueryUseCase} 가 하고, 운영 코드에서 이 포트를 부르는 것도 그
 * 유스케이스뿐이다 (ArchUnit R13).
 */
public interface QueryExecutor {

  /**
   * 조회를 실행하고 행을 소비자에게 준다.
   *
   * @param id 풀의 접속 ID
   * @param type 접속 정보의 DB 종류 (Provider 를 고른다)
   * @return 소비자에게 준 행 수, 잘림 여부, 걸린 시간
   * @throws QueryFailedException 조회가 실패하면 (분류, SQLState, 오류 코드만. 메시지는 고정이고 원인이 없다). 이 종류에서 읽기 전용
   *     실행을 할 수 없으면 UNSUPPORTED_DATABASE_TYPE (연결을 빌리지 않는다)
   * @throws RuntimeException 소비자가 던진 예외 그대로 (되돌리고 연결을 돌려준 뒤)
   */
  QueryResultSummary execute(
      ConnectionId id, DatabaseType type, ReadOnlyQuery query, RowConsumer consumer);
}
