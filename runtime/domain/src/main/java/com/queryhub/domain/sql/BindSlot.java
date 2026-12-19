package com.queryhub.domain.sql;

import java.util.Objects;

/**
 * JDBC 문장의 {@code ?} 하나에 묶을 값의 자리 (P2-03 F7). 값은 담지 않는다: 어느 매개변수의 값인지와, 모음 매개변수이면 몇 번째 원소인지만 담는다.
 *
 * <p>{@link #toString()} 은 이름 대신 이름의 길이만 보인다.
 *
 * @param name 매개변수 이름
 * @param elementIndex 모음 매개변수의 원소 위치 (0 부터). 하나짜리 매개변수이면 {@link #SCALAR}
 */
public record BindSlot(ParameterName name, int elementIndex) {

  /** 하나짜리(모음이 아닌) 매개변수의 원소 위치. */
  public static final int SCALAR = -1;

  /** 원소 위치가 범위 밖일 때의 고정 메시지. */
  static final String INVALID_ELEMENT_INDEX =
      "원소 위치는 -1(하나짜리) 이거나 0-" + (NamedParameterSql.MAX_COLLECTION_SIZE - 1) + " 이어야 한다.";

  /**
   * @throws NullPointerException name 이 null 이면
   * @throws IllegalArgumentException 원소 위치가 {@link #SCALAR} 보다 작거나 {@link
   *     NamedParameterSql#MAX_COLLECTION_SIZE} 이상이면
   */
  public BindSlot {
    Objects.requireNonNull(name, "name");
    if (elementIndex < SCALAR || elementIndex >= NamedParameterSql.MAX_COLLECTION_SIZE) {
      throw new IllegalArgumentException(INVALID_ELEMENT_INDEX);
    }
  }

  /** 하나짜리 매개변수의 자리. */
  public static BindSlot scalar(ParameterName name) {
    return new BindSlot(name, SCALAR);
  }

  /** 모음 매개변수의 {@code index} 번째(0 부터) 원소의 자리. */
  public static BindSlot element(ParameterName name, int index) {
    if (index < 0) {
      throw new IllegalArgumentException(INVALID_ELEMENT_INDEX);
    }
    return new BindSlot(name, index);
  }

  /** 모음 매개변수의 원소이면 true. */
  public boolean isCollectionElement() {
    return elementIndex != SCALAR;
  }

  /** 이름은 길이만 보인다. */
  @Override
  public String toString() {
    return "BindSlot[nameLength=" + name.value().length() + ", elementIndex=" + elementIndex + "]";
  }
}
