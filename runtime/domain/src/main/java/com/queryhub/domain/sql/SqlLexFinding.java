package com.queryhub.domain.sql;

import java.util.Objects;

/**
 * SQL 을 읽다가 찾은 것 하나 (P2-03 F5): 종류와 시작 위치(UTF-16 인덱스)뿐이다. SQL 의 글은 담지 않는다.
 *
 * <p>시작 위치: 매개변수 모양({@code ?}, {@code :1}, {@code $1}, 잘못된 이름)은 첫 글자, 문자열과 따옴표 식별자는 여는 따옴표(접두사
 * {@code E}, {@code N}, {@code q}, {@code nq} 는 빼고), 주석은 {@code /*} 의 {@code /}, 달러 인용은 첫 {@code
 * $}, 짝이 맞지 않는 서로게이트는 그 글자다.
 *
 * @param kind 종류
 * @param start 시작 위치
 */
public record SqlLexFinding(SqlLexFindingKind kind, int start) {

  /** 음수 위치의 고정 메시지. */
  static final String NEGATIVE_START = "발견 위치는 음수가 아니어야 한다.";

  /**
   * @throws NullPointerException kind 가 null 이면
   * @throws IllegalArgumentException start 가 음수이면
   */
  public SqlLexFinding {
    Objects.requireNonNull(kind, "kind");
    if (start < 0) {
      throw new IllegalArgumentException(NEGATIVE_START);
    }
  }
}
