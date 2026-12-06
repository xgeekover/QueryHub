package com.queryhub.adapter.web.admin.connection;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * POST /admin/api/v1/connections 의 본문 (P1-09 F3, F4).
 *
 * <p>값은 검사하지 않은 그대로다. 누락과 형식은 {@link ConnectionRequestMapper} 가, 나머지 규칙은 카탈로그와 도메인이 검사한다 (ADR-028
 * 결정 3). 비밀번호는 필수이고, version 은 이 본문에 없는 속성이라 보내면 거부된다. 읽기, 비밀번호, toString 의 규칙은 {@link
 * ConnectionFields} 에 있다.
 */
public final class CreateConnectionRequest extends ConnectionFields {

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
   * @param password 비밀번호 (필수)
   */
  @JsonCreator
  public CreateConnectionRequest(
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
      @JsonProperty("password") char[] password) {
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
  }

  /** 비밀번호와 옵션 값을 보이지 않는다. */
  @Override
  public String toString() {
    return "CreateConnectionRequest[" + describeFields() + "]";
  }
}
