package com.queryhub.domain.sqldefinition;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * SQL 정의의 코드 (sqlCode, 사람의 결정 R8). 쓴 대소문자를 그대로 두고, 대소문자만 다른 코드는 같은 키({@link #key()})라서 둘 저장할 수 없다.
 *
 * <p>ASCII 영문자로 시작하고 ASCII 영문자, 숫자, {@code _}, {@code -} 가 이어지는 1–64 자다.
 *
 * @param value {@code [A-Za-z][A-Za-z0-9_-]{0,63}}
 */
public record SqlCode(String value) {

  private static final Pattern VALUE = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");

  /**
   * @throws SqlDefinitionException 규칙에 맞지 않으면 (필드 {@code code}). 메시지에 값은 없다.
   */
  public SqlCode {
    if (value == null || !VALUE.matcher(value).matches()) {
      throw SqlDefinitionException.definition("code");
    }
  }

  /** 같은 코드인지 가르는 키: 소문자로 바꾼 코드. */
  public String key() {
    return value.toLowerCase(Locale.ROOT);
  }

  /** 코드는 길이만 보인다 (이 패키지의 toString 에는 사용자가 쓴 글이 없다). */
  @Override
  public String toString() {
    return "SqlCode[length=" + value.length() + "]";
  }
}
