package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import java.sql.SQLException;
import java.util.Set;

/**
 * 조회 실패의 분류 (P1-12b F6, BACKLOG P112A-8). 정리된 실패({@link DriverCallFailedException})의 분류({@link
 * DriverCallFailedException#kind()}), SQLState, 오류 코드만 본다. 예외의 하위 클래스(예: SQLTimeoutException)는 정리할
 * 때 사라지므로 보지 않고, 메시지도 읽지 않는다.
 *
 * <p>순서 (처음 맞는 것):
 *
 * <ol>
 *   <li>SQLState 분류 08(연결 예외) → CONNECTION_FAILED. 네트워크 읽기 제한(풀의 330 초)에 걸린 실패도 드라이버가 08 로 알리므로 여기서
 *       CONNECTION_FAILED 가 된다 (정리된 분류가 TIMEOUT 이어도).
 *   <li>정리된 분류 TIMEOUT, SQLState 57014(PostgreSQL 의 문장 취소), 70100(MariaDB 의 문장 제한 시간)이나 HY008(작업
 *       취소, P1-12c F12: mssql-jdbc 13.4.0 은 조회 제한 시간을 SQLTimeoutException 이 아닌 SQLState {@code
 *       STATEMENT_CANCELED} = HY008 의 SQLServerException 으로 알린다, javap {@code TDSCommand}, {@code
 *       SQLState}), Provider 의 제한 시간 오류 코드({@link JdbcProviderSpi#queryTimeoutVendorCodes()},
 *       Oracle 1013) → TIMEOUT.
 *   <li>SQLState 25006(읽기 전용 트랜잭션)이나 Provider 의 읽기 전용 위반 오류 코드({@link
 *       JdbcProviderSpi#readOnlyViolationVendorCodes()}, Oracle 1456) → READ_ONLY_VIOLATION.
 *   <li>정리된 분류 UNREACHABLE → CONNECTION_FAILED.
 *   <li>그 밖 → QUERY_FAILED.
 * </ol>
 *
 * <p>풀에서 연결을 빌리지 못한 실패는 {@link #borrowFailure} 가 언제나 CONNECTION_FAILED 로 둔다. 접속 시험의 분류({@link
 * ConnectionFailureKind}, {@link JdbcProviderSpi#classify})는 바뀌지 않는다.
 *
 * <p>SQLState 와 오류 코드는 드라이버가 실제로 어떻게 알리는지 단위 시험으로는 보지 않았다: 실제 서버의 값은 통합 시험(P1-12b AC12)이 확인한다.
 */
final class QueryFailureClassifier {

  /** PostgreSQL: 문장 취소 (setQueryTimeout 의 취소 포함). */
  static final String QUERY_CANCELED = "57014";

  /** MariaDB: 문장 제한 시간(max_statement_time)이나 KILL QUERY 로 끊긴 문장. */
  static final String STATEMENT_INTERRUPTED = "70100";

  /**
   * 작업 취소 (ODBC/SQL CLI 의 HY008). SQL Server: mssql-jdbc 가 조회 제한 시간으로 문장을 끊은 실패 (P1-12c F12, 검증하지
   * 않음: javap 뿐). Connector/J, pgjdbc, ojdbc 는 제한 시간이 아닌 뜻으로 이 값을 쓰지 않는다 (가정, requirements).
   */
  static final String OPERATION_CANCELED = "HY008";

  /** 읽기 전용 SQL 트랜잭션에서의 쓰기 (SQL 표준). */
  static final String READ_ONLY_SQL_TRANSACTION = "25006";

  /** 연결 예외의 SQLState 분류. */
  static final String CONNECTION_EXCEPTION_CLASS = "08";

  private QueryFailureClassifier() {}

  /** 조회 중의 JDBC 실패를 분류한다. 정리된 실패가 아니면(예: HikariCP 가 직접 던진 예외) 정리된 분류 없이 SQLState 와 오류 코드만 본다. */
  static QueryFailedException classify(SQLException failure, JdbcProviderSpi spi) {
    ConnectionFailureKind driverKind =
        failure instanceof DriverCallFailedException sanitized ? sanitized.kind() : null;
    String sqlState = ConnectionFailedException.safeSqlState(failure.getSQLState());
    int vendorCode = failure.getErrorCode();
    QueryFailureKind kind =
        kind(driverKind, sqlState, vendorCode, codes(spi, true), codes(spi, false));
    return QueryFailedException.of(kind, sqlState, vendorCode);
  }

  /** 풀에서 연결을 빌리지 못했다: 언제나 CONNECTION_FAILED. SQLException 이면 SQLState 와 오류 코드를 옮긴다. */
  static QueryFailedException borrowFailure(Exception failure) {
    if (failure instanceof SQLException sql) {
      return QueryFailedException.of(
          QueryFailureKind.CONNECTION_FAILED,
          ConnectionFailedException.safeSqlState(sql.getSQLState()),
          sql.getErrorCode());
    }
    return QueryFailedException.of(QueryFailureKind.CONNECTION_FAILED);
  }

  /** 분류 규칙 (클래스 설명의 순서). */
  static QueryFailureKind kind(
      ConnectionFailureKind driverKind,
      String sqlState,
      int vendorCode,
      Set<Integer> timeoutCodes,
      Set<Integer> readOnlyCodes) {
    boolean hasVendorCode = vendorCode != 0;
    if (sqlState != null
        && sqlState.length() == 5
        && sqlState.startsWith(CONNECTION_EXCEPTION_CLASS)) {
      return QueryFailureKind.CONNECTION_FAILED;
    }
    if (driverKind == ConnectionFailureKind.TIMEOUT
        || QUERY_CANCELED.equals(sqlState)
        || STATEMENT_INTERRUPTED.equals(sqlState)
        || OPERATION_CANCELED.equals(sqlState)
        || (hasVendorCode && timeoutCodes.contains(vendorCode))) {
      return QueryFailureKind.TIMEOUT;
    }
    if (READ_ONLY_SQL_TRANSACTION.equals(sqlState)
        || (hasVendorCode && readOnlyCodes.contains(vendorCode))) {
      return QueryFailureKind.READ_ONLY_VIOLATION;
    }
    if (driverKind == ConnectionFailureKind.UNREACHABLE) {
      return QueryFailureKind.CONNECTION_FAILED;
    }
    return QueryFailureKind.QUERY_FAILED;
  }

  /** Provider 의 오류 코드 집합. null 이거나 Provider 가 실패하면 빈 집합 (분류는 SQLState 와 정리된 분류로 계속한다). */
  private static Set<Integer> codes(JdbcProviderSpi spi, boolean timeout) {
    try {
      Set<Integer> codes =
          timeout ? spi.queryTimeoutVendorCodes() : spi.readOnlyViolationVendorCodes();
      return codes == null ? Set.of() : codes;
    } catch (RuntimeException providerBug) {
      return Set.of();
    }
  }
}
