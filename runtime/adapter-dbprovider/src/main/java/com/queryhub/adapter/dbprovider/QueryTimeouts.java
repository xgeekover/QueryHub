package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.query.ReadOnlyQuery;
import java.time.Duration;

/**
 * 업무 조회의 제한 시간 (P1-12a, 사람의 결정 Q7 「30초·상한 300초 (권장)」).
 *
 * <ul>
 *   <li>{@link #DEFAULT_QUERY_TIMEOUT} 30 초: 업무 조회의 기본 제한 시간. 조회 경로({@link JdbcQueryExecutor},
 *       P1-12b)는 {@code Statement.setQueryTimeout} 으로 끊고 행 사이에서 같은 기한을 본다. 값의 출처는 도메인의 {@link
 *       ReadOnlyQuery#DEFAULT_TIMEOUT} 이다 (같은 값을 두 곳에 적지 않는다).
 *   <li>{@link #MAX_QUERY_TIMEOUT} 300 초: 조회 제한 시간의 상한.
 *   <li>{@link #POOL_READ_TIMEOUT} 330 초 = 상한 + {@link #POOL_READ_TIMEOUT_MARGIN}(30 초): 풀 연결의 드라이버
 *       읽기 제한. 풀 연결은 접속 테스트와 같은 고정 속성({@link JdbcProviderSpi#fixedProperties}, 읽기 제한 = 접속 제한 시간)으로
 *       로그인하고, 로그인 직후 풀용 {@code DriverConnectDataSource} 가 {@code Connection.setNetworkTimeout} 으로
 *       이 값을 준다 (로그인은 접속 제한 시간에 끝난다). 응답하지 않는 서버(TCP RST 도 없는 경우)를 위한 마지막 경계라서 조회 제한 시간이 언제나 먼저
 *       끊는다. 접속 설정의 접속 제한 시간(1-120 초)보다 늘 길어서 그 값과 같아질 수 없다.
 * </ul>
 */
public final class QueryTimeouts {

  /** 업무 조회의 기본 제한 시간. */
  public static final Duration DEFAULT_QUERY_TIMEOUT = ReadOnlyQuery.DEFAULT_TIMEOUT;

  /** 업무 조회 제한 시간의 상한. */
  public static final Duration MAX_QUERY_TIMEOUT = ReadOnlyQuery.MAX_TIMEOUT;

  /** 풀의 드라이버 읽기 제한이 조회 제한 시간의 상한보다 더 기다리는 시간. */
  public static final Duration POOL_READ_TIMEOUT_MARGIN = Duration.ofSeconds(30);

  /** 풀 연결의 드라이버 읽기 제한: {@link #MAX_QUERY_TIMEOUT} + {@link #POOL_READ_TIMEOUT_MARGIN}. */
  public static final Duration POOL_READ_TIMEOUT = MAX_QUERY_TIMEOUT.plus(POOL_READ_TIMEOUT_MARGIN);

  private QueryTimeouts() {}
}
