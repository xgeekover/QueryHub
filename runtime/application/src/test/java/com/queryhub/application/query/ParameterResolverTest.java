package com.queryhub.application.query;

import static com.queryhub.application.query.ParameterFixtures.assertRefused;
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
import static com.queryhub.application.query.ParameterFixtures.withDefault;
import static com.queryhub.domain.connection.DatabaseType.MARIADB;
import static com.queryhub.domain.connection.DatabaseType.MSSQL;
import static com.queryhub.domain.connection.DatabaseType.ORACLE;
import static com.queryhub.domain.connection.DatabaseType.POSTGRESQL;
import static com.queryhub.domain.sqldefinition.ParameterDataType.BOOLEAN;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DATE;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DATETIME;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DECIMAL;
import static com.queryhub.domain.sqldefinition.ParameterDataType.INTEGER;
import static com.queryhub.domain.sqldefinition.ParameterDataType.LONG;
import static com.queryhub.domain.sqldefinition.ParameterDataType.STRING;
import static com.queryhub.domain.sqldefinition.ParameterDataType.TIME;
import static com.queryhub.domain.sqldefinition.ParameterDataType.TIMESTAMP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.ParameterDataType;
import com.queryhub.domain.sqldefinition.ParameterInput;
import com.queryhub.domain.sqldefinition.ParameterValueException.Reason;
import com.queryhub.domain.sqldefinition.ResolvedParameter;
import com.queryhub.domain.sqldefinition.ResolvedParameters;
import com.queryhub.domain.sqldefinition.SqlParameterDefinition;
import com.queryhub.domain.sqldefinition.ValidationFailure;
import com.queryhub.domain.sqldefinition.ValidationRule;
import java.math.BigDecimal;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** P2-07a AC09, AC12 (사람의 결정 R3·R4·R5·Q3·Q5·Q8): 준 값을 정의에 대어 보고 묶을 값으로 바꾼다. */
class ParameterResolverTest {

  private static final ParameterInput NULL = new ParameterInput.Null();
  private static final ParameterInput TRUE = new ParameterInput.Bool(true);

  private static ResolvedParameters resolve(
      DatabaseType database,
      List<SqlParameterDefinition> definitions,
      Map<String, ParameterInput> inputs) {
    return ParameterResolver.resolve(database, definitions, sqlOf(database, definitions), inputs);
  }

  /** 정의 하나에 값 하나를 준 결과. */
  private static ResolvedParameter resolveOne(
      DatabaseType database, SqlParameterDefinition definition, ParameterInput input) {
    ResolvedParameters resolved =
        resolve(database, List.of(definition), Map.of(definition.name().value(), input));
    assertThat(resolved.byName()).containsOnlyKeys(definition.name());
    return resolved.byName().get(definition.name());
  }

  private static void assertRefusedOne(
      SqlParameterDefinition definition, ParameterInput input, Reason reason, int position) {
    assertRefused(
        () -> resolveOne(POSTGRESQL, definition, input),
        reason,
        definition.name().value(),
        position);
  }

  private static ResolvedParameter single(ParameterDataType type, Object value) {
    return new ResolvedParameter.Single(type, value);
  }

  private static String sample(ParameterDataType type) {
    return switch (type) {
      case STRING -> "";
      case INTEGER -> "-7";
      case LONG -> "9007199254740993";
      case DECIMAL -> "1.50";
      case BOOLEAN -> "true";
      case DATE -> "2026-12-27";
      case TIME -> "23:59:59.5";
      case DATETIME -> "2026-12-27T10:00";
      case TIMESTAMP -> "2026-12-27T10:00:00+09:00";
    };
  }

