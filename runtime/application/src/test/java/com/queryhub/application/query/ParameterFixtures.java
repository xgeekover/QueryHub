package com.queryhub.application.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.ParameterDataType;
import com.queryhub.domain.sqldefinition.ParameterInput;
import com.queryhub.domain.sqldefinition.ParameterValueException;
import com.queryhub.domain.sqldefinition.ParameterValueException.Reason;
import com.queryhub.domain.sqldefinition.SqlParameterDefinition;
import com.queryhub.domain.sqldefinition.ValidationRule;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;

/** 파라미터 값의 시험이 함께 쓰는 정의, SQL, 값. */
final class ParameterFixtures {

  static final String MESSAGE = "SQL 파라미터의 값이 올바르지 않습니다.";

  private ParameterFixtures() {}

  static ValidationRule noRule(ParameterDataType type) {
    return new ValidationRule(type, null, null, null, null, null, null);
  }

  static SqlParameterDefinition required(String name, ParameterDataType type) {
    return definition(name, true, false, null, noRule(type));
  }

  static SqlParameterDefinition optional(String name, ParameterDataType type) {
    return definition(name, false, false, null, noRule(type));
  }

  static SqlParameterDefinition withDefault(String name, ParameterDataType type, String value) {
    return definition(name, false, false, value, noRule(type));
  }

  static SqlParameterDefinition list(String name, ParameterDataType type) {
    return definition(name, true, true, null, noRule(type));
  }

  static SqlParameterDefinition definition(
      String name, boolean required, boolean multiple, String defaultValue, ValidationRule rule) {
    return new SqlParameterDefinition(
        new ParameterName(name), rule.type(), required, multiple, defaultValue, null, rule);
  }

  /** 정의한 파라미터를 한 번씩 쓰는 SQL. */
  static NamedParameterSql sqlOf(DatabaseType database, List<SqlParameterDefinition> definitions) {
    return NamedParameterSql.parse(
        database,
        definitions.stream()
            .map(
                definition ->
                    definition.multiple()
                        ? "c IN (:" + definition.name() + ")"
                        : "c = :" + definition.name())
            .collect(Collectors.joining(" AND ", "SELECT a FROM t WHERE 1 = 1 AND ", "")));
  }

  static ParameterInput text(String text) {
    return new ParameterInput.Text(text);
  }

  static ParameterInput number(String literal) {
    return new ParameterInput.Number(literal);
  }

  static ParameterInput many(ParameterInput... elements) {
    return new ParameterInput.Many(Arrays.asList(elements));
  }

  static ParameterValueException refusal(ThrowingCallable call) {
    Throwable thrown = catchThrowable(call);
    assertThat(thrown).isExactlyInstanceOf(ParameterValueException.class);
    ParameterValueException refusal = (ParameterValueException) thrown;
    assertThat(refusal.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
    assertThat(refusal).hasMessage(MESSAGE).hasNoCause();
    return refusal;
  }

  /**
   * @param name 예외가 나를 이름, 없어야 하면 null
   * @param position 예외가 나를 원소의 자리, 없어야 하면 0
   */
  static void assertRefused(ThrowingCallable call, Reason reason, String name, int position) {
    ParameterValueException refusal = refusal(call);
    assertThat(refusal.reason()).isEqualTo(reason);
    assertThat(refusal.parameterName().map(ParameterName::value).orElse(null)).isEqualTo(name);
    assertThat(refusal.elementPosition().orElse(0)).isEqualTo(position);
    assertThat(refusal.validationFailure().isPresent()).isEqualTo(reason == Reason.RULE_BROKEN);
  }
}
