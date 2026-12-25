package com.queryhub.domain.sqldefinition;

/** 값이 어긴 검증 규칙 ({@link ValidationRule#check}, P2-06a AC06). 이름은 고정이다. 값과 규칙의 내용은 담지 않는다. */
public enum ValidationFailure {

  /** 값이 {@value ValidationRule#MAX_VALUE_LENGTH} 자를 넘는다. 키가 없는 규칙에도 있는 상한이다. */
  VALUE_TOO_LONG,

  /** minLength 보다 짧다. */
  MIN_LENGTH,

  /** maxLength 보다 길다. */
  MAX_LENGTH,

  /** 값 전체가 pattern 에 맞지 않는다. */
  PATTERN,

  /** min 보다 작다. */
  MIN,

  /** max 보다 크다. */
  MAX,

  /** allowedValues 에 없다. */
  ALLOWED_VALUES
}