  // 받는 모양: 글, 수, 참과 거짓

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void aTextIsReadByTheOneReaderOfItsType(ParameterDataType type) {
    Object value = type.parse(sample(type)).orElseThrow();

    assertThat(resolveOne(POSTGRESQL, required("p", type), text(sample(type))))
        .isEqualTo(single(type, value));
    assertThat(resolveOne(POSTGRESQL, list("p", type), many(text(sample(type)))))
        .isEqualTo(new ResolvedParameter.Many(type, List.of(value)));
    if (type != STRING) {
      assertRefusedOne(required("p", type), text(" "), Reason.WRONG_TYPE, 0);
      assertRefusedOne(list("p", type), many(text(sample(type)), text(" ")), Reason.WRONG_TYPE, 2);
    }
  }

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void aNumberIsTakenOnlyByTheThreeNumberTypes(ParameterDataType type) {
    if (type == INTEGER || type == LONG || type == DECIMAL) {
      Object value = type.parse(sample(type)).orElseThrow();
      assertThat(resolveOne(MARIADB, required("p", type), number(sample(type))))
          .isEqualTo(single(type, value));
      assertThat(resolveOne(MARIADB, list("p", type), many(number(sample(type)))))
          .isEqualTo(new ResolvedParameter.Many(type, List.of(value)));
    } else {
      assertRefusedOne(required("p", type), number("1"), Reason.WRONG_TYPE, 0);
      assertRefusedOne(list("p", type), many(number("1")), Reason.WRONG_TYPE, 1);
    }
    // 지수는 어느 형식도 받지 않는다. 뒤의 것은 짧은 글이지만 펼치면 백만 자리다.
    assertRefusedOne(required("p", type), number("1e3"), Reason.WRONG_TYPE, 0);
    assertRefusedOne(required("p", type), number("1e1000000"), Reason.WRONG_TYPE, 0);
  }

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void aBooleanIsTakenOnlyByBoolean(ParameterDataType type) {
    if (type == BOOLEAN) {
      assertThat(resolveOne(MSSQL, required("p", type), TRUE)).isEqualTo(single(type, true));
      assertThat(resolveOne(MSSQL, list("p", type), many(new ParameterInput.Bool(false), TRUE)))
          .isEqualTo(new ResolvedParameter.Many(type, List.of(false, true)));
    } else {
      assertRefusedOne(required("p", type), TRUE, Reason.WRONG_TYPE, 0);
      assertRefusedOne(list("p", type), many(TRUE), Reason.WRONG_TYPE, 1);
    }
  }

  @Test
  void aNumberIsReadAsItWasWritten() {
    assertRefusedOne(required("p", INTEGER), number("1.0"), Reason.WRONG_TYPE, 0);
    assertRefusedOne(required("p", INTEGER), number("2147483648"), Reason.WRONG_TYPE, 0);
    assertRefusedOne(required("p", LONG), number("9223372036854775808"), Reason.WRONG_TYPE, 0);
    assertRefusedOne(required("p", DECIMAL), number("12 ' OR 1"), Reason.WRONG_TYPE, 0);
    assertRefusedOne(required("p", BOOLEAN), text("TRUE"), Reason.WRONG_TYPE, 0);
    for (DatabaseType database : DatabaseType.values()) {
      assertThat(resolveOne(database, required("p", DECIMAL), number("1.00")))
          .isEqualTo(single(DECIMAL, new BigDecimal("1.00")));
    }
  }

  // 빠진 값, 기본값, 명시적 null

  @Test
  void aValueThatIsLeftOutTakesTheDefaultThenFailsOrIsNull() {
    SqlParameterDefinition requiredWithDefault = definition("p", true, false, "7", noRule(INTEGER));
    for (SqlParameterDefinition definition :
        List.of(requiredWithDefault, withDefault("p", INTEGER, "7"))) {
      assertThat(resolve(ORACLE, List.of(definition), Map.of()).byName())
          .containsExactly(Map.entry(new ParameterName("p"), single(INTEGER, 7)));
      assertThat(resolveOne(ORACLE, definition, number("8"))).isEqualTo(single(INTEGER, 8));
    }
    assertThat(resolve(ORACLE, List.of(optional("p", DATE)), Map.of()).byName())
        .containsExactly(Map.entry(new ParameterName("p"), new ResolvedParameter.Null(DATE)));
    for (SqlParameterDefinition definition : List.of(required("p", DATE), list("p", DATE))) {
      assertRefused(() -> resolve(ORACLE, List.of(definition), Map.of()), Reason.REQUIRED, "p", 0);
    }
  }

