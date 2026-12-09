package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.query.ReadOnlyQuery;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** P1-12a AC5 (사람의 결정 Q7 「30초·상한 300초 (권장)」): 조회 제한 시간의 기본값, 상한, 풀의 드라이버 읽기 제한. */
class QueryTimeoutsTest {

  @Test
  void theDefaultIsThirtySecondsAndTheCeilingThreeHundred() {
    assertThat(QueryTimeouts.DEFAULT_QUERY_TIMEOUT).isEqualTo(Duration.ofSeconds(30));
    assertThat(QueryTimeouts.MAX_QUERY_TIMEOUT).isEqualTo(Duration.ofSeconds(300));
    assertThat(QueryTimeouts.DEFAULT_QUERY_TIMEOUT).isLessThan(QueryTimeouts.MAX_QUERY_TIMEOUT);
  }

  /** P1-12b: 조회 경로의 기본값과 상한은 도메인의 ReadOnlyQuery 와 같은 값이다 (한 곳에 적는다). */
  @Test
  void theQueryPathUsesTheSameDefaultAndCeiling() {
    assertThat(QueryTimeouts.DEFAULT_QUERY_TIMEOUT).isEqualTo(ReadOnlyQuery.DEFAULT_TIMEOUT);
    assertThat(QueryTimeouts.MAX_QUERY_TIMEOUT).isEqualTo(ReadOnlyQuery.MAX_TIMEOUT);
    assertThat(ReadOnlyQuery.of("SELECT 1").timeout())
        .isEqualTo(QueryTimeouts.DEFAULT_QUERY_TIMEOUT);
  }

  @Test
  void thePoolReadTimeoutIs330SecondsWhichIs300Plus30() {
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT_MARGIN).isEqualTo(Duration.ofSeconds(30));
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT).isEqualTo(Duration.ofSeconds(330));
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT)
        .isEqualTo(QueryTimeouts.MAX_QUERY_TIMEOUT.plus(QueryTimeouts.POOL_READ_TIMEOUT_MARGIN));
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT.toSeconds()).isEqualTo(300 + 30);
  }

  /** 풀의 읽기 제한은 조회 제한 시간의 상한보다 길고, 어떤 접속 제한 시간(1-120 초)과도 같을 수 없다. */
  @Test
  void thePoolReadTimeoutOutlastsEveryQueryAndEveryConnectTimeout() {
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT).isGreaterThan(QueryTimeouts.MAX_QUERY_TIMEOUT);
    assertThat(QueryTimeouts.POOL_READ_TIMEOUT)
        .isGreaterThan(ConnectionSettings.MAX_CONNECT_TIMEOUT);
  }
}
