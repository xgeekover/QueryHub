package com.queryhub.application.connection;

import com.queryhub.domain.connection.ConnectionDraft;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 저장소({@link ConnectionRepository})가 읽은 접속 정보 한 행: database_connection 의 행과 그 옵션 행 (P1-08b F1, F3).
 *
 * <p>값은 검사하지 않은 원시 값이다 ({@link Values}). 저장 파일을 직접 고치면 CHECK 제약은 지키면서 도메인 규칙을 어기는 행(예: 호스트 {@code
 * a/b}, 모르는 옵션)이 생길 수 있으므로, 어댑터는 도메인 타입을 만들지 않고 값 그대로 돌려준다. 도메인 타입({@link
 * com.queryhub.domain.connection.StoredConnection})으로 바꾸고 규칙을 검사하는 것은 카탈로그다 (F10: 어긴 행은
 * STORED_CONNECTION_INVALID).
 *
 * <p>ID 는 기본 키이고 CHECK 제약이 {@link ConnectionId} 의 규칙과 같으므로 도메인 타입이다.
 *
 * @param connectionId 기본 키
 * @param values 바꿀 수 있는 열과 옵션
 * @param version row_version. 1 이상이고 고칠 때마다 1 씩 는다
 * @param createdAt 처음 저장한 시각
 * @param updatedAt 마지막으로 고친 시각
 */
public record StoredConnectionRow(
    ConnectionId connectionId, Values values, long version, Instant createdAt, Instant updatedAt) {

  /**
   * @throws NullPointerException 참조 값이 null 이면
   * @throws IllegalArgumentException version 이 1 보다 작으면
   */
  public StoredConnectionRow {
    Objects.requireNonNull(connectionId, "connectionId");
    Objects.requireNonNull(values, "values");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(updatedAt, "updatedAt");
    if (version < 1) {
      throw new IllegalArgumentException("접속 정보 행의 버전은 1 이상이어야 한다.");
    }
  }

  /**
   * 한 행에서 카탈로그가 쓰는 값: database_connection 의 열(키, 버전, 시각 제외)과 그 옵션 행. insert 와 update 의 입력이고 find 의
   * 결과다. 열마다 NOT NULL 이므로 null 은 받지 않지만 형식은 검사하지 않는다.
   *
   * <p>toString 은 옵션 값과 암호문을 보이지 않는다 (옵션은 이름만).
   *
   * @param name connection_name: 보이는 이름 (NFC)
   * @param nameKey name_key: 이름의 유일성 키 ({@link
   *     com.queryhub.domain.connection.ConnectionName#key()})
   * @param databaseType database_type: {@link com.queryhub.domain.connection.DatabaseType} 의 이름
   * @param host host: 괄호 없는 호스트
   * @param port port
   * @param databaseName database_name
   * @param username username
   * @param connectTimeoutMillis connect_timeout_millis
   * @param maxPoolSize max_pool_size
   * @param enabled enabled
   * @param options database_connection_option 의 (option_name, option_value). 이름 순(String 순서)의 바꿀 수
   *     없는 사본으로 둔다
   * @param encryptedPassword encrypted_password: SecretCipher 의 저장 값 (qh1 형식)
   */
  public record Values(
      String name,
      String nameKey,
      String databaseType,
      String host,
      int port,
      String databaseName,
      String username,
      long connectTimeoutMillis,
      int maxPoolSize,
      boolean enabled,
      Map<String, String> options,
      String encryptedPassword) {

    /**
     * @throws NullPointerException 참조 값이나 옵션의 이름, 값이 null 이면
     */
    public Values {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(nameKey, "nameKey");
      Objects.requireNonNull(databaseType, "databaseType");
      Objects.requireNonNull(host, "host");
      Objects.requireNonNull(databaseName, "databaseName");
      Objects.requireNonNull(username, "username");
      Objects.requireNonNull(options, "options");
      Objects.requireNonNull(encryptedPassword, "encryptedPassword");
      TreeMap<String, String> sorted = new TreeMap<>();
      options.forEach(
          (optionName, optionValue) ->
              sorted.put(
                  Objects.requireNonNull(optionName, "option name"),
                  Objects.requireNonNull(optionValue, "option value")));
      options = Collections.unmodifiableMap(sorted);
    }

    /** 검사를 마친 입력 초안과 그 비밀번호의 저장 값으로 만든다. 이름 키는 {@code draft.name().key()} 다. */
    public static Values of(ConnectionDraft draft, String encryptedPassword) {
      Objects.requireNonNull(draft, "draft");
      ConnectionSettings settings = draft.settings();
      return new Values(
          draft.name().value(),
          draft.name().key(),
          settings.type().name(),
          settings.host(),
          settings.port(),
          settings.databaseName(),
          settings.username(),
          settings.connectTimeout().toMillis(),
          settings.maxPoolSize(),
          draft.enabled(),
          settings.options(),
          encryptedPassword);
    }

    @Override
    public String toString() {
      return "Values[name="
          + name
          + ", databaseType="
          + databaseType
          + ", host="
          + host
          + ", port="
          + port
          + ", databaseName="
          + databaseName
          + ", username="
          + username
          + ", connectTimeoutMillis="
          + connectTimeoutMillis
          + ", maxPoolSize="
          + maxPoolSize
          + ", enabled="
          + enabled
          + ", options="
          + options.keySet()
          + ", encryptedPassword=***]";
    }
  }
}
