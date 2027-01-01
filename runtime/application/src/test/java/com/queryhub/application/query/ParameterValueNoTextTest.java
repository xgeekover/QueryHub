package com.queryhub.application.query;

import static com.queryhub.application.query.ParameterFixtures.definition;
import static com.queryhub.application.query.ParameterFixtures.list;
import static com.queryhub.application.query.ParameterFixtures.many;
import static com.queryhub.application.query.ParameterFixtures.noRule;
import static com.queryhub.application.query.ParameterFixtures.number;
import static com.queryhub.application.query.ParameterFixtures.optional;
import static com.queryhub.application.query.ParameterFixtures.refusal;
import static com.queryhub.application.query.ParameterFixtures.required;
import static com.queryhub.application.query.ParameterFixtures.sqlOf;
import static com.queryhub.application.query.ParameterFixtures.text;
import static com.queryhub.domain.connection.DatabaseType.ORACLE;
import static com.queryhub.domain.sqldefinition.ParameterDataType.BOOLEAN;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DECIMAL;
import static com.queryhub.domain.sqldefinition.ParameterDataType.INTEGER;
import static com.queryhub.domain.sqldefinition.ParameterDataType.STRING;
import static com.queryhub.domain.sqldefinition.ParameterDataType.TIME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.ParameterInput;
import com.queryhub.domain.sqldefinition.ParameterValueException;
import com.queryhub.domain.sqldefinition.ParameterValueException.Reason;
import com.queryhub.domain.sqldefinition.ResolvedParameter;
import com.queryhub.domain.sqldefinition.ResolvedParameters;
import com.queryhub.domain.sqldefinition.SqlParameterDefinition;
import com.queryhub.domain.sqldefinition.ValidationRule;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** P2-07a AC11: 새 형식의 메시지와 toString 에 값도 값의 일부도 없다. */
class ParameterValueNoTextTest {

  /** 값으로만 쓰는 표지. 이름의 규칙에는 맞지 않는다. */
  private static final String MARKER = "77031-qhMarker7f3e";

  /** 수로 쓰는 표지. */
  private static final String DIGITS = "70331";

  private static final ParameterInput SECRET = text(MARKER);

  private static ParameterValueException refused(
      List<SqlParameterDefinition> definitions, Map<String, ParameterInput> inputs) {
    return refusal(
        () -> ParameterResolver.resolve(ORACLE, definitions, sqlOf(ORACLE, definitions), inputs));
  }

  private static ParameterValueException refused(
      SqlParameterDefinition definition, ParameterInput input) {
    return refused(List.of(definition), Map.of("p", input));
  }

  /** 까닭마다 표지를 값으로 준 호출 하나. 까닭이 늘면 이 표도 늘어야 한다. */
  private static ParameterValueException example(Reason reason) {
    ValidationRule rule = new ValidationRule(STRING, null, null, "[a-z]+", null, null, null);
    return switch (reason) {
      case UNKNOWN_PARAMETER -> refused(List.of(optional("p", STRING)), Map.of(MARKER, SECRET));
      case REQUIRED ->
          refused(List.of(required("p", STRING), required("q", STRING)), Map.of("p", SECRET));
      case NULL_NOT_ALLOWED -> refused(required("p", STRING), new ParameterInput.Null());
      case LIST_EXPECTED -> refused(list("p", STRING), SECRET);
      case SINGLE_VALUE_EXPECTED -> refused(required("p", STRING), many(SECRET));
      case EMPTY_LIST -> refused(list("p", STRING), many());
      case NULL_ELEMENT -> refused(list("p", STRING), many(SECRET, new ParameterInput.Null()));
      case TOO_MANY_ELEMENTS ->
          refused(list("p", STRING), new ParameterInput.Many(Collections.nCopies(1_001, SECRET)));
      case TOO_MANY_VALUES -> {
        ParameterInput thousand = new ParameterInput.Many(Collections.nCopies(1_000, SECRET));
        yield refused(
            List.of(list("p", STRING), list("q", STRING), required("r", STRING)),
            Map.of("p", thousand, "q", thousand, "r", SECRET));
      }
      case VALUES_TOO_LONG -> refused(required("p", STRING), text(MARKER.repeat(10_000)));
      case WRONG_TYPE -> refused(required("p", INTEGER), SECRET);
      case RULE_BROKEN -> refused(definition("p", true, false, null, rule), SECRET);
      case NOT_SUPPORTED_BY_DATABASE -> refused(required("p", DECIMAL), number(DIGITS.repeat(8)));
    };
  }

