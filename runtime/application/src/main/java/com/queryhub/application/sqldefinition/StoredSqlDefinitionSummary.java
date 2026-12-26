package com.queryhub.application.sqldefinition;

import java.time.Instant;

/**
 * 목록의 한 줄: 저장된 버전 하나에서 SQL 과 파라미터를 뺀 것 (P2-06b). 정의의 목록과 한 정의의 버전 목록이 함께 쓴다.
 *
 * <p>값은 저장된 그대로다. 읽지 못한 값은 null 이고, 정의가 가리키는 버전의 행이 없으면 ID 와 버전 말고는 모두 null 이다. 유스케이스({@link
 * SqlDefinitionCatalog#list})는 규칙을 어긴 줄도 그렇게 만들어 돌려준다.
 *
 * @param definitionId 정의의 ID
 * @param version 버전
 * @param code 코드
 * @param name 이름
 * @param description 설명. 없어도 null 이다
 * @param connectionId 연결의 ID
 * @param enabled 켜져 있는지
 * @param savedAt 이 버전을 저장한 시각
 */
public record StoredSqlDefinitionSummary(
    String definitionId,
    long version,
    String code,
    String name,
    String description,
    String connectionId,
    Boolean enabled,
    Instant savedAt) {

  /** 사용자가 쓴 글은 보이지 않는다. */
  @Override
  public String toString() {
    return "StoredSqlDefinitionSummary[definitionId=" + definitionId + ", version=" + version + "]";
  }
}
