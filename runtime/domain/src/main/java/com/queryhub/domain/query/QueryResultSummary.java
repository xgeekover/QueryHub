package com.queryhub.domain.query;

import java.time.Duration;
import java.util.Objects;

/**
 * 끝난 조회의 요약 (P1-12b F1, F8). 행은 담지 않는다: 행은 소비자가 하나씩 받는다 (ADR-005).
 *
 * @param rowCount 소비자에게 준 행 수
 * @param truncated 최대 행 수보다 행이 더 있어서 나머지를 주지 않았으면 true (사람의 결정 B2 「1천/10만 행, 넘으면 잘림 (권장)」,
 *     2026-12-09). 소비자가 스스로 멈춘 것은 잘림이 아니다
 * @param elapsed 걸린 시간
 */
public record QueryResultSummary(long rowCount, boolean truncated, Duration elapsed) {

  static final String NEGATIVE_ROW_COUNT = "행 수는 음수가 아니어야 한다.";
  static final String NEGATIVE_ELAPSED = "걸린 시간은 음수가 아니어야 한다.";

  /**
   * @throws IllegalArgumentException 행 수나 걸린 시간이 음수이면
   * @throws NullPointerException elapsed 가 null 이면
   */
  public QueryResultSummary {
    if (rowCount < 0) {
      throw new IllegalArgumentException(NEGATIVE_ROW_COUNT);
    }
    Objects.requireNonNull(elapsed, "elapsed");
    if (elapsed.isNegative()) {
      throw new IllegalArgumentException(NEGATIVE_ELAPSED);
    }
  }
}
