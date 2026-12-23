package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.sql.SelectShapeRules.TextRule;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.sf.jsqlparser.expression.Expression;
import org.junit.jupiter.api.Test;

/**
 * review A R8: 순회가 아는 노드({@link SelectShapeRules#KNOWN_NODES})의 글 필드는 모두 세 목록 가운데 하나에 있다.
 * JSqlParser 를 올려 새 글 필드가 생기면 이 시험이 실패한다 (그 필드는 운영에서도 값이 있으면 거부된다).
 */
class SelectShapeRulesTextFieldAuditTest {

  /** KNOWN_NODES 의 클래스와 그 JSqlParser 상위 클래스가 선언한, 순회가 읽는 글 필드 (키 → 필드). */
  private static Map<String, Field> textFields() {
    Map<String, Field> fields = new HashMap<>();
    for (Class<?> known : SelectShapeRules.KNOWN_NODES) {
      for (Class<?> c = known;
          c != null && c.getName().startsWith("net.sf.jsqlparser.");
          c = c.getSuperclass()) {
        for (Field field : c.getDeclaredFields()) {
          int modifiers = field.getModifiers();
          if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)) {
            continue;
          }
          if (SelectShapeRules.canHoldText(field)) {
            fields.put(SelectShapeRules.textFieldKey(field), field);
          }
        }
      }
    }
    return fields;
  }

  private static Set<String> listed() {
    Set<String> listed = new HashSet<>();
    listed.addAll(SelectShapeRules.ALLOWED_TEXT_FIELDS.keySet());
    listed.addAll(SelectShapeRules.NO_CALL_TEXT_FIELDS.keySet());
    listed.addAll(SelectShapeRules.REJECTED_TEXT_FIELDS.keySet());
    return listed;
  }

  @Test
  void everyTextFieldOfAKnownNodeIsInExactlyOneList() {
    Map<String, Field> fields = textFields();
    assertThat(fields).as("the audit finds the raw-text fields").isNotEmpty();
    List<String> unlisted = new ArrayList<>(new TreeSet<>(fields.keySet()));
    unlisted.removeAll(listed());
    assertThat(unlisted)
        .as("text fields in neither list (decide: allow with a reason, or reject)")
        .isEmpty();

    Map<String, Integer> count = new HashMap<>();
    for (Map<String, String> list :
        List.of(
            SelectShapeRules.ALLOWED_TEXT_FIELDS,
            SelectShapeRules.NO_CALL_TEXT_FIELDS,
            SelectShapeRules.REJECTED_TEXT_FIELDS)) {
      list.keySet().forEach(key -> count.merge(key, 1, Integer::sum));
    }
    assertThat(count)
        .as("a key in more than one list")
        .allSatisfy((key, n) -> assertThat(n).isOne());
  }

  @Test
  void everyListedKeyNamesARealTextFieldAndHasAReason() {
    Set<String> real = textFields().keySet();
    assertThat(real).as("stale list entries").containsAll(listed());
    for (Map<String, String> list :
        List.of(
            SelectShapeRules.ALLOWED_TEXT_FIELDS,
            SelectShapeRules.NO_CALL_TEXT_FIELDS,
            SelectShapeRules.REJECTED_TEXT_FIELDS)) {
      assertThat(list.values()).allSatisfy(reason -> assertThat(reason).isNotBlank());
    }
  }

  @Test
  void theRawTimeTravelFieldsAreRejected() {
    assertThat(SelectShapeRules.REJECTED_TEXT_FIELDS)
        .containsKeys("Table.timeTravelStr", "Table.timeTravelStrAfterAlias");
    assertThat(SelectShapeRules.NO_CALL_TEXT_FIELDS).containsKey("ColDataType.argumentsStringList");
  }

  /** 키는 클래스의 단순 이름을 쓰므로, 순회가 아는 클래스 사이에 같은 단순 이름이 없어야 한다. */
  @Test
  void simpleClassNamesAreUniqueSoKeysAreUnambiguous() {
    Map<String, Set<String>> byName = new HashMap<>();
    for (Class<?> known : SelectShapeRules.KNOWN_NODES) {
      for (Class<?> c = known;
          c != null && c.getName().startsWith("net.sf.jsqlparser.");
          c = c.getSuperclass()) {
        byName.computeIfAbsent(c.getSimpleName(), k -> new TreeSet<>()).add(c.getName());
      }
    }
    assertThat(byName).allSatisfy((name, classes) -> assertThat(classes).as(name).hasSize(1));
  }

  /** 목록에 없는 글 필드: 값이 있으면 거부, 없으면 통과 (닫힌 쪽으로 실패). */
  @SuppressWarnings("unused")
  private static final class NewParserNode {
    String rawText;
    List<String> rawParts;
    Expression expression;
    char[] chars;
    Object anything;
    int count;
  }

  @Test
  void aTextFieldInNoListIsUnknownAndRejectedWhenPresent() throws NoSuchFieldException {
    Field raw = NewParserNode.class.getDeclaredField("rawText");
    assertThat(SelectShapeRules.textRule(raw)).isEqualTo(TextRule.UNKNOWN);
    assertThat(SelectShapeRules.textAllowed(TextRule.UNKNOWN, null)).isTrue();
    assertThat(SelectShapeRules.textAllowed(TextRule.UNKNOWN, List.of())).isTrue();
    assertThat(SelectShapeRules.textAllowed(TextRule.UNKNOWN, "x")).isFalse();
    assertThat(SelectShapeRules.textAllowed(TextRule.UNKNOWN, "")).isFalse();
    assertThat(SelectShapeRules.textAllowed(TextRule.UNKNOWN, List.of("x"))).isFalse();
  }

  @Test
  void eachRuleDecidesOnTheValue() {
    assertThat(SelectShapeRules.textAllowed(TextRule.ALLOWED, "anything")).isTrue();
    assertThat(SelectShapeRules.textAllowed(TextRule.REJECTED, null)).isTrue();
    assertThat(SelectShapeRules.textAllowed(TextRule.REJECTED, " FOR SYSTEM_TIME AS OF '0'"))
        .isFalse();
    assertThat(SelectShapeRules.textAllowed(TextRule.NO_CALL, List.of("10 CHAR"))).isTrue();
    assertThat(SelectShapeRules.textAllowed(TextRule.NO_CALL, "TRUNCATE '0' WITH COUNT")).isTrue();
    assertThat(SelectShapeRules.textAllowed(TextRule.NO_CALL, List.of("pg_sleep (1)"))).isFalse();
    assertThat(SelectShapeRules.textAllowed(TextRule.NO_CALL, "x)")).isFalse();
  }

  @Test
  void textCapableFieldsAreFoundByType() throws NoSuchFieldException {
    assertThat(SelectShapeRules.canHoldText(NewParserNode.class.getDeclaredField("rawText")))
        .isTrue();
    assertThat(SelectShapeRules.canHoldText(NewParserNode.class.getDeclaredField("rawParts")))
        .isTrue();
    assertThat(SelectShapeRules.canHoldText(NewParserNode.class.getDeclaredField("chars")))
        .isTrue();
    assertThat(SelectShapeRules.canHoldText(NewParserNode.class.getDeclaredField("anything")))
        .isTrue();
    assertThat(SelectShapeRules.canHoldText(NewParserNode.class.getDeclaredField("expression")))
        .isFalse();
    assertThat(SelectShapeRules.canHoldText(NewParserNode.class.getDeclaredField("count")))
        .isFalse();
  }
}
