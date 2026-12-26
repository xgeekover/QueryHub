package com.queryhub.domain.sqldefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * SQL 파라미터 하나의 검증 규칙 (사람의 결정 R5, P2-06a AC06). 없는 키는 null 이고, 키가 하나도 없는 규칙도 보통의 값이다.
 *
 * <table>
 *   <caption>데이터 형식마다 쓸 수 있는 키</caption>
 *   <tr><th>형식</th><th>키</th></tr>
 *   <tr><td>STRING</td><td>minLength, maxLength, pattern, allowedValues</td></tr>
 *   <tr><td>INTEGER, LONG, DECIMAL</td><td>min, max, allowedValues</td></tr>
 *   <tr><td>DATE, TIME, DATETIME, TIMESTAMP</td><td>min, max</td></tr>
 *   <tr><td>BOOLEAN</td><td>없음</td></tr>
 * </table>
 *
 * <ul>
 *   <li>글자 수는 모두 코드 포인트의 수다 (UTF-16 문자의 수가 아니다): minLength, maxLength, 값의 상한, 패턴의 길이와 패턴의 글자 하나.
 *       그래서 {@code maxLength} 5 와 {@code .{0,5}} 는 같은 길이를 뜻한다.
 *   <li>minLength 와 maxLength 는 0–{@value #MAX_VALUE_LENGTH} 이다. 값은 규칙과 관계없이 {@value
 *       #MAX_VALUE_LENGTH} 자까지다.
 *   <li>min, max, allowedValues 의 글은 {@link ParameterDataType#parse} 로 읽고 값으로 견준다. min 과 max 는 그 값도
 *       받는다.
 *   <li>allowedValues 는 1–{@value #MAX_ALLOWED_VALUES} 개다. 같은 값({@link
 *       ParameterDataType#sameValue})은 둘 쓸 수 없다: DECIMAL 의 {@code 1.0} 과 {@code 1.00}, INTEGER 의
 *       {@code 0} 과 {@code -0} 은 같은 값이고, STRING 은 글자가 모두 같아야 같은 값이다. 규칙의 다른 키를 어기는 허용 값은 쓸 수 있는 값이
 *       아니므로 규칙을 만들 때 거부한다.
 *   <li>pattern 의 문법과 상한은 {@link BoundedPattern} 에 있다. 값 전체가 맞아야 한다.
 * </ul>
 *
 * <p>JSON 으로 쓴 규칙의 상한은 저장소의 일이다 (P2-06b).
 *
 * <p>{@link #toString()} 은 데이터 형식만 보인다. 예외와 {@link #check} 의 답에도 규칙과 값의 내용이 없다.
 *
 * @param type 데이터 형식
 * @param minLength 가장 짧은 글자 수, 없으면 null
 * @param maxLength 가장 긴 글자 수, 없으면 null
 * @param pattern 값 전체가 맞아야 하는 패턴, 없으면 null
 * @param min 가장 작은 값의 글, 없으면 null
 * @param max 가장 큰 값의 글, 없으면 null
 * @param allowedValues 허용 값의 글, 없으면 null
 */
public record ValidationRule(
    ParameterDataType type,
    Integer minLength,
    Integer maxLength,
    String pattern,
    String min,
    String max,
    List<String> allowedValues) {

  /** 값 하나의 글자 수의 상한 (코드 포인트). */
  public static final int MAX_VALUE_LENGTH = 4_096;

  /** 허용 값의 수의 상한. */
  public static final int MAX_ALLOWED_VALUES = 100;

  static final String TYPE_REQUIRED = "데이터 형식은 null 이 아니어야 한다.";
  static final String VALUE_NOT_OF_TYPE = "검사할 값이 규칙의 데이터 형식의 글이 아니다.";

  /**
   * @throws NullPointerException type 이 null 이면 (메시지는 고정)
   * @throws ValidationRuleException 규칙을 만들 수 없으면
   */
  public ValidationRule {
    Objects.requireNonNull(type, TYPE_REQUIRED);
    requireAllowedKeys(
        type,
        minLength != null || maxLength != null || pattern != null,
        min != null || max != null,
        allowedValues != null);
    requireLength(minLength);
    requireLength(maxLength);
    if (minLength != null && maxLength != null && minLength > maxLength) {
      throw new ValidationRuleException(ValidationRuleProblem.RANGE_REVERSED);
    }
    if (pattern != null) {
      // 만들 수 있는지만 본다. 검사는 글에서 다시 만든다 (record 가 규칙의 글만 가진다).
      new BoundedPattern(pattern);
    }
    requireBound(type, min);
    requireBound(type, max);
    if (min != null && max != null && compare(type, min, max) > 0) {
      throw new ValidationRuleException(ValidationRuleProblem.RANGE_REVERSED);
    }
    if (allowedValues != null) {
      // 너무 긴 목록은 베끼지 않는다 (P2-06b, review A2-R2). 수는 사본에서 다시 센다: 목록이 그 사이에 바뀔 수 있다.
      if (allowedValues.size() > MAX_ALLOWED_VALUES) {
        throw new ValidationRuleException(ValidationRuleProblem.ALLOWED_VALUES_COUNT);
      }
      // 먼저 베끼고 사본을 본다: 검사한 값과 규칙이 가지는 값이 언제나 같다. List.copyOf 는 null 원소에서 NullPointerException
      // 을 던지므로 검사한 뒤에 쓴다.
      List<String> copy = new ArrayList<>(allowedValues);
      requireAllowedValues(
          new ValidationRule(type, minLength, maxLength, pattern, min, max, null), copy);
      allowedValues = List.copyOf(copy);
    }
  }

  /**
   * 값이 규칙에 맞는지 본다. 규칙은 {@link ValidationFailure} 의 순서로 보고 처음 어긴 것 하나만 돌려준다.
   *
   * @param text 규칙의 데이터 형식의 글 ({@link ParameterDataType#accepts})
   * @return 어긴 규칙. 맞으면 비어 있다
   * @throws NullPointerException text 가 null 이면 (메시지는 고정)
   * @throws IllegalArgumentException text 가 데이터 형식의 글이 아니면 (메시지는 고정)
   */
  public Optional<ValidationFailure> check(String text) {
    if (!type.accepts(text)) {
      throw new IllegalArgumentException(VALUE_NOT_OF_TYPE);
    }
    return Optional.ofNullable(firstFailure(text));
  }

  /** 데이터 형식만. 패턴, 경계, 허용 값은 보이지 않는다. */
  @Override
  public String toString() {
    return "ValidationRule[type=" + type + "]";
  }

  private ValidationFailure firstFailure(String text) {
    int length = text.codePointCount(0, text.length());
    if (length > MAX_VALUE_LENGTH) {
      return ValidationFailure.VALUE_TOO_LONG;
    }
    if (minLength != null && length < minLength) {
      return ValidationFailure.MIN_LENGTH;
    }
    if (maxLength != null && length > maxLength) {
      return ValidationFailure.MAX_LENGTH;
    }
    if (pattern != null && !new BoundedPattern(pattern).matches(text)) {
      return ValidationFailure.PATTERN;
    }
    if (min != null && compare(type, text, min) < 0) {
      return ValidationFailure.MIN;
    }
    if (max != null && compare(type, text, max) > 0) {
      return ValidationFailure.MAX;
    }
    if (allowedValues != null
        && allowedValues.stream().noneMatch(allowed -> same(type, text, allowed))) {
      return ValidationFailure.ALLOWED_VALUES;
    }
    return null;
  }

  private static void requireAllowedKeys(
      ParameterDataType type, boolean textKeys, boolean bounds, boolean allowedValues) {
    boolean valid =
        switch (type) {
          case STRING -> !bounds;
          case INTEGER, LONG, DECIMAL -> !textKeys;
          case DATE, TIME, DATETIME, TIMESTAMP -> !textKeys && !allowedValues;
          case BOOLEAN -> !textKeys && !bounds && !allowedValues;
        };
    if (!valid) {
      throw new ValidationRuleException(ValidationRuleProblem.KEY_NOT_ALLOWED);
    }
  }

  private static void requireLength(Integer length) {
    if (length != null && (length < 0 || length > MAX_VALUE_LENGTH)) {
      throw new ValidationRuleException(ValidationRuleProblem.LENGTH_OUT_OF_RANGE);
    }
  }

  private static void requireBound(ParameterDataType type, String bound) {
    if (bound != null && !type.accepts(bound)) {
      throw new ValidationRuleException(ValidationRuleProblem.BOUND_INVALID);
    }
  }

  /**
   * @param others allowedValues 만 뺀 같은 규칙
   */
  private static void requireAllowedValues(ValidationRule others, List<String> values) {
    if (values.isEmpty() || values.size() > MAX_ALLOWED_VALUES) {
      throw new ValidationRuleException(ValidationRuleProblem.ALLOWED_VALUES_COUNT);
    }
    for (int i = 0; i < values.size(); i++) {
      String value = values.get(i);
      if (value == null || !others.type.accepts(value)) {
        throw new ValidationRuleException(ValidationRuleProblem.ALLOWED_VALUE_INVALID);
      }
      if (values.subList(0, i).stream().anyMatch(earlier -> same(others.type, value, earlier))) {
        throw new ValidationRuleException(ValidationRuleProblem.ALLOWED_VALUE_DUPLICATE);
      }
      if (others.firstFailure(value) != null) {
        throw new ValidationRuleException(ValidationRuleProblem.ALLOWED_VALUE_BREAKS_RULE);
      }
    }
  }

  private static int compare(ParameterDataType type, String left, String right) {
    return type.compare(type.parse(left).orElseThrow(), type.parse(right).orElseThrow());
  }

  private static boolean same(ParameterDataType type, String left, String right) {
    return type.sameValue(type.parse(left).orElseThrow(), type.parse(right).orElseThrow());
  }
}
