package com.queryhub.application.query;

import static com.queryhub.application.query.ParameterFixtures.assertRefused;
import static com.queryhub.application.query.ParameterFixtures.definition;
import static com.queryhub.application.query.ParameterFixtures.list;
import static com.queryhub.application.query.ParameterFixtures.number;
import static com.queryhub.application.query.ParameterFixtures.optional;
import static com.queryhub.application.query.ParameterFixtures.required;
import static com.queryhub.application.query.ParameterFixtures.sqlOf;
import static com.queryhub.application.query.ParameterFixtures.text;
import static com.queryhub.application.query.ParameterFixtures.withDefault;
import static com.queryhub.domain.connection.DatabaseType.MARIADB;
import static com.queryhub.domain.sqldefinition.ParameterDataType.BOOLEAN;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DECIMAL;
import static com.queryhub.domain.sqldefinition.ParameterDataType.STRING;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sqldefinition.ParameterDataType;
import com.queryhub.domain.sqldefinition.ParameterInput;
import com.queryhub.domain.sqldefinition.ParameterValueException.Reason;
import com.queryhub.domain.sqldefinition.ResolvedParameters;
import com.queryhub.domain.sqldefinition.SqlParameterDefinition;
import com.queryhub.domain.sqldefinition.ValidationRule;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * P2-07a AC10 (BACKLOG P206A-1): 한 호출의 글자는 131,072 자까지이고, 값을 읽거나 규칙에 대어 보기 전에 센다. 묶을 값의 수도 그렇다. 시간이
 * 아니라 읽은 횟수를 센다: {@link ParameterResolver#read} 가 글을 읽고 규칙에 대어 보는 유일한 곳이다.
 */
class ParameterValueLimitsTest {

  private static final int LIMIT = 131_072;

  /** UTF-16 으로 두 문자인 글자. 세는 단위가 코드 포인트임을 보인다. */
  private static final String WIDE = "😀";

  private final List<String> read = new ArrayList<>();

  private ResolvedParameters resolve(
      List<SqlParameterDefinition> definitions,
      NamedParameterSql sql,
      Map<String, ParameterInput> inputs) {
    read.clear();
    return ParameterResolver.resolve(
        MARIADB,
        definitions,
        sql,
        inputs,
        (definition, text) -> {
          read.add(definition.name().value());
          return ParameterResolver.read(definition, text);
        });
  }

  private static SqlParameterDefinition patterned(String name, boolean multiple) {
    ValidationRule rule = new ValidationRule(STRING, null, null, ".*", null, null, null);
    return definition(name, true, multiple, null, rule);
  }

  @Test
  void theLimitIsAcceptedAndOneMoreCharacterIsRefusedBeforeAnyRuleRuns() {
    List<SqlParameterDefinition> definitions = new ArrayList<>();
    Map<String, ParameterInput> inputs = new LinkedHashMap<>();
    for (int i = 0; i < 32; i++) {
      definitions.add(patterned("p" + i, false));
      inputs.put("p" + i, text(WIDE.repeat(4_096)));
    }
    definitions.add(patterned("last", false));
    NamedParameterSql sql = sqlOf(MARIADB, definitions);

    inputs.put("last", text(""));
    assertThat(resolve(definitions, sql, inputs).byName()).hasSize(33);
    assertThat(read).hasSize(33);

    inputs.put("last", text("a"));
    assertRefused(() -> resolve(definitions, sql, inputs), Reason.VALUES_TOO_LONG, null, 0);
    assertThat(read).isEmpty();
  }

  @Test
  void eachElementOfAListCountsOnce() {
    List<SqlParameterDefinition> definitions = List.of(patterned("p", true));
    // 같은 목록을 두 번 쓴다: 묶는 값은 두 배지만 글자는 한 번 센다.
    NamedParameterSql sql =
        NamedParameterSql.parse(MARIADB, "SELECT a FROM t WHERE b IN (:p) OR c IN (:p)");
    List<ParameterInput> elements = new ArrayList<>();
    for (int i = 0; i < 1_000; i++) {
      elements.add(text(WIDE.repeat(i < 72 ? 132 : 131)));
    }

    resolve(definitions, sql, Map.of("p", new ParameterInput.Many(elements)));
    assertThat(read).hasSize(1_000);

    elements.set(999, text("a".repeat(132)));
    assertRefused(
        () -> resolve(definitions, sql, Map.of("p", new ParameterInput.Many(elements))),
        Reason.VALUES_TOO_LONG,
        null,
        0);
    assertThat(read).isEmpty();
  }

  /** 수의 글도 센다. 참과 거짓, null, 기본값에는 받은 글자가 없다. */
  @Test
  void onlyTheCharactersThatWereGivenCount() {
    List<SqlParameterDefinition> definitions =
        List.of(
            list("s", STRING),
            optional("n", DECIMAL),
            required("b", BOOLEAN),
            optional("z", STRING),
            withDefault("d", STRING, "x".repeat(4_096)));
    NamedParameterSql sql = sqlOf(MARIADB, definitions);
    List<ParameterInput> elements = new ArrayList<>();
    for (int i = 0; i < 31; i++) {
      elements.add(text("a".repeat(4_096)));
    }
    elements.add(text("a".repeat(4_093)));
    Map<String, ParameterInput> inputs = new LinkedHashMap<>();
    inputs.put("s", new ParameterInput.Many(elements));
    inputs.put("b", new ParameterInput.Bool(false));
    inputs.put("z", new ParameterInput.Null());

    inputs.put("n", number("1.5"));
    resolve(definitions, sql, inputs);
    assertThat(read).hasSize(34);

    inputs.put("n", number("1.25"));
    assertRefused(() -> resolve(definitions, sql, inputs), Reason.VALUES_TOO_LONG, null, 0);
    assertThat(read).isEmpty();
  }

  /** 묶을 값이 너무 많으면 하나도 읽지 않는다: 목록 100 개의 원소 100,000 개도, 상한보다 하나 많은 것도. */
  @Test
  void tooManyBindsAreRefusedBeforeAnyRuleRuns() {
    List<SqlParameterDefinition> definitions = new ArrayList<>();
    Map<String, ParameterInput> inputs = new LinkedHashMap<>();
    for (int i = 0; i < 100; i++) {
      definitions.add(patterned("p" + i, true));
      inputs.put("p" + i, new ParameterInput.Many(Collections.nCopies(1_000, text("a"))));
    }
    assertRefused(
        () -> resolve(definitions, sqlOf(MARIADB, definitions), inputs),
        Reason.TOO_MANY_VALUES,
        null,
        0);
    assertThat(read).isEmpty();

    // 같은 목록을 쓴 자리마다 센다.
    List<SqlParameterDefinition> two = List.of(patterned("p0", true), patterned("q", false));
    Map<String, ParameterInput> given = Map.of("p0", inputs.get("p0"), "q", text("a"));
    String twice = "SELECT a FROM t WHERE b IN (:p0) OR c IN (:p0)";
    assertRefused(
        () -> resolve(two, NamedParameterSql.parse(MARIADB, twice + " OR d = :q"), given),
        Reason.TOO_MANY_VALUES,
        null,
        0);
    assertThat(read).isEmpty();
    List<SqlParameterDefinition> one = List.of(patterned("p0", true));
    resolve(one, NamedParameterSql.parse(MARIADB, twice), Map.of("p0", inputs.get("p0")));
    assertThat(read).hasSize(1_000);
  }

  /** 형식도 규칙도 맞지 않는 긴 글도 읽지 않는다. */
  @Test
  void aVeryLongTextIsNotRead() {
    for (ParameterDataType type : ParameterDataType.values()) {
      List<SqlParameterDefinition> definitions = List.of(required("p", type));
      for (int length : List.of(LIMIT + 1, 2 * LIMIT, 2 * LIMIT + 1, 5_000_000)) {
        assertRefused(
            () ->
                resolve(
                    definitions,
                    sqlOf(MARIADB, definitions),
                    Map.of("p", text("1".repeat(length)))),
            Reason.VALUES_TOO_LONG,
            null,
            0);
        assertThat(read).isEmpty();
      }
    }
    assertThat(ParameterResolver.MAX_INPUT_CHARACTERS).isEqualTo(LIMIT);
  }
}
