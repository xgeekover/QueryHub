package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.ParameterOccurrence;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * SQL 의 파라미터와 파라미터 정의를 견준 결과 (명세 7절 「파라미터 정의와 SQL 내 실제 변수의 일치 여부를 저장 전 검증」, 사람의 결정 R3, P2-06a
 * AC09). 어긋난 것을 처음 하나가 아니라 모두 담는다.
 *
 * @param missing SQL 에 있지만 정의가 없는 이름, SQL 에 처음 나온 순서대로
 * @param unused 정의는 있지만 SQL 에 없는 이름, 정의의 순서대로
 * @param misplacedCollections {@code IN (...)} 이나 {@code NOT IN (...)} 의 유일한 항목이 아닌 자리에 한 번이라도 쓰인
 *     목록 파라미터, SQL 에서 처음 어긋난 순서대로
 * @param tooManyBinds 목록마다 원소가 하나뿐이어도 묶을 값이 {@value NamedParameterSql#MAX_BINDS_PER_CALL} 개를 넘어 실행할
 *     수 없는 SQL 인지
 */
public record SqlParameterMatch(
    List<ParameterName> missing,
    List<ParameterName> unused,
    List<ParameterName> misplacedCollections,
    boolean tooManyBinds) {

  static final String HAS_FINDINGS = "발견 사항이 있는 SQL 은 파라미터 정의와 견주지 않는다.";

  public SqlParameterMatch {
    missing = List.copyOf(missing);
    unused = List.copyOf(unused);
    misplacedCollections = List.copyOf(misplacedCollections);
  }

  /**
   * 견준다. 부르는 쪽이 SQL 검사기로 먼저 거부해야 한다: 발견 사항이 있는 SQL 은 렉서가 파라미터를 빠뜨렸을 수 있어서 어긋난 이름을 믿을 수 없다.
   *
   * @param parameters 이름이 서로 다른 정의 ({@link SqlDefinitionContent#parameters()})
   * @throws IllegalStateException SQL 에 발견 사항이 있으면 ({@link NamedParameterSql#toJdbc()} 와 같다). 메시지는
   *     고정이고 SQL 을 담지 않는다
   */
  public static SqlParameterMatch of(
      NamedParameterSql sql, List<SqlParameterDefinition> parameters) {
    if (sql.hasFindings()) {
      throw new IllegalStateException(HAS_FINDINGS);
    }
    Set<ParameterName> unused = new LinkedHashSet<>();
    Set<ParameterName> collections = new LinkedHashSet<>();
    for (SqlParameterDefinition parameter : parameters) {
      unused.add(parameter.name());
      if (parameter.multiple()) {
        collections.add(parameter.name());
      }
    }
    List<ParameterName> missing = new ArrayList<>();
    for (ParameterName name : sql.parameterNames()) {
      if (!unused.remove(name)) {
        missing.add(name);
      }
    }
    Set<ParameterName> misplaced = new LinkedHashSet<>();
    for (ParameterOccurrence occurrence : sql.occurrences()) {
      if (!occurrence.soleInListItem() && collections.contains(occurrence.name())) {
        misplaced.add(occurrence.name());
      }
    }
    // 쓰인 자리마다 값을 적어도 하나 묶는다.
    boolean tooManyBinds = sql.occurrences().size() > NamedParameterSql.MAX_BINDS_PER_CALL;
    return new SqlParameterMatch(
        missing, List.copyOf(unused), List.copyOf(misplaced), tooManyBinds);
  }

  /**
   * 어긋난 것이 하나라도 있으면 거부한다.
   *
   * @throws SqlDefinitionException 어긋난 것이 있으면 (필드 {@code parameters}). 이 결과가 {@link
   *     SqlDefinitionException#mismatch()} 다
   */
  public void requireMatch() {
    if (!missing.isEmpty()
        || !unused.isEmpty()
        || !misplacedCollections.isEmpty()
        || tooManyBinds) {
      throw new SqlDefinitionException(
          SqlDefinitionException.Kind.PARAMETER_MISMATCH, "parameters", List.of(), this);
    }
  }

  /** 이름은 개수만 보인다. */
  @Override
  public String toString() {
    return "SqlParameterMatch[missingCount="
        + missing.size()
        + ", unusedCount="
        + unused.size()
        + ", misplacedCollectionCount="
        + misplacedCollections.size()
        + ", tooManyBinds="
        + tooManyBinds
        + "]";
  }
}
