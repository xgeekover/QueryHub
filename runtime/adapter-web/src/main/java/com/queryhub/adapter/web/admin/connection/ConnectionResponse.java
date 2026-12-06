package com.queryhub.adapter.web.admin.connection;

import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.StoredConnection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 접속 정보 하나의 응답 data (P1-09 F2). 만들기, 읽기, 고치기가 돌려준다.
 *
 * <p>비밀번호, 암호문, 키 ID 는 필드가 없으므로 어느 경로로도 나가지 않는다 ({@link StoredConnection} 에도 없다).
 *
 * @param id 접속 ID
 * @param name 보이는 이름
 * @param type DB 종류 이름 (DatabaseType)
 * @param host 호스트
 * @param port 포트
 * @param databaseName 데이터베이스 이름
 * @param username 사용자
 * @param connectTimeoutSeconds 접속 제한 시간(초)
 * @param maxPoolSize 풀 크기
 * @param options 드라이버 옵션 (이름 순, 값 포함). 없으면 빈 객체
 * @param enabled 사용 여부
 * @param version 낙관적 잠금 버전. PUT 본문의 version 으로 돌려보낸다
 * @param createdAt 만든 시각 (ISO-8601, UTC)
 * @param updatedAt 마지막으로 고친 시각 (ISO-8601, UTC)
 */
public record ConnectionResponse(
    String id,
    String name,
    String type,
    String host,
    int port,
    String databaseName,
    String username,
    long connectTimeoutSeconds,
    int maxPoolSize,
    Map<String, String> options,
    boolean enabled,
    long version,
    String createdAt,
    String updatedAt) {

  public ConnectionResponse {
    options =
        options == null
            ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(new TreeMap<>(options)));
  }

  public static ConnectionResponse from(StoredConnection connection) {
    ConnectionSettings settings = connection.settings();
    return new ConnectionResponse(
        connection.id().value(),
        connection.name().value(),
        settings.type().name(),
        settings.host(),
        settings.port(),
        settings.databaseName(),
        settings.username(),
        settings.connectTimeout().toSeconds(),
        settings.maxPoolSize(),
        settings.options(),
        connection.enabled(),
        connection.version(),
        connection.createdAt().toString(),
        connection.updatedAt().toString());
  }
}
