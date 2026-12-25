package com.queryhub.domain.sqldefinition;

import java.util.regex.Pattern;

/**
 * 저장된 SQL 정의의 식별자. 규칙은 접속 정보의 식별자와 같다.
 *
 * @param value {@code [A-Za-z0-9][A-Za-z0-9_-]{0,63}}
 */
public record SqlDefinitionId(String value) {

  private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");

  /**
   * @throws IllegalArgumentException 규칙에 맞지 않으면. 메시지에 값은 없다.
   */
  public SqlDefinitionId {
    if (value == null || !VALUE.matcher(value).matches()) {
      throw new IllegalArgumentException("SQL 정의 ID 는 [A-Za-z0-9][A-Za-z0-9_-]{0,63} 이어야 한다.");
    }
  }

  @Override
  public String toString() {
    return value;
  }
}
