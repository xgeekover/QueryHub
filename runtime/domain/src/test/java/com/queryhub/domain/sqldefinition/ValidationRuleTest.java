package com.queryhub.domain.sqldefinition;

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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** P2-06a AC06 (사람의 결정 R5): 데이터 형식마다의 키, 만들 수 없는 규칙, 값의 검사. */
class ValidationRuleTest {

  /** 보조 평면의 글자 (UTF-16 으로는 둘). */
  private static final String FACE = "\uD83D\uDE00";

  private static ValidationRule text(Integer minLength, Integer maxLength, String pattern) {
    return new ValidationRule(STRING, minLength, maxLength, pattern, null, null, null);
  }

  private static ValidationRule range(ParameterDataType type, String min, String max) {
    return new ValidationRule(type, null, null, null, min, max, null);
  }

  private static ValidationRule allowed(ParameterDataType type, List<String> values) {
    return new ValidationRule(type, null, null, null, null, null, values);
  }

  /** 순서가 있는 형식마다 작은 값, 가운데 값, 큰 값. */
  private static final Map<ParameterDataType, List<String>> ORDERED =
      Map.of(
          INTEGER, List.of("-10", "9", "10"),
          LONG, List.of("-3000000000", "0", "3000000000"),
          DECIMAL, List.of("-0.5", "9.99", "10"),
          DATE, List.of("0999-12-31", "2026-12-25", "2026-12-26"),
          TIME, List.of("09:00", "09:00:00.000000001", "10:00"),
          DATETIME, List.of("2026-12-25T09:00", "2026-12-25T10:00", "2026-12-26T00:00"),
          TIMESTAMP,
              List.of(
                  "2026-12-25T10:00:00+09:00",
                  "2026-12-25T02:00:00Z",
                  "2026-12-24T23:00:00-05:00"));

  // ---- 형식마다의 키 ----

  private static final Map<ParameterDataType, Set<String>> KEYS =
      Map.of(
          STRING, Set.of("minLength", "maxLength", "pattern", "allowedValues"),
          INTEGER, Set.of("min", "max", "allowedValues"),
          LONG, Set.of("min", "max", "allowedValues"),
          DECIMAL, Set.of("min", "max", "allowedValues"),
          BOOLEAN, Set.of(),
          DATE, Set.of("min", "max"),
          TIME, Set.of("min", "max"),
          DATETIME, Set.of("min", "max"),
          TIMESTAMP, Set.of("min", "max"));

  private static final Map<ParameterDataType, String> VALID_TEXT =
      Map.of(
          STRING, "1",
          INTEGER, "1",
          LONG, "1",
          DECIMAL, "1",
          BOOLEAN, "true",
          DATE, "2026-12-25",
          TIME, "10:15",
          DATETIME, "2026-12-25T10:15",
          TIMESTAMP, "2026-12-25T10:15Z");

  /** 키 하나만 있는 규칙. 값은 그 형식에 맞다. */
  private static ValidationRule withOnly(ParameterDataType type, String key) {
    String value = VALID_TEXT.get(type);
    return switch (key) {
      case "minLength" -> new ValidationRule(type, 0, null, null, null, null, null);
      case "maxLength" -> new ValidationRule(type, null, 9, null, null, null, null);
      case "pattern" -> new ValidationRule(type, null, null, ".*", null, null, null);
      case "min" -> new ValidationRule(type, null, null, null, value, null, null);
      case "max" -> new ValidationRule(type, null, null, null, null, value, null);
      case "allowedValues" ->
          new ValidationRule(type, null, null, null, null, null, List.of(value));
      default -> throw new IllegalArgumentException(key);
    };
  }

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void eachTypeTakesOnlyItsOwnKeys(ParameterDataType type) {
    for (String key : List.of("minLength", "maxLength", "pattern", "min", "max", "allowedValues")) {
      if (KEYS.get(type).contains(key)) {
        assertThat(withOnly(type, key).check(VALID_TEXT.get(type))).as(key).isEmpty();
      } else {
        assertProblem(() -> withOnly(type, key), ValidationRuleProblem.KEY_NOT_ALLOWED);
      }
    }
  }

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void aRuleWithoutKeysTakesEveryTextOfTheType(ParameterDataType type) {
    ValidationRule empty = new ValidationRule(type, null, null, null, null, null, null);
    assertThat(empty.check(VALID_TEXT.get(type))).isEmpty();
    assertThat(empty).isEqualTo(new ValidationRule(type, null, null, null, null, null, null));
  }

