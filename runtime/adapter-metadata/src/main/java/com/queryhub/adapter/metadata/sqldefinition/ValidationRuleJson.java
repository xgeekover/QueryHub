package com.queryhub.adapter.metadata.sqldefinition;

import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import com.queryhub.domain.sqldefinition.ValidationRule;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검증 규칙을 sql_parameter.validation_rule 의 JSON 으로 쓰고 읽는다 (P2-06b).
 *
 * <p>쓴 글은 언제나 같다: 있는 키만, 정해진 순서로, 공백 없이 쓴다. 키가 없는 규칙은 NULL 이다. 데이터 형식은 다른 열에 있다.
 *
 * <p>읽을 때는 여기서 쓴 꼴만 받는다. 규칙이 맞는지는 보지 않는다 (도메인이 본다). Jackson 의 예외는 메시지에 읽던 글을 담으므로 원인으로 붙이지 않는다.
 */
final class ValidationRuleJson {

  /**
   * 읽는 글의 길이의 상한 (UTF-16 문자). 정의 하나의 규칙의 글은 65,536 자까지이고 JSON 에서 글자 하나는 많아야 여섯 자(제어 문자)다. 그 합
   * 393,216 에 키, 따옴표, 쉼표를 더해도 넘지 않는다.
   */
  static final int MAX_LENGTH = 400_000;

  static final String UNREADABLE = "저장된 검증 규칙을 읽을 수 없다.";

  private static final String MIN_LENGTH = "minLength";
  private static final String MAX_LENGTH_KEY = "maxLength";
  private static final String PATTERN = "pattern";
  private static final String MIN = "min";
  private static final String MAX = "max";
  private static final String ALLOWED_VALUES = "allowedValues";

  private static final Set<String> KEYS =
      Set.of(MIN_LENGTH, MAX_LENGTH_KEY, PATTERN, MIN, MAX, ALLOWED_VALUES);

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private ValidationRuleJson() {}

  /** 규칙의 JSON. 키가 없으면 null. */
  static String write(ValidationRule rule) {
    Map<String, Object> keys = new LinkedHashMap<>();
    keys.put(MIN_LENGTH, rule.minLength());
    keys.put(MAX_LENGTH_KEY, rule.maxLength());
    keys.put(PATTERN, rule.pattern());
    keys.put(MIN, rule.min());
    keys.put(MAX, rule.max());
    keys.put(ALLOWED_VALUES, rule.allowedValues());
    keys.values().removeIf(Objects::isNull);
    return keys.isEmpty() ? null : JSON.writeValueAsString(keys);
  }

  /**
   * 저장된 글을 읽는다. null 은 null 이다 (규칙이 없다).
   *
   * @throws IllegalArgumentException 상한보다 길거나, JSON 객체 하나가 아니거나, 모르는 키나 겹친 키가 있거나, 값의 형식이 다르면. 메시지는
   *     고정이다
   */
  static Rule read(String json) {
    if (json == null) {
      return null;
    }
    if (json.length() > MAX_LENGTH) {
      throw unreadable();
    }
    JsonNode rule;
    try {
      rule = JSON.readTree(json);
    } catch (JacksonException notJson) {
      throw unreadable();
    }
    if (!rule.isObject() || !KEYS.containsAll(rule.propertyNames())) {
      throw unreadable();
    }
    return new Rule(
        integer(rule.get(MIN_LENGTH)),
        integer(rule.get(MAX_LENGTH_KEY)),
        text(rule.get(PATTERN)),
        text(rule.get(MIN)),
        text(rule.get(MAX)),
        texts(rule.get(ALLOWED_VALUES)));
  }

  /** 소수점이나 지수가 없는 int 범위의 수. 없는 키는 null 이고, 값이 null 인 키는 거부한다. */
  private static Integer integer(JsonNode value) {
    if (value == null) {
      return null;
    }
    if (!value.isInt()) {
      throw unreadable();
    }
    return value.intValue();
  }

  private static String text(JsonNode value) {
    if (value == null) {
      return null;
    }
    if (!value.isString()) {
      throw unreadable();
    }
    return value.stringValue();
  }

  private static List<String> texts(JsonNode values) {
    if (values == null) {
      return null;
    }
    if (!values.isArray()) {
      throw unreadable();
    }
    return values.valueStream().map(ValidationRuleJson::text).toList();
  }

  private static IllegalArgumentException unreadable() {
    return new IllegalArgumentException(UNREADABLE);
  }
}
