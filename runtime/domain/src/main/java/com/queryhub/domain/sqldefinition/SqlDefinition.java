package com.queryhub.domain.sqldefinition;

import java.time.Instant;
import java.util.Objects;

/**
 * 저장된 SQL 정의의 지금 상태 (P2-06a). 내용은 마지막 버전의 것이다.
 *
 * @param id SQL 정의 ID
 * @param version 지금 버전. 1 부터 시작하고 저장할 때마다 1 씩 는다 (사람의 결정 R7). 낙관적 잠금에도 쓴다
 * @param content 내용
 * @param createdAt 만든 시각 (UTC)
 * @param updatedAt 마지막으로 저장한 시각 (UTC)
 */
public record SqlDefinition(
    SqlDefinitionId id,
    long version,
    SqlDefinitionContent content,
    Instant createdAt,
    Instant updatedAt) {

  /**
   * @throws NullPointerException 참조 필드가 null 이면
   * @throws IllegalArgumentException version 이 1 보다 작으면. 메시지에 값은 없다.
   */
  public SqlDefinition {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(content, "content");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(updatedAt, "updatedAt");
    SqlDefinitionVersion.requireVersion(version);
  }
}