  @Test
  void anExplicitNullNeverTakesTheDefault() {
    assertThat(resolveOne(MARIADB, optional("p", LONG), NULL))
        .isEqualTo(new ResolvedParameter.Null(LONG));
    assertThat(resolveOne(MARIADB, withDefault("p", LONG, "7"), NULL))
        .isEqualTo(new ResolvedParameter.Null(LONG));
    assertRefusedOne(required("p", LONG), NULL, Reason.NULL_NOT_ALLOWED, 0);
    assertRefusedOne(
        definition("p", true, false, "7", noRule(LONG)), NULL, Reason.NULL_NOT_ALLOWED, 0);
    // 목록은 언제나 필수다 (Q3).
    assertRefusedOne(list("p", LONG), NULL, Reason.NULL_NOT_ALLOWED, 0);
  }

  // 목록

  @Test
  void aListAndASingleValueAreNotExchanged() {
    assertRefusedOne(required("p", LONG), many(number("1")), Reason.SINGLE_VALUE_EXPECTED, 0);
    assertRefusedOne(optional("p", LONG), many(), Reason.SINGLE_VALUE_EXPECTED, 0);
    assertRefusedOne(list("p", LONG), number("1"), Reason.LIST_EXPECTED, 0);
    assertRefusedOne(
        list("p", LONG), many(number("1"), many(number("2"))), Reason.SINGLE_VALUE_EXPECTED, 2);
  }

  @Test
  void anEmptyListAndANullElementAreRefused() {
    assertRefusedOne(list("p", LONG), many(), Reason.EMPTY_LIST, 0);
    assertRefusedOne(list("p", LONG), many(NULL), Reason.NULL_ELEMENT, 1);
    assertRefusedOne(list("p", LONG), many(number("1"), number("2"), NULL), Reason.NULL_ELEMENT, 3);
  }

  private static ParameterInput ones(int count) {
    return new ParameterInput.Many(Collections.nCopies(count, number("1")));
  }

  @Test
  void aListTakesAThousandElements() {
    ResolvedParameters resolved =
        resolve(ORACLE, List.of(list("p", LONG)), Map.of("p", ones(1_000)));

    assertThat(resolved.collectionSizes()).containsExactly(Map.entry("p", 1_000));
    assertRefusedOne(list("p", LONG), ones(1_001), Reason.TOO_MANY_ELEMENTS, 0);
  }

  /** 상한보다 하나 많은 원소까지만 읽는다. 크기를 말하는 목록을 믿지도 않는다. */
  @Test
  void aHugeListIsNotRead() {
    List<Integer> read = new ArrayList<>();
    List<ParameterInput> huge =
        new AbstractList<>() {
          @Override
          public ParameterInput get(int index) {
            read.add(index);
            return number("1");
          }

          @Override
          public int size() {
            return Integer.MAX_VALUE;
          }
        };

    assertRefusedOne(list("p", LONG), new ParameterInput.Many(huge), Reason.TOO_MANY_ELEMENTS, 0);
    assertThat(read).hasSizeLessThanOrEqualTo(1_001);
  }

  @Test
  void aCallBindsTwoThousandValues() {
    List<SqlParameterDefinition> definitions =
        List.of(list("a", LONG), required("b", LONG), list("c", LONG));
    // 쓰인 자리마다 센다: a 는 두 번, b 는 세 번.
    NamedParameterSql sql =
        NamedParameterSql.parse(
            MARIADB,
            "SELECT :b FROM t WHERE x IN (:a) OR y NOT IN (:a) OR z = :b OR w = :b OR v IN (:c)");

    ResolvedParameters resolved =
        ParameterResolver.resolve(
            MARIADB, definitions, sql, Map.of("a", ones(900), "b", number("1"), "c", ones(197)));

    assertThat(sql.toJdbc(resolved.collectionSizes()).bindSlots()).hasSize(2_000);
    assertRefused(
        () ->
            ParameterResolver.resolve(
                MARIADB,
                definitions,
                sql,
                Map.of("a", ones(900), "b", number("1"), "c", ones(198))),
        Reason.TOO_MANY_VALUES,
        null,
        0);
  }

