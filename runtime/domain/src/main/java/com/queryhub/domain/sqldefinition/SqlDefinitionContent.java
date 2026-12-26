package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionName;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.sql.ParameterName;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * SQL 정의의 내용 (사람의 결정 R8, P2-06a AC08). 만들거나 고칠 때 저장하는 내용이고, 저장된 버전 하나의 내용이다. 저장된 버전은 바뀌지 않는다.
 *
 * <p>혼자서 볼 수 있는 규칙만 본다. SQL 이 SELECT 하나인지는 검사기(application 의 {@code SqlInspector})가, SQL 의 파라미터와
 * 정의가 맞는지는 {@link SqlParameterMatch} 가 본다. 둘 다 연결의 DB 종류를 알아야 한다.
 *
 * <ul>
 *   <li>이름의 글자 수(1–100)와 설명의 글자 수({@value #MAX_DESCRIPTION_LENGTH} 까지)는 코드 포인트로 센다.
 *   <li>SQL 의 길이(1–{@value #MAX_SQL_LENGTH})만 UTF-16 문자로 센다. 검사기의 상한({@code
 *       SqlInspector.MAX_SQL_LENGTH})이 같은 단위의 같은 수이고 렉서의 위치도 UTF-16 인덱스라서, 여기서 받은 SQL 을 검사기가 길이로
 *       거부하는 일이 없다. 코드 포인트의 수는 언제나 이보다 크지 않다.
 *   <li>SQL 은 받은 글 그대로 둔다. 공백과 줄 바꿈만 있는 글은 거부한다.
 *   <li>SQL 과 설명에 NUL 이나 짝이 맞지 않는 서로게이트가 있으면 거부한다. 저장소가 받은 글 그대로 담지 못한다 ({@link ParameterDataType}
 *       의 STRING 과 같은 까닭).
 *   <li>파라미터는 {@value #MAX_PARAMETERS} 개까지이고 순서가 보이는 순서다. 같은 이름은 둘 쓸 수 없고, 대소문자만 다른 이름은 다른 파라미터다.
 *   <li>모든 파라미터의 기본값, 패턴, 경계, 허용 값은 합쳐서 {@value #MAX_RULE_TEXT_LENGTH} 자까지다 (코드 포인트, P2-06b). 정의를
 *       읽을 때마다 규칙을 다시 만들기 때문이다. 이름, 설명, SQL 은 세지 않는다. 규칙을 만들기 전에 보는 것은 {@link SqlDefinitionInput}
 *       이고, 여기서도 보므로 다시 읽지 못할 정의는 만들 수 없다.
 * </ul>
 *
 * @param code 코드. 대소문자를 가리지 않고 유일한지는 저장소가 본다
 * @param name 이름. {@link ConnectionName} 의 규칙을 그대로 쓰고 NFC 로 정규화한다. 유일하지 않아도 된다
 * @param description 설명, 없으면 null
 * @param connectionId SQL 을 실행할 연결
 * @param sql SQL 원문
 * @param enabled 켜져 있는지
 * @param parameters 파라미터 정의, 보이는 순서대로
 */
public record SqlDefinitionContent(
    SqlCode code,
    String name,
    String description,
    ConnectionId connectionId,
    String sql,
    boolean enabled,
    List<SqlParameterDefinition> parameters) {

  /** 설명의 글자 수의 상한 (코드 포인트). 파라미터의 설명도 같다. */
  public static final int MAX_DESCRIPTION_LENGTH = 1_000;

  /** SQL 의 길이의 상한 (UTF-16 문자). */
  public static final int MAX_SQL_LENGTH = 100_000;

  /** 파라미터의 수의 상한. */
  public static final int MAX_PARAMETERS = 100;

  /** 모든 파라미터의 기본값, 패턴, 경계(min, max), 허용 값을 합친 글자 수의 상한 (코드 포인트). */
  public static final int MAX_RULE_TEXT_LENGTH = 65_536;

  /**
   * @throws NullPointerException code, connectionId, parameters 나 그 원소가 null 이면
   * @throws SqlDefinitionException 규칙에 맞지 않으면 (필드 {@code name}, {@code description}, {@code sql},
   *     {@code parameters}. 이 순서로 보고 처음 것만)
   */
  public SqlDefinitionContent {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(connectionId, "connectionId");
    parameters = List.copyOf(parameters);
    name = normalizedName(name);
    requireDescription(description);
    if (sql == null || sql.length() > MAX_SQL_LENGTH || sql.isBlank() || !isStorable(sql)) {
      throw SqlDefinitionException.definition("sql");
    }
    requireWithinLimits(
        parameters.size(), parameters.stream().flatMap(SqlParameterDefinition::ruleTexts));
    requireDistinctNames(parameters);
  }

  /** 글은 길이와 개수만 보인다. */
  @Override
  public String toString() {
    return "SqlDefinitionContent[connectionId="
        + connectionId
        + ", sqlLength="
        + sql.length()
        + ", enabled="
        + enabled
        + ", parameterCount="
        + parameters.size()
        + "]";
  }

  /**
   * 파라미터의 수를 보고, 그다음 규칙의 글의 합을 본다. 남은 글자 수의 두 배보다 긴 글은 세지 않고 거부한다 (코드 포인트 하나는 많아야 UTF-16 문자 둘이다).
   * 그래서 아무리 긴 글이 와도 세는 일은 상한 안에서 끝나고 합이 넘치지 않는다.
   *
   * @param ruleTexts {@link SqlParameterDefinition#ruleTexts} 의 글
   * @throws SqlDefinitionException 상한을 넘으면 (필드 {@code parameters})
   */
  static void requireWithinLimits(int parameterCount, Stream<String> ruleTexts) {
    if (parameterCount > MAX_PARAMETERS) {
      throw SqlDefinitionException.definition("parameters");
    }
    int left = MAX_RULE_TEXT_LENGTH;
    for (String text : ruleTexts.toList()) {
      left = text.length() > 2 * left ? -1 : left - text.codePointCount(0, text.length());
      if (left < 0) {
        throw SqlDefinitionException.definition("parameters");
      }
    }
  }

  /**
   * @throws SqlDefinitionException 설명으로 쓸 수 없는 글이면 (필드 {@code description})
   */
  static void requireDescription(String text) {
    if (!isDescription(text)) {
      throw SqlDefinitionException.definition("description");
    }
  }

  /** 설명으로 쓸 수 있는 글이거나 null 이면 true. */
  static boolean isDescription(String text) {
    return text == null
        || (text.codePointCount(0, text.length()) <= MAX_DESCRIPTION_LENGTH && isStorable(text));
  }

  /** 저장소가 그대로 담는 글이면 true: STRING 값이 될 수 있는 글과 같다. */
  private static boolean isStorable(String text) {
    return ParameterDataType.STRING.accepts(text);
  }

  /**
   * @return NFC 로 정규화한 이름
   * @throws SqlDefinitionException 이름으로 쓸 수 없는 글이면 (필드 {@code name})
   */
  static String normalizedName(String name) {
    try {
      return new ConnectionName(name).value();
    } catch (InvalidConnectionSettingsException invalid) {
      throw SqlDefinitionException.definition("name");
    }
  }

  private static void requireDistinctNames(List<SqlParameterDefinition> parameters) {
    Set<ParameterName> seen = new HashSet<>();
    List<ParameterName> repeated =
        parameters.stream()
            .map(SqlParameterDefinition::name)
            .filter(name -> !seen.add(name))
            .distinct()
            .toList();
    if (!repeated.isEmpty()) {
      throw SqlDefinitionException.repeatedParameters(repeated);
    }
  }
}
