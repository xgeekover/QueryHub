package com.queryhub.adapter.web.admin.connection;

import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.DatabaseType;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 요청 본문을 카탈로그 입력으로, 카탈로그 실패를 오류 본문의 field 로 바꾼다 (P1-09 F3, F4, F7).
 *
 * <p>웹 계층은 누락과 JSON 형식만 본다. JSON 형식(모르는 속성, 값의 타입)은 {@link ConnectionRequestReader} 가 읽을 때 거부하고, 이
 * 클래스는 빠진 숫자·불리언·type·version·password, DatabaseType 이름이 아닌 type, 비밀번호 규칙을 본다. 빠진 필드는 0 이나 false 로
 * 바꾸지 않고 {@link ConnectionCatalogException#invalidSettings} 에 API 필드 이름을 붙여 던진다. 문자열 필드의 규칙(이름,
 * 호스트, 사용자 등)과 값의 범위는 카탈로그와 도메인이 검사한다 (ADR-028 결정 3).
 *
 * <p>field 에는 이 클래스가 아는 API 필드 이름만 넣는다. 요청이 보낸 속성 이름은 절대 넣지 않는다.
 */
final class ConnectionRequestMapper {

  /** API 필드 이름: 오류 본문의 field 에 쓸 수 있는 이름의 전부. */
  static final Set<String> API_FIELDS =
      Set.of(
          "name",
          "type",
          "host",
          "port",
          "databaseName",
          "username",
          "connectTimeoutSeconds",
          "maxPoolSize",
          "options",
          "enabled",
          "password",
          "version");

  /** 도메인 필드 이름과 API 필드 이름이 다른 것. 나머지는 이름이 같다. */
  private static final Map<String, String> DOMAIN_TO_API =
      Map.of("connectTimeout", "connectTimeoutSeconds");

  private ConnectionRequestMapper() {}

  /**
   * 본문을 카탈로그 입력으로 바꾼다. 비밀번호와 version 은 따로 꺼낸다.
   *
   * @throws ConnectionCatalogException INVALID_SETTINGS: type, port, connectTimeoutSeconds,
   *     maxPoolSize, enabled 가 없거나 type 이 DatabaseType 이름이 아니다 (field 는 그 API 이름)
   */
  static ConnectionInput toInput(ConnectionFields request) {
    DatabaseType type = databaseType(request.type());
    int port = required(request.port(), "port");
    int connectTimeoutSeconds = required(request.connectTimeoutSeconds(), "connectTimeoutSeconds");
    int maxPoolSize = required(request.maxPoolSize(), "maxPoolSize");
    boolean enabled = required(request.enabled(), "enabled");
    return new ConnectionInput(
        request.name(),
        type,
        request.host(),
        port,
        request.databaseName(),
        request.username(),
        Duration.ofSeconds(connectTimeoutSeconds),
        maxPoolSize,
        request.options(),
        enabled);
  }

  /**
   * PUT 의 version.
   *
   * @throws ConnectionCatalogException INVALID_SETTINGS field version: 없다
   */
  static long requiredVersion(UpdateConnectionRequest request) {
    return required(request.version(), "version");
  }

  /**
   * POST 의 비밀번호. 반환한 객체는 호출한 쪽이 지운다. 받은 배열은 지우지 않는다.
   *
   * @throws ConnectionCatalogException INVALID_SETTINGS field password: 없다. INVALID_PASSWORD: 비었거나
   *     너무 길거나 짝이 맞지 않는 서로게이트가 있다 (처리기가 field password 를 붙인다)
   */
  static ConnectionPassword requiredPassword(char @Nullable [] password) {
    if (password == null) {
      throw ConnectionCatalogException.invalidSettings("password");
    }
    return password(password);
  }

  /**
   * PUT 의 비밀번호. 없으면 null(새 비밀번호 없음). 빈 문자열은 없음이 아니라 거부다.
   *
   * @throws ConnectionCatalogException INVALID_PASSWORD: 비었거나 너무 길거나 짝이 맞지 않는 서로게이트가 있다
   */
  static @Nullable ConnectionPassword optionalPassword(char @Nullable [] password) {
    return password == null ? null : password(password);
  }

  private static ConnectionPassword password(char[] password) {
    try {
      return ConnectionPassword.of(password);
    } catch (IllegalArgumentException notAPassword) {
      // 메시지에 값이 없는 예외지만 원인으로도 붙이지 않는다.
      throw ConnectionCatalogException.of(Kind.INVALID_PASSWORD);
    }
  }

  /** 배열을 0 으로 덮는다. null 이면 아무것도 하지 않는다. */
  static void wipe(char @Nullable [] chars) {
    if (chars != null) {
      Arrays.fill(chars, '\0');
    }
  }

  /**
   * 카탈로그 실패를 오류 본문으로 바꿀 예외와 field. 도메인 필드 이름은 API 이름으로 바꾸고(connectTimeout → connectTimeoutSeconds),
   * 메시지에 붙은 이름도 같게 맞춘다. OPTION_REJECTED 는 options, INVALID_PASSWORD 는 password 다. 그 밖은 field 가 없다.
   */
  static ApiError apiError(ConnectionCatalogException exception) {
    return switch (exception.kind()) {
      case INVALID_SETTINGS -> {
        String field = apiFieldName(exception.field());
        yield field == null || field.equals(exception.field())
            ? new ApiError(exception, field)
            : new ApiError(ConnectionCatalogException.invalidSettings(field), field);
      }
      case STORED_CONNECTION_INVALID -> {
        String field = apiFieldName(exception.field());
        yield field == null || field.equals(exception.field())
            ? new ApiError(exception, field)
            : new ApiError(ConnectionCatalogException.storedConnectionInvalid(field), field);
      }
      case OPTION_REJECTED -> new ApiError(exception, "options");
      case INVALID_PASSWORD -> new ApiError(exception, "password");
      default -> new ApiError(exception, null);
    };
  }

  /** 도메인(또는 이 클래스)의 필드 이름을 API 필드 이름으로. 모르는 이름이면 null. */
  static @Nullable String apiFieldName(@Nullable String field) {
    if (field == null) {
      return null;
    }
    String mapped = DOMAIN_TO_API.getOrDefault(field, field);
    return API_FIELDS.contains(mapped) ? mapped : null;
  }

  /**
   * 오류 응답의 재료.
   *
   * @param exception 응답의 코드와 메시지를 정하는 예외
   * @param field 오류 본문의 error.field. null 이면 붙이지 않는다
   */
  record ApiError(ConnectionCatalogException exception, @Nullable String field) {}

  private static DatabaseType databaseType(@Nullable String name) {
    if (name != null) {
      for (DatabaseType type : DatabaseType.values()) {
        if (type.name().equals(name)) {
          return type;
        }
      }
    }
    throw ConnectionCatalogException.invalidSettings("type");
  }

  private static <T> T required(@Nullable T value, String apiField) {
    if (value == null) {
      throw ConnectionCatalogException.invalidSettings(apiField);
    }
    return value;
  }
}
