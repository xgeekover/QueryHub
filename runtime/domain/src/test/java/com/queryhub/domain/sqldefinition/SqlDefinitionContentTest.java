package com.queryhub.domain.sqldefinition;

import static com.queryhub.domain.sqldefinition.ParameterDataType.DATE;
import static com.queryhub.domain.sqldefinition.ParameterDataType.INTEGER;
import static com.queryhub.domain.sqldefinition.ParameterDataType.STRING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** P2-06a AC08 (사람의 결정 R4, R8, AR-19 Q3): SQL 정의와 파라미터 정의의 상한과 규칙. 상한마다 꼭 그 값과 하나 넘는 값을 본다. */
class SqlDefinitionContentTest {

  /** 보조 평면의 글자 (UTF-16 으로는 둘). */
  private static final String FACE = "\uD83D\uDE00";

  private static final String NUL = "\u0000";

  private static final String LONE_SURROGATE = "\uD83D";

  private static final ConnectionId CONNECTION = new ConnectionId("c1");

  private static SqlDefinitionContent content(
      String name, String description, String sql, List<SqlParameterDefinition> parameters) {
    return new SqlDefinitionContent(
        new SqlCode("orders"), name, description, CONNECTION, sql, true, parameters);
  }

  private static SqlDefinitionContent withName(String name) {
    return content(name, null, "SELECT 1", List.of());
  }

  private static SqlDefinitionContent withDescription(String description) {
    return content("Orders", description, "SELECT 1", List.of());
  }

  private static SqlDefinitionContent withSql(String sql) {
    return content("Orders", null, sql, List.of());
  }

  private static SqlDefinitionContent withParameters(List<SqlParameterDefinition> parameters) {
    return content("Orders", null, "SELECT 1", parameters);
  }

  private static ValidationRule noRule(ParameterDataType type) {
    return new ValidationRule(type, null, null, null, null, null, null);
  }

  private static SqlParameterDefinition scalar(String name) {
    return new SqlParameterDefinition(
        new ParameterName(name), STRING, true, false, null, null, noRule(STRING));
  }

  private static SqlParameterDefinition withDefault(
      ParameterDataType type, String defaultValue, ValidationRule rule) {
    return new SqlParameterDefinition(
        new ParameterName("p"), type, false, false, defaultValue, null, rule);
  }

  private static SqlParameterDefinition collection(boolean required, String defaultValue) {
    return new SqlParameterDefinition(
        new ParameterName("ids"), INTEGER, required, true, defaultValue, null, noRule(INTEGER));
  }

  private static SqlDefinitionException refusal(Runnable make) {
    Throwable thrown = catchThrowable(make::run);
    assertThat(thrown).isExactlyInstanceOf(SqlDefinitionException.class).hasNoCause();
    return (SqlDefinitionException) thrown;
  }

