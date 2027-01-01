package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import com.queryhub.domain.sql.ParameterName;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * 조회를 부를 때 준 파라미터의 값을 쓸 수 없다 (P2-07a AC09, AC11, ADR-040). 오류 코드는 언제나 {@code INVALID_PARAMETER} 이고
 * 메시지는 고정 문장 하나다.
 *
 * <p>무엇이 틀렸는지는 자료로만 나른다: 까닭({@link #reason()}), 파라미터의 이름, 목록이면 원소의 자리, 어긴 검증 규칙. 값과 값의 일부는 메시지에도
 * 자료에도 없고, 원인 예외도 붙이지 않는다. 정의에 없는 이름은 부른 쪽이 쓴 글이므로 이름의 규칙에 맞을 때만 나른다.
 */
public final class ParameterValueException extends QueryHubException {

  private static final long serialVersionUID = 1L;

  static final String MESSAGE = "SQL 파라미터의 값이 올바르지 않습니다.";
  static final String DETAIL_MISMATCH = "까닭과 자료가 서로 맞지 않는다.";

  /** 목록의 원소의 실패가 아니다. 자리는 1 부터 센다. */
  private static final int NO_ELEMENT = 0;

  /** 값을 쓸 수 없는 까닭. 이름은 고정이다. */
  public enum Reason {
    /** 정의에 없는 이름이다. */
    UNKNOWN_PARAMETER(false),
    /** 필수인 파라미터의 값이 빠졌고 기본값이 없다. */
    REQUIRED(true),
    /** 필수인 파라미터(목록은 언제나 필수다)에 명시적 null 을 주었다. */
    NULL_NOT_ALLOWED(true),
    /** 목록 파라미터에 값 하나를 주었다. */
    LIST_EXPECTED(true),
    /** 목록이 아닌 파라미터에 목록을 주었거나, 목록의 원소가 목록이다. */
    SINGLE_VALUE_EXPECTED(true),
    /** 목록이 비어 있다. */
    EMPTY_LIST(true),
    /** 목록의 원소가 null 이다. */
    NULL_ELEMENT(true),
    /** 목록의 원소가 상한보다 많다. */
    TOO_MANY_ELEMENTS(true),
    /** 한 번에 묶는 값이 상한보다 많다. 파라미터 하나의 실패가 아니므로 이름이 없다. */
    TOO_MANY_VALUES(false),
    /** 받은 값의 글자를 모두 합친 수가 상한보다 많다. 파라미터 하나의 실패가 아니므로 이름이 없다. */
    VALUES_TOO_LONG(false),
    /** 값이 데이터 형식에 맞지 않는다. */
    WRONG_TYPE(true),
    /** 값이 검증 규칙을 어겼다. 어긴 규칙은 {@link #validationFailure()} 다. */
    RULE_BROKEN(true),
    /** 데이터 형식에는 맞지만 이 종류의 DB 가 그대로 담지 못한다. */
    NOT_SUPPORTED_BY_DATABASE(true);

    private final boolean ofOneParameter;

    Reason(boolean ofOneParameter) {
      this.ofOneParameter = ofOneParameter;
    }
  }

  private final Reason reason;
  private final ParameterName parameterName;
  private final int elementPosition;
  private final ValidationFailure validationFailure;

  private ParameterValueException(
      Reason reason,
      ParameterName parameterName,
      int elementPosition,
      ValidationFailure validationFailure) {
    super(ErrorCode.INVALID_PARAMETER, MESSAGE);
    this.reason = reason;
    this.parameterName = parameterName;
    this.elementPosition = elementPosition;
    this.validationFailure = validationFailure;
  }

  /**
   * 정의에 없는 이름 ({@link Reason#UNKNOWN_PARAMETER}).
   *
   * @param name 부른 쪽이 쓴 이름. {@link ParameterName} 의 규칙에 맞지 않으면 버린다
   */
  public static ParameterValueException unknownParameter(String name) {
    return new ParameterValueException(
        Reason.UNKNOWN_PARAMETER,
        ParameterName.isValid(name) ? new ParameterName(name) : null,
        NO_ELEMENT,
        null);
  }

  /**
   * 파라미터 하나가 아니라 호출 전체의 실패: {@link Reason#TOO_MANY_VALUES}, {@link Reason#VALUES_TOO_LONG}.
   *
   * @throws IllegalArgumentException 다른 까닭이면
   */
  public static ParameterValueException ofCall(Reason reason) {
    require(reason != Reason.UNKNOWN_PARAMETER && !reason.ofOneParameter);
    return new ParameterValueException(reason, null, NO_ELEMENT, null);
  }

  /**
   * 파라미터 하나의 실패. 어긴 규칙이 있는 실패는 {@link #ruleBroken} 이다.
   *
   * @throws IllegalArgumentException 파라미터 하나의 까닭이 아니거나 {@link Reason#RULE_BROKEN} 이면
   */
  public static ParameterValueException of(Reason reason, ParameterName name) {
    require(reason.ofOneParameter && reason != Reason.RULE_BROKEN);
    return new ParameterValueException(
        reason, Objects.requireNonNull(name, "name"), NO_ELEMENT, null);
  }

  /** 검증 규칙을 어긴 값 ({@link Reason#RULE_BROKEN}). */
  public static ParameterValueException ruleBroken(ParameterName name, ValidationFailure failure) {
    return new ParameterValueException(
        Reason.RULE_BROKEN,
        Objects.requireNonNull(name, "name"),
        NO_ELEMENT,
        Objects.requireNonNull(failure, "failure"));
  }

  /**
   * 파라미터 하나의 이 실패에 목록의 원소의 자리를 붙인 것.
   *
   * @param position 원소의 자리, 1 부터
   * @throws IllegalArgumentException 파라미터 하나의 실패가 아니거나 자리가 1 보다 작으면
   */
  public ParameterValueException atElement(int position) {
    require(reason.ofOneParameter && position > NO_ELEMENT);
    return new ParameterValueException(reason, parameterName, position, validationFailure);
  }

  private static void require(boolean matching) {
    if (!matching) {
      throw new IllegalArgumentException(DETAIL_MISMATCH);
    }
  }

  /** 값을 쓸 수 없는 까닭. */
  public Reason reason() {
    return reason;
  }

  /**
   * 실패한 파라미터의 이름. 호출 전체의 실패({@link Reason#TOO_MANY_VALUES}, {@link Reason#VALUES_TOO_LONG})와 이름의
   * 규칙에 맞지 않는 모르는 이름에서는 비어 있다.
   */
  public Optional<ParameterName> parameterName() {
    return Optional.ofNullable(parameterName);
  }

  /** 실패한 원소의 자리, 1 부터. 목록의 원소 하나의 실패에만 있다. */
  public OptionalInt elementPosition() {
    return elementPosition == NO_ELEMENT ? OptionalInt.empty() : OptionalInt.of(elementPosition);
  }

  /** 어긴 검증 규칙. 까닭이 {@link Reason#RULE_BROKEN} 일 때 꼭 있고 그 밖에는 비어 있다. */
  public Optional<ValidationFailure> validationFailure() {
    return Optional.ofNullable(validationFailure);
  }
}
