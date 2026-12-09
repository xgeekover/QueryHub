package com.queryhub.domain.query;

import com.queryhub.domain.error.QueryHubException;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 읽기 전용 조회가 실패했다 (P1-12b F1). 조회 경로(RunReadOnlyQueryUseCase, QueryExecutor)가 던지는 조회 실패다.
 *
 * <p>메시지는 분류({@link QueryFailureKind})의 고정 메시지이고 SQL, 값, 드라이버 문장을 담지 않는다. 원인 예외를 붙이지 않는다 (원인의 메시지나
 * 원인 사슬로 드라이버 글이 새는 길을 만들지 않는다). 옮기는 것은 분류, SQLState(다섯 자 영숫자일 때만), 오류 코드뿐이다.
 */
public final class QueryFailedException extends QueryHubException {

  private static final long serialVersionUID = 1L;

  private static final Pattern SQL_STATE = Pattern.compile("[0-9A-Z]{5}");

  private final QueryFailureKind kind;
  private final String sqlState;
  private final int vendorCode;

  private QueryFailedException(QueryFailureKind kind, String sqlState, int vendorCode) {
    super(Objects.requireNonNull(kind, "kind").errorCode(), kind.message());
    this.kind = kind;
    this.sqlState = safeSqlState(sqlState);
    this.vendorCode = vendorCode;
  }

  /** SQLState 와 오류 코드가 없는 실패. */
  public static QueryFailedException of(QueryFailureKind kind) {
    return new QueryFailedException(kind, null, 0);
  }

  /**
   * 드라이버 실패에서 온 실패.
   *
   * @param sqlState 다섯 자 영숫자(대문자)가 아니면 버린다 (null)
   * @param vendorCode DB 의 오류 코드 (없으면 0)
   */
  public static QueryFailedException of(QueryFailureKind kind, String sqlState, int vendorCode) {
    return new QueryFailedException(kind, sqlState, vendorCode);
  }

  /** 실패 분류. */
  public QueryFailureKind kind() {
    return kind;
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
