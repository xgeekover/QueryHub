package com.queryhub.application.connection;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.TlsModeOrder;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 유스케이스: 접속 설정으로 연결을 시험한다. DB 종류로 Provider 를 고르고, 등록된 Provider 가 없는 종류는 {@link
 * ConnectionFailureKind#UNSUPPORTED_DATABASE_TYPE} 결과를 돌려준다. 앱은 P1-11 부터 {@link DatabaseType} 의 네
 * 종류 모두에 Provider 를 등록하므로(MariaDB, PostgreSQL P1-07, Oracle P1-10, SQL Server P1-11) 앱에서는 이 경로에 닿지
 * 않는다. 이 클래스는 받은 Provider 묶음만 알기 때문에 경로는 남아 있다.
 *
 * <p>Provider 등록부이기도 하다 (P1-08b): 종류마다 설정 검사({@link #checkSettings})와 TLS 모드 순서({@link
 * #tlsModeOrder})를 준다. 이 둘은 결과가 아닌 예외로 답하므로, 등록되지 않은 종류는 {@link
 * InvalidConnectionSettingsException#unsupportedType} (필드 {@code type}, UNSUPPORTED_DATABASE_TYPE 의
 * 고정 메시지)이다. {@link ConnectionPools#open} 과 같은 규칙이다.
 */
public final class TestConnectionUseCase {

  private final Map<DatabaseType, DatabaseProvider> providers;

  /**
   * @throws IllegalArgumentException 같은 DB 종류의 Provider 가 둘 이상이면
   */
  public TestConnectionUseCase(Collection<? extends DatabaseProvider> providers) {
    Objects.requireNonNull(providers, "providers");
    EnumMap<DatabaseType, DatabaseProvider> byType = new EnumMap<>(DatabaseType.class);
    for (DatabaseProvider provider : providers) {
      DatabaseType type = Objects.requireNonNull(provider.type(), "provider.type()");
      if (byType.putIfAbsent(type, provider) != null) {
        throw new IllegalArgumentException("DB 종류 " + type + " 의 Provider 가 둘 이상이다.");
      }
    }
    this.providers = Collections.unmodifiableMap(byType);
  }

  /**
   * 접속을 시험한다. 접속 실패, 거부된 옵션(OPTION_REJECTED), Provider 가 없는 종류는 예외가 아닌 결과로 돌려준다.
   *
   * @throws InvalidConnectionSettingsException 그 종류의 Provider 의 필드 규칙이 필드를 거부하면 ({@link
   *     InvalidConnectionSettingsException#providerRule}: 예를 들어 Oracle 의 따옴표 없는 사용자 이름 P1-10, SQL
   *     Server 의 역슬래시가 든 사용자 이름 거부 (NO_WINDOWS_DOMAIN_USERNAME) P1-11). 필드 이름과 고정 메시지만 있고 거부된 옵션은
   *     null 이며 거부된 값은 밝히지 않는다. 드라이버를 부르지 않는다 ({@link DatabaseProvider#testConnection})
   */
  public ConnectionTestResult test(ConnectionSettings settings, ConnectionPassword password) {
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(password, "password");
    DatabaseProvider provider = providers.get(settings.type());
    if (provider == null) {
      return ConnectionTestResult.failure(
          ConnectionFailureKind.UNSUPPORTED_DATABASE_TYPE, Duration.ZERO);
    }
    return Objects.requireNonNull(
        provider.testConnection(settings, password), "provider.testConnection()");
  }

  /**
   * 설정을 그 종류의 Provider 규칙(필드 규칙, 옵션 이름과 값의 허용 목록)으로 검사한다. 접속하지 않는다.
   *
   * @throws InvalidConnectionSettingsException 그 종류의 Provider 가 없으면 ({@link
   *     InvalidConnectionSettingsException#unsupportedType}: 필드 {@code type}, 거부된 옵션 없음), Provider
   *     의 필드 규칙이 필드를 거부하면 ({@link InvalidConnectionSettingsException#providerRule}: 그 필드 이름과 고정
   *     메시지만 있고 거부된 옵션은 null, 옵션보다 먼저 검사한다), 또는 거부된 옵션이 있으면 (그 옵션 이름만 밝힌다, {@link
   *     DatabaseProvider#checkSettings})
   */
  public void checkSettings(ConnectionSettings settings) {
    Objects.requireNonNull(settings, "settings");
    provider(settings.type()).checkSettings(settings);
  }

  /**
   * 그 종류의 TLS 모드 순서. 빈 값이면 그 종류에는 TLS 모드 옵션이 없다.
   *
   * @throws InvalidConnectionSettingsException 그 종류의 Provider 가 없으면 ({@link
   *     InvalidConnectionSettingsException#unsupportedType})
   */
  public Optional<TlsModeOrder> tlsModeOrder(DatabaseType type) {
    Objects.requireNonNull(type, "type");
    return Objects.requireNonNull(provider(type).tlsModeOrder(), "provider.tlsModeOrder()");
  }

  /** 접속할 수 있는 DB 종류. */
  public Set<DatabaseType> supportedTypes() {
    return providers.keySet();
  }

  private DatabaseProvider provider(DatabaseType type) {
    DatabaseProvider provider = providers.get(type);
    if (provider == null) {
      throw InvalidConnectionSettingsException.unsupportedType(type);
    }
    return provider;
  }
}
