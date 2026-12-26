package com.queryhub.adapter.metadata.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.sqldefinition.ParameterDataType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import com.queryhub.domain.sqldefinition.ValidationRule;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** P2-06b AC26: 검증 규칙의 JSON. 쓴 글은 고정이고, 읽을 때는 그 꼴만 받는다. */
class ValidationRuleJsonTest {

  private static final String MARKER = "MARKER-4711";

  /** 따옴표, 역슬래시, 줄 바꿈, 이스케이프해야 하는 제어 문자, 한글(완성형과 풀어쓴 것), 이모지, U+2028. */
  private static final String TEXT =
      "\"'\\/\r\n\t\u0001\u001f\u007f\ud55c\u1112\u1161\u11ab\ud83d\ude00\u2028 ";

  static Stream<ValidationRule> rules() {
    ParameterDataType string = ParameterDataType.STRING;
    return Stream.of(
        new ValidationRule(string, 0, null, null, null, null, null),
        new ValidationRule(string, null, 4_096, null, null, null, null),
        new ValidationRule(string, null, null, "[\"\\\\\ud55c\ud83d\ude00\\d]*", null, null, null),
        new ValidationRule(string, null, null, null, null, null, List.of(TEXT, "", "null", "1")),
        new ValidationRule(ParameterDataType.DECIMAL, null, null, null, "-1.50", null, null),
        new ValidationRule(ParameterDataType.DATE, null, null, null, null, "2026-12-31", null),
        new ValidationRule(string, 1, 40, "[^x]*", null, null, List.of("a", TEXT)),
        new ValidationRule(
            ParameterDataType.LONG, null, null, null, "0", "9007199254740993", List.of("7")));
  }

  @ParameterizedTest
  @MethodSource("rules")
  void everyKeyComesBackExactlyAndTheTextIsStable(ValidationRule rule) {
    String json = ValidationRuleJson.write(rule);
    assertThat(ValidationRuleJson.read(json))
        .isEqualTo(
            new Rule(
                rule.minLength(),
                rule.maxLength(),
                rule.pattern(),
                rule.min(),
                rule.max(),
                rule.allowedValues()));
    assertThat(ValidationRuleJson.write(rule)).isEqualTo(json);
  }

  @Test
  void theKeysAreWrittenInAFixedOrderAndMissingKeysAreLeftOut() {
    assertThat(
            ValidationRuleJson.write(
                new ValidationRule(
                    ParameterDataType.STRING, 1, 9, "[^x]*", null, null, List.of("\"b\"", "a\n"))))
        .isEqualTo(
            "{\"minLength\":1,\"maxLength\":9,\"pattern\":\"[^x]*\","
                + "\"allowedValues\":[\"\\\"b\\\"\",\"a\\n\"]}");
    assertThat(
            ValidationRuleJson.write(
                new ValidationRule(
                    ParameterDataType.INTEGER, null, null, null, "-1", "10", List.of("3", "2"))))
        .isEqualTo("{\"min\":\"-1\",\"max\":\"10\",\"allowedValues\":[\"3\",\"2\"]}");
  }