  private static void assertHidden(String shown) {
    assertThat(shown).doesNotContain("7703", "qhMarker", DIGITS);
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void noRefusalShowsTheValue(Reason reason) {
    ParameterValueException refusal = example(reason);
    StringWriter trace = new StringWriter();
    refusal.printStackTrace(new PrintWriter(trace, true));

    assertThat(refusal.reason()).isEqualTo(reason);
    assertHidden(trace.toString());
    assertHidden(refusal.toString());
    assertHidden(refusal.clientMessage());
    assertHidden(refusal.parameterName() + " " + refusal.elementPosition());
    assertThat(refusal.getSuppressed()).isEmpty();
  }

  /** 정의에 없는 이름은 이름의 규칙에 맞으면 자료로만 나르고 메시지에는 없다. */
  @Test
  void anUnknownNameIsNotInTheMessage() {
    ParameterValueException refusal =
        refused(List.of(optional("p", STRING)), Map.of("qhMarker7f3e", SECRET));

    assertThat(refusal.parameterName()).contains(new ParameterName("qhMarker7f3e"));
    assertHidden(refusal.toString());
  }

  @Test
  void inputsShowTheirKindAndCountOnly() {
    assertThat(SECRET).hasToString("ParameterInput.Text[***]");
    assertThat(number(DIGITS)).hasToString("ParameterInput.Number[***]");
    assertThat(new ParameterInput.Bool(true)).hasToString("ParameterInput.Bool[***]");
    assertThat(new ParameterInput.Null()).hasToString("ParameterInput.Null");
    assertThat(many(SECRET, SECRET)).hasToString("ParameterInput.Many[count=2]");
  }

  @Test
  void resolvedValuesShowTheirTypeAndCountOnly() {
    List<SqlParameterDefinition> definitions =
        List.of(
            list("qhMarker7f3e", STRING),
            required("n", DECIMAL),
            required("b", BOOLEAN),
            optional("z", STRING));
    NamedParameterSql sql = sqlOf(ORACLE, definitions);

    ResolvedParameters resolved =
        ParameterResolver.resolve(
            ORACLE,
            definitions,
            sql,
            Map.of(
                "qhMarker7f3e",
                many(SECRET, SECRET),
                "n",
                number(DIGITS),
                "b",
                new ParameterInput.Bool(true)));

    assertThat(resolved).hasToString("ResolvedParameters[count=4]");
    assertThat(resolved.byName().values())
        .extracting(ResolvedParameter::toString)
        .containsExactly(
            "ResolvedParameter.Many[dataType=STRING, count=2]",
            "ResolvedParameter.Single[dataType=DECIMAL]",
            "ResolvedParameter.Single[dataType=BOOLEAN]",
            "ResolvedParameter.Null[dataType=STRING]");
  }

  @Test
  void programmingErrorsShowNoValueEither() {
    for (Runnable wrong :
        List.<Runnable>of(
            () -> new ResolvedParameter.Single(INTEGER, MARKER),
            () -> new ResolvedParameter.Many(TIME, List.of(MARKER)),
            () -> new ResolvedParameter.Many(TIME, List.of()),
            () ->
                ParameterResolver.resolve(
                    ORACLE,
                    List.of(definition("p", true, false, null, noRule(STRING))),
                    NamedParameterSql.parse(ORACLE, "SELECT '" + MARKER + "' FROM dual"),
                    Map.of("p", SECRET)))) {
      Throwable thrown = catchThrowable(wrong::run);
      assertThat(thrown).isInstanceOf(RuntimeException.class);
      assertHidden(thrown.toString());
    }
  }
}