  // 모르는 이름

  @Test
  void anUnknownNameIsCarriedOnlyIfItIsAName() {
    List<SqlParameterDefinition> definitions = List.of(optional("p", LONG));
    for (String name : List.of("q", "P", "p_", "a".repeat(64))) {
      assertRefused(
          () -> resolve(MARIADB, definitions, Map.of(name, NULL)),
          Reason.UNKNOWN_PARAMETER,
          name,
          0);
    }
    for (String name : List.of("", " p", "1", ":p", "p'--", "한", "a".repeat(65))) {
      assertRefused(
          () -> resolve(MARIADB, definitions, Map.of(name, NULL)),
          Reason.UNKNOWN_PARAMETER,
          null,
          0);
    }
  }

  // 검증 규칙

  static List<Arguments> brokenRules() {
    return List.of(
        Arguments.of(
            new ValidationRule(STRING, 2, null, null, null, null, null),
            "ab",
            "a",
            ValidationFailure.MIN_LENGTH),
        Arguments.of(
            new ValidationRule(STRING, null, 2, null, null, null, null),
            "ab",
            "abc",
            ValidationFailure.MAX_LENGTH),
        Arguments.of(
            new ValidationRule(STRING, null, null, "[a-c]+", null, null, null),
            "abc",
            "abd",
            ValidationFailure.PATTERN),
        Arguments.of(
            new ValidationRule(DATE, null, null, null, "2026-01-01", null, null),
            "2026-01-01",
            "2025-12-31",
            ValidationFailure.MIN),
        Arguments.of(
            new ValidationRule(DECIMAL, null, null, null, null, "9.5", null),
            "9.50",
            "9.51",
            ValidationFailure.MAX),
        Arguments.of(
            new ValidationRule(INTEGER, null, null, null, null, null, List.of("1", "2")),
            "2",
            "3",
            ValidationFailure.ALLOWED_VALUES),
        Arguments.of(
            noRule(STRING),
            "a".repeat(4_096),
            "a".repeat(4_097),
            ValidationFailure.VALUE_TOO_LONG));
  }

  @ParameterizedTest
  @MethodSource("brokenRules")
  void aBrokenRuleIsNamed(
      ValidationRule rule, String kept, String broken, ValidationFailure failure) {
    SqlParameterDefinition one = definition("p", true, false, null, rule);
    SqlParameterDefinition many = definition("p", true, true, null, rule);
    Object value = rule.type().parse(kept).orElseThrow();

    assertThat(resolveOne(MARIADB, one, text(kept))).isEqualTo(single(rule.type(), value));
    assertRefusedOne(one, text(broken), Reason.RULE_BROKEN, 0);
    assertRefusedOne(many, many(text(kept), text(broken)), Reason.RULE_BROKEN, 2);
    assertThat(refusal(() -> resolveOne(MARIADB, one, text(broken))).validationFailure())
        .contains(failure);
    assertThat(refusal(() -> resolveOne(MARIADB, many, many(text(broken)))).validationFailure())
        .contains(failure);
  }

  // 검사의 순서: 이웃한 두 문제를 함께 가진 호출

  private static Map<String, ParameterInput> inOrder(Object... namesAndInputs) {
    Map<String, ParameterInput> inputs = new LinkedHashMap<>();
    for (int i = 0; i < namesAndInputs.length; i += 2) {
      inputs.put((String) namesAndInputs[i], (ParameterInput) namesAndInputs[i + 1]);
    }
    return inputs;
  }

  @Test
  void unknownNamesComeFirstInTheOrderOfTheGivenMap() {
    List<SqlParameterDefinition> definitions = List.of(required("a", LONG), required("b", LONG));

    assertRefused(
        () -> resolve(MARIADB, definitions, inOrder("a", many(), "z", NULL, "y", NULL)),
        Reason.UNKNOWN_PARAMETER,
        "z",
        0);
  }