  // ---- 만들 수 없는 규칙 ----

  private static void assertProblem(Runnable make, ValidationRuleProblem problem) {
    Throwable thrown = catchThrowable(make::run);
    assertThat(thrown)
        .isExactlyInstanceOf(ValidationRuleException.class)
        .hasMessage("SQL 파라미터의 정의가 올바르지 않습니다. 필드: validationRule")
        .hasNoCause()
        .hasNoSuppressedExceptions();
    ValidationRuleException refusal = (ValidationRuleException) thrown;
    assertThat(refusal.problem()).isEqualTo(problem);
    assertThat(refusal.patternPosition().isPresent())
        .isEqualTo(problem.name().startsWith("PATTERN_"));
  }

  @Test
  void lengthsAreBetween0And4096() {
    assertThat(text(0, 4_096, null).check("")).isEmpty();
    assertThat(text(4_096, 4_096, null).check("a".repeat(4_096))).isEmpty();
    for (int length : new int[] {-1, 4_097, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
      assertProblem(() -> text(length, null, null), ValidationRuleProblem.LENGTH_OUT_OF_RANGE);
      assertProblem(() -> text(null, length, null), ValidationRuleProblem.LENGTH_OUT_OF_RANGE);
    }
  }

  @Test
  void minLengthMayEqualButNotExceedMaxLength() {
    assertThat(text(3, 3, null).check("abc")).isEmpty();
    assertProblem(() -> text(4, 3, null), ValidationRuleProblem.RANGE_REVERSED);
  }

  static List<ParameterDataType> orderedTypes() {
    return Arrays.stream(ParameterDataType.values()).filter(ParameterDataType::isOrdered).toList();
  }

  @ParameterizedTest
  @MethodSource("orderedTypes")
  void minMayEqualButNotExceedMax(ParameterDataType type) {
    String low = ORDERED.get(type).get(0);
    String high = ORDERED.get(type).get(2);
    assertThat(range(type, low, low).check(low)).isEmpty();
    assertProblem(() -> range(type, high, low), ValidationRuleProblem.RANGE_REVERSED);
  }

  @Test
  void boundsMayBeTheSameValueWrittenInTwoWays() {
    assertThat(range(DECIMAL, "1.00", "1.0").check("1")).isEmpty();
    assertThat(
            range(TIMESTAMP, "2026-12-25T09:00+09:00", "2026-12-25T00:00Z")
                .check("2026-12-24T19:00-05:00"))
        .isEmpty();
  }

  static List<Arguments> invalidBounds() {
    return List.of(
        Arguments.of(INTEGER, "2147483648"),
        Arguments.of(INTEGER, "1.0"),
        Arguments.of(LONG, "9223372036854775808"),
        Arguments.of(DECIMAL, "1e3"),
        Arguments.of(DATE, "2026-02-29"),
        Arguments.of(TIME, "24:00"),
        Arguments.of(DATETIME, "2026-12-25T10:15Z"),
        Arguments.of(TIMESTAMP, "2026-12-25T10:15"),
        Arguments.of(DATE, ""));
  }

  @ParameterizedTest
  @MethodSource("invalidBounds")
  void boundsAreTextsOfTheType(ParameterDataType type, String bound) {
    assertProblem(() -> range(type, bound, null), ValidationRuleProblem.BOUND_INVALID);
    assertProblem(() -> range(type, null, bound), ValidationRuleProblem.BOUND_INVALID);
  }

  @Test
  void aPatternIsRefusedWithItsOwnReason() {
    assertThat(text(null, null, "a".repeat(200)).check("a".repeat(200))).isEmpty();
    assertProblem(() -> text(null, null, "a".repeat(201)), ValidationRuleProblem.PATTERN_TOO_LONG);
    assertProblem(() -> text(null, null, "(a"), ValidationRuleProblem.PATTERN_SYNTAX_ERROR);
    assertProblem(
        () -> text(null, null, "(?=a)"), ValidationRuleProblem.PATTERN_UNSUPPORTED_SYNTAX);
    assertProblem(() -> text(null, null, "a{1000}"), ValidationRuleProblem.PATTERN_TOO_COMPLEX);
  }

  @Test
  void allowedValuesAreBetween1And100() {
    List<String> numbers = IntStream.rangeClosed(1, 101).mapToObj(Integer::toString).toList();
    assertThat(allowed(INTEGER, numbers.subList(0, 100)).check("100")).isEmpty();
    assertThat(allowed(INTEGER, numbers.subList(0, 1)).check("1")).isEmpty();
    assertProblem(() -> allowed(INTEGER, numbers), ValidationRuleProblem.ALLOWED_VALUES_COUNT);
    assertProblem(() -> allowed(INTEGER, List.of()), ValidationRuleProblem.ALLOWED_VALUES_COUNT);
  }

  /** 너무 긴 목록은 베끼기 전에 거부한다 (review A2-R2). 베낀 뒤에 세면 앞의 것은 원소를 읽고 뒤의 것은 메모리가 모자란다. */
  @Test
  void tooManyAllowedValuesAreRefusedWithoutBeingCopied() {
    List<String> unreadable =
        new AbstractList<>() {
          @Override
          public String get(int index) {
            throw new AssertionError("원소를 읽었다.");
          }

          @Override
          public int size() {
            return ValidationRule.MAX_ALLOWED_VALUES + 1;
          }
        };
    assertProblem(() -> allowed(STRING, unreadable), ValidationRuleProblem.ALLOWED_VALUES_COUNT);
    assertProblem(
        () -> allowed(STRING, Collections.nCopies(Integer.MAX_VALUE, "a")),
        ValidationRuleProblem.ALLOWED_VALUES_COUNT);
  }

  /** 처음 센 수보다 많은 원소를 내놓는 목록: 사본의 수도 본다. */
  @Test
  void theNumberOfTheCopiedValuesIsCheckedToo() {
    List<String> growing =
        new AbstractList<>() {
          @Override
          public String get(int index) {
            return Integer.toString(index);
          }

          @Override
          public int size() {
            return 1;
          }

          @Override
          public Object[] toArray() {
            return IntStream.rangeClosed(1, 101).mapToObj(Integer::toString).toArray();
          }
        };
    assertProblem(() -> allowed(INTEGER, growing), ValidationRuleProblem.ALLOWED_VALUES_COUNT);
  }

  @Test
  void allowedValuesAreTextsOfTheType() {
    assertProblem(
        () -> allowed(INTEGER, List.of("1", "x")), ValidationRuleProblem.ALLOWED_VALUE_INVALID);
    assertProblem(
        () -> allowed(STRING, Arrays.asList("a", null)),
        ValidationRuleProblem.ALLOWED_VALUE_INVALID);
    assertProblem(
        () -> allowed(STRING, List.of("a\u0000")), ValidationRuleProblem.ALLOWED_VALUE_INVALID);
  }

  static List<Arguments> duplicates() {
    return List.of(
        Arguments.of(STRING, List.of("a", "b", "a")),
        Arguments.of(STRING, List.of("", "")),
        Arguments.of(INTEGER, List.of("0", "-0")),
        Arguments.of(LONG, List.of("7", "7")),
        Arguments.of(DECIMAL, List.of("1.0", "2", "1.00")));
  }

  @ParameterizedTest
  @MethodSource("duplicates")
  void theSameAllowedValueTwiceIsRefused(ParameterDataType type, List<String> values) {
    assertProblem(() -> allowed(type, values), ValidationRuleProblem.ALLOWED_VALUE_DUPLICATE);
  }

  @Test
  void stringsThatDifferInAnyCharacterAreDifferentAllowedValues() {
    ValidationRule rule = allowed(STRING, List.of("a", "A", "a ", "\u00E9", "e\u0301"));
    assertThat(rule.check("A")).isEmpty();
    assertThat(rule.check("A ")).contains(ValidationFailure.ALLOWED_VALUES);
  }

  @Test
  void anAllowedValueThatBreaksTheOtherKeysIsRefused() {
    List<ValidationRule> others =
        List.of(
            text(2, null, null),
            text(null, 0, null),
            text(null, null, "[b-z]"),
            range(INTEGER, "2", null),
            range(DECIMAL, null, "0.99"));
    for (ValidationRule other : others) {
      String value = other.type() == STRING ? "a" : "1";
      assertProblem(
          () -> withAllowed(other, value), ValidationRuleProblem.ALLOWED_VALUE_BREAKS_RULE);
    }
    assertThat(withAllowed(text(1, 1, "[a-z]"), "a").check("a")).isEmpty();
    assertThat(withAllowed(range(INTEGER, "1", "1"), "1").check("1")).isEmpty();
  }

  private static ValidationRule withAllowed(ValidationRule rule, String value) {
    return new ValidationRule(
        rule.type(),
        rule.minLength(),
        rule.maxLength(),
        rule.pattern(),
        rule.min(),
        rule.max(),
        List.of(value));
  }

  @Test
  void anAllowedValueHasAtMost4096CodePoints() {
    assertThat(allowed(STRING, List.of(FACE.repeat(4_096))).check(FACE.repeat(4_096))).isEmpty();
    assertProblem(
        () -> allowed(STRING, List.of("a".repeat(4_097))),
        ValidationRuleProblem.ALLOWED_VALUE_BREAKS_RULE);
  }

  @Test
  void theRuleKeepsItsOwnCopyOfTheAllowedValues() {
    List<String> values = new ArrayList<>(List.of("a"));
    ValidationRule rule = allowed(STRING, values);
    values.set(0, "b");
    assertThat(rule.check("a")).isEmpty();
    assertThat(rule.allowedValues()).containsExactly("a").isUnmodifiable();
  }

  // ---- 값의 검사 ----

  /** 한 번 읽은 뒤에 원소가 바뀌는 목록: 검사한 값과 규칙이 가지는 값이 같다 (review A1-R3). */
  @Test
  void theCheckedValuesAreTheKeptValues() {
    ValidationRule rule = allowed(STRING, new ChangingList("a", "a\u0000"));
    assertThat(rule.allowedValues()).containsExactly("a");
    assertThat(rule.check("a")).isEmpty();

    assertProblem(
        () -> allowed(STRING, new ChangingList("a\u0000", "a")),
        ValidationRuleProblem.ALLOWED_VALUE_INVALID);
    assertProblem(
        () -> allowed(STRING, new ChangingList(null, "a")),
        ValidationRuleProblem.ALLOWED_VALUE_INVALID);
  }

  /** 원소 하나. 처음 읽을 때와 그 뒤의 답이 다르다. */
  private static final class ChangingList extends AbstractList<String> {
    private final String firstAnswer;
    private final String laterAnswer;
    private boolean read;

    ChangingList(String firstAnswer, String laterAnswer) {
      this.firstAnswer = firstAnswer;
      this.laterAnswer = laterAnswer;
    }

    @Override
    public String get(int index) {
      String answer = read ? laterAnswer : firstAnswer;
      read = true;
      return answer;
    }

    @Override
    public int size() {
      return 1;
    }
  }

  @Test
  void lengthsCountCodePoints() {
    ValidationRule rule = text(2, 3, null);
    assertThat(rule.check("a")).contains(ValidationFailure.MIN_LENGTH);
    assertThat(rule.check("ab")).isEmpty();
    assertThat(rule.check("abc")).isEmpty();
    assertThat(rule.check("abcd")).contains(ValidationFailure.MAX_LENGTH);
    assertThat(rule.check(FACE)).contains(ValidationFailure.MIN_LENGTH);
    assertThat(rule.check(FACE.repeat(3))).isEmpty();
    assertThat(rule.check(FACE.repeat(4))).contains(ValidationFailure.MAX_LENGTH);
  }

  @Test
  void aValueHasAtMost4096CodePointsEvenWithoutKeys() {
    for (ValidationRule rule : List.of(text(null, null, null), text(null, 4_096, "[^b]*"))) {
      assertThat(rule.check("a".repeat(4_096))).isEmpty();
      assertThat(rule.check(FACE.repeat(4_096))).isEmpty();
      assertThat(rule.check("a".repeat(4_097))).contains(ValidationFailure.VALUE_TOO_LONG);
      assertThat(rule.check(FACE.repeat(4_097))).contains(ValidationFailure.VALUE_TOO_LONG);
    }
  }

  @Test
  void theWholeValueMatchesThePattern() {
    ValidationRule rule = text(null, null, "[A-Z]{3}-[0-9]{4,12}");
    assertThat(rule.check("ABC-1234")).isEmpty();
    assertThat(rule.check("xABC-1234")).contains(ValidationFailure.PATTERN);
    assertThat(rule.check("ABC-1234\n")).contains(ValidationFailure.PATTERN);
  }

  @ParameterizedTest
  @MethodSource("orderedTypes")
  void minAndMaxAreInclusive(ParameterDataType type) {
    String low = ORDERED.get(type).get(0);
    String middle = ORDERED.get(type).get(1);
    String high = ORDERED.get(type).get(2);
    assertThat(range(type, middle, null).check(low)).contains(ValidationFailure.MIN);
    assertThat(range(type, middle, null).check(middle)).isEmpty();
    assertThat(range(type, middle, null).check(high)).isEmpty();
    assertThat(range(type, null, middle).check(low)).isEmpty();
    assertThat(range(type, null, middle).check(middle)).isEmpty();
    assertThat(range(type, null, middle).check(high)).contains(ValidationFailure.MAX);
  }

  @Test
  void allowedValuesAreComparedAsValues() {
    ValidationRule rule = allowed(DECIMAL, List.of("1.0", "2.50"));
    assertThat(rule.check("1.000")).isEmpty();
    assertThat(rule.check("2.5")).isEmpty();
    assertThat(rule.check("2.51")).contains(ValidationFailure.ALLOWED_VALUES);
  }

  @Test
  void theFirstBrokenRuleIsReported() {
    assertThat(text(2, null, "b*").check("a")).contains(ValidationFailure.MIN_LENGTH);
    assertThat(text(null, 1, "b*").check("aa")).contains(ValidationFailure.MAX_LENGTH);
    assertThat(withAllowed(text(null, null, "b*"), "b").check("a"))
        .contains(ValidationFailure.PATTERN);
    assertThat(withAllowed(range(INTEGER, "5", null), "7").check("4"))
        .contains(ValidationFailure.MIN);
    assertThat(withAllowed(range(INTEGER, null, "9"), "7").check("10"))
        .contains(ValidationFailure.MAX);
  }

  // ---- 글이 새지 않는다 ----

  @Test
  void wrongArgumentsFailWithFixedMessages() {
    ValidationRule rule = range(INTEGER, "1", "2");
    assertThat(catchThrowable(() -> rule.check("qh_marker")))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("검사할 값이 규칙의 데이터 형식의 글이 아니다.")
        .hasNoCause();
    assertThat(catchThrowable(() -> rule.check(null)))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("값의 글은 null 이 아니어야 한다.");
    assertThat(catchThrowable(() -> range(null, "1", "2")))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("데이터 형식은 null 이 아니어야 한다.");
  }

  @Test
  void toStringShowsOnlyTheType() {
    ValidationRule words =
        new ValidationRule(STRING, 3, 77, "qh_marker[0-9]", null, null, List.of("qh_marker7"));
    assertThat(words.toString()).isEqualTo("ValidationRule[type=STRING]");
    assertThat(range(LONG, "4242", "4343").toString()).isEqualTo("ValidationRule[type=LONG]");
  }
}
