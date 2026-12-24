package com.queryhub.archfixture.adapter.web;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcQueryExecutor;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.query.RowConsumer;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.ReadOnlyQuery;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;

/**
 * R13 위반: 조회 유스케이스 밖에서 SQL 검사 없이 풀을 열고 실행기를 부른다 (포트, 구현 클래스, 메서드 참조). 그리고 adapter.dbprovider 밖에서 열린
 * 풀의 연결을 그대로 꺼낸다 (호출, 메서드 참조).
 */
public class UninspectedQueryFixture {

  /** {@link QueryExecutor#execute} 와 같은 모양. */
  @FunctionalInterface
  public interface Run {
    QueryResultSummary run(
        ConnectionId id, DatabaseType type, ReadOnlyQuery query, RowConsumer consumer);
  }

  public void openPool(ConnectionCatalog catalog, ConnectionId id) {
    catalog.openPoolForQuery(id, Set.of(DatabaseType.values()), type -> {});
  }

  public QueryResultSummary callPort(
      QueryExecutor executor, ConnectionId id, ReadOnlyQuery query, RowConsumer consumer) {
    return executor.execute(id, DatabaseType.MARIADB, query, consumer);
  }

  public QueryResultSummary callImplementation(
      JdbcQueryExecutor executor, ConnectionId id, ReadOnlyQuery query, RowConsumer consumer) {
    return executor.execute(id, DatabaseType.MARIADB, query, consumer);
  }

  public Run reference(QueryExecutor executor) {
    return executor::execute;
  }

  /** {@link HikariConnectionPools#getConnection} 과 같은 모양. */
  @FunctionalInterface
  public interface Borrow {
    Connection borrow(ConnectionId id) throws SQLException;
  }

  public Connection rawConnection(HikariConnectionPools pools, ConnectionId id)
      throws SQLException {
    return pools.getConnection(id);
  }

  public Borrow rawConnectionReference(HikariConnectionPools pools) {
    return pools::getConnection;
  }
}