  @Test
  void theShapeOfListsComesBeforeTheCharacters() {
    List<SqlParameterDefinition> definitions = List.of(required("a", STRING), list("b", LONG));
    ParameterInput tooLong = text("x".repeat(200_000));

    assertRefused(
        () -> resolve(MARIADB, definitions, Map.of("a", tooLong, "b", many())),
        Reason.EMPTY_LIST,
        "b",
        0);
    assertRefused(
        () -> resolve(MARIADB, definitions, Map.of("a", tooLong, "b", ones(1_001))),
        Reason.TOO_MANY_ELEMENTS,
        "b",
        0);
  }

  /** 모양 다음, 글자와 값 하나하나의 앞. 읽은 값이 없는 것은 ParameterValueLimitsTest 가 센다. */
  @Test
  void theNumberOfBindsComesAfterTheShapeOfListsAndBeforeTheCharactersAndTheValues() {
    List<SqlParameterDefinition> definitions =
        List.of(list("a", LONG), list("b", LONG), required("c", STRING), list("d", LONG));
    Map<String, ParameterInput> tooMany =
        Map.of("a", ones(1_000), "b", ones(1_000), "c", text("x"), "d", ones(1));

    Map<String, ParameterInput> badShape = new LinkedHashMap<>(tooMany);
    badShape.put("d", many());
    assertRefused(() -> resolve(MARIADB, definitions, badShape), Reason.EMPTY_LIST, "d", 0);

    for (ParameterInput later : List.of(text("x".repeat(200_000)), TRUE, NULL)) {
      Map<String, ParameterInput> inputs = new LinkedHashMap<>(tooMany);
      inputs.put("c", later);
      assertRefused(() -> resolve(MARIADB, definitions, inputs), Reason.TOO_MANY_VALUES, null, 0);
    }
  }

  /** 빠졌거나 null 인 목록은 하나로 센다. 그 까닭은 값을 하나씩 볼 때 나온다. */
  @Test
  void aListThatIsLeftOutOrNullCountsAsOneBind() {
    List<SqlParameterDefinition> definitions =
        List.of(list("a", LONG), list("b", LONG), list("c", LONG));

    assertRefused(
        () -> resolve(MARIADB, definitions, Map.of("a", ones(1_000), "b", ones(999))),
        Reason.REQUIRED,
        "c",
        0);
    assertRefused(
        () -> resolve(MARIADB, definitions, Map.of("a", ones(1_000), "b", ones(999), "c", NULL)),
        Reason.NULL_NOT_ALLOWED,
        "c",
        0);
    assertRefused(
        () -> resolve(MARIADB, definitions, Map.of("a", ones(1_000), "b", ones(1_000))),
        Reason.TOO_MANY_VALUES,
        null,
        0);
  }

  @Test
  void theCharactersComeBeforeEachParameter() {
    List<SqlParameterDefinition> definitions = List.of(required("a", LONG), required("b", STRING));
    ParameterInput tooLong = text("x".repeat(200_000));

    for (Map<String, ParameterInput> inputs :
        List.of(
            Map.of("b", tooLong),
            Map.of("a", NULL, "b", tooLong),
            Map.of("a", TRUE, "b", tooLong))) {
      assertRefused(() -> resolve(MARIADB, definitions, inputs), Reason.VALUES_TOO_LONG, null, 0);
    }
  }

  @Test
  void parametersAreReadInTheOrderOfTheDefinition() {
    List<SqlParameterDefinition> definitions =
        List.of(required("a", LONG), required("b", LONG), required("c", LONG));

    assertRefused(
        () -> resolve(MARIADB, definitions, inOrder("c", NULL, "b", TRUE, "a", number("1"))),
        Reason.WRONG_TYPE,
        "b",
        0);
    assertRefused(
        () -> resolve(MARIADB, definitions, inOrder("c", NULL, "b", TRUE)),
        Reason.REQUIRED,
        "a",
        0);
  }

  @Test
  void elementsAreReadInTheirOrder() {
    ParameterInput wrong = text("x");

    assertRefusedOne(list("p", LONG), many(wrong, NULL), Reason.WRONG_TYPE, 1);
    assertRefusedOne(list("p", LONG), many(NULL, wrong), Reason.NULL_ELEMENT, 1);
  }

