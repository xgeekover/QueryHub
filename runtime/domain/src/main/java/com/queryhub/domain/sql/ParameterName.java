package com.queryhub.domain.sql;

import java.util.Objects;

/**
 * 이름 붙은 매개변수의 이름 (P2-03 F2, 사람의 결정 R2). SQL 의 {@code :name} 에서 {@code name} 이다.
 *
 * <p>규칙: ASCII 글자나 {@code _} 로 시작하고 ASCII 글자, 숫자, {@code _} 가 이어지며 1-{@value
 * NamedParameterSql#MAX_NAME_LENGTH} 자다 ({@code [A-Za-z_][A-Za-z0-9_]{0,63}}). 대소문자를 구별한다 ({@code
 * id} 와 {@code ID} 는 다른 이름이다). 정규식을 쓰지 않고 글자를 하나씩 본다.
 *
 * <p>null 이면 {@link NullPointerException}("value"), 규칙에 맞지 않으면 고정 메시지의 {@link
 * IllegalArgumentException} 이고, 메시지에 값은 없다. 이름은 값이 아니어서 {@link #toString()} 은 이름을 그대로 보인다.
 *
 * @param value 이름 ({@code :} 는 빼고)
 */
public record ParameterName(String value) {

  /** 규칙 위반의 고정 메시지. 입력 값을 넣지 않는다. */
  static final String INVALID_MESSAGE =
      "매개변수 이름은 ASCII 글자나 _ 로 시작하고 ASCII 글자, 숫자, _ 로 된 1-"
          + NamedParameterSql.MAX_NAME_LENGTH
          + " 자여야 한다.";

  /**
   * @throws NullPointerException 이름이 null 이면
   * @throws IllegalArgumentException 이름이 규칙에 맞지 않으면. 메시지는 고정이고 값을 담지 않는다
   */
  public ParameterName {
    Objects.requireNonNull(value, "value");
    if (!isValid(value)) {
      throw new IllegalArgumentException(INVALID_MESSAGE);
    }
  }

  /** 값이 이름 규칙에 맞는지 (null 이면 false). 예외를 던지지 않는다. */
  public static boolean isValid(String value) {
    if (value == null || value.isEmpty() || value.length() > NamedParameterSql.MAX_NAME_LENGTH) {
      return false;
    }
    if (!isNameStart(value.charAt(0))) {
      return false;
    }
    for (int i = 1; i < value.length(); i++) {
      if (!isNamePart(value.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /** 이름의 첫 글자가 될 수 있는 글자: ASCII 글자와 {@code _}. */
  static boolean isNameStart(char c) {
    return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
  }

  /** 이름의 둘째 글자부터 올 수 있는 글자: ASCII 글자, 숫자, {@code _}. */
  static boolean isNamePart(char c) {
    return isNameStart(c) || (c >= '0' && c <= '9');
  }

  /** 이름 그대로. 값이 아니다. */
  @Override
  public String toString() {
    return value;
  }
}
