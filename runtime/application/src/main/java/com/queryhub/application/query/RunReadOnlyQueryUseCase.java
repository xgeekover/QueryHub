package com.queryhub.application.query;

import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.StoredConnection;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.ReadOnlyQuery;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 유스케이스: 저장된 접속 정보로 읽기 전용 조회를 하나 실행한다 (P1-12b F3). 내부 전용이다: HTTP 엔드포인트가 없고 코드와 시험만 부른다 (사람의 결정 Q1
 * 「내부 전용 (권장)」). Phase 1 에는 SQL 파서가 없다.
 *
 * <p>순서: 카탈로그가 저장된 행을 읽어 다시 검사하고(NOT_FOUND, STORED_CONNECTION_INVALID), 꺼진 접속
 * 정보(CONNECTION_DISABLED)와 조회할 수 없는 DB 종류(UNSUPPORTED_DATABASE_TYPE)를 복호화 전에 거부한 다음, 복호화해 그 행 버전의
 * 풀이 열려 있게 하고 비밀번호를 지운다 ({@link ConnectionCatalog#openPoolForQuery}). 그다음 실행기가 조회를 실행한다.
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
  private final QueryExecutor executor;

  public RunReadOnlyQueryUseCase(ConnectionCatalog catalog, QueryExecutor executor) {
    this.catalog = Objects.requireNonNull(catalog, "catalog");
    this.executor = Objects.requireNonNull(executor, "executor");
  }

  /**
   * 조회를 실행하고 행을 소비자에게 하나씩 준다.
   *
   * @return 소비자에게 준 행 수, 잘림 여부, 걸린 시간
   * @throws ConnectionCatalogException NOT_FOUND, STORED_CONNECTION_INVALID, PASSWORD_KEY_UNKNOWN,
   *     PASSWORD_DAMAGED, STORE_BUSY, STORE_FAILED
   * @throws QueryFailedException CONNECTION_DISABLED, UNSUPPORTED_DATABASE_TYPE (복호화 전), 또는 실행기의 조회
   *     실패
   * @throws RuntimeException 소비자가 던진 예외 그대로
   */
  public QueryResultSummary run(ConnectionId id, ReadOnlyQuery query, RowConsumer consumer) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(query, "query");
    Objects.requireNonNull(consumer, "consumer");
    StoredConnection connection = catalog.openPoolForQuery(id, QUERYABLE_TYPES);
    return Objects.requireNonNull(
        executor.execute(id, connection.settings().type(), query, consumer), "executor.execute()");
  }
}