  @Test
  void theRuleComesBeforeTheDatabaseAndTheTypeBeforeTheRule() {
    ValidationRule rule = new ValidationRule(DECIMAL, null, null, null, null, "5", null);
    SqlParameterDefinition definition = definition("p", true, false, null, rule);
    String digits = "1".repeat(39);

    assertRefused(() -> resolveOne(ORACLE, definition, number(digits)), Reason.RULE_BROKEN, "p", 0);
    assertRefused(
        () -> resolveOne(ORACLE, definition, number("0." + digits)),
        Reason.NOT_SUPPORTED_BY_DATABASE,
        "p",
        0);
    assertRefused(
        () -> resolveOne(ORACLE, definition, number(digits + "e")), Reason.WRONG_TYPE, "p", 0);
  }

  // DB 마다의 한계. 거부하는 값 옆에 받는 가장 큰 값이 있다

  private static Arguments fits(
      DatabaseType database, ParameterDataType type, String text, String value) {
    return Arguments.of(database, type, text, type.parse(value).orElseThrow());
  }

  private static Arguments fits(DatabaseType database, ParameterDataType type, String text) {
    return fits(database, type, text, text);
  }

  private static Arguments refused(DatabaseType database, ParameterDataType type, String text) {
    return Arguments.of(database, type, text, null);
  }

  static Stream<Arguments> databaseLimits() {
    String n27 = "1".repeat(27);
    String n38 = "1".repeat(38);
    List<Arguments> cases = new ArrayList<>();
    for (DatabaseType database : List.of(ORACLE, MSSQL)) {
      cases.addAll(
          List.of(
              fits(database, DECIMAL, n38),
              refused(database, DECIMAL, n38 + "1"),
              // 38 자리 수의 끝의 0 은 소수점 앞에 있으면 센다.
              refused(database, DECIMAL, n38 + "0"),
              fits(database, DECIMAL, "-" + n27 + ".00000000001"),
              refused(database, DECIMAL, "-" + n27 + ".000000000001"),
              // 혼자 있는 0 은 세지 않는다.
              fits(database, DECIMAL, "0." + n38),
              refused(database, DECIMAL, "0." + n38 + "1"),
              refused(database, DECIMAL, "0." + "0".repeat(38) + "1"),
              // 끝의 0 은 들어가지 않는 만큼만 뺀다.
              fits(database, DECIMAL, n38 + ".00", n38),
              fits(database, DECIMAL, n27 + ".5" + "0".repeat(20), n27 + ".5" + "0".repeat(10)),
              fits(database, DECIMAL, n27 + ".5" + "0".repeat(10)),
              fits(database, DECIMAL, "0." + "0".repeat(64), "0." + "0".repeat(38))));
    }
    cases.addAll(
        List.of(
            fits(MARIADB, DECIMAL, "9".repeat(65)),
            fits(MARIADB, DECIMAL, n27 + "." + n38),
            fits(MARIADB, DECIMAL, "0." + n38),
            refused(MARIADB, DECIMAL, "0." + n38 + "1"),
            refused(MARIADB, DECIMAL, "7." + "0".repeat(38) + "1"),
            fits(MARIADB, DECIMAL, "7." + n38 + "000", "7." + n38),
            fits(POSTGRESQL, DECIMAL, "9".repeat(65)),
            fits(POSTGRESQL, DECIMAL, "0." + "9".repeat(64)),
            fits(POSTGRESQL, DECIMAL, "7." + "0".repeat(64))));
    fractions(cases, MARIADB, "999999", "9999999");
    fractions(cases, POSTGRESQL, "999999", "9999999");
    fractions(cases, MSSQL, "9999999", "99999999");
    fractions(cases, ORACLE, "999999999", null);
    cases.add(refused(ORACLE, TIME, "10:00"));
    for (DatabaseType database : DatabaseType.values()) {
      cases.addAll(
          List.of(
              fits(database, TIMESTAMP, "0001-01-01T00:00:00Z"),
              fits(database, TIMESTAMP, "0001-01-01T14:00:00+14:00"),
              refused(database, TIMESTAMP, "0001-01-01T13:59:59+14:00"),
              fits(database, TIMESTAMP, "9999-12-31T23:59:59.999999Z"),
              fits(database, TIMESTAMP, "9999-12-31T09:59:59-14:00"),
              refused(database, TIMESTAMP, "9999-12-31T10:00:00-14:00"),
              fits(database, DATETIME, "9999-12-31T23:59:59.999999"),
              fits(database, DATE, "9999-12-31"),
              fits(database, LONG, "-9223372036854775808"),
              fits(database, STRING, "")));
    }
    return cases.stream();
  }

