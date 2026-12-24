package com.queryhub.archfixture.adapter.dbprovider;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.domain.connection.ConnectionId;
import java.sql.Connection;
import java.sql.SQLException;

/** R13 이 허용하는 자리: root.adapter.dbprovider 는 열린 풀의 연결을 꺼낸다. */
public class PoolConnectionFixture {

  public Connection borrow(HikariConnectionPools pools, ConnectionId id) throws SQLException {
    return pools.getConnection(id);
  }
}
