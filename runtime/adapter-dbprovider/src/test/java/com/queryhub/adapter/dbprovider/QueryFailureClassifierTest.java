package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * P1-12b AC6 (F6, BACKLOG P112A-8): 조회 실패의 분류는 정리된 분류, SQLState, 오류 코드로만 정한다. 예외의 하위 클래스와 메시지는 보지
 * 않는다. Oracle 의 오류 코드(1013, 1456)는 Provider 의 집합에서 온다.
 */
class QueryFailureClassifierTest {

  private static final Set<Integer> ORACLE_TIMEOUT = Set.of(1013);
  private static final Set<Integer> ORACLE_READ_ONLY = Set.of(1456);

  private static QueryFailureKind kind(
      ConnectionFailureKind driverKind, String sqlState, int code) {
    return QueryFailureClassifier.kind(
        driverKind, sqlState, code, ORACLE_TIMEOUT, ORACLE_READ_ONLY);
  }

  @Test
  void timeouts() {
    assertThat(kind(ConnectionFailureKind.TIMEOUT, null, 0)).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(kind(ConnectionFailureKind.TIMEOUT, "HYT00", 0)).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(kind(ConnectionFailureKind.CONNECTION_FAILED, "57014", 0))
        .isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(kind(null, "70100", 1969)).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(kind(ConnectionFailureKind.CONNECTION_FAILED, "72000", 1013))
        .isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(kind(null, null, 1013)).isEqualTo(QueryFailureKind.TIMEOUT);
  }

  /**
   * P1-12c AC7 (F12): SQLState HY008 (mssql-jdbc 의 조회 제한 시간, SQLTimeoutException 이 아닌
   * SQLServerException) 은 정리된 분류, 오류 코드, Provider 의 집합과 상관없이 TIMEOUT 이다. 정리된 실패와 정리되지 않은
   * SQLException 모두. 연결 예외(08)가 먼저인 규칙은 그대로다.
   */
  @Test
  void hy008IsATimeout() {
    assertThat(kind(null, "HY008", 0)).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(kind(ConnectionFailureKind.CONNECTION_FAILED, "HY008", 0))
        .isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(QueryFailureClassifier.kind(null, "HY008", 0, Set.of(), Set.of()))
        .as("Provider 의 오류 코드 없이")
        .isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(kind(null, "HY000", 0)).as("다른 HY 상태").isEqualTo(QueryFailureKind.QUERY_FAILED);

    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    QueryFailedException plain =
        QueryFailureClassifier.classify(new SQLException("query timed out", "HY008", 0), spi);
    assertThat(plain.kind()).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(plain.sqlState()).isEqualTo("HY008");
    assertThat(plain.getCause()).isNull();
    QueryFailedException sanitized =
        QueryFailureClassifier.classify(
            new DriverCallFailedException(ConnectionFailureKind.CONNECTION_FAILED, "HY008", 0),
            spi);
    assertThat(sanitized.kind()).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(sanitized.sqlState()).isEqualTo("HY008");
  }

  @Test
  void readOnlyViolations() {
    assertThat(kind(ConnectionFailureKind.CONNECTION_FAILED, "25006", 1792))
        .isEqualTo(QueryFailureKind.READ_ONLY_VIOLATION);
    assertThat(kind(null, "25006", 0)).isEqualTo(QueryFailureKind.READ_ONLY_VIOLATION);
    assertThat(kind(ConnectionFailureKind.CONNECTION_FAILED, "72000", 1456))
        .isEqualTo(QueryFailureKind.READ_ONLY_VIOLATION);
  }

  @Test
  void connectionExceptionsIncludingANetworkReadTimeout() {
    for (String sqlState : new String[] {"08000", "08001", "08003", "08006", "08S01"}) {
      assertThat(kind(ConnectionFailureKind.UNREACHABLE, sqlState, 0))
          .as(sqlState)
          .isEqualTo(QueryFailureKind.CONNECTION_FAILED);
      assertThat(kind(ConnectionFailureKind.TIMEOUT, sqlState, 17002))
          .as("네트워크 읽기 제한: %s", sqlState)
          .isEqualTo(QueryFailureKind.CONNECTION_FAILED);
    }
    assertThat(kind(ConnectionFailureKind.UNREACHABLE, null, 0))
        .isEqualTo(QueryFailureKind.CONNECTION_FAILED);
  }

