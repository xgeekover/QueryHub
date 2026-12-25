package com.queryhub.domain.sqldefinition;

import java.time.Instant;
import java.util.Objects;

/**
 * SQL 정의를 한 번 저장한 것의 스냅샷 (사람의 결정 R7, P2-06a). 저장한 뒤에 바뀌지 않는다.
 *
 * @param version 버전. 1 부터 시작한다
 * @param content 그때 저장한 내용
 * @param savedAt 저장한 시각 (UTC)
 */
public record SqlDefinitionVersion(long version, SqlDefinitionContent content, Instant savedAt) {

  /** 버전이 1 보다 작을 때의 고정 메시지. */
  static final String INVALID_VERSION = "SQL 정의의 버전은 1 이상이어야 한다.";

  /**
   * @throws NullPointerException content 나 savedAt 이 null 이면
   * @throws IllegalArgumentException version 이 1 보다 작으면. 메시지에 값은 없다.
   */
  public SqlDefinitionVersion {
    Objects.requireNonNull(content, "content");
    Objects.requireNonNull(savedAt, "savedAt");
    requireVersion(version);
  }

  static void requireVersion(long version) {
    if (version < 1) {
      throw new IllegalArgumentException(INVALID_VERSION);
    }
  }
}
