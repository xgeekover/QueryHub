package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 한 호출의 검사를 마친 값 모두 (P2-07a AC09, ADR-040): 정의한 파라미터마다 하나씩, 정의의 순서대로. 바꿀 수 없는 값이다. toString 은 수만
 * 보인다.
 *
 * @param byName 이름과 값
 */
public record ResolvedParameters(Map<ParameterName, ResolvedParameter> byName) {

  /**
   * @throws NullPointerException byName 이나 그 이름, 값이 null 이면
   */
  public ResolvedParameters {
    // Map.copyOf 는 순서를 지키지 않는다. null 만 그것으로 본다.
    Map.copyOf(byName);
    byName = Collections.unmodifiableMap(new LinkedHashMap<>(byName));
  }

  /** 목록 파라미터의 이름과 원소의 수. {@link NamedParameterSql#toJdbc(Map)} 에 준다. */
  public Map<String, Integer> collectionSizes() {
    Map<String, Integer> sizes = new LinkedHashMap<>();
    byName.forEach(
        (name, parameter) -> {
          if (parameter instanceof ResolvedParameter.Many many) {
            sizes.put(name.value(), many.values().size());
          }
        });
    return Collections.unmodifiableMap(sizes);
  }

  @Override
  public String toString() {
    return "ResolvedParameters[count=" + byName.size() + "]";
  }
}