  @Test
  void everythingElseIsQueryFailed() {
    assertThat(kind(ConnectionFailureKind.CONNECTION_FAILED, "42000", 942))
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(kind(ConnectionFailureKind.CONNECTION_FAILED, "42P01", 0))
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(kind(null, null, 0)).isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(kind(ConnectionFailureKind.AUTHENTICATION_FAILED, "28000", 1045))
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(kind(ConnectionFailureKind.VALIDATION_FAILED, "22012", 1476))
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(kind(null, "0800", 0)).as("다섯 자가 아닌 08").isEqualTo(QueryFailureKind.QUERY_FAILED);
  }

  /** 오류 코드 0 은 어떤 집합과도 맞지 않는다 (코드가 없다는 뜻). 다른 DB 의 코드는 그 Provider 의 집합에 없으면 맞지 않는다. */
  @Test
  void vendorCodesComeOnlyFromTheProviderSets() {
    assertThat(QueryFailureClassifier.kind(null, null, 0, Set.of(0), Set.of(0)))
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(QueryFailureClassifier.kind(null, null, 1013, Set.of(), Set.of()))
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(QueryFailureClassifier.kind(null, null, 1456, Set.of(), Set.of()))
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
  }

  /** 정리된 예외에서 분류를 읽고, 클래스(SQLTimeoutException)는 보지 않는다. Provider 의 집합을 쓴다. */
  @Test
  void classifyReadsTheSanitizedKindAndTheProviderCodes() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    spi.timeoutCodes = Set.of(1013);
    spi.readOnlyCodes = Set.of(1456);

    QueryFailedException timeout =
        QueryFailureClassifier.classify(
            new DriverCallFailedException(ConnectionFailureKind.TIMEOUT, null, 0), spi);
    assertThat(timeout.kind()).isEqualTo(QueryFailureKind.TIMEOUT);

    assertThat(
            QueryFailureClassifier.classify(new SQLTimeoutException("x", "HY000", 0), spi).kind())
        .as("하위 클래스만으로는 TIMEOUT 이 아니다")
        .isEqualTo(QueryFailureKind.QUERY_FAILED);

    QueryFailedException readOnly =
        QueryFailureClassifier.classify(
            new DriverCallFailedException(ConnectionFailureKind.CONNECTION_FAILED, "72000", 1456),
            spi);
    assertThat(readOnly.kind()).isEqualTo(QueryFailureKind.READ_ONLY_VIOLATION);
    assertThat(readOnly.sqlState()).isEqualTo("72000");
    assertThat(readOnly.vendorCode()).isEqualTo(1456);

    QueryFailedException unsafe =
        QueryFailureClassifier.classify(new SQLException("x", "bad state!", 5), spi);
    assertThat(unsafe.sqlState()).isNull();
    assertThat(unsafe.getCause()).isNull();

    spi.timeoutCodes = null;
    spi.readOnlyCodes = null;
    assertThat(
            QueryFailureClassifier.classify(
                    new DriverCallFailedException(
                        ConnectionFailureKind.CONNECTION_FAILED, null, 1013),
                    spi)
                .kind())
        .as("기본 구현은 빈 집합")
        .isEqualTo(QueryFailureKind.QUERY_FAILED);
  }

  @Test
  void aBorrowFailureIsAlwaysAConnectionFailure() {
    QueryFailedException failure =
        QueryFailureClassifier.borrowFailure(
            new SQLTransientConnectionException("timeout", "57014", 1013));
    assertThat(failure.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED);
    assertThat(failure.sqlState()).isEqualTo("57014");
    assertThat(QueryFailureClassifier.borrowFailure(new IllegalStateException("no pool")).kind())
        .isEqualTo(QueryFailureKind.CONNECTION_FAILED);
  }
}
