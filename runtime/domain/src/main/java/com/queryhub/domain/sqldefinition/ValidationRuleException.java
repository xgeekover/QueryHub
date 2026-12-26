package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.sql.ParameterName;
import java.util.List;
import java.util.OptionalInt;

/**
 * 검증 규칙을 만들 수 없다 (P2-06a AC06). 필드 {@code validationRule} 의 {@link SqlDefinitionException} 이고, 까닭과
 * 패턴 안의 위치를 더 나른다. 메시지는 분류의 고정 메시지다 (패턴, 경계, 허용 값은 어디에도 없다).
 *
 * <p>규칙은 자기 파라미터를 모르므로 {@link ValidationRule} 이 던진 것에는 {@link #parameterNames()} 와 {@link
 * #parameterPosition()} 이 비어 있다. {@link SqlDefinitionInput} 이 파라미터를 만들 때 둘을 붙인다 (P2-06b). 잡지 않아도
 * {@code INVALID_PARAMETER} 이고 500 이 되지 않는다.
 */
public final class ValidationRuleException extends SqlDefinitionException {

  private static final long serialVersionUID = 1L;

  private static final int NO_POSITION = -1;

  private final ValidationRuleProblem problem;
  private final int patternPosition;

  ValidationRuleException(ValidationRuleProblem problem) {
    this(problem, NO_POSITION);
  }

  ValidationRuleException(ValidationRuleProblem problem, int patternPosition) {
    this(problem, patternPosition, NO_PARAMETER, List.of());
  }

  private ValidationRuleException(
      ValidationRuleProblem problem,
      int patternPosition,
      int parameterPosition,
      List<ParameterName> parameterNames) {
    super(
        Kind.INVALID_PARAMETER_DEFINITION,
        "validationRule",
        parameterPosition,
        parameterNames,
        null,
        null);
    this.problem = problem;
    this.patternPosition = patternPosition;
  }

  @Override
  ValidationRuleException at(int position, ParameterName name) {
    return new ValidationRuleException(problem, patternPosition, position, List.of(name));
  }

  /** 만들 수 없는 까닭. */
  public ValidationRuleProblem problem() {
    return problem;
  }

  /** 까닭이 {@code PATTERN_} 으로 시작하면 패턴 안의 위치(UTF-16 인덱스, 패턴의 끝일 수 있다). 그 밖에는 비어 있다. */
  public OptionalInt patternPosition() {
    return patternPosition == NO_POSITION ? OptionalInt.empty() : OptionalInt.of(patternPosition);
  }
}
