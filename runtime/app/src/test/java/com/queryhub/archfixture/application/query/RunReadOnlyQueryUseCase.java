package com.queryhub.archfixture.application.query;

import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.query.RowConsumer;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.ReadOnlyQuery;
import java.util.Set;

/** R13 이 허용하는 자리: root.application.query.RunReadOnlyQueryUseCase 는 풀을 열고 실행기를 부른다. */
public class RunReadOnlyQueryUseCase {

  public QueryResultSummary run(
      ConnectionCatalog catalog,
      QueryExecutor executor,
      ConnectionId id,
      ReadOnlyQuery query,
      RowConsumer consumer) {
    catalog.openPoolForQuery(id, Set.of(DatabaseType.values()), type -> {});
    return executor.execute(id, DatabaseType.MARIADB, query, consumer);
  }
}
