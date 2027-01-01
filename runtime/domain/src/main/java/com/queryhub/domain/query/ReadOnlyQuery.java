package com.queryhub.domain.query;

import java.time.Duration;

/**
 * 읽기 전용 조회 하나 (P1-12b F1): SQL, 제한 시간, 최대 행 수, fetchSize. 만들 때 검사하고, 범위 밖의 값은 고정 메시지로 거부한다 (자르거나
 * 맞추지 않는다).
 *
 * <ul>
 *   <li>제한 시간: 기본 {@link #DEFAULT_TIMEOUT} 30 초, 1-300 초 (사람의 결정 Q7 「30초·상한 300초 (권장)」). 초 단위로 올림한다
 *       (1.2 초는 2 초). 0 이하나 300 초 초과는 거부한다.
 *   <li>최대 행 수: 기본 {@link #DEFAULT_MAX_ROWS} 1,000, 1-{@value #MAX_ROWS_LIMIT}. fetchSize: 기본
 *       {@link #DEFAULT_FETCH_SIZE} 500, 1-{@value #MAX_FETCH_SIZE}. 칸 한도: 문자열 {@value
 *       #MAX_TEXT_CHARS} 자, 바이트열 {@value #MAX_BINARY_BYTES} 바이트 (사람의 결정 B2 「1천/10만 행, 넘으면 잘림 (권장)」,
 *       2026-12-09). 최대 행 수보다 행이 많으면 앞의 최대 행 수만큼만 주고 잘렸다고 표시한다 (오류가 아니다).
 *   <li>SQL 은 비어 있지 않아야 한다. {@link #toString()} 은 SQL 을 보이지 않는다 (길이만).
 * </ul>
 *
 * @param sql 실행할 SQL (매개변수 없음). 조회 유스케이스가 받을 때는 원문이고, 실행 전에 검사한 다음 (P2-05) 검사한 글로 바꾼다 (P2-07a)
 * @param timeout 제한 시간 (초 단위로 올림한 값)
 * @param maxRows 소비자에게 줄 최대 행 수
 * @param fetchSize 드라이버가 한 번에 가져올 행 수
 */
public record ReadOnlyQuery(String sql, Duration timeout, int maxRows, int fetchSize) {

  /** 기본 제한 시간 (Q7). */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

  /** 제한 시간의 상한 (Q7). */
  public static final Duration MAX_TIMEOUT = Duration.ofSeconds(300);

  /** 기본 최대 행 수 (B2). */
  public static final int DEFAULT_MAX_ROWS = 1_000;

  /** 최대 행 수의 상한 (B2). */
  public static final int MAX_ROWS_LIMIT = 100_000;

  /** 기본 fetchSize (B2). */
  public static final int DEFAULT_FETCH_SIZE = 500;

  /** fetchSize 의 상한 (B2). */
  public static final int MAX_FETCH_SIZE = 5_000;

  /** 문자열 칸 한도 (UTF-16 문자 수, B2). 넘으면 자르고 잘렸다고 표시한다. */
  public static final int MAX_TEXT_CHARS = 1_048_576;

  /** 바이트열 칸 한도 (B2). 넘으면 자르고 잘렸다고 표시한다. */
  public static final int MAX_BINARY_BYTES = 1_048_576;

  static final String SQL_REQUIRED = "조회 SQL 은 비어 있지 않아야 한다.";
  static final String TIMEOUT_OUT_OF_RANGE = "조회 제한 시간은 1-300 초여야 한다.";
  static final String MAX_ROWS_OUT_OF_RANGE = "최대 행 수는 1-100000 이어야 한다.";
  static final String FETCH_SIZE_OUT_OF_RANGE = "fetchSize 는 1-5000 이어야 한다.";

  /**
   * @throws IllegalArgumentException SQL 이 null 이거나 비어 있으면, 제한 시간이 null 이거나 0 이하이거나 300 초보다 길면, 최대
   *     행 수나 fetchSize 가 범위 밖이면. 메시지는 고정이고 SQL 을 담지 않는다
   */
  public ReadOnlyQuery {
    if (sql == null || sql.isBlank()) {
      throw new IllegalArgumentException(SQL_REQUIRED);
    }
    timeout = wholeSeconds(timeout);
    if (maxRows < 1 || maxRows > MAX_ROWS_LIMIT) {
      throw new IllegalArgumentException(MAX_ROWS_OUT_OF_RANGE);
    }
    if (fetchSize < 1 || fetchSize > MAX_FETCH_SIZE) {
      throw new IllegalArgumentException(FETCH_SIZE_OUT_OF_RANGE);
    }
  }

  /** 기본 제한 시간, 기본 최대 행 수, 기본 fetchSize 의 조회. */
  public static ReadOnlyQuery of(String sql) {
    return new ReadOnlyQuery(sql, DEFAULT_TIMEOUT, DEFAULT_MAX_ROWS, DEFAULT_FETCH_SIZE);
  }

  /** SQL 만 바꾼 사본 (검사기가 검사한 글, P2-07a). */
  public ReadOnlyQuery withSql(String value) {
    return new ReadOnlyQuery(value, timeout, maxRows, fetchSize);
  }

  /** 제한 시간만 바꾼 사본. */
  public ReadOnlyQuery withTimeout(Duration value) {
    return new ReadOnlyQuery(sql, value, maxRows, fetchSize);
  }

  /** 최대 행 수만 바꾼 사본. */
  public ReadOnlyQuery withMaxRows(int value) {
    return new ReadOnlyQuery(sql, timeout, value, fetchSize);
  }

  /** fetchSize 만 바꾼 사본. */
  public ReadOnlyQuery withFetchSize(int value) {
    return new ReadOnlyQuery(sql, timeout, maxRows, value);
  }

  /** 제한 시간 (초, 1-300). {@code Statement.setQueryTimeout} 에 준다. */
  public int timeoutSeconds() {
    return Math.toIntExact(timeout.getSeconds());
  }

  /** 범위를 검사하고 초 단위로 올린다. 범위 검사를 먼저 해서 올림이 넘치지 않는다 (300 초 이하의 값은 올려도 300 초 이하다). */
  private static Duration wholeSeconds(Duration value) {
    if (value == null || value.isNegative() || value.isZero() || value.compareTo(MAX_TIMEOUT) > 0) {
      throw new IllegalArgumentException(TIMEOUT_OUT_OF_RANGE);
    }
    long seconds = value.getSeconds() + (value.getNano() > 0 ? 1 : 0);
    return Duration.ofSeconds(seconds);
  }

  /** SQL 은 길이만 보인다 (로그나 예외 메시지에 SQL 이 남지 않게). */
  @Override
  public String toString() {
    return "ReadOnlyQuery[sqlLength="
        + sql.length()
        + ", timeout="
        + timeout
        + ", maxRows="
        + maxRows
        + ", fetchSize="
        + fetchSize
        + "]";
  }
}
