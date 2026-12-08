package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P1-12a AC10 (BACKLOG P108A-R6): {@link JdbcDatabaseProvider} 와 {@link HikariConnectionPools} 의
 * 생성자가 잘못 만든 Provider 를 {@link IllegalStateException} 으로 멈춘다. 메시지는 고정 문구와 DB 종류뿐이다 (옵션 이름, 값, 속성
 * 이름이 없다). 드라이버는 불리지 않는다.
 */
class ProviderShapeTest {

  /** 메시지에 나오면 안 되는 Provider 의 이름과 값 (옵션 이름, 허용 값, 고정 속성 이름과 값). */
  private static final List<String> PROVIDER_TEXT =
      List.of(
          "sslMode",
          "tcpKeepAlive",
          "tlsMode",
          "verify-full",
          "VALMARK",
          "user",
          "User",
          "PASSWORD",
          "password",
          "connectTimeout");

  private static final String OPTION_WITHOUT_VALUES =
      "Provider 의 허용 옵션 가운데 허용 값이 없는 것이 있다 (MARIADB).";
  private static final String INTERPRETED_NOT_ALLOWED =
      "Provider 가 스스로 해석하는 옵션 가운데 허용 옵션에 없는 것이 있다 (MARIADB).";
  private static final String CREDENTIAL_IN_FIXED =
      "Provider 의 고정 속성에 사용자 이름이나 비밀번호 속성이 있다 (MARIADB).";

  private static Map<String, String> withEntry(
      Map<String, String> properties, String name, String value) {
    Map<String, String> copy = new LinkedHashMap<>(properties);
    copy.put(name, value);
    return copy;
  }

  private static Arguments careless(
      String why, Map<String, Set<String>> allowed, Consumer<FakeProviderSpi> change, String msg) {
    return Arguments.of(why, allowed, change, msg);
  }

  static Stream<Arguments> carelessProviders() {
    Map<String, Set<String>> nullValues = new HashMap<>();
    nullValues.put("sslMode", null);
    Map<String, Set<String>> ok = Map.of("sslMode", FakeProviderSpi.SSL_MODES);
    Consumer<FakeProviderSpi> none = spi -> {};
    return Stream.of(
        careless("null value set", nullValues, none, OPTION_WITHOUT_VALUES),
        careless("empty value set", Map.of("sslMode", Set.of()), none, OPTION_WITHOUT_VALUES),
        careless(
            "one of two options has an empty value set",
            Map.of("sslMode", FakeProviderSpi.SSL_MODES, "tcpKeepAlive", Set.of()),
            none,
            OPTION_WITHOUT_VALUES),
        careless(
            "interpreted option not allowed",
            ok,
            spi -> spi.interpreted = Set.of("tlsMode"),
            INTERPRETED_NOT_ALLOWED),
        careless(
            "user in the fixed properties",
            ok,
            spi ->
                spi.fixedOverride =
                    s -> withEntry(FakeProviderSpi.defaultFixed(s), "user", "VALMARK"),
            CREDENTIAL_IN_FIXED),
        careless(
            "PASSWORD in the fixed properties",
            ok,
            spi ->
                spi.fixedOverride =
                    s -> withEntry(FakeProviderSpi.defaultFixed(s), "PASSWORD", "VALMARK"),
            CREDENTIAL_IN_FIXED),
        careless(
            "password in the fixed properties",
            ok,
            spi ->
                spi.fixedOverride =
                    s -> withEntry(FakeProviderSpi.defaultFixed(s), "password", "VALMARK"),
            CREDENTIAL_IN_FIXED),
        careless(
            "User in the fixed properties",
            ok,
            spi ->
                spi.fixedOverride =
                    s -> withEntry(FakeProviderSpi.defaultFixed(s), "User", "VALMARK"),
            CREDENTIAL_IN_FIXED),
        careless(
            "password in the fixed properties only for one allowed option value",
            ok,
            spi ->
                spi.fixedOverride =
                    s ->
                        "verify-full".equals(s.options().get("sslMode"))
                            ? withEntry(FakeProviderSpi.defaultFixed(s), "password", "VALMARK")
                            : FakeProviderSpi.defaultFixed(s),
            CREDENTIAL_IN_FIXED));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("carelessProviders")
  void bothConstructorsRefuseAMisbuiltProviderNamingOnlyTheDatabaseType(
      String why,
      Map<String, Set<String>> allowed,
      Consumer<FakeProviderSpi> change,
      String expected) {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver(), DatabaseType.MARIADB, allowed);
    change.accept(spi);

    assertThatThrownBy(() -> new JdbcDatabaseProvider(spi))
        .as(why)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(expected)
        .satisfies(failure -> assertNoProviderText(failure.getMessage()));
    assertThatThrownBy(() -> new HikariConnectionPools(List.of(spi)))
        .as(why)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(expected)
        .satisfies(failure -> assertNoProviderText(failure.getMessage()));
    assertThat(spi.driver.connects).hasValue(0);
    assertThat(spi.fieldCheckCalls).as("필드 규칙은 생성자가 부르지 않는다").hasValue(0);
  }

