package com.queryhub.application.sqldefinition;

import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 저장소({@link SqlDefinitionRepository})에서 읽은 SQL 정의의 버전 하나 (P2-06b).
 *
 * <p>값은 저장된 그대로다. 규칙은 {@link SqlDefinitionInput#toContent()} 가 본다. 이 형식에 담을 수 없는 것만 저장소가 {@link
 * #unreadable} 에 적는다. 하나라도 있으면 values 는 저장된 정의가 아니므로 쓰지 않는다.
 *
 * <p>toString 에는 사용자가 쓴 글이 없다.
 *
 * @param id 정의의 ID
 * @param version 버전
 * @param values 저장된 내용. 읽지 못한 검증 규칙은 null 이다
 * @param createdAt 정의를 만든 시각. 읽지 못했으면 null
 * @param savedAt 이 버전을 저장한 시각. 읽지 못했으면 null
 * @param unreadable 읽지 못한 값
 */
public record StoredSqlDefinitionRow(
    SqlDefinitionId id,
    long version,
    SqlDefinitionInput values,
    Instant createdAt,
    Instant savedAt,
    List<Unreadable> unreadable) {

  public StoredSqlDefinitionRow {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(values, "values");
    unreadable = List.copyOf(unreadable);
  }

  /**
   * 읽지 못한 값 하나의 자리.
   *
   * @param field 필드의 이름. 저장소가 상수로 적는다
   * @param parameterPosition 파라미터의 값이면 그 자리(1 부터), 아니면 0
   */
  public record Unreadable(String field, int parameterPosition) {}
}
