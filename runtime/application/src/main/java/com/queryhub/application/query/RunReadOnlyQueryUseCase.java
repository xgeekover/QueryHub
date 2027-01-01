package com.queryhub.application.query;

import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.StoredConnection;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.ReadOnlyQuery;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 유스케이스: 저장된 접속 정보로 읽기 전용 조회를 하나 실행한다 (P1-12b F3). 내부 전용이다: HTTP 엔드포인트가 없고 코드와 시험만 부른다 (사람의 결정 Q1
 * 「내부 전용 (권장)」).
 *
 * <p>순서: 카탈로그가 저장된 행을 읽어 다시 검사하고(NOT_FOUND, STORED_CONNECTION_INVALID), 꺼진 접속
 * 정보(CONNECTION_DISABLED)와 조회할 수 없는 DB 종류(UNSUPPORTED_DATABASE_TYPE)를 거부한다. 이어서 SQL 검사기가 그 행의 DB
 * 종류로 SQL 원문을 검사하고, SELECT 문장 하나가 아니면 SQL_REJECTED 로 거부한다 (P2-05, ADR-036). 여기까지의 거부는 모두 복호화 전이고 풀과
 * 드라이버에 닿지 않는다. 그다음 복호화해 그 행 버전의 풀이 열려 있게 하고 비밀번호를 지운 뒤 ({@link
 * ConnectionCatalog#openPoolForQuery}) 실행기가 조회를 실행한다. 풀을 여는 사이에 행이 바뀌어 한 번 더 하면 새 행의 종류로 다시 검사하므로,
 * 실행기에 주는 종류는 언제나 검사를 통과한 종류다.
 *
 * <p>실행하는 SQL 은 검사기가 검사한 글이다 ({@link SqlInspection#executableSql()}, P2-07a, 사람의 결정 Q11): 원문에서 주석만
 * 공백으로 바뀌었다. 실행기는 원문이 아니라 그 글을 넣은 {@link ReadOnlyQuery} 를 받고, 제한 시간과 행 수는 호출한 쪽이 준 그대로다. 주석의 규칙은 DB
 * 종류마다 다르므로 글은 실행기에 주는 종류로 검사한 것을 쓴다. 검사기는 데이터를 바꾸는 SQL 을 막는 첫 층이고, 읽기 전용 트랜잭션과 롤백(실행기)은 그대로 둘째 층이다
 * (ADR-004). 검사에 걸린 시간은 조회 제한 시간에 들지 않는다. 거부는 다른 실행 전 거부처럼 로그를 남기지 않고, 예외에는 이유 코드만 있고 SQL 은 없다.
 *
 * <p>조회할 수 있는 종류는 {@link #QUERYABLE_TYPES} 다: MariaDB, PostgreSQL, Oracle (P1-12b), SQL Server
 * (P1-12c F13, 늘 되돌리는 트랜잭션, AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」). 그래서 지금은 {@link DatabaseType} 의 모든 종류다. 목록
 * 밖의 종류를 복호화, 풀, 드라이버 호출 없이 거부하는 카탈로그의 검사는 앞으로 더할 종류를 위해 남는다.
 *
 * <p>여러 스레드에서 함께 써도 된다 (상태가 없다).
 */
public final class RunReadOnlyQueryUseCase {

  /** 조회할 수 있는 DB 종류 (P1-12c 부터 SQL Server 포함, 네 종류 모두). */
  public static final Set<DatabaseType> QUERYABLE_TYPES =
      Collections.unmodifiableSet(
          EnumSet.of(
              DatabaseType.MARIADB,
              DatabaseType.POSTGRESQL,
              DatabaseType.ORACLE,
              DatabaseType.MSSQL));

  private final ConnectionCatalog catalog;
  private final SqlInspector inspector;
  private final QueryExecutor executor;

  public RunReadOnlyQueryUseCase(
      ConnectionCatalog catalog, SqlInspector inspector, QueryExecutor executor) {
    this.catalog = Objects.requireNonNull(catalog, "catalog");
    this.inspector = Objects.requireNonNull(inspector, "inspector");
    this.executor = Objects.requireNonNull(executor, "executor");
  }

  /**
   * 조회를 실행하고 행을 소비자에게 하나씩 준다.
   *
   * @return 소비자에게 준 행 수, 잘림 여부, 걸린 시간
   * @throws ConnectionCatalogException NOT_FOUND, STORED_CONNECTION_INVALID, PASSWORD_KEY_UNKNOWN,
   *     PASSWORD_DAMAGED, STORE_BUSY, STORE_FAILED
   * @throws QueryFailedException CONNECTION_DISABLED, UNSUPPORTED_DATABASE_TYPE, SQL_REJECTED (모두
   *     복호화 전. SQL_REJECTED 는 {@link QueryFailedException#rejectionReason()} 이 있다), 또는 실행기의 조회 실패
   * @throws RuntimeException 소비자가 던진 예외 그대로. 검사기가 계약을 어기고 던지거나 null 을 돌려줘도 예외이고, 그때도 복호화, 풀, 실행기에
   *     닿지 않는다
   */
  public QueryResultSummary run(ConnectionId id, ReadOnlyQuery query, RowConsumer consumer) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(query, "query");
    Objects.requireNonNull(consumer, "consumer");
    Map<DatabaseType, String> executableSql = new EnumMap<>(DatabaseType.class);
    StoredConnection connection =
        catalog.openPoolForQuery(
            id,
            QUERYABLE_TYPES,
            type -> executableSql.put(type, requireAccepted(inspector.inspect(type, query.sql()))));
    DatabaseType type = connection.settings().type();
    ReadOnlyQuery inspected = query.withSql(executableSql.get(type));
    return Objects.requireNonNull(
        executor.execute(id, type, inspected, consumer), "executor.execute()");
  }

  /** 받은 검사 결과의 실행할 글. 거부는 이유 코드만 담은 SQL_REJECTED 이고, 결과가 없으면(null) 실패다 (닫힌 쪽). */
  private static String requireAccepted(SqlInspection inspection) {
    Objects.requireNonNull(inspection, "inspector.inspect()");
    if (!inspection.accepted()) {
      throw QueryFailedException.sqlRejected(inspection.reason().orElseThrow());
    }
    return inspection.executableSql();
  }
}
