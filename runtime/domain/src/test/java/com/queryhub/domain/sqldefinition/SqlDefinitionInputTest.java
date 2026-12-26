package com.queryhub.domain.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** P2-06b AC24, AC25: 검사하지 않은 값에서 정의까지의 길 하나. 차례, 규칙의 글의 합의 상한, 값마다의 거부. */
class SqlDefinitionInputTest {

  /** 보조 평면의 글자 (UTF-16 으로는 둘). */
  private static final String FACE = "😀";

  private static final String LONE_SURROGATE = "\uD83D";

  private static final int LIMIT = 65_536;

  /** 값 하나의 상한. */
  private static final int LONGEST_VALUE = 4_096;

  private static SqlDefinitionInput input(List<Parameter> parameters) {
    return new SqlDefinitionInput("orders", "Orders", null, "c1", "SELECT 1", true, parameters);
  }

  private static Parameter parameter(String name, String dataType, String defaultValue, Rule rule) {
    return new Parameter(name, dataType, true, false, defaultValue, null, rule);
  }

  private static Parameter text(String name, String defaultValue) {
    return parameter(name, "STRING", defaultValue, null);
  }

  private static Rule pattern(String pattern) {
    return new Rule(null, null, pattern, null, null, null);
  }

  private static Rule allowed(List<String> values) {
    return new Rule(null, null, null, null, null, values);
  }

  private static SqlDefinitionException refusal(SqlDefinitionInput input) {
    Throwable thrown = catchThrowable(input::toContent);
    assertThat(thrown).isInstanceOf(SqlDefinitionException.class).hasNoCause();
    SqlDefinitionException refusal = (SqlDefinitionException) thrown;
    assertThat(refusal.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
    return refusal;
  }

  private static void assertDefinitionRefused(SqlDefinitionInput input, String field) {
    SqlDefinitionException refusal = refusal(input);
    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_DEFINITION);
    assertThat(refusal.field()).isEqualTo(field);
    assertThat(refusal.parameterPosition()).isEmpty();
    assertThat(refusal.parameterNames()).isEmpty();
  }

  // ---- 맞는 값 ----

  @Test
  void validValuesBecomeTheContent() {
    Rule word = new Rule(1, 9, "[a-z]+", null, null, List.of("ab", "cd"));
    Rule range = new Rule(null, null, null, "1", "9", null);
    SqlDefinitionInput given =
        new SqlDefinitionInput(
            "Orders",
            "주문",
            "설명",
            "c1",
            " SELECT 1\r\n",
            false,
            List.of(
                new Parameter("word", "STRING", true, false, "ab", "낱말", word),
                new Parameter("ids", "LONG", true, true, null, null, range),
                new Parameter("on", "BOOLEAN", false, false, null, null, null)));

    assertThat(given.toContent())
        .isEqualTo(
            new SqlDefinitionContent(
                new SqlCode("Orders"),
                "주문",
                "설명",
                new ConnectionId("c1"),
                " SELECT 1\r\n",
                false,
                List.of(
                    new SqlParameterDefinition(
                        new ParameterName("word"),
                        ParameterDataType.STRING,
                        true,
                        false,
                        "ab",
                        "낱말",
                        new ValidationRule(
                            ParameterDataType.STRING,
                            1,
                            9,
                            "[a-z]+",
                            null,
                            null,
                            List.of("ab", "cd"))),
                    new SqlParameterDefinition(
                        new ParameterName("ids"),
                        ParameterDataType.LONG,
                        true,
                        true,
                        null,
                        null,
                        new ValidationRule(
                            ParameterDataType.LONG, null, null, null, "1", "9", null)),
                    new SqlParameterDefinition(
                        new ParameterName("on"),
                        ParameterDataType.BOOLEAN,
                        false,
                        false,
                        null,
                        null,
                        new ValidationRule(
                            ParameterDataType.BOOLEAN, null, null, null, null, null, null)))));
  }

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void everyDataTypeIsReadByItsExactName(ParameterDataType type) {
    SqlDefinitionContent content =
        input(List.of(parameter("p", type.name(), null, null))).toContent();

    assertThat(content.parameters())
        .extracting(SqlParameterDefinition::dataType)
        .containsExactly(type);
  }

