package com.queryhub.domain.query;

import com.queryhub.domain.error.QueryHubException;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 읽기 전용 조회가 실패했다 (P1-12b F1). 조회 경로(RunReadOnlyQueryUseCase, QueryExecutor)가 던지는 조회 실패다.
 *
 * <p>메시지는 분류({@link QueryFailureKind})의 고정 메시지이고 SQL, 값, 드라이버 문장을 담지 않는다. 원인 예외를 붙이지 않는다 (원인의 메시지나
 * 원인 사슬로 드라이버 글이 새는 길을 만들지 않는다). 옮기는 것은 분류, SQLState(다섯 자 영숫자일 때만), 오류 코드, SQL 검사기의 거부 이유뿐이다.
 *
 * <p>거부 이유({@link #rejectionReason()})는 분류가 {@link QueryFailureKind#SQL_REJECTED} 일 때 꼭 있고 그 밖에는 없다
 * (P2-05). 둘이 어긋난 예외는 만들 수 없다: {@link #sqlRejected} 만 그 분류를 만들고 {@code of} 는 그 분류를 받지 않는다.
 */
public final class QueryFailedException extends QueryHubException {

  private static final long serialVersionUID = 1L;

  static final String REASON_REQUIRED = "SQL_REJECTED 는 거부 이유와 함께 sqlRejected 로만 만든다.";

  private static final Pattern SQL_STATE = Pattern.compile("[0-9A-Z]{5}");

  private final QueryFailureKind kind;
  private final SqlRejectionReason rejectionReason;
  private final String sqlState;
  private final int vendorCode;

  private QueryFailedException(
      QueryFailureKind kind, SqlRejectionReason rejectionReason, String sqlState, int vendorCode) {
    super(Objects.requireNonNull(kind, "kind").errorCode(), kind.message());
    if ((kind == QueryFailureKind.SQL_REJECTED) != (rejectionReason != null)) {
      throw new IllegalArgumentException(REASON_REQUIRED);
    }
    this.kind = kind;
    this.rejectionReason = rejectionReason;
    this.sqlState = safeSqlState(sqlState);
    this.vendorCode = vendorCode;
  }

  /**
   * SQLState 와 오류 코드가 없는 실패.
   *
   * @throws IllegalArgumentException kind 가 SQL_REJECTED 면 ({@link #sqlRejected} 를 쓴다)
   */
  public static QueryFailedException of(QueryFailureKind kind) {
    return new QueryFailedException(kind, null, null, 0);
  }

  /**
   * 드라이버 실패에서 온 실패.
   *
   * @param sqlState 다섯 자 영숫자(대문자)가 아니면 버린다 (null)
   * @param vendorCode DB 의 오류 코드 (없으면 0)
   * @throws IllegalArgumentException kind 가 SQL_REJECTED 면 ({@link #sqlRejected} 를 쓴다)
   */
  public static QueryFailedException of(QueryFailureKind kind, String sqlState, int vendorCode) {
    return new QueryFailedException(kind, null, sqlState, vendorCode);
  }

  /**
   * SQL 검사기의 거부 (P2-05): 분류는 {@link QueryFailureKind#SQL_REJECTED} 다. SQL 은 받지도 담지도 않는다.
   *
   * @throws NullPointerException reason 이 null 이면
   */
  public static QueryFailedException sqlRejected(SqlRejectionReason reason) {
    Objects.requireNonNull(reason, "reason");
    return new QueryFailedException(QueryFailureKind.SQL_REJECTED, reason, null, 0);
  }

  /** 실패 분류. */
  public QueryFailureKind kind() {
    return kind;
  }

  /** SQL 검사기가 거부한 이유. 분류가 {@link QueryFailureKind#SQL_REJECTED} 일 때 꼭 있고 그 밖에는 비어 있다. */
  public Optional<SqlRejectionReason> rejectionReason() {
    return Optional.ofNullable(rejectionReason);
  }

  /** SQLState (다섯 자 영숫자). 없거나 형식이 맞지 않았으면 null. */
  public String sqlState() {
    return sqlState;
  }

  /** DB 의 오류 코드. 없으면 0. */
  public int vendorCode() {
    return vendorCode;
  }

  /** 다섯 자 영숫자(대문자)가 아니면 null (SQLState 자리에 다른 글이 들어오는 것을 막는다). */
  static String safeSqlState(String sqlState) {
    return sqlState != null && SQL_STATE.matcher(sqlState).matches() ? sqlState : null;
  }
}
