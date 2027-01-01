package com.queryhub.domain.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.ParameterValueException.Reason;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** P2-07a AC09: 까닭마다 정해진 자료만 나르고, 오류 코드와 메시지는 하나다. */
class ParameterValueExceptionTest {

  private static final ParameterName NAME = new ParameterName("p");
  private static final Set<Reason> OF_THE_CALL =
      EnumSet.of(Reason.TOO_MANY_VALUES, Reason.VALUES_TOO_LONG);

  @Test
  void theReasonsAreFixed() {
    assertThat(Reason.values())
        .extracting(Reason::name)
        .containsExactly(
            "UNKNOWN_PARAMETER",
            "REQUIRED",
            "NULL_NOT_ALLOWED",
            "LIST_EXPECTED",
            "SINGLE_VALUE_EXPECTED",
            "EMPTY_LIST",
            "NULL_ELEMENT",
            "TOO_MANY_ELEMENTS",
            "TOO_MANY_VALUES",
            "VALUES_TOO_LONG",
            "WRONG_TYPE",
            "RULE_BROKEN",
            "NOT_SUPPORTED_BY_DATABASE");
  }

  private static ParameterValueException example(Reason reason) {
    if (reason == Reason.UNKNOWN_PARAMETER) {
      return ParameterValueException.unknownParameter("p");
    }
    if (reason == Reason.RULE_BROKEN) {
      return ParameterValueException.ruleBroken(NAME, ValidationFailure.MAX);
    }
    return OF_THE_CALL.contains(reason)
        ? ParameterValueException.ofCall(reason)
        : ParameterValueException.of(reason, NAME);
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void everyReasonCarriesExactlyItsDetails(Reason reason) {
    ParameterValueException refusal = example(reason);

    assertThat(refusal.reason()).isEqualTo(reason);
    assertThat(refusal.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
    assertThat(refusal).hasMessage("SQL 파라미터의 값이 올바르지 않습니다.").hasNoCause();
    assertThat(refusal.clientMessage()).isEqualTo(refusal.getMessage());
    assertThat(refusal.parameterName().isPresent()).isNotEqualTo(OF_THE_CALL.contains(reason));
    assertThat(refusal.validationFailure().isPresent()).isEqualTo(reason == Reason.RULE_BROKEN);
    assertThat(refusal.elementPosition()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void onlyAFailureOfOneParameterHasAnElement(Reason reason) {
    ParameterValueException refusal = example(reason);
    if (reason == Reason.UNKNOWN_PARAMETER || OF_THE_CALL.contains(reason)) {
      assertMismatch(() -> refusal.atElement(1));
      return;
    }
    ParameterValueException element = refusal.atElement(3);

    assertThat(element.elementPosition()).hasValue(3);
    assertThat(element.reason()).isEqualTo(reason);
    assertThat(element.parameterName()).contains(NAME);
    assertThat(element.validationFailure()).isEqualTo(refusal.validationFailure());
    assertMismatch(() -> refusal.atElement(0));
  }

  @Test
  void aReasonCannotBeMadeWithoutItsDetails() {
    for (Reason reason : Reason.values()) {
      if (!OF_THE_CALL.contains(reason)) {
        assertMismatch(() -> ParameterValueException.ofCall(reason));
      }
    }
    for (Reason reason :
        List.of(
            Reason.UNKNOWN_PARAMETER,
            Reason.TOO_MANY_VALUES,
            Reason.VALUES_TOO_LONG,
            Reason.RULE_BROKEN)) {
      assertMismatch(() -> ParameterValueException.of(reason, NAME));
    }
    assertThatThrownBy(() -> ParameterValueException.of(Reason.REQUIRED, null))
        .isExactlyInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> ParameterValueException.ruleBroken(NAME, null))
        .isExactlyInstanceOf(NullPointerException.class);
  }

  @Test
  void anUnknownNameThatIsNotANameIsDropped() {
    for (String text : new String[] {null, "", "1", "p'--", "a".repeat(65)}) {
      assertThat(ParameterValueException.unknownParameter(text).parameterName()).isEmpty();
    }
  }

  private static void assertMismatch(Runnable make) {
    assertThatThrownBy(make::run)
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ParameterValueException.DETAIL_MISMATCH);
  }
}
