package com.queryhub.domain.sqldefinition;

/**
 * 검증 규칙({@link ValidationRule})을 만들 수 없는 까닭 (P2-06a AC06, AC07). 이름은 고정이다. 규칙의 값(패턴, 경계, 허용 값)은 담지
 * 않는다.
 */
public enum ValidationRuleProblem {

  /** 데이터 형식에 쓸 수 없는 키가 있다 ({@link ValidationRule} 의 표). */
  KEY_NOT_ALLOWED,

  /** minLength 나 maxLength 가 0–{@value ValidationRule#MAX_VALUE_LENGTH} 밖이다. */
  LENGTH_OUT_OF_RANGE,

  /** min 이나 max 가 데이터 형식의 글이 아니다. */
  BOUND_INVALID,

  /** minLength 가 maxLength 보다 크거나 min 이 max 보다 크다. */
  RANGE_REVERSED,

  /** 패턴이 {@value BoundedPattern#MAX_LENGTH} 자를 넘는다. */
  PATTERN_TOO_LONG,

  /** 패턴의 문법 오류: 닫히지 않은 괄호, 되풀이할 것이 없는 {@code *}, 거꾸로 된 구간 등. */
  PATTERN_SYNTAX_ERROR,

  /** 받지 않는 정규식 문법이다: 앞뒤 보기, 역참조, 게으른 되풀이 등. */
  PATTERN_UNSUPPORTED_SYNTAX,

  /** 되풀이를 펼친 패턴의 상태가 {@value BoundedPattern#MAX_STATES} 개를 넘는다. */
  PATTERN_TOO_COMPLEX,

  /** allowedValues 가 비어 있거나 {@value ValidationRule#MAX_ALLOWED_VALUES} 개를 넘는다. */
  ALLOWED_VALUES_COUNT,

  /** 허용 값에 null 이나 데이터 형식의 글이 아닌 것이 있다. */
  ALLOWED_VALUE_INVALID,

  /**
   * 같은 값인 허용 값이 둘 있다 ({@link ParameterDataType#sameValue}: DECIMAL 의 {@code 1.0} 과 {@code 1.00} 도).
   */
  ALLOWED_VALUE_DUPLICATE,

  /** 규칙의 다른 키나 값의 길이 상한을 어기는 허용 값이 있다. */
  ALLOWED_VALUE_BREAKS_RULE
}
