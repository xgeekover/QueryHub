package com.queryhub.domain.connection;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 한 DB 종류의 TLS 모드 순서 (P1-08b F11, 사람 결정 Q1). Provider 가 드라이버의 뜻에 맞게 선언하고, 비밀번호 없이 고칠 때 TLS 모드가
 * 약해졌는지는 application 이 {@link #strengthOf} 로 비교한다.
 *
 * <p>값과 옵션 이름은 대소문자를 그대로 비교한다 (허용 목록과 같은 규칙).
 *
 * @param optionName TLS 모드를 정하는 옵션 이름 (예: PostgreSQL {@code sslmode}, MariaDB {@code sslMode})
 * @param values 허용되는 값. 가장 약한 것부터 가장 강한 것 순서. 비어 있지 않고 겹치지 않는다
 * @param defaultValue 옵션이 없을 때 드라이버가 쓰는 값. {@code values} 에 있어야 한다
 */
public record TlsModeOrder(String optionName, List<String> values, String defaultValue) {

  /**
   * 값을 검사하고 목록을 바꿀 수 없는 사본으로 둔다.
   *
   * @throws IllegalArgumentException 옵션 이름 형식이 아니거나, 목록이 비었거나 null 이나 빈 값이 있거나 겹치거나, 기본값이 목록에 없으면.
   *     메시지에 값은 없다.
   */
  public TlsModeOrder {
    if (optionName == null || !ConnectionFieldRules.isOptionName(optionName)) {
      throw new IllegalArgumentException("TLS 모드 옵션 이름 형식이 아니다.");
    }
    if (values == null || values.isEmpty()) {
      throw new IllegalArgumentException("TLS 모드 값 목록이 비어 있다.");
    }
    Set<String> seen = new HashSet<>();
    for (String value : values) {
      if (value == null || value.isEmpty()) {
        throw new IllegalArgumentException("TLS 모드 값 목록에 빈 값이 있다.");
      }
      if (!seen.add(value)) {
        throw new IllegalArgumentException("TLS 모드 값 목록에 같은 값이 두 번 있다.");
      }
    }
    values = List.copyOf(values);
    if (defaultValue == null || !values.contains(defaultValue)) {
      throw new IllegalArgumentException("TLS 모드 기본값이 값 목록에 없다.");
    }
  }

  /**
   * 옵션의 TLS 모드 강도: 값의 목록 위치(0 이 가장 약하다). 옵션이 없으면 기본값의 위치다.
   *
   * @param options 접속 옵션 (예: {@link ConnectionSettings#options()})
   * @throws NullPointerException options 가 null 이면
   * @throws IllegalArgumentException 옵션 값이 목록에 없으면. 메시지에 값은 없다.
   */
  public int strengthOf(Map<String, String> options) {
    Objects.requireNonNull(options, "options");
    String value = options.get(optionName);
    int index = values.indexOf(value == null ? defaultValue : value);
    if (index < 0) {
      throw new IllegalArgumentException("TLS 모드 옵션 값이 순서 목록에 없다.");
    }
    return index;
  }
}
