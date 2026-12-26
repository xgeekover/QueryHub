package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.sql.ParameterName;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * 아직 검사하지 않은 SQL 정의의 값 (P2-06b). 받은 그대로 담고, {@link #toContent()} 가 {@link SqlDefinitionContent} 를
 * 만든다. 저장하려고 받은 값도 저장소에서 읽은 행도 이 길 하나로만 정의가 된다.
 *
 * <p>무엇을 넣어도 실패는 {@link SqlDefinitionException} 이다. 값의 규칙은 여기에 없다: 도메인 값의 생성자가 보고, 여기서는 그 앞의 차례와
 * 파라미터의 자리만 정한다.
 *
 * <p>받은 목록은 만들 때 한 번만 읽어 베낀다. 그래서 검사한 값과 정의가 가지는 값이 언제나 같다. 상한보다 하나 많은 원소까지만 베낀다: 그보다 긴 목록은 어차피
 * 거부하므로 나머지는 읽지 않는다.
 *
 * @param code 코드 ({@link SqlCode})
 * @param name 이름
 * @param description 설명, 없으면 null
 * @param connectionId 연결 ID ({@link ConnectionId})
 * @param sql SQL 원문
 * @param enabled 켜져 있는지
 * @param parameters 파라미터, 보이는 순서대로
 */
public record SqlDefinitionInput(
    String code,
    String name,
    String description,
    String connectionId,
    String sql,
    boolean enabled,
    List<Parameter> parameters) {

  public SqlDefinitionInput {
    parameters = copy(parameters, SqlDefinitionContent.MAX_PARAMETERS);
  }

  /**
   * 검사하고 정의의 내용을 만든다.
   *
   * <p>차례: 파라미터의 수, 규칙의 글의 합({@link SqlDefinitionContent#MAX_RULE_TEXT_LENGTH}), 그다음에야 값 하나하나(코드,
   * 연결 ID, 파라미터를 순서대로, 나머지는 {@link SqlDefinitionContent} 의 차례). 규칙 하나를 만드는 데 드는 시간은 글의 길이를 따라 늘어서,
   * 합을 보기 전에는 패턴도 허용 값도 보지 않는다.
   *
   * @throws SqlDefinitionException 규칙에 맞지 않으면. 처음 것만. 파라미터 하나의 실패에는 그 자리({@link
   *     SqlDefinitionException#parameterPosition()})가 있고, 이름이 규칙에 맞으면 이름도 있다
   */
  public SqlDefinitionContent toContent() {
    if (parameters == null) {
      throw SqlDefinitionException.definition("parameters");
    }
    SqlDefinitionContent.requireWithinLimits(
        parameters.size(),
        parameters.stream().filter(Objects::nonNull).flatMap(Parameter::ruleTexts));
    return new SqlDefinitionContent(
        new SqlCode(code),
        name,
        description,
        connection(connectionId),
        sql,
        enabled,
        IntStream.rangeClosed(1, parameters.size()).mapToObj(this::parameter).toList());
  }

  /**
   * 목록에 보이는 글만 검사한다. 목록은 SQL 과 파라미터를 읽지 않으므로 {@link #toContent()} 를 쓸 수 없다. 규칙은 같은 것이고 같은 자리에 있다.
   *
   * @throws SqlDefinitionException 규칙에 맞지 않으면 (필드 {@code code}, {@code connectionId}, {@code name},
   *     {@code description}. 이 순서로 보고 처음 것만)
   */
  public static void requireListable(
      String code, String name, String description, String connectionId) {
    new SqlCode(code);
    connection(connectionId);
    SqlDefinitionContent.normalizedName(name);
    SqlDefinitionContent.requireDescription(description);
  }

  /** 파라미터의 수만 보인다. */
  @Override
  public String toString() {
    return "SqlDefinitionInput[parameterCount=" + size(parameters) + "]";
  }

  private static ConnectionId connection(String id) {
    try {
      return new ConnectionId(id);
    } catch (IllegalArgumentException invalid) {
      throw SqlDefinitionException.definition("connectionId");
    }
  }

  /**
   * @param position 1 부터 센 자리
   */
  private SqlParameterDefinition parameter(int position) {
    Parameter given = parameters.get(position - 1);
    if (given == null) {
      throw SqlDefinitionException.missingParameter(position);
    }
    if (!ParameterName.isValid(given.name)) {
      throw SqlDefinitionException.invalidParameterName(position);
    }
    ParameterName name = new ParameterName(given.name);
    try {
      ParameterDataType type =
          Arrays.stream(ParameterDataType.values())
              .filter(known -> known.name().equals(given.dataType))
              .findFirst()
              .orElseThrow(() -> SqlDefinitionException.parameter(name, "dataType"));
      Rule rule = given.validationRule;
      return new SqlParameterDefinition(
          name,
          type,
          given.required,
          given.multiple,
          given.defaultValue,
          given.description,
          new ValidationRule(
              type,
              rule.minLength,
              rule.maxLength,
              rule.pattern,
              rule.min,
              rule.max,
              rule.allowedValues));
    } catch (SqlDefinitionException refusal) {
      throw refusal.at(position, name);
    }
  }

  private static <T> List<T> copy(List<T> given, int limit) {
    return given == null ? null : given.stream().limit(limit + 1L).toList();
  }

  private static int size(List<?> list) {
    return list == null ? 0 : list.size();
  }

  /**
   * 아직 검사하지 않은 파라미터 하나.
   *
   * @param name 이름
   * @param dataType {@link ParameterDataType} 의 이름. 글자 그대로 읽는다: 공백을 떼지 않고 대소문자를 바꾸지 않는다
   * @param required 필수인지
   * @param multiple 목록인지
   * @param defaultValue 기본값의 글, 없으면 null
   * @param description 설명, 없으면 null
   * @param validationRule 검증 규칙. null 은 키가 없는 규칙과 같다
   */
  public record Parameter(
      String name,
      String dataType,
      boolean required,
      boolean multiple,
      String defaultValue,
      String description,
      Rule validationRule) {

    public Parameter {
      if (validationRule == null) {
        validationRule = new Rule(null, null, null, null, null, null);
      }
    }

    /** 허용 값의 수만 보인다. */
    @Override
    public String toString() {
      return "Parameter[allowedValueCount=" + size(validationRule.allowedValues) + "]";
    }

    private Stream<String> ruleTexts() {
      return SqlParameterDefinition.ruleTexts(
          defaultValue,
          validationRule.pattern,
          validationRule.min,
          validationRule.max,
          validationRule.allowedValues);
    }
  }

  /** 아직 검사하지 않은 검증 규칙. 키의 뜻은 {@link ValidationRule} 과 같고, 없는 키는 null 이다. */
  public record Rule(
      Integer minLength,
      Integer maxLength,
      String pattern,
      String min,
      String max,
      List<String> allowedValues) {

    public Rule {
      allowedValues = copy(allowedValues, ValidationRule.MAX_ALLOWED_VALUES);
    }

    /** 허용 값의 수만 보인다. */
    @Override
    public String toString() {
      return "Rule[allowedValueCount=" + size(allowedValues) + "]";
    }
  }
}
