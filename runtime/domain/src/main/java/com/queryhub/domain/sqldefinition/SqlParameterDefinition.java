package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.sql.ParameterName;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * SQL 파라미터 하나의 정의 (P2-06a AC08).
 *
 * <ul>
 *   <li>기본값은 데이터 형식의 글이고 검증 규칙에 맞아야 한다 (값의 상한 {@value ValidationRule#MAX_VALUE_LENGTH} 자도 규칙이 본다).
 *   <li>필수인 파라미터도 기본값을 가질 수 있다. 사람의 결정 R4 「누락이면 기본값을 쓰고, 기본값이 없으면 필수는 400, 아니면 NULL 이다」는 필수인지보다
 *       기본값을 먼저 본다. 필수이고 기본값이 있으면 값을 빼는 것은 되고 null 을 주는 것은 안 된다는 뜻이다 (명시적 null 은 기본값을 쓰지 않는다).
 *   <li>목록 파라미터({@code multiple})는 늘 필수이고 기본값이 없다 (AR-19 Q3 「항상 필수로 (권장)」). 검증 규칙은 원소 하나의 규칙이다.
 * </ul>
 *
 * @param name SQL 의 {@code :name} 의 이름. 대소문자를 가린다
 * @param dataType 값(목록이면 원소)의 데이터 형식
 * @param required 필수인지
 * @param multiple {@code IN (:ids)} 에 쓰는 목록인지
 * @param defaultValue 기본값의 글, 없으면 null
 * @param description 설명, 없으면 null. 상한은 {@value SqlDefinitionContent#MAX_DESCRIPTION_LENGTH} 자
 * @param validationRule 같은 데이터 형식의 검증 규칙. 규칙이 없으면 키가 없는 규칙이다
 */
public record SqlParameterDefinition(
    ParameterName name,
    ParameterDataType dataType,
    boolean required,
    boolean multiple,
    String defaultValue,
    String description,
    ValidationRule validationRule) {

  /**
   * @throws NullPointerException name, dataType, validationRule 이 null 이면
   * @throws SqlDefinitionException 규칙에 맞지 않으면 (필드 {@code validationRule}, {@code required}, {@code
   *     defaultValue}, {@code description}. 이 순서로 보고 처음 것만)
   */
  public SqlParameterDefinition {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(dataType, "dataType");
    Objects.requireNonNull(validationRule, "validationRule");
    if (validationRule.type() != dataType) {
      throw SqlDefinitionException.parameter(name, "validationRule");
    }
    if (multiple && !required) {
      throw SqlDefinitionException.parameter(name, "required");
    }
    if (defaultValue != null
        && (multiple
            || !dataType.accepts(defaultValue)
            || validationRule.check(defaultValue).isPresent())) {
      throw SqlDefinitionException.parameter(name, "defaultValue");
    }
    if (!SqlDefinitionContent.isDescription(description)) {
      throw SqlDefinitionException.parameter(name, "description");
    }
  }

  /** 이 파라미터의 글 가운데 정의 전체의 상한이 세는 것. */
  Stream<String> ruleTexts() {
    return ruleTexts(
        defaultValue,
        validationRule.pattern(),
        validationRule.min(),
        validationRule.max(),
        validationRule.allowedValues());
  }

  /** 정의 전체의 상한({@link SqlDefinitionContent#MAX_RULE_TEXT_LENGTH})이 세는 글. 없는 것(null)은 뺀다. */
  static Stream<String> ruleTexts(
      String defaultValue, String pattern, String min, String max, List<String> allowedValues) {
    return Stream.concat(
            Stream.of(defaultValue, pattern, min, max),
            allowedValues == null ? Stream.empty() : allowedValues.stream())
        .filter(Objects::nonNull);
  }

  /** 이름, 기본값, 설명, 규칙의 내용은 보이지 않는다. */
  @Override
  public String toString() {
    return "SqlParameterDefinition[dataType="
        + dataType
        + ", required="
        + required
        + ", multiple="
        + multiple
        + "]";
  }
}
