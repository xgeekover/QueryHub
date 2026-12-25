package com.queryhub.domain.sqldefinition;

import java.util.List;
import java.util.OptionalInt;

/**
 * 검증 규칙을 만들 수 없다 (P2-06a AC06). 필드 {@code validationRule} 의 {@link SqlDefinitionException} 이고, 까닭과
 * 패턴 안의 위치를 더 나른다. 메시지는 분류의 고정 메시지다 (패턴, 경계, 허용 값은 어디에도 없다).
 *
 * <p>규칙은 자기 파라미터를 모르므로 {@link #parameterNames()} 는 비어 있다. 어느 파라미터인지는 규칙을 만드는 쪽이 안다. 잡지 않아도 {@code
 * INVALID_PARAMETER} 이고 500 이 되지 않는다.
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
    super(Kind.INVALID_PARAMETER_DEFINITION, "validationRule", List.of(), null);
    this.problem = problem;
    this.patternPosition = patternPosition;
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
