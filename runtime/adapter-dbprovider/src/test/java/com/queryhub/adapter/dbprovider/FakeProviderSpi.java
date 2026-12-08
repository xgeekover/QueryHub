package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import java.sql.Driver;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 단위 테스트용 Provider SPI: FakeDriver, 고정 속성 두 개, 허용 옵션 하나(sslMode, 값 {@link #SSL_MODES}), TLS 모드 순서
 * {@link #TLS_MODE_ORDER}. 고정 속성은 {@link #fixedOverride} 로 바꿀 수 있다 (null 이면 기본, P1-12a). 다른 허용 목록은
 * 세 인자 생성자로 준다 (옵션 이름 → 허용 값, TLS 모드 순서 없음). TLS 모드 순서를 바꾸려면 네 인자 생성자에 순서를 만드는 함수를 준다 (부를 때마다 만든다:
 * 잘못된 순서는 그때 예외가 난다). 스스로 해석하는 옵션과 필드 규칙(P1-10)은 {@link #interpreted}, {@link #fieldCheck} 로 준다
 * (null 이면 SPI 의 기본 구현).
 */
final class FakeProviderSpi implements JdbcProviderSpi {

  /** 기본 SPI 의 TLS 모드 순서 (약한 것부터). 허용 값 {@link #SSL_MODES} 는 이 목록에서 만든다. */
  static final TlsModeOrder TLS_MODE_ORDER =
      new TlsModeOrder("sslMode", List.of("disable", "require", "verify-full"), "disable");

  static final Set<String> SSL_MODES = Set.copyOf(TLS_MODE_ORDER.values());

  final FakeDriver driver;
  private final DatabaseType type;
  private final Map<String, Set<String>> allowed;
  private final Supplier<Optional<TlsModeOrder>> order;

  /** tlsModeOrder() 를 부른 횟수. */
  final AtomicInteger orderCalls = new AtomicInteger();

  /** 스스로 해석하는 옵션 (P1-10 F4a). null 이면 SPI 의 기본 구현을 쓴다. */
  volatile Set<String> interpreted;

  /** Provider 의 필드 규칙 (P1-10 F4b). null 이면 SPI 의 기본 구현을 쓴다. */
  volatile Consumer<ConnectionSettings> fieldCheck;

  /** checkFields() 를 부른 횟수. */
  final AtomicInteger fieldCheckCalls = new AtomicInteger();

  /** 고정 속성 (P1-12a). null 이면 기본 (connectTimeout, allowLocalInfile). */
  volatile Function<ConnectionSettings, Map<String, String>> fixedOverride;

  FakeProviderSpi(FakeDriver driver) {
    this(
        driver,
        DatabaseType.POSTGRESQL,
        Map.of(TLS_MODE_ORDER.optionName(), SSL_MODES),
        () -> Optional.of(TLS_MODE_ORDER));
  }

  FakeProviderSpi(FakeDriver driver, DatabaseType type, Map<String, Set<String>> allowed) {
    this(driver, type, allowed, Optional::empty);
  }

  FakeProviderSpi(
      FakeDriver driver,
      DatabaseType type,
      Map<String, Set<String>> allowed,
      Supplier<Optional<TlsModeOrder>> order) {
    this.driver = driver;
    this.type = type;
    this.allowed = allowed;
    this.order = order;
  }

  @Override
  public DatabaseType type() {
    return type;
  }

  @Override
  public Driver driver() {
    return driver;
  }

  @Override
  public String jdbcUrl(ConnectionSettings settings) {
    return JdbcUrls.hostPortDatabase(FakeDriver.URL_PREFIX, settings);
  }

  @Override
  public Map<String, String> fixedProperties(ConnectionSettings settings) {
    Function<ConnectionSettings, Map<String, String>> given = fixedOverride;
    return given == null ? defaultFixed(settings) : given.apply(settings);
  }

  static Map<String, String> defaultFixed(ConnectionSettings settings) {
    Map<String, String> fixed = new LinkedHashMap<>();
    fixed.put("connectTimeout", String.valueOf(settings.connectTimeout().toMillis()));
    fixed.put("allowLocalInfile", "false");
    return fixed;
  }

  @Override
  public Map<String, Set<String>> allowedOptions() {
    return allowed;
  }

  @Override
  public Optional<TlsModeOrder> tlsModeOrder() {
    orderCalls.incrementAndGet();
    return order.get();
  }

  @Override
  public Set<String> interpretedOptions() {
    Set<String> given = interpreted;
    return given == null ? JdbcProviderSpi.super.interpretedOptions() : given;
  }

  @Override
  public void checkFields(ConnectionSettings settings) {
    fieldCheckCalls.incrementAndGet();
    Consumer<ConnectionSettings> given = fieldCheck;
    if (given == null) {
      JdbcProviderSpi.super.checkFields(settings);
    } else {
      given.accept(settings);
    }
  }

  @Override
  public String validationQuery() {
    return "SELECT 1";
  }
}
