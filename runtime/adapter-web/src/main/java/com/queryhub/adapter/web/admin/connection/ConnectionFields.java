package com.queryhub.adapter.web.admin.connection;

import java.util.Map;
import java.util.TreeMap;

/**
 * 만들기와 고치기 본문이 함께 가진 접속 정보 필드 (P1-09 F3, F4). {@link ConnectionRequestMapper} 가 두 본문을 같은 규칙으로 바꾼다.
 *
 * <p>모든 값은 null 일 수 있다(JSON 에 없거나 null). 누락을 0 이나 false 로 바꾸지 않으려고 숫자와 불리언은 박싱 타입이다.
 *
 * <p>본문은 {@link ConnectionRequestReader} 의 엄격한 JsonMapper 만 읽는다. 모르는 속성, 형식이 틀린 값, 바꿔 읽기(소수 → 정수,
 * 문자열 → 수·불리언, 수 → 문자열)는 그 클래스가 거부한다. 이 클래스들은 Spring 의 메시지 변환기나 Boot 의 전역 JsonMapper 로 읽지 않는다(그 매퍼는
 * 모르는 속성을 무시한다).
 *
 * <p>비밀번호는 char[] 다. 리더가 JSON 문자열을 char[] 로 바로 옮기고, 컨트롤러가 다 쓰고 0 으로 덮는다. toString 은 비밀번호와 옵션 값을 보이지
 * 않는다.
 */
abstract class ConnectionFields {

  private final String name;
  private final String type;
  private final String host;
  private final Integer port;
  private final String databaseName;
  private final String username;
  private final Integer connectTimeoutSeconds;
  private final Integer maxPoolSize;
  private final Map<String, String> options;
  private final Boolean enabled;
  private final char[] password;

  ConnectionFields(
      String name,
      String type,
      String host,
      Integer port,
      String databaseName,
      String username,
      Integer connectTimeoutSeconds,
      Integer maxPoolSize,
      Map<String, String> options,
      Boolean enabled,
      char[] password) {
    this.name = name;
    this.type = type;
    this.host = host;
    this.port = port;
    this.databaseName = databaseName;
    this.username = username;
    this.connectTimeoutSeconds = connectTimeoutSeconds;
    this.maxPoolSize = maxPoolSize;
    this.options = options;
    this.enabled = enabled;
    this.password = password;
  }

  public String name() {
    return name;
  }

  /** DB 종류 이름. DatabaseType 의 이름과 정확히 같아야 한다. */
  public String type() {
    return type;
  }

  public String host() {
    return host;
  }

  public Integer port() {
    return port;
  }

  public String databaseName() {
    return databaseName;
  }

  public String username() {
    return username;
  }

  public Integer connectTimeoutSeconds() {
    return connectTimeoutSeconds;
  }

  public Integer maxPoolSize() {
    return maxPoolSize;
  }

  /** 드라이버 옵션. 없거나 null 이면 옵션 없음. */
  public Map<String, String> options() {
    return options;
  }

  public Boolean enabled() {
    return enabled;
  }

  /** 비밀번호 배열 그 자체(사본이 아니다). 컨트롤러가 다 쓰고 0 으로 덮는다. */
  public char[] password() {
    return password;
  }

  /** 하위 클래스의 toString 이 쓰는 필드 목록. 비밀번호는 있는지만, 옵션은 이름만 보인다. */
  String describeFields() {
    return "name="
        + name
        + ", type="
        + type
        + ", host="
        + host
        + ", port="
        + port
        + ", databaseName="
        + databaseName
        + ", username="
        + username
        + ", connectTimeoutSeconds="
        + connectTimeoutSeconds
        + ", maxPoolSize="
        + maxPoolSize
        + ", options="
        + optionNames()
        + ", enabled="
        + enabled
        + ", password="
        + (password == null ? "null" : "******");
  }

  private Object optionNames() {
    if (options == null) {
      return null;
    }
    TreeMap<String, String> sorted = new TreeMap<>();
    options.forEach((optionName, value) -> sorted.put(String.valueOf(optionName), ""));
    return sorted.keySet();
  }
}