  /**
   * @param lost 말없이 잃는 가장 짧은 소수, 없으면 null
   */
  private static void fractions(
      List<Arguments> cases, DatabaseType database, String kept, String lost) {
    Map<ParameterDataType, String> before = new LinkedHashMap<>();
    if (database != ORACLE) {
      before.put(TIME, "23:59:59.");
    }
    before.put(DATETIME, "2026-12-31T23:59:59.");
    before.put(TIMESTAMP, "2026-12-31T23:59:59.");
    before.forEach(
        (type, text) -> {
          String offset = type == TIMESTAMP ? "+09:00" : "";
          cases.add(fits(database, type, text + kept + offset));
          cases.add(fits(database, type, text + kept + "0".repeat(9 - kept.length()) + offset));
          if (lost != null) {
            cases.add(refused(database, type, text + lost + offset));
            cases.add(refused(database, type, text + "000000001" + offset));
          }
        });
  }

  @ParameterizedTest
  @MethodSource("databaseLimits")
  void aValueThatTheDatabaseWouldChangeIsRefused(
      DatabaseType database, ParameterDataType type, String text, Object value) {
    SqlParameterDefinition withDefault = withDefault("p", type, text);
    if (value == null) {
      assertRefused(
          () -> resolveOne(database, required("p", type), text(text)),
          Reason.NOT_SUPPORTED_BY_DATABASE,
          "p",
          0);
      assertRefused(
          () -> resolveOne(database, list("p", type), many(text(text))),
          Reason.NOT_SUPPORTED_BY_DATABASE,
          "p",
          1);
      assertRefused(
          () -> resolve(database, List.of(withDefault), Map.of()),
          Reason.NOT_SUPPORTED_BY_DATABASE,
          "p",
          0);
      return;
    }
    // BigDecimal 의 equals 는 자리수(scale)도 견준다.
    assertThat(resolveOne(database, required("p", type), text(text)))
        .isEqualTo(single(type, value));
    assertThat(resolveOne(database, list("p", type), many(text(text), text(text))))
        .isEqualTo(new ResolvedParameter.Many(type, List.of(value, value)));
    assertThat(resolve(database, List.of(withDefault), Map.of()).byName().values())
        .containsExactly(single(type, value));
  }

  /** Oracle 에는 TIME 의 자리가 없으므로 NULL 도 묶을 형식이 없다. 형식의 NULL 은 다른 DB 에서는 된다. */
  @Test
  void aNullOfATypeThatTheDatabaseDoesNotHaveIsRefused() {
    SqlParameterDefinition definition = optional("p", TIME);

    assertRefused(
        () -> resolveOne(ORACLE, definition, NULL), Reason.NOT_SUPPORTED_BY_DATABASE, "p", 0);
    assertRefused(
        () -> resolve(ORACLE, List.of(definition), Map.of()),
        Reason.NOT_SUPPORTED_BY_DATABASE,
        "p",
        0);
    assertThat(resolveOne(MARIADB, definition, NULL)).isEqualTo(new ResolvedParameter.Null(TIME));
  }

  // 부른 쪽의 잘못

