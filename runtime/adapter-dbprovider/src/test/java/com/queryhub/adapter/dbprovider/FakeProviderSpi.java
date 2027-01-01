package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ValueKind;
import java.sql.Driver;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 단위 테스트용 Provider SPI: FakeDriver, 고정 속성 두 개, 허용 옵션 하나(sslMode, 값 {@link #SSL_MODES}), TLS 모드 순서
 * {@link #TLS_MODE_ORDER}. 고정 속성은 {@link #fixedOverride} 로 바꿀 수 있다 (null 이면 기본, P1-12a). 다른 허용 목록은
 * 세 인자 생성자로 준다 (옵션 이름 → 허용 값, TLS 모드 순서 없음). TLS 모드 순서를 바꾸려면 네 인자 생성자에 순서를 만드는 함수를 준다 (부를 때마다 만든다:
 * 잘못된 순서는 그때 예외가 난다). 스스로 해석하는 옵션과 필드 규칙(P1-10)은 {@link #interpreted}, {@link #fieldCheck} 로 준다
 * (null 이면 SPI 의 기본 구현). 조회 경로(P1-12b)의 읽기 전용 방법은 {@link #readOnlyMode} (기본 READ_ONLY_TRANSACTION),
 * 오류 코드와 형식 훅은 {@link #timeoutCodes}, {@link #readOnlyCodes}, {@link #valueKinds} 로 준다 (null 이면 SPI
 * 의 기본 구현). 쓰기 권한 확인 쿼리(P1-12c)는 {@link #writePrivilegeQuery} 다.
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

  /** 조회 경로의 읽기 전용 방법 (P1-12b). */
  volatile ReadOnlyMode readOnlyMode = ReadOnlyMode.READ_ONLY_TRANSACTION;

  /** 조회 제한 시간 오류 코드 (P1-12b). null 이면 SPI 의 기본 구현. */
  volatile Set<Integer> timeoutCodes;

  /** 읽기 전용 위반 오류 코드 (P1-12b). null 이면 SPI 의 기본 구현. */
  volatile Set<Integer> readOnlyCodes;

  /** DB 형식 이름별 값 종류 훅 (P1-12b). null 이면 SPI 의 기본 구현. */
  volatile Map<String, ValueKind> valueKinds;

  /** 형식 훅이 던질 예외 (P1-12b). null 이면 던지지 않는다. */
  volatile RuntimeException valueKindFailure;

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

  /**
   * P1-12c: 쓰기 권한 확인 쿼리의 기본 글 (FakeDriver 의 executeQuery 가 {@link FakeDriver#privilegeCount} 로
   * 답한다).
   */
  static final String WRITE_PRIVILEGE_QUERY = "SELECT fake_write_privilege_count";

  /** P1-12c F16: 쓰기 권한 확인 쿼리. 기본 {@link #WRITE_PRIVILEGE_QUERY}. null 이나 빈 글도 줄 수 있다. */
  volatile String writePrivilegeQuery = WRITE_PRIVILEGE_QUERY;

  @Override
  public String writePrivilegeQuery() {
    return writePrivilegeQuery;
  }

  @Override
  public ReadOnlyMode readOnlyMode() {
    return readOnlyMode;
  }

  /** P2-07a: 드라이버가 글을 고쳐 쓰는지 (원문, nativeSQL 의 답). null 이면 SPI 의 기본 (글자 그대로 같은가). */
  volatile BiPredicate<String, String> keepsText;

  @Override
  public boolean driverKeepsText(String sql, String nativeSql) {
    BiPredicate<String, String> hook = keepsText;
    return hook == null
        ? JdbcProviderSpi.super.driverKeepsText(sql, nativeSql)
        : hook.test(sql, nativeSql);
  }

  /** P1-12b F13: 조회마다 세션을 되돌리는 문장 (null 이면 SPI 의 기본, 빈 목록). */
  volatile List<String> sessionResets;

  /** P1-12b F14: 여러 결과를 보는 때 (null 이면 SPI 의 기본, BEFORE_ROWS). */
  volatile MoreResultsCheck moreResults;

  @Override
  public MoreResultsCheck moreResultsCheck() {
    MoreResultsCheck given = moreResults;
    return given == null ? JdbcProviderSpi.super.moreResultsCheck() : given;
  }

  @Override
  public List<String> sessionResetStatements() {
    List<String> given = sessionResets;
    return given == null ? JdbcProviderSpi.super.sessionResetStatements() : given;
  }

  @Override
  public Set<Integer> queryTimeoutVendorCodes() {
    Set<Integer> given = timeoutCodes;
    return given == null ? JdbcProviderSpi.super.queryTimeoutVendorCodes() : given;
  }

  @Override
  public Set<Integer> readOnlyViolationVendorCodes() {
    Set<Integer> given = readOnlyCodes;
    return given == null ? JdbcProviderSpi.super.readOnlyViolationVendorCodes() : given;
  }

  @Override
  public Optional<ValueKind> valueKind(int jdbcType, String typeName, int precision, int scale) {
    RuntimeException failure = valueKindFailure;
    if (failure != null) {
      throw failure;
    }
    Map<String, ValueKind> given = valueKinds;
    return given == null
        ? JdbcProviderSpi.super.valueKind(jdbcType, typeName, precision, scale)
        : Optional.ofNullable(given.get(typeName));
  }
}