  @Test
  void aRuleWithoutKeysIsNull() {
    assertThat(
            ValidationRuleJson.write(
                new ValidationRule(ParameterDataType.STRING, null, null, null, null, null, null)))
        .isNull();
    assertThat(ValidationRuleJson.read(null)).isNull();
    // 여기서 쓰지는 않지만 뜻이 하나뿐이다.
    assertThat(ValidationRuleJson.read("{}"))
        .isEqualTo(new Rule(null, null, null, null, null, null));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // 객체 하나가 아니다
        "",
        " ",
        "null",
        "\"MARKER-4711\"",
        "[]",
        "[{\"min\":\"1\"}]",
        "1",
        "{\"min\":\"MARKER-4711\"} {}",
        "{\"min\":\"1\"} MARKER-4711",
        "{\"min\":\"1\"},",
        "{\"min\":\"MARKER-4711",
        "{min:\"1\"}",
        "{'min':'1'}",
        "{\"min\":\"1\",}",
        "/* MARKER-4711 */ {}",
        "{\"min\":MARKER-4711}",
        "{\"pattern\":\"a\nb\"}",
        // 모르는 키, 겹친 키
        "{\"MARKER-4711\":1}",
        "{\"Min\":\"1\"}",
        "{\"min\":\"1\",\"type\":\"LONG\"}",
        "{\"min\":\"1\",\"min\":\"1\"}",
        "{\"min\":\"1\",\"max\":\"2\",\"\\u006din\":\"MARKER-4711\"}",
        // 값의 형식
        "{\"minLength\":1.0}",
        "{\"minLength\":1e0}",
        "{\"minLength\":\"1\"}",
        "{\"minLength\":true}",
        "{\"minLength\":null}",
        "{\"minLength\":[1]}",
        "{\"maxLength\":2147483648}",
        "{\"maxLength\":2.5}",
        "{\"maxLength\":\"MARKER-4711\"}",
        "{\"pattern\":1}",
        "{\"pattern\":null}",
        "{\"pattern\":{\"a\":\"MARKER-4711\"}}",
        "{\"min\":1}",
        "{\"max\":1.5}",
        "{\"max\":false}",
        "{\"allowedValues\":\"MARKER-4711\"}",
        "{\"allowedValues\":null}",
        "{\"allowedValues\":{\"0\":\"a\"}}",
        "{\"allowedValues\":[\"a\",1]}",
        "{\"allowedValues\":[\"a\",null]}",
        "{\"allowedValues\":[[\"MARKER-4711\"]]}",
      })
  void anythingElseIsRefusedWithAFixedMessage(String json) {
    assertUnreadable(json);
  }

  /** Jackson 자신의 상한(깊이, 수의 길이)에 걸리는 글도 같은 거부다. */
  @Test
  void textsAtJacksonsOwnLimitsAreRefusedTheSameWay() {
    assertUnreadable("[".repeat(300_000));
    assertUnreadable("{\"pattern\":" + "[".repeat(200_000) + "]".repeat(199_000) + "}");
    assertUnreadable("{\"minLength\":" + "9".repeat(390_000) + "}");
    assertUnreadable("{\"" + MARKER.repeat(30_000) + "\":1}");
  }

  @Test
  void aTextOverTheLengthLimitIsRefusedEvenIfItIsAValidRule() {
    String atLimit = "{}" + " ".repeat(ValidationRuleJson.MAX_LENGTH - 2);
    assertThat(ValidationRuleJson.read(atLimit)).isNotNull();
    assertUnreadable(atLimit + " ");
  }

  /** 도메인이 받는 가장 긴 규칙: 글의 합 65,536 자가 모두 여섯 자로 이스케이프되는 제어 문자이고, 허용 값이 100 개이며, 쓸 수 있는 키가 모두 있다. */
  @Test
  void theLongestRuleThatTheDomainAcceptsStaysUnderTheLimit() {
    String pattern = "[\u0001-\u0006]*";
    int left = SqlDefinitionContent.MAX_RULE_TEXT_LENGTH - pattern.length();
    List<String> values = new ArrayList<>();
    for (int i = 0; i < ValidationRule.MAX_ALLOWED_VALUES; i++) {
      int length = left / (ValidationRule.MAX_ALLOWED_VALUES - i);
      // 앞의 세 글자로 값을 다르게 한다.
      String head = "" + (char) (1 + i % 6) + (char) (1 + i / 6 % 6) + (char) (1 + i / 36);
      values.add(head + "\u0001".repeat(length - 3));
      left -= length;
    }
    Rule longest = new Rule(1, 4_096, pattern, null, null, values);
    SqlDefinitionContent content =
        new SqlDefinitionInput(
                "code",
                "name",
                null,
                "c1",
                "SELECT :p",
                true,
                List.of(new Parameter("p", "STRING", true, false, null, null, longest)))
            .toContent();

    String json = ValidationRuleJson.write(content.parameters().get(0).validationRule());

    assertThat(json.length()).isBetween(393_000, ValidationRuleJson.MAX_LENGTH - 6_000);
    assertThat(ValidationRuleJson.read(json)).isEqualTo(longest);
  }

  private static void assertUnreadable(String json) {
    assertThatThrownBy(() -> ValidationRuleJson.read(json))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ValidationRuleJson.UNREADABLE)
        .hasNoCause()
        .hasNoSuppressedExceptions();
  }
}