  // ---- 규칙의 글의 합 (D1) ----

  /** 기본값의 글자 수를 모두 더하면 total 인 파라미터들. */
  private static List<Parameter> defaults(String character, int total) {
    List<Parameter> parameters = new ArrayList<>();
    for (int left = total; left > 0; left -= LONGEST_VALUE) {
      parameters.add(
          text("d" + parameters.size(), character.repeat(Math.min(left, LONGEST_VALUE))));
    }
    return parameters;
  }

  @ParameterizedTest
  @ValueSource(strings = {"a", "한", FACE})
  void theRuleTextsHaveTogetherAtMost65536CodePoints(String character) {
    assertThat(input(defaults(character, LIMIT)).toContent().parameters()).hasSize(16);
    assertDefinitionRefused(input(defaults(character, LIMIT + 1)), "parameters");
  }

  /** 세는 글마다 석 자. */
  static Stream<Arguments> countedTexts() {
    return Stream.of(
        Arguments.of("default", parameter("p", "STRING", "abc", null)),
        Arguments.of("pattern", parameter("p", "STRING", null, pattern("abc"))),
        Arguments.of(
            "min", parameter("p", "INTEGER", null, new Rule(null, null, null, "123", null, null))),
        Arguments.of(
            "max", parameter("p", "INTEGER", null, new Rule(null, null, null, null, "123", null))),
        Arguments.of(
            "allowedValues", parameter("p", "INTEGER", null, allowed(List.of("12", "3")))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("countedTexts")
  void everyPartOfTheRulesIsCounted(String part, Parameter threeCharacters) {
    List<Parameter> full = defaults("a", LIMIT - 3);
    full.add(threeCharacters);
    assertThat(input(full).toContent().parameters()).hasSize(17);

    List<Parameter> tooMuch = defaults("a", LIMIT - 2);
    tooMuch.add(threeCharacters);
    assertDefinitionRefused(input(tooMuch), "parameters");
  }

  @Test
  void namesDescriptionsAndTheSqlAreNotCounted() {
    List<Parameter> parameters =
        IntStream.range(0, 16)
            .mapToObj(
                i ->
                    new Parameter(
                        ("p" + i + "_").repeat(12),
                        "STRING",
                        true,
                        false,
                        "a".repeat(LONGEST_VALUE),
                        "d".repeat(1_000),
                        null))
            .toList();
    SqlDefinitionInput given =
        new SqlDefinitionInput(
            "c".repeat(64),
            "n".repeat(100),
            "d".repeat(1_000),
            "c1",
            "x".repeat(100_000),
            true,
            parameters);

    assertThat(given.toContent().parameters()).hasSize(16);
  }

  /** 규칙을 만들기 전에 본다: 첫 규칙이 틀렸어도, 다른 값이 모두 틀렸어도 답은 상한이다. */
  @Test
  void theLimitIsReportedBeforeAnyRuleIsBuilt() {
    List<Parameter> parameters = new ArrayList<>();
    parameters.add(parameter("p", "STRING", null, pattern("(")));
    parameters.addAll(defaults("a", LIMIT));
    assertDefinitionRefused(input(parameters), "parameters");

    parameters.add(0, null);
    assertDefinitionRefused(
        new SqlDefinitionInput(null, null, null, null, null, true, parameters), "parameters");
  }

  /** 글의 길이를 int 로 더하면 꼭 2^32, 곧 0 이 되는 입력. */
  @Test
  void aHugeInputDoesNotOverflowTheCount() {
    Rule huge = allowed(Collections.nCopies(64, "a".repeat(1 << 20)));
    List<Parameter> parameters =
        IntStream.range(0, 64).mapToObj(i -> parameter("p" + i, "STRING", null, huge)).toList();

    assertDefinitionRefused(input(parameters), "parameters");
  }

  /** 한 자리에서 가장 많은 걸음이 드는 패턴과 상한을 꽉 채운 값. 시간은 단언하지 않는다. */
  @Test
  void aDefinitionAtTheLimitMayUseTheHeaviestPattern() {
    String heaviest = "(?:[ab]{0,498})*";
    List<String> values =
        IntStream.range(0, 15)
            .mapToObj(i -> "a".repeat(LONGEST_VALUE - 1 - i) + "b".repeat(i + 1))
            .toList();
    int left = LIMIT - 15 * LONGEST_VALUE - heaviest.length();
    List<String> all = new ArrayList<>(values);
    all.add("a".repeat(left));

    SqlDefinitionContent content =
        input(
                List.of(
                    parameter(
                        "p", "STRING", null, new Rule(null, null, heaviest, null, null, all))))
            .toContent();

    assertThat(content.parameters().get(0).validationRule().allowedValues()).hasSize(16);
  }

  // ---- 파라미터의 수와 목록 ----

  @Test
  void aDefinitionHasAtMost100Parameters() {
    List<Parameter> most =
        new ArrayList<>(IntStream.range(0, 100).mapToObj(i -> text("p" + i, null)).toList());
    assertThat(input(most).toContent().parameters())
        .extracting(parameter -> parameter.name().value())
        .containsExactlyElementsOf(most.stream().map(Parameter::name).toList());

    // 원소가 틀렸어도, 다른 값이 틀렸어도 수가 먼저다.
    List<Parameter> tooMany = new ArrayList<>(Collections.nCopies(101, null));
    assertDefinitionRefused(input(tooMany), "parameters");
    assertDefinitionRefused(
        new SqlDefinitionInput(null, null, null, null, null, true, tooMany), "parameters");
  }

  @Test
  void aMissingListIsRefusedBeforeTheOtherValues() {
    assertDefinitionRefused(input(null), "parameters");
    assertDefinitionRefused(
        new SqlDefinitionInput(null, null, null, null, null, true, null), "parameters");
  }

  @Test
  void aMissingParameterIsRefusedWithItsPosition() {
    SqlDefinitionException refusal =
        refusal(input(Arrays.asList(text("a", null), text("b", null), null)));

    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_DEFINITION);
    assertThat(refusal.field()).isEqualTo("parameters");
    assertThat(refusal.parameterPosition()).hasValue(3);
    assertThat(refusal.parameterNames()).isEmpty();
  }

  @Test
  void repeatedNamesAreRefusedAsBefore() {
    SqlDefinitionException refusal =
        refusal(input(List.of(text("a", null), text("b", null), text("a", null))));

    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_DEFINITION);
    assertThat(refusal.field()).isEqualTo("parameters");
    assertThat(refusal.parameterNames()).containsExactly(new ParameterName("a"));
  }

  /** 원소마다 한 번만 읽을 수 있는 목록. */
  private static <T> List<T> readOnce(List<T> values) {
    List<T> left = new ArrayList<>(values);
    return new AbstractList<>() {
      @Override
      public T get(int index) {
        T value = left.get(index);
        assertThat(value).as("두 번 읽었다").isNotNull();
        left.set(index, null);
        return value;
      }

      @Override
      public int size() {
        return left.size();
      }
    };
  }

  @Test
  void theListsAreReadOnceAndCopied() {
    SqlDefinitionInput fromReadOnce =
        input(
            readOnce(
                List.of(
                    parameter("p", "STRING", null, allowed(readOnce(List.of("a", "b")))),
                    text("q", null))));
    assertThat(fromReadOnce.toContent()).isEqualTo(fromReadOnce.toContent());
    assertThat(fromReadOnce.toContent().parameters()).hasSize(2);

    List<String> values = new ArrayList<>(List.of("a"));
    List<Parameter> parameters =
        new ArrayList<>(List.of(parameter("p", "STRING", null, allowed(values))));
    SqlDefinitionInput copied = input(parameters);
    values.set(0, "\u0000");
    parameters.add(null);
    SqlDefinitionContent content = copied.toContent();
    assertThat(content.parameters()).hasSize(1);
    assertThat(content.parameters().get(0).validationRule().allowedValues()).containsExactly("a");
  }

  /** 원소가 1,000 개이고 101 개까지만 읽을 수 있는 목록. */
  private static <T> List<T> readableTo101(T value) {
    return new AbstractList<>() {
      @Override
      public T get(int index) {
        assertThat(index).as("상한을 지나 읽었다").isLessThan(101);
        return value;
      }

      @Override
      public int size() {
        return 1_000;
      }
    };
  }

  @Test
  void listsThatAreTooLongAreNotReadToTheirEnd() {
    assertDefinitionRefused(input(readableTo101(text("p", null))), "parameters");

    Parameter tooManyValues = parameter("p", "STRING", null, allowed(readableTo101("")));
    assertThat(((ValidationRuleException) refusal(input(List.of(tooManyValues)))).problem())
        .isEqualTo(ValidationRuleProblem.ALLOWED_VALUES_COUNT);
  }

  @Test
  void aRuleHasAtMost100AllowedValues() {
    List<String> values = IntStream.rangeClosed(1, 101).mapToObj(Integer::toString).toList();
    Parameter most = parameter("p", "INTEGER", null, allowed(values.subList(0, 100)));
    assertThat(input(List.of(most)).toContent().parameters().get(0).validationRule())
        .extracting(ValidationRule::allowedValues)
        .isEqualTo(values.subList(0, 100));

    Parameter tooMany = parameter("p", "INTEGER", null, allowed(values));
    assertThat(((ValidationRuleException) refusal(input(List.of(tooMany)))).problem())
        .isEqualTo(ValidationRuleProblem.ALLOWED_VALUES_COUNT);
  }

  // ---- 정의의 값 ----

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"-c", "c 1", "c1\n", "연결"})
  void aConnectionIdFollowsItsRule(String connectionId) {
    assertDefinitionRefused(
        new SqlDefinitionInput("orders", "Orders", null, connectionId, "SELECT 1", true, List.of()),
        "connectionId");
  }

  /** 값마다의 규칙은 SqlDefinitionContentTest 가 본다. 여기서는 null 과 틀린 값 하나씩, 그리고 처음 것만 알리는 차례를 본다. */
  @Test
  void theFirstInvalidValueIsReported() {
    List<Parameter> wrong = List.of(text("1p", null));
    List<Parameter> right = List.of(text("p", null));
    String longText = "d".repeat(1_001);

    for (String code : new String[] {null, "1"}) {
      assertDefinitionRefused(
          new SqlDefinitionInput(code, null, longText, null, null, true, wrong), "code");
    }
    assertDefinitionRefused(
        new SqlDefinitionInput("c", null, longText, null, null, true, wrong), "connectionId");
    assertThat(
            refusal(new SqlDefinitionInput("c", null, longText, "c1", null, true, wrong))
                .parameterPosition())
        .hasValue(1);
    for (String name : new String[] {null, " n"}) {
      assertDefinitionRefused(
          new SqlDefinitionInput("c", name, longText, "c1", null, true, right), "name");
    }
    assertDefinitionRefused(
        new SqlDefinitionInput("c", "n", longText, "c1", null, true, right), "description");
    for (String sql : new String[] {null, " "}) {
      assertDefinitionRefused(
          new SqlDefinitionInput("c", "n", null, "c1", sql, true, right), "sql");
    }
  }

  // ---- 파라미터의 값 ----

  /** 틀린 파라미터, 필드, 이름이 규칙에 맞는지. */
  static Stream<Arguments> invalidParameters() {
    Rule none = null;
    return Stream.of(
        Arguments.of(text(null, null), "name", false),
        Arguments.of(text("", null), "name", false),
        Arguments.of(text("1p", null), "name", false),
        Arguments.of(text(" p", null), "name", false),
        Arguments.of(text("p\n", null), "name", false),
        Arguments.of(text("p".repeat(65), null), "name", false),
        // 이름과 다른 값이 함께 틀리면 이름이다.
        Arguments.of(parameter("이름", null, null, pattern("(")), "name", false),
        Arguments.of(parameter("p", null, null, none), "dataType", true),
        Arguments.of(parameter("p", "", null, none), "dataType", true),
        Arguments.of(parameter("p", "TEXT", null, none), "dataType", true),
        Arguments.of(parameter("p", "string", null, none), "dataType", true),
        Arguments.of(parameter("p", "STRING ", null, none), "dataType", true),
        Arguments.of(parameter("p", " STRING", null, none), "dataType", true),
        Arguments.of(parameter("p", "INTEGER", "x", none), "defaultValue", true),
        Arguments.of(parameter("p", "STRING", "b", pattern("a")), "defaultValue", true),
        Arguments.of(new Parameter("p", "STRING", false, true, null, null, none), "required", true),
        Arguments.of(
            new Parameter("p", "STRING", true, true, "a", null, none), "defaultValue", true),
        Arguments.of(
            new Parameter("p", "STRING", true, false, null, "\u0000", none), "description", true));
  }

  @ParameterizedTest
  @MethodSource("invalidParameters")
  void aRefusedParameterCarriesItsPositionAndItsValidName(
      Parameter invalid, String field, boolean validName) {
    SqlDefinitionException refusal =
        refusal(input(List.of(text("first", null), invalid, text("1", null))));

    assertThat(refusal).isExactlyInstanceOf(SqlDefinitionException.class);
    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_PARAMETER_DEFINITION);
    assertThat(refusal.field()).isEqualTo(field);
    assertThat(refusal.parameterPosition()).hasValue(2);
    if (validName) {
      assertThat(refusal.parameterNames()).containsExactly(new ParameterName("p"));
    } else {
      assertThat(refusal.parameterNames()).isEmpty();
    }
  }

  @Test
  void aRefusedRuleKeepsItsProblemAndPatternPosition() {
    SqlDefinitionException syntax =
        refusal(input(List.of(text("a", null), parameter("p", "STRING", null, pattern("ab(")))));
    assertThat(syntax).isExactlyInstanceOf(ValidationRuleException.class);
    assertThat(syntax.kind()).isEqualTo(Kind.INVALID_PARAMETER_DEFINITION);
    assertThat(syntax.field()).isEqualTo("validationRule");
    assertThat(syntax.parameterPosition()).hasValue(2);
    assertThat(syntax.parameterNames()).containsExactly(new ParameterName("p"));
    ValidationRuleException original =
        (ValidationRuleException)
            catchThrowable(
                () ->
                    new ValidationRule(
                        ParameterDataType.STRING, null, null, "ab(", null, null, null));
    assertThat(original.patternPosition()).isPresent();
    assertThat(((ValidationRuleException) syntax).problem()).isEqualTo(original.problem());
    assertThat(((ValidationRuleException) syntax).patternPosition())
        .isEqualTo(original.patternPosition());

    ValidationRuleException nullValue =
        (ValidationRuleException)
            refusal(
                input(List.of(parameter("p", "STRING", null, allowed(Arrays.asList("a", null))))));
    assertThat(nullValue.problem()).isEqualTo(ValidationRuleProblem.ALLOWED_VALUE_INVALID);
    assertThat(nullValue.patternPosition()).isEmpty();
    assertThat(nullValue.parameterPosition()).hasValue(1);
  }

  /** 필드마다 별난 값을 넣어도 정의가 되거나 SqlDefinitionException 이다. 다른 예외는 500 이 된다. */
  @Test
  void nothingButThisExceptionComesOut() {
    List<String> odd =
        Arrays.asList(
            null,
            "",
            " ",
            "\u0000",
            LONE_SURROGATE,
            FACE,
            "0",
            "-0",
            "1E9",
            "true",
            "(",
            "a**",
            "2026-02-30",
            "9".repeat(5_000),
            "p".repeat(LIMIT + 1));
    List<Integer> lengths = Arrays.asList(null, Integer.MIN_VALUE, 0, Integer.MAX_VALUE);
    List<SqlDefinitionInput> inputs = new ArrayList<>();
    for (String text : odd) {
      inputs.add(new SqlDefinitionInput(text, "n", null, "c1", "x", true, List.of()));
      inputs.add(new SqlDefinitionInput("c", text, null, "c1", "x", true, List.of()));
      inputs.add(new SqlDefinitionInput("c", "n", text, "c1", "x", true, List.of()));
      inputs.add(new SqlDefinitionInput("c", "n", null, text, "x", true, List.of()));
      inputs.add(new SqlDefinitionInput("c", "n", null, "c1", text, true, List.of()));
      inputs.add(input(List.of(text(text, null))));
      inputs.add(input(List.of(parameter("p", text, null, null))));
      inputs.add(input(List.of(new Parameter("p", "STRING", true, false, null, text, null))));
      for (ParameterDataType type : ParameterDataType.values()) {
        List<Rule> rules =
            Arrays.asList(
                pattern(text),
                new Rule(null, null, null, text, null, null),
                new Rule(null, null, null, null, text, null),
                new Rule(null, null, null, text, "1", null),
                allowed(Collections.singletonList(text)),
                allowed(Arrays.asList(text, text)));
        inputs.add(input(List.of(parameter("p", type.name(), text, null))));
        for (Rule rule : rules) {
          inputs.add(input(List.of(parameter("p", type.name(), null, rule))));
          inputs.add(input(List.of(parameter("p", type.name(), text, rule))));
        }
        for (Integer min : lengths) {
          for (Integer max : lengths) {
            Rule rule = new Rule(min, max, null, null, null, List.of());
            inputs.add(input(List.of(parameter("p", type.name(), text, rule))));
            Rule noValues = new Rule(min, max, null, null, null, null);
            inputs.add(input(List.of(parameter("p", type.name(), text, noValues))));
          }
        }
      }
    }
    int accepted = 0;
    for (SqlDefinitionInput given : inputs) {
      Throwable thrown = catchThrowable(given::toContent);
      if (thrown == null) {
        accepted++;
      } else {
        assertThat(thrown).isInstanceOf(SqlDefinitionException.class);
      }
    }
    assertThat(accepted).isBetween(1, inputs.size() - 1);
  }

  // ---- 목록에 보이는 값 ----

  /** SQL 없이 보는 답은 언제나 정의를 만들 때의 답과 같다: 받는지도, 먼저 걸리는 필드도. */
  @Test
  void theListedValuesFollowTheSameRulesAsTheDefinition() {
    List<String> codes = Arrays.asList("Orders", null, "1x", "c".repeat(65));
    List<String> connectionIds = Arrays.asList("c1", null, "", "a b");
    List<String> names = Arrays.asList("이름", null, " ", "n".repeat(101), "a\u0000");
    List<String> descriptions = Arrays.asList(null, "", FACE.repeat(1_000), FACE.repeat(1_001));
    int accepted = 0;
    for (String code : codes) {
      for (String connectionId : connectionIds) {
        for (String name : names) {
          for (String description : descriptions) {
            SqlDefinitionInput whole =
                new SqlDefinitionInput(
                    code, name, description, connectionId, "SELECT 1", true, List.of());
            Throwable thrown =
                catchThrowable(
                    () ->
                        SqlDefinitionInput.requireListable(code, name, description, connectionId));
            if (thrown == null) {
              assertThat(whole.toContent()).isNotNull();
              accepted++;
            } else {
              assertThat(thrown).isInstanceOf(SqlDefinitionException.class).hasNoCause();
              assertDefinitionRefused(whole, ((SqlDefinitionException) thrown).field());
            }
          }
        }
      }
    }
    assertThat(accepted).isEqualTo(3);
  }

  // ---- toString ----

  @Test
  void toStringShowsCountsOnly() {
    Parameter parameter = parameter("name", "STRING", "default", allowed(List.of("a", "b")));

    assertThat(input(List.of(parameter))).hasToString("SqlDefinitionInput[parameterCount=1]");
    assertThat(input(null)).hasToString("SqlDefinitionInput[parameterCount=0]");
    assertThat(parameter).hasToString("Parameter[allowedValueCount=2]");
    assertThat(parameter.validationRule()).hasToString("Rule[allowedValueCount=2]");
    assertThat(text("p", null)).hasToString("Parameter[allowedValueCount=0]");
  }
}