  @Test
  void aDefinitionThatDoesNotMatchTheSqlIsAProgrammingError() {
    SqlParameterDefinition a = optional("a", LONG);
    String manyUses = "SELECT " + String.join(",", Collections.nCopies(2_001, ":a")) + " FROM t";
    record Mismatch(DatabaseType database, List<SqlParameterDefinition> definitions, String sql) {}
    for (Mismatch mismatch :
        List.of(
            new Mismatch(MARIADB, List.of(), "SELECT :a"),
            new Mismatch(MARIADB, List.of(a, optional("b", LONG)), "SELECT :a"),
            new Mismatch(MARIADB, List.of(a, a), "SELECT :a"),
            new Mismatch(MARIADB, List.of(list("a", LONG)), "SELECT :a"),
            new Mismatch(MARIADB, List.of(a), manyUses),
            new Mismatch(MARIADB, List.of(a), "SELECT :a, ?"),
            new Mismatch(ORACLE, List.of(a), "SELECT :a"))) {
      NamedParameterSql sql = NamedParameterSql.parse(MARIADB, mismatch.sql());
      // 모르는 이름보다 먼저 본다: 값을 준 사람의 오류로 보이면 안 된다.
      assertThatThrownBy(
              () ->
                  ParameterResolver.resolve(
                      mismatch.database(), mismatch.definitions(), sql, Map.of("z", NULL)))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageNotContaining(":a");
    }
    assertThatThrownBy(
            () ->
                ParameterResolver.resolve(
                    MARIADB, List.of(), NamedParameterSql.parse(MARIADB, "SELECT :a"), Map.of()))
        .hasMessage(ParameterResolver.DEFINITION_MISMATCH);
  }

  @Test
  void aJavaNullIsAProgrammingError() {
    List<SqlParameterDefinition> definitions = List.of(optional("p", LONG));
    assertThatThrownBy(() -> resolve(MARIADB, definitions, Collections.singletonMap(null, NULL)))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage(ParameterResolver.NAME_REQUIRED);
    assertThatThrownBy(() -> resolve(MARIADB, definitions, Collections.singletonMap("p", null)))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage(ParameterResolver.INPUT_REQUIRED);
    assertThatThrownBy(() -> resolveOne(MARIADB, list("p", LONG), many(number("1"), null)))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage(ParameterResolver.INPUT_REQUIRED);
  }

  // 결과

  @Test
  void theResultHasEveryParameterInTheOrderOfTheDefinitionAndFitsTheSql() {
    List<SqlParameterDefinition> definitions =
        List.of(
            list("ids", LONG),
            optional("b", STRING),
            withDefault("a", BOOLEAN, "true"),
            required("z", DATE));
    NamedParameterSql sql =
        NamedParameterSql.parse(
            POSTGRESQL, "SELECT 1 FROM t WHERE z = :z AND a = :a AND id IN (:ids) AND b LIKE :b");
    List<ParameterInput> ids = new ArrayList<>(List.of(number("3"), text("4")));

    ResolvedParameters resolved =
        ParameterResolver.resolve(
            POSTGRESQL,
            definitions,
            sql,
            Map.of("z", text("2026-12-27"), "ids", new ParameterInput.Many(ids)));
    ids.clear();

    assertThat(resolved.byName().keySet())
        .extracting(ParameterName::value)
        .containsExactly("ids", "b", "a", "z");
    assertThat(resolved.byName().get(new ParameterName("ids")))
        .isEqualTo(new ResolvedParameter.Many(LONG, List.of(3L, 4L)));
    assertThat(resolved.byName().values())
        .extracting(ResolvedParameter::dataType)
        .containsExactly(LONG, STRING, BOOLEAN, DATE);
    assertThat(sql.toJdbc(resolved.collectionSizes()).sql())
        .isEqualTo("SELECT 1 FROM t WHERE z = ? AND a = ? AND id IN (?, ?) AND b LIKE ?");
    assertThatThrownBy(() -> resolved.byName().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> resolved.collectionSizes().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void aDefinitionWithoutParametersResolvesToNothing() {
    NamedParameterSql sql = NamedParameterSql.parse(MSSQL, "SELECT 1");

    assertThat(ParameterResolver.resolve(MSSQL, List.of(), sql, Map.of()).byName()).isEmpty();
    assertRefused(
        () -> ParameterResolver.resolve(MSSQL, List.of(), sql, Map.of("p", NULL)),
        Reason.UNKNOWN_PARAMETER,
        "p",
        0);
  }
}