  private static void assertDefinitionRefused(Runnable make, String field) {
    SqlDefinitionException refusal = refusal(make);
    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_DEFINITION);
    assertThat(refusal.field()).isEqualTo(field);
    assertThat(refusal.parameterNames()).isEmpty();
  }

  private static void assertParameterRefused(Runnable make, String name, String field) {
    SqlDefinitionException refusal = refusal(make);
    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_PARAMETER_DEFINITION);
    assertThat(refusal.field()).isEqualTo(field);
    assertThat(refusal.parameterNames()).containsExactly(new ParameterName(name));
  }

  // ---- 코드와 ID ----

  @ParameterizedTest
  @ValueSource(strings = {"a", "Z", "Order_List-2", "a_", "a-"})
  void aCodeStartsWithALetterAndKeepsItsSpelling(String code) {
    assertThat(new SqlCode(code).value()).isEqualTo(code);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "1a", "_a", "-a", "a b", " a", "a ", "a\n", "a.b", "a:b", "주문", "a주", "é", "a\uFF11"
      })
  void otherCodesAreRefused(String code) {
    assertDefinitionRefused(() -> new SqlCode(code), "code");
  }

  @Test
  void aCodeHasAtMost64Characters() {
    assertThat(new SqlCode("a".repeat(64)).value()).hasSize(64);
    assertDefinitionRefused(() -> new SqlCode("a".repeat(65)), "code");
  }

  @Test
  void codesThatDifferOnlyInCaseHaveTheSameKey() {
    assertThat(new SqlCode("Order_LIST-I").key()).isEqualTo("order_list-i");
    assertThat(new SqlCode("order_list-i").key()).isEqualTo(new SqlCode("ORDER_LIST-I").key());
    assertThat(new SqlCode("order_list-i")).isNotEqualTo(new SqlCode("ORDER_LIST-I"));
    assertThat(new SqlCode("order-list").key()).isNotEqualTo(new SqlCode("order_list").key());
  }

  @Test
  void anIdFollowsTheRuleOfConnectionIds() {
    String longest = "0" + "-".repeat(63);
    assertThat(new SqlDefinitionId(longest)).hasToString(longest);
    for (String id : new String[] {null, "", "-a", "a b", "a\n", longest + "-"}) {
      assertThatThrownBy(() -> new SqlDefinitionId(id))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("SQL 정의 ID 는 [A-Za-z0-9][A-Za-z0-9_-]{0,63} 이어야 한다.");
    }
  }

  // ---- 이름과 설명 ----

  @Test
  void aNameHas1To100CodePointsAndIsNormalized() {
    assertThat(withName("a").name()).isEqualTo("a");
    assertThat(withName(FACE.repeat(100)).name()).isEqualTo(FACE.repeat(100));
    // 분해된 글자는 NFC 로 합친다.
    assertThat(withName("\u1112\u1161\u11AB").name()).isEqualTo("한");
    assertDefinitionRefused(() -> withName(""), "name");
    assertDefinitionRefused(() -> withName(FACE.repeat(101)), "name");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" a", "a ", "a\tb", "a\nb", "a\u200Bb", LONE_SURROGATE})
  void aNameFollowsTheRulesOfConnectionNames(String name) {
    assertDefinitionRefused(() -> withName(name), "name");
  }

  @Test
  void aDescriptionIsOptionalAndHasAtMost1000CodePoints() {
    assertThat(withDescription(null).description()).isNull();
    for (String text : List.of("", " 첫 줄\n\t둘째 줄 ", FACE.repeat(1_000))) {
      assertThat(withDescription(text).description()).isEqualTo(text);
      assertThat(described(text).description()).isEqualTo(text);
    }
    for (String text : List.of("a".repeat(1_001), "a" + NUL, LONE_SURROGATE)) {
      assertDefinitionRefused(() -> withDescription(text), "description");
      assertParameterRefused(() -> described(text), "p", "description");
    }
  }

  private static SqlParameterDefinition described(String description) {
    return new SqlParameterDefinition(
        new ParameterName("p"), STRING, true, false, null, description, noRule(STRING));
  }

  // ---- SQL ----

  @Test
  void theSqlIsKeptUnchanged() {
    String sql = "\r\n  SELECT '\u1112\u1161\u11AB " + FACE + "'\t\n\nFROM t -- end  \r\n";
    assertThat(withSql(sql).sql()).isEqualTo(sql);
  }

  /** 단위는 SqlInspector 와 같은 UTF-16 문자다: 보조 평면의 글자는 둘로 센다. */
  @Test
  void theSqlHas1To100000Utf16Characters() {
    assertThat(withSql("x").sql()).isEqualTo("x");
    assertThat(withSql("x".repeat(100_000)).sql()).hasSize(100_000);
    assertThat(withSql(FACE.repeat(50_000)).sql()).hasSize(100_000);
    assertDefinitionRefused(() -> withSql("x".repeat(100_001)), "sql");
    assertDefinitionRefused(() -> withSql(FACE.repeat(50_000) + "x"), "sql");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {" ", " \t\r\n\n", "SELECT '" + NUL + "'", "SELECT '" + LONE_SURROGATE + "'"})
  void blankSqlAndSqlThatTheStoreCannotKeepAreRefused(String sql) {
    assertDefinitionRefused(() -> withSql(sql), "sql");
  }

  // ---- 파라미터의 목록 ----

  @Test
  void aDefinitionHasAtMost100ParametersInTheirOrder() {
    List<SqlParameterDefinition> most =
        IntStream.range(0, 100).mapToObj(i -> scalar("p" + (99 - i))).toList();
    assertThat(withParameters(most).parameters()).isEqualTo(most);
    assertThat(withParameters(List.of()).parameters()).isEmpty();

    List<SqlParameterDefinition> tooMany = new ArrayList<>(most);
    tooMany.add(scalar("p100"));
    assertDefinitionRefused(() -> withParameters(tooMany), "parameters");
  }

  /** 세는 것과 차례는 SqlDefinitionInputTest 가 본다. 생성자도 보므로 다시 읽지 못할 정의는 만들 수 없다. */
  @Test
  void theRuleTextsHaveTogetherAtMost65536CodePoints() {
    List<SqlParameterDefinition> most =
        new ArrayList<>(
            IntStream.range(0, 16)
                .mapToObj(
                    i ->
                        new SqlParameterDefinition(
                            new ParameterName("p" + i),
                            STRING,
                            true,
                            false,
                            FACE.repeat(4_096),
                            null,
                            noRule(STRING)))
                .toList());
    assertThat(withParameters(most).parameters()).hasSize(16);

    most.add(withDefault(STRING, "a", noRule(STRING)));
    assertDefinitionRefused(() -> withParameters(most), "parameters");
  }

  @Test
  void repeatedParameterNamesAreRefusedAndAllNamed() {
    SqlDefinitionException refusal =
        refusal(
            () ->
                withParameters(
                    List.of(
                        scalar("b"),
                        scalar("a"),
                        scalar("c"),
                        scalar("a"),
                        scalar("b"),
                        scalar("a"))));

    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_DEFINITION);
    assertThat(refusal.field()).isEqualTo("parameters");
    assertThat(refusal.parameterNames())
        .containsExactly(new ParameterName("a"), new ParameterName("b"));
  }

  @Test
  void parameterNamesThatDifferOnlyInCaseAreTwoParameters() {
    assertThat(withParameters(List.of(scalar("id"), scalar("ID"), scalar("Id"))).parameters())
        .extracting(parameter -> parameter.name().value())
        .containsExactly("id", "ID", "Id");
  }

  @Test
  void theParametersAreCopied() {
    List<SqlParameterDefinition> given = new ArrayList<>(List.of(scalar("a")));
    SqlDefinitionContent content = withParameters(given);
    given.add(scalar("b"));

    assertThat(content.parameters()).hasSize(1).isUnmodifiable();
  }

  // ---- 기본값 ----

  @Test
  void aDefaultIsATextOfTheTypeThatSatisfiesTheRule() {
    ValidationRule upTo9 = new ValidationRule(INTEGER, null, null, null, null, "9", null);
    ValidationRule word = new ValidationRule(STRING, null, null, "[a-z]+", null, null, null);

    assertThat(withDefault(INTEGER, "9", upTo9).defaultValue()).isEqualTo("9");
    assertThat(withDefault(STRING, "ab", word).defaultValue()).isEqualTo("ab");
    assertThat(withDefault(STRING, "", noRule(STRING)).defaultValue()).isEmpty();
    // 형식에 맞지 않는 기본값
    assertParameterRefused(() -> withDefault(INTEGER, "x", noRule(INTEGER)), "p", "defaultValue");
    assertParameterRefused(() -> withDefault(INTEGER, "", noRule(INTEGER)), "p", "defaultValue");
    assertParameterRefused(
        () -> withDefault(DATE, "2026-02-29", noRule(DATE)), "p", "defaultValue");
    // 규칙에 맞지 않는 기본값
    assertParameterRefused(() -> withDefault(INTEGER, "10", upTo9), "p", "defaultValue");
    assertParameterRefused(() -> withDefault(STRING, "ab1", word), "p", "defaultValue");
  }

  @Test
  void aDefaultHasAtMost4096CodePoints() {
    assertThat(withDefault(STRING, FACE.repeat(4_096), noRule(STRING)).defaultValue())
        .isEqualTo(FACE.repeat(4_096));
    assertParameterRefused(
        () -> withDefault(STRING, "a".repeat(4_097), noRule(STRING)), "p", "defaultValue");
  }

  /** R4: 누락이면 필수인지보다 기본값을 먼저 본다. 그래서 둘을 함께 쓸 수 있다. */
  @Test
  void aRequiredParameterMayHaveADefault() {
    SqlParameterDefinition both =
        new SqlParameterDefinition(
            new ParameterName("p"), INTEGER, true, false, "1", null, noRule(INTEGER));

    assertThat(both.required()).isTrue();
    assertThat(both.defaultValue()).isEqualTo("1");
  }

  // ---- 목록 파라미터 (AR-19 Q3) ----

  @Test
  void aCollectionIsRequiredAndHasNoDefault() {
    assertThat(collection(true, null).multiple()).isTrue();
    assertParameterRefused(() -> collection(false, null), "ids", "required");
    assertParameterRefused(() -> collection(true, "1"), "ids", "defaultValue");
    assertParameterRefused(() -> collection(false, "1"), "ids", "required");
  }

  // ---- 검증 규칙의 형식 ----

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void theRuleHasTheDataTypeOfTheParameter(ParameterDataType type) {
    for (ParameterDataType ruleType : ParameterDataType.values()) {
      if (ruleType == type) {
        assertThat(withDefault(type, null, noRule(type)).validationRule().type()).isEqualTo(type);
      } else {
        assertParameterRefused(
            () -> withDefault(type, null, noRule(ruleType)), "p", "validationRule");
      }
    }
  }

  // ---- 저장된 정의와 버전 ----

  @Test
  void storedVersionsStartAt1() {
    SqlDefinitionContent content = withSql("SELECT 1");
    Instant time = Instant.parse("2026-12-25T00:00:00Z");
    SqlDefinitionId id = new SqlDefinitionId("d1");

    assertThat(new SqlDefinition(id, 1, content, time, time).content()).isSameAs(content);
    assertThat(new SqlDefinitionVersion(1, content, time).content()).isSameAs(content);
    assertThatThrownBy(() -> new SqlDefinition(id, 0, content, time, time))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(SqlDefinitionVersion.INVALID_VERSION);
    assertThatThrownBy(() -> new SqlDefinitionVersion(0, content, time))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(SqlDefinitionVersion.INVALID_VERSION);
  }

  @Test
  void missingObjectsAreProgrammingErrors() {
    SqlCode code = new SqlCode("orders");
    SqlDefinitionContent content = withSql("SELECT 1");
    Instant time = Instant.EPOCH;
    SqlDefinitionId id = new SqlDefinitionId("d1");
    ParameterName name = new ParameterName("p");
    List<Runnable> makers =
        List.of(
            () -> new SqlDefinitionContent(null, "n", null, CONNECTION, "x", true, List.of()),
            () -> new SqlDefinitionContent(code, "n", null, null, "x", true, List.of()),
            () -> new SqlDefinitionContent(code, "n", null, CONNECTION, "x", true, null),
            () -> new SqlParameterDefinition(null, DATE, true, false, null, null, noRule(DATE)),
            () -> new SqlParameterDefinition(name, null, true, false, null, null, noRule(DATE)),
            () -> new SqlParameterDefinition(name, DATE, true, false, null, null, null),
            () -> new SqlDefinition(null, 1, content, time, time),
            () -> new SqlDefinition(id, 1, null, time, time),
            () -> new SqlDefinition(id, 1, content, null, time),
            () -> new SqlDefinition(id, 1, content, time, null),
            () -> new SqlDefinitionVersion(1, null, time),
            () -> new SqlDefinitionVersion(1, content, null));
    for (Runnable maker : makers) {
      assertThat(catchThrowable(maker::run)).isExactlyInstanceOf(NullPointerException.class);
    }
  }
}
