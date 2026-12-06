package com.queryhub.adapter.web.admin.connection;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * PUT /admin/api/v1/connections/{id} 의 본문 (P1-09 F3, F4, F8). 모든 필드를 바꾼다(전체 교체).
 *
 * <p>{@link CreateConnectionRequest} 와 같은 필드에 {@code version} 이 더해진다. version 은 GET 으로 읽은 버전이고
 * 필수다(없으면 400 field version). password 는 선택이다: 없거나 null 이면 새 비밀번호가 없고 저장된 비밀번호의
 * 정책(PasswordRebindPolicy)을 따른다. 빈 문자열은 400 이다. 읽기, 비밀번호, toString 의 규칙은 {@link ConnectionFields} 에
 * 있다.
 */
public final class UpdateConnectionRequest extends ConnectionFields {

  private final Long version;

  /**
   * @param name 보이는 이름
   * @param type DB 종류 이름
   * @param host 호스트
   * @param port 포트
   * @param databaseName 데이터베이스 이름
   * @param username 사용자
   * @param connectTimeoutSeconds 접속 제한 시간(초)
   * @param maxPoolSize 풀 크기
   * @param options 드라이버 옵션. 없거나 null 이면 옵션 없음
   * @param enabled 사용 여부
   * @param password 새 비밀번호. null 이면 없음
   * @param version 호출한 쪽이 읽은 버전 (필수)
   */
  @JsonCreator
  public UpdateConnectionRequest(
      @JsonProperty("name") String name,
      @JsonProperty("type") String type,
      @JsonProperty("host") String host,
      @JsonProperty("port") Integer port,
      @JsonProperty("databaseName") String databaseName,
      @JsonProperty("username") String username,
      @JsonProperty("connectTimeoutSeconds") Integer connectTimeoutSeconds,
      @JsonProperty("maxPoolSize") Integer maxPoolSize,
      @JsonProperty("options") Map<String, String> options,
      @JsonProperty("enabled") Boolean enabled,
      @JsonProperty("password") char[] password,
      @JsonProperty("version") Long version) {
    super(
        name,
        type,
        host,
        port,
        databaseName,
        username,
        connectTimeoutSeconds,
        maxPoolSize,
        options,
        enabled,
        password);
    this.version = version;
  }

  /** 호출한 쪽이 읽은 버전. 없으면 null. */
  public Long version() {
    return version;
  }

  /** 비밀번호와 옵션 값을 보이지 않는다. */
  @Override
  public String toString() {
    return "UpdateConnectionRequest[" + describeFields() + ", version=" + version + "]";
  }
}
