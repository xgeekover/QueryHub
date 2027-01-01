package com.queryhub.application.query;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.ParameterOccurrence;
import com.queryhub.domain.sqldefinition.DatabaseValueLimits;
import com.queryhub.domain.sqldefinition.ParameterDataType;
import com.queryhub.domain.sqldefinition.ParameterInput;
import com.queryhub.domain.sqldefinition.ParameterValueException;
import com.queryhub.domain.sqldefinition.ParameterValueException.Reason;
import com.queryhub.domain.sqldefinition.ResolvedParameter;
import com.queryhub.domain.sqldefinition.ResolvedParameters;
import com.queryhub.domain.sqldefinition.SqlParameterDefinition;
import com.queryhub.domain.sqldefinition.SqlParameterMatch;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * 조회를 부를 때 준 값을 파라미터 정의에 대어 보고 묶을 값으로 바꾼다 (P2-07a AC09–AC12, ADR-040, 사람의 결정 R3·R4·R5·Q3·Q5·Q8).
 * 연결을 열기 전에 쓰는 순수한 계산이다. 아직 부르는 유스케이스가 없다: 값을 묶는 것은 P2-07b 다.
 *
 * <p>아래의 순서로 보고 처음 만난 문제 하나만 {@link ParameterValueException} 으로 알린다.
 *
 * <ol>
 *   <li>정의에 없는 이름 (받은 맵의 순서). 오타 하나는 모르는 이름과 빠진 이름을 함께 만들므로 먼저 본다.
 *   <li>목록의 모양: 목록과 값 하나가 뒤바뀐 것, 빈 목록, {@value NamedParameterSql#MAX_COLLECTION_SIZE} 개보다 많은 원소, 목록
 *       안의 목록.
 *   <li>묶을 값의 수 (쓰인 자리마다 센다), {@value NamedParameterSql#MAX_BINDS_PER_CALL} 개. 목록의 크기만 있으면 셀 수 있으므로
 *       값을 읽기 전에 본다. 빠졌거나 null 인 목록은 하나로 세고, 그 까닭은 아래 다섯째에서 알린다.
 *   <li>받은 글과 수의 글자를 모두 합쳐 {@value #MAX_INPUT_CHARACTERS} 자 (코드 포인트). 값을 읽거나 규칙에 대어 보기 전에 센다: 규칙의
 *       일이 글자 수에 비례한다.
 *   <li>파라미터 하나하나, 정의의 순서대로: 빠진 값(기본값, 없으면 필수는 오류, 아니면 NULL), 명시적 null (필수면 오류, 아니면 NULL. 기본값은 쓰지
 *       않는다), null 원소, 데이터 형식, 검증 규칙, DB 의 한계 ({@link DatabaseValueLimits}).
 * </ol>
 *
 * <p>글은 모든 데이터 형식의 값이 될 수 있고, 수는 INTEGER, LONG, DECIMAL 의 값만, 참과 거짓은 BOOLEAN 의 값만 될 수 있다. 읽는 방법은
 * 언제나 {@link ParameterDataType#parse} 하나다. 그래서 INTEGER 의 {@code 1.0} 과 모든 수의 {@code 1e3} 은 거부한다.
 *
 * <p>예외에 값은 없다. 로그를 남기지 않는다.
 */
public final class ParameterResolver {

  /** 한 호출에 준 글과 수의 글자를 모두 합친 수의 상한 (코드 포인트). 목록의 원소는 하나씩 한 번 센다. */
  public static final int MAX_INPUT_CHARACTERS = 131_072;

  static final String DEFINITION_MISMATCH = "파라미터 정의와 SQL 이 서로 맞지 않는다. 저장할 때 맞았어야 한다.";
  static final String NAME_REQUIRED = "파라미터의 이름은 null 이 아니어야 한다.";
  static final String INPUT_REQUIRED = "값은 null 이 아니어야 한다. 명시적 null 은 ParameterInput.Null 이다.";

  private ParameterResolver() {}

  /**
   * @param database 조회할 연결의 DB 종류. SQL 을 읽은 종류와 같아야 한다
   * @param definitions 정의의 파라미터, 정의의 순서대로
   * @param sql 정의의 SQL
   * @param inputs 이름과 준 값. 빠진 값은 이름이 없는 것이다
   * @return 정의한 파라미터마다 값 하나. 그 {@link ResolvedParameters#collectionSizes()} 로 {@link
   *     NamedParameterSql#toJdbc(Map)} 가 언제나 된다
   * @throws ParameterValueException 값을 쓸 수 없으면. 오류 코드는 {@code INVALID_PARAMETER} 다
   * @throws IllegalStateException 정의, SQL, DB 종류가 서로 맞지 않으면. 저장할 때 견준 것이므로 부른 쪽의 잘못이다 (메시지는 고정)
   * @throws NullPointerException 인자나, inputs 의 이름과 값, 목록의 원소가 Java 의 null 이면 (메시지는 고정)
   */
  public static ResolvedParameters resolve(
      DatabaseType database,
      List<SqlParameterDefinition> definitions,
      NamedParameterSql sql,
      Map<String, ParameterInput> inputs) {
    return resolve(database, definitions, sql, inputs, ParameterResolver::read);
  }

  /**
   * @param reader 받은 글 하나를 읽고 규칙에 대어 보는 일 ({@link #read}). 시험이 부른 횟수를 센다
   */
  static ResolvedParameters resolve(
      DatabaseType database,
      List<SqlParameterDefinition> definitions,
      NamedParameterSql sql,
      Map<String, ParameterInput> inputs,
      BiFunction<SqlParameterDefinition, String, Object> reader) {
    Objects.requireNonNull(database, "database");
    Objects.requireNonNull(definitions, "definitions");
    Objects.requireNonNull(sql, "sql");
    Objects.requireNonNull(inputs, "inputs");
    requireMatch(database, definitions, sql);
    Map<ParameterName, ParameterInput> given = known(definitions, inputs);
    for (SqlParameterDefinition definition : definitions) {
      given.computeIfPresent(definition.name(), (name, input) -> shaped(definition, input));
    }
    requireWithinBindLimit(sql, given);
    requireWithinCharacterLimit(definitions, given);
    Map<ParameterName, ResolvedParameter> resolved = new LinkedHashMap<>();
    for (SqlParameterDefinition definition : definitions) {
      resolved.put(
          definition.name(),
          resolveOne(database, definition, given.get(definition.name()), reader));
    }
    return new ResolvedParameters(resolved);
  }

  private static void requireMatch(
      DatabaseType database, List<SqlParameterDefinition> definitions, NamedParameterSql sql) {
    SqlParameterMatch match = SqlParameterMatch.of(sql, definitions);
    long names = definitions.stream().map(SqlParameterDefinition::name).distinct().count();
    if (sql.databaseType() != database
        || names != definitions.size()
        || !match.missing().isEmpty()
        || !match.unused().isEmpty()
        || !match.misplacedCollections().isEmpty()
        || match.tooManyBinds()) {
      throw new IllegalStateException(DEFINITION_MISMATCH);
    }
  }

  /** 받은 맵을 한 번만 읽어 베낀다. 모르는 이름에서 멈추므로 아는 이름의 수보다 많이 읽지 않는다. */
  private static Map<ParameterName, ParameterInput> known(
      List<SqlParameterDefinition> definitions, Map<String, ParameterInput> inputs) {
    Map<String, ParameterName> names = new HashMap<>();
    definitions.forEach(definition -> names.put(definition.name().value(), definition.name()));
    Map<ParameterName, ParameterInput> given = new HashMap<>();
    for (Map.Entry<String, ParameterInput> entry : inputs.entrySet()) {
      String text = Objects.requireNonNull(entry.getKey(), NAME_REQUIRED);
      ParameterName name = names.get(text);
      if (name == null) {
        throw ParameterValueException.unknownParameter(text);
      }
      given.put(name, Objects.requireNonNull(entry.getValue(), INPUT_REQUIRED));
    }
    return given;
  }

  /**
   * 목록과 값 하나가 정의와 맞는지 본다. 목록은 상한보다 하나 많은 원소까지만 읽어 베끼고, 그 뒤로는 사본만 본다. 명시적 null 은 목록 파라미터의 것도 여기서
   * 지나간다.
   */
  private static ParameterInput shaped(SqlParameterDefinition definition, ParameterInput input) {
    ParameterName name = definition.name();
    if (!(input instanceof ParameterInput.Many many)) {
      if (definition.multiple() && !(input instanceof ParameterInput.Null)) {
        throw ParameterValueException.of(Reason.LIST_EXPECTED, name);
      }
      return input;
    }
    if (!definition.multiple()) {
      throw ParameterValueException.of(Reason.SINGLE_VALUE_EXPECTED, name);
    }
    List<ParameterInput> elements =
        many.elements().stream().limit(NamedParameterSql.MAX_COLLECTION_SIZE + 1L).toList();
    if (elements.isEmpty()) {
      throw ParameterValueException.of(Reason.EMPTY_LIST, name);
    }
    if (elements.size() > NamedParameterSql.MAX_COLLECTION_SIZE) {
      throw ParameterValueException.of(Reason.TOO_MANY_ELEMENTS, name);
    }
    for (int i = 0; i < elements.size(); i++) {
      if (Objects.requireNonNull(elements.get(i), INPUT_REQUIRED) instanceof ParameterInput.Many) {
        throw ParameterValueException.of(Reason.SINGLE_VALUE_EXPECTED, name).atElement(i + 1);
      }
    }
    return new ParameterInput.Many(elements);
  }

  /** 목록의 크기와 이름이 쓰인 자리만 본다. 값은 읽지 않는다. 받은 목록이 아니면 모두 하나로 센다. */
  private static void requireWithinBindLimit(
      NamedParameterSql sql, Map<ParameterName, ParameterInput> given) {
    long binds = 0;
    for (ParameterOccurrence occurrence : sql.occurrences()) {
      binds +=
          given.get(occurrence.name()) instanceof ParameterInput.Many many
              ? many.elements().size()
              : 1;
    }
    if (binds > NamedParameterSql.MAX_BINDS_PER_CALL) {
      throw ParameterValueException.ofCall(Reason.TOO_MANY_VALUES);
    }
  }

  /** 남은 글자 수의 두 배보다 긴 글은 세지 않고 거부한다 (코드 포인트 하나는 많아야 UTF-16 문자 둘이다). 그래서 세는 일도 상한 안에서 끝난다. */
  private static void requireWithinCharacterLimit(
      List<SqlParameterDefinition> definitions, Map<ParameterName, ParameterInput> given) {
    int left = MAX_INPUT_CHARACTERS;
    for (SqlParameterDefinition definition : definitions) {
      ParameterInput input = given.get(definition.name());
      List<ParameterInput> values =
          input == null
              ? List.of()
              : input instanceof ParameterInput.Many many ? many.elements() : List.of(input);
      for (ParameterInput value : values) {
        String text = characters(value);
        left = text.length() > 2 * left ? -1 : left - text.codePointCount(0, text.length());
        if (left < 0) {
          throw ParameterValueException.ofCall(Reason.VALUES_TOO_LONG);
        }
      }
    }
  }

  /** 받은 글자. 참과 거짓, null 에는 받은 글자가 없다. */
  private static String characters(ParameterInput input) {
    if (input instanceof ParameterInput.Text text) {
      return text.text();
    }
    return input instanceof ParameterInput.Number number ? number.literal() : "";
  }

  /**
   * @param input 받은 값. 빠졌으면 null
   */
  private static ResolvedParameter resolveOne(
      DatabaseType database,
      SqlParameterDefinition definition,
      ParameterInput input,
      BiFunction<SqlParameterDefinition, String, Object> reader) {
    ParameterDataType type = definition.dataType();
    if (input == null && definition.defaultValue() != null) {
      // 규칙은 정의를 만들 때 이미 대어 보았다.
      Object value = type.parse(definition.defaultValue()).orElseThrow();
      return new ResolvedParameter.Single(type, fitted(database, definition, value));
    }
    if (input == null || input instanceof ParameterInput.Null) {
      if (definition.required()) {
        throw ParameterValueException.of(
            input == null ? Reason.REQUIRED : Reason.NULL_NOT_ALLOWED, definition.name());
      }
      if (!DatabaseValueLimits.hasType(database, type)) {
        throw ParameterValueException.of(Reason.NOT_SUPPORTED_BY_DATABASE, definition.name());
      }
      return new ResolvedParameter.Null(type);
    }
    if (!(input instanceof ParameterInput.Many many)) {
      return new ResolvedParameter.Single(type, valueOf(database, definition, input, reader));
    }
    List<Object> values = new ArrayList<>(many.elements().size());
    for (ParameterInput element : many.elements()) {
      try {
        if (element instanceof ParameterInput.Null) {
          throw ParameterValueException.of(Reason.NULL_ELEMENT, definition.name());
        }
        values.add(valueOf(database, definition, element, reader));
      } catch (ParameterValueException failure) {
        throw failure.atElement(values.size() + 1);
      }
    }
    return new ResolvedParameter.Many(type, values);
  }

  /** 값 하나(목록이면 원소 하나)를 읽고, 규칙과 DB 의 한계에 대어 본다. */
  private static Object valueOf(
      DatabaseType database,
      SqlParameterDefinition definition,
      ParameterInput input,
      BiFunction<SqlParameterDefinition, String, Object> reader) {
    String text = textFor(definition.dataType(), input);
    if (text == null) {
      throw ParameterValueException.of(Reason.WRONG_TYPE, definition.name());
    }
    return fitted(database, definition, reader.apply(definition, text));
  }

  /** 데이터 형식이 이 모양의 값을 받으면 읽을 글, 아니면 null. */
  private static String textFor(ParameterDataType type, ParameterInput input) {
    if (input instanceof ParameterInput.Text text) {
      return text.text();
    }
    if (input instanceof ParameterInput.Number number) {
      return switch (type) {
        case INTEGER, LONG, DECIMAL -> number.literal();
        case STRING, BOOLEAN, DATE, TIME, DATETIME, TIMESTAMP -> null;
      };
    }
    return input instanceof ParameterInput.Bool bool && type == ParameterDataType.BOOLEAN
        ? Boolean.toString(bool.value())
        : null;
  }

  /** 글을 데이터 형식으로 읽고 검증 규칙에 대어 본다. */
  static Object read(SqlParameterDefinition definition, String text) {
    Object value =
        definition
            .dataType()
            .parse(text)
            .orElseThrow(() -> ParameterValueException.of(Reason.WRONG_TYPE, definition.name()));
    definition
        .validationRule()
        .check(text)
        .ifPresent(
            failure -> {
              throw ParameterValueException.ruleBroken(definition.name(), failure);
            });
    return value;
  }

  private static Object fitted(
      DatabaseType database, SqlParameterDefinition definition, Object value) {
    return DatabaseValueLimits.fit(database, definition.dataType(), value)
        .orElseThrow(
            () -> ParameterValueException.of(Reason.NOT_SUPPORTED_BY_DATABASE, definition.name()));
  }
}
