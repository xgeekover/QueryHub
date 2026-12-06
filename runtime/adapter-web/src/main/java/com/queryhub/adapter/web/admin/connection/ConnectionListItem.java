package com.queryhub.adapter.web.admin.connection;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.queryhub.application.connection.ConnectionCatalog;
import java.util.Map;

/**
 * GET /admin/api/v1/connections 목록의 항목 (P1-09 F2, P1-08b F10).
 *
 * <p>규칙에 맞는 행은 {@code {"valid": true, "id": ..., 그 밖의 연결 필드}} 이고 필드는 {@link ConnectionResponse} 와
 * 같다. 저장소 밖에서 바뀌어 규칙을 어긴 행은 {@code {"valid": false, "id": ...}} 만 보인다(값을 믿을 수 없어 내지 않는다). 그래서 valid
 * 와 id 밖의 필드는 null 이면 JSON 에서 뺀다. 비밀번호, 암호문, 키 ID 는 필드가 없다.
 *
 * @param valid 행이 규칙에 맞으면 true
 * @param id 접속 ID
 * @param name 보이는 이름. 규칙을 어긴 행은 null
 * @param type DB 종류 이름
 * @param host 호스트
 * @param port 포트
 * @param databaseName 데이터베이스 이름
 * @param username 사용자
 * @param connectTimeoutSeconds 접속 제한 시간(초)
 * @param maxPoolSize 풀 크기
 * @param options 드라이버 옵션 (이름 순, 값 포함)
 * @param enabled 사용 여부
 * @param version 낙관적 잠금 버전
 * @param createdAt 만든 시각 (ISO-8601, UTC)
 * @param updatedAt 마지막으로 고친 시각 (ISO-8601, UTC)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConnectionListItem(
    boolean valid,
    String id,
    String name,
    String type,
    String host,
    Integer port,
    String databaseName,
    String username,
    Long connectTimeoutSeconds,
    Integer maxPoolSize,
    Map<String, String> options,
    Boolean enabled,
    Long version,
    String createdAt,
    String updatedAt) {

  public static ConnectionListItem from(ConnectionCatalog.ListEntry entry) {
    if (!entry.valid()) {
      return new ConnectionListItem(
          false,
          entry.id().value(),
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null);
    }
    ConnectionResponse c = ConnectionResponse.from(entry.connection());
    return new ConnectionListItem(
        true,
        c.id(),
        c.name(),
        c.type(),
        c.host(),
        c.port(),
        c.databaseName(),
        c.username(),
        c.connectTimeoutSeconds(),
        c.maxPoolSize(),
        c.options(),
        c.enabled(),
        c.version(),
        c.createdAt(),
        c.updatedAt());
  }
}