  private static void assertNoProviderText(String message) {
    assertThat(message).endsWith("(MARIADB).");
    for (String text : PROVIDER_TEXT) {
      assertThat(message).as(text).doesNotContain(text);
    }
  }

  /** 맞게 만든 Provider 는 두 생성자를 통과한다 (옵션이 없는 Provider, 스스로 해석하는 옵션이 있는 Provider 포함). */
  @Test
  void wellFormedProvidersConstruct() {
    FakeProviderSpi plain = new FakeProviderSpi(new FakeDriver());
    FakeProviderSpi interpreting = new FakeProviderSpi(new FakeDriver());
    interpreting.interpreted = Set.of("sslMode");
    FakeProviderSpi noOptions = new FakeProviderSpi(new FakeDriver(), DatabaseType.MSSQL, Map.of());
    for (FakeProviderSpi spi : List.of(plain, interpreting, noOptions)) {
      assertThat(new JdbcDatabaseProvider(spi).type()).isEqualTo(spi.type());
      new HikariConnectionPools(List.of(spi)).closeAll();
      assertThat(spi.driver.connects).hasValue(0);
    }
  }

  /** 고정 속성을 만들다 던지는 Provider 도 생성자에서 멈춘다 (원인은 그 Provider 의 예외). */
  @Test
  void aProviderWhosePropertiesThrowIsRefusedAtConstruction() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver(), DatabaseType.ORACLE, Map.of());
    spi.fixedOverride =
        s -> {
          throw new UnsupportedOperationException("not built");
        };
    assertThatThrownBy(() -> new JdbcDatabaseProvider(spi))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Provider 가 고정 속성을 만들지 못했다 (ORACLE).")
        .hasCauseInstanceOf(UnsupportedOperationException.class);
    spi.fixedOverride = s -> null;
    assertThatThrownBy(() -> new HikariConnectionPools(List.of(spi)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Provider 가 고정 속성을 주지 않았다 (ORACLE).");
  }

  /**
   * 생성자 검사는 대표 설정만 본다: 실제 설정에서만 생기는 user/password 는 {@code ConnectionProperties.build} 가 부를 때마다 다시
   * 막는다 (풀 열기도 같다).
   */
  @Test
  void theBuildStillRefusesCredentialsThatOnlyTheRealSettingsProduce() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    spi.fixedOverride =
        s ->
            "real.example.com".equals(s.host())
                ? withEntry(FakeProviderSpi.defaultFixed(s), "password", "VALMARK")
                : FakeProviderSpi.defaultFixed(s);
    JdbcDatabaseProvider provider = new JdbcDatabaseProvider(spi);
    ConnectionSettings real =
        new ConnectionSettings(
            DatabaseType.POSTGRESQL,
            "real.example.com",
            5432,
            "app",
            "app_user",
            Duration.ofSeconds(2),
            1,
            Map.of());

    assertThatThrownBy(() -> provider.checkSettings(real))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("고정 속성에 user, password 를 넣을 수 없다 (POSTGRESQL).");
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi))) {
      assertThatThrownBy(
              () -> pools.open(new ConnectionId("p1"), real, JdbcDatabaseProviderTest.password()))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThat(spi.driver.connects).hasValue(0);
  }
}
