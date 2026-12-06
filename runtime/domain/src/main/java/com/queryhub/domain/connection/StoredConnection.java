package com.queryhub.domain.connection;

import java.time.Instant;
import java.util.Objects;

/**
 * 저장된 접속 정보를 읽어 보여 주는 값 (P1-08b F2). 조회(get, list)의 결과다.
 *
 * <p>비밀번호도 암호문도 담지 않는다. 암호문은 저장소와 ConnectionCatalog 사이에서만 오가고 이 값으로는 나오지 않는다. toString 의 설정 부분은
 * {@link ConnectionSettings#toString()} 이라 옵션 값을 빼고 옵션 이름만 보인다.
 *
 * @param id 접속 ID
 * @param name 접속 이름
 * @param settings 접속 설정
 * @param enabled 켜져 있는지
 * @param version 낙관적 잠금 버전. 1 부터 시작하고 고칠 때마다 1 씩 는다
 * @param createdAt 만든 시각 (UTC)
 * @param updatedAt 마지막으로 고친 시각 (UTC)
 */
public record StoredConnection(
    ConnectionId id,
    ConnectionName name,
    ConnectionSettings settings,
    boolean enabled,
    long version,
    Instant createdAt,
    Instant updatedAt) {

  /**
   * @throws NullPointerException 참조 필드가 null 이면
   * @throws IllegalArgumentException version 이 1 보다 작으면. 메시지에 값은 없다.
   */
  public StoredConnection {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(updatedAt, "updatedAt");
    if (version < 1) {
      throw new IllegalArgumentException("접속 정보의 버전은 1 이상이어야 한다.");
    }
  }

  /** 옵션 값과 비밀 값 없이 보인다. */
  @Override
  public String toString() {
    return "StoredConnection[id="
        + id
        + ", name="
        + name
        + ", settings="
        + settings
        + ", enabled="
        + enabled
        + ", version="
        + version
        + ", createdAt="
        + createdAt
        + ", updatedAt="
        + updatedAt
        + "]";
  }
}
