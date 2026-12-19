package com.queryhub.domain.sql;

import java.util.Objects;

/**
 * SQL 안에서 이름 붙은 매개변수가 한 번 쓰인 자리 (P2-03 F1). 위치는 UTF-16 인덱스다.
 *
 * <p>{@link #toString()} 은 이름 대신 이름의 길이와 위치만 보인다 (SQL 의 글이 로그에 남지 않게).
 *
 * @param name 매개변수 이름
 * @param start {@code :} 의 위치
 * @param end 이름 바로 뒤의 위치 (끝은 포함하지 않는다). 언제나 {@code start + 1 + 이름 길이} 다
 * @param soleInListItem 주석과 공백을 빼고 보아 {@code IN (} 바로 뒤에 있고 바로 다음이 {@code )} 이면 true (사람의 결정 R3).
 *     모음 매개변수는 이 자리에서만 쓸 수 있다
 */
public record ParameterOccurrence(ParameterName name, int start, int end, boolean soleInListItem) {

  /** 위치가 이름과 맞지 않을 때의 고정 메시지. */
  static final String INVALID_RANGE = "매개변수의 위치가 이름의 길이와 맞지 않는다.";

  /**
   * @throws NullPointerException name 이 null 이면
   * @throws IllegalArgumentException start 가 음수이거나 end 가 {@code start + 1 + 이름 길이} 가 아니면
   */
  public ParameterOccurrence {
    Objects.requireNonNull(name, "name");
    if (start < 0 || (long) start + 1 + name.value().length() != end) {
      throw new IllegalArgumentException(INVALID_RANGE);
    }
  }

  /** 이름은 길이만 보인다. */
  @Override
  public String toString() {
    return "ParameterOccurrence[nameLength="
        + name.value().length()
        + ", start="
        + start
        + ", end="
        + end
        + ", soleInListItem="
        + soleInListItem
        + "]";
  }
}
