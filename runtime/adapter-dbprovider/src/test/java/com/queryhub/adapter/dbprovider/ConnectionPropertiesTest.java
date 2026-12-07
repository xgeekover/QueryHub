package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P1-08a A-AC3 (R2): 옵션 값의 허용 목록. 값은 정확히 같아야 하고(대소문자 구분), 값 집합이 없는 허용 옵션은 Provider 의 잘못이다. */
class ConnectionPropertiesTest {

  private static FakeProviderSpi spi(Map<String, Set<String>> allowed) {
    return new FakeProviderSpi(new FakeDriver(), DatabaseType.POSTGRESQL, allowed);
  }

  private static Properties build(JdbcProviderSpi spi, String option, String value) {
    return ConnectionProperties.build(
        spi, JdbcDatabaseProviderTest.settings(Map.of(option, value)));
  }

  @Test
  void everyAllowedValueReachesTheDriverUnchanged() {
    FakeProviderSpi both =
        spi(
            Map.of(
                "sslmode",
                JdbcDatabaseProviderTest.PG_SSL_MODES,
                "sslMode",
                JdbcDatabaseProviderTest.MARIADB_SSL_MODES));
    for (String value : JdbcDatabaseProviderTest.PG_SSL_MODES) {
      assertThat(build(both, "sslmode", value)).containsEntry("sslmode", value);
    }
    for (String value : JdbcDatabaseProviderTest.MARIADB_SSL_MODES) {
      assertThat(build(both, "sslMode", value)).containsEntry("sslMode", value);
    }
    // 옵션이 없으면 고정 속성만 간다.
    assertThat(ConnectionProperties.build(both, JdbcDatabaseProviderTest.settings(Map.of())))
        .containsOnlyKeys("connectTimeout", "allowLocalInfile");
  }

  @Test
  void valuesMatchExactlyByCaseAndRefusalNamesOnlyTheOption() {
    FakeProviderSpi pg = spi(Map.of("sslmode", JdbcDatabaseProviderTest.PG_SSL_MODES));
    for (String value : new String[] {"requir", "REQUIRE", "Prefer", " require", "require ", ""}) {
      assertThatThrownBy(() -> build(pg, "sslmode", value))
          .as("[%s]", value)
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              refused -> {
                assertThat(refused.rejectedOption()).isEqualTo("sslmode");
                assertThat(refused.getMessage())
                    .isEqualTo(ConnectionFailureKind.OPTION_REJECTED.message("sslmode"));
              });
    }
  }

  @Test
  void theFirstRefusedOptionByNameIsReported() {
    FakeProviderSpi pg = spi(Map.of("sslmode", JdbcDatabaseProviderTest.PG_SSL_MODES));
    // 이름 순: aaa (목록에 없음) 가 sslmode (값이 틀림) 보다 먼저다.
    assertThatThrownBy(
            () ->
                ConnectionProperties.build(
                    pg, JdbcDatabaseProviderTest.settings(Map.of("sslmode", "bad", "aaa", "x"))))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> assertThat(refused.rejectedOption()).isEqualTo("aaa"));
    assertThatThrownBy(
            () ->
                ConnectionProperties.build(
                    pg, JdbcDatabaseProviderTest.settings(Map.of("sslmode", "bad", "zeta", "x"))))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> assertThat(refused.rejectedOption()).isEqualTo("sslmode"));
  }

  @Test
  void anAllowedOptionWithoutAValueSetIsAProviderBug() {
    Map<String, Set<String>> nullValues = new HashMap<>();
    nullValues.put("sslMode", null);
    for (Map<String, Set<String>> careless :
        List.<Map<String, Set<String>>>of(
            Map.of("sslMode", Set.of()),
            Map.of("sslMode", FakeProviderSpi.SSL_MODES, "tcpKeepAlive", Set.of()),
            nullValues)) {
      FakeProviderSpi spi = spi(careless);
      // 옵션을 주지 않아도, 다른 옵션만 주어도 실패한다: 잘못 만든 Provider 를 처음 쓰는 순간 드러낸다.
      assertThatThrownBy(
              () -> ConnectionProperties.build(spi, JdbcDatabaseProviderTest.settings(Map.of())))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("허용 값이 없다");
      assertThatThrownBy(() -> build(spi, "sslMode", "require"))
          .isInstanceOf(IllegalStateException.class);
      // 접속 테스트도 드라이버를 부르기 전에 같은 예외로 멈춘다 (설정 거부 결과로 숨기지 않는다).
      assertThatThrownBy(
              () ->
                  new JdbcDatabaseProvider(spi)
                      .testConnection(
                          JdbcDatabaseProviderTest.settings(Map.of()),
                          JdbcDatabaseProviderTest.password()))
          .isInstanceOf(IllegalStateException.class);
      assertThat(spi.driver.connects).hasValue(0);
    }
  }

  @Test
  void theDefaultFakeProviderRefusesAnUnknownTlsModeThroughTheTestConnection() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    ConnectionTestResult result =
        new JdbcDatabaseProvider(spi)
            .testConnection(
                JdbcDatabaseProviderTest.settings(Map.of("sslMode", "VERIFY_IDENTITY")),
                JdbcDatabaseProviderTest.password());
    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.rejectedOption()).isEqualTo("sslMode");
    assertThat(spi.driver.connects).hasValue(0);
  }

  // --- P1-10 F4: Provider 가 스스로 해석하는 옵션, Provider 의 필드 규칙 ---

  @Test
  void theDefaultSpiInterpretsNoOptionAndChecksNoField() {
    JdbcProviderSpi bare = spi(Map.of("sslMode", FakeProviderSpi.SSL_MODES));
    // FakeProviderSpi 의 interpreted, fieldCheck 가 null 이면 SPI 의 기본 구현이 불린다.
    assertThat(bare.interpretedOptions()).isEmpty();
    bare.checkFields(JdbcDatabaseProviderTest.settings(Map.of()));
    assertThat(build(bare, "sslMode", "require")).containsEntry("sslMode", "require");
  }

  @Test
  void anInterpretedOptionIsCheckedLikeAnyOptionButNeverReachesTheDriver() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    spi.interpreted = Set.of("sslMode");
    for (String value : FakeProviderSpi.TLS_MODE_ORDER.values()) {
      assertThat(build(spi, "sslMode", value))
          .as(value)
          .containsOnlyKeys("connectTimeout", "allowLocalInfile");
    }
    // 값 검사는 그대로다: 대소문자 변형과 목록 밖의 값은 옵션 이름만 밝혀 거부된다.
    for (String value : new String[] {"REQUIRE", "Disable", "verify_full", ""}) {
      assertThatThrownBy(() -> build(spi, "sslMode", value))
          .as("[%s]", value)
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              refused -> {
                assertThat(refused.rejectedOption()).isEqualTo("sslMode");
                assertThat(refused.getMessage())
                    .isEqualTo(ConnectionFailureKind.OPTION_REJECTED.message("sslMode"));
              });
    }
    // 해석하지 않는 다른 허용 옵션은 그대로 드라이버로 간다.
    FakeProviderSpi two =
        spi(Map.of("sslMode", FakeProviderSpi.SSL_MODES, "tcpKeepAlive", Set.of("true")));
    two.interpreted = Set.of("sslMode");
    assertThat(
            ConnectionProperties.build(
                two,
                JdbcDatabaseProviderTest.settings(
                    Map.of("sslMode", "require", "tcpKeepAlive", "true"))))
        .containsEntry("tcpKeepAlive", "true")
        .doesNotContainKey("sslMode");
  }

  @Test
  void anInterpretedOptionOutsideTheAllowedOptionsIsAProviderBug() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    spi.interpreted = Set.of("tlsMode");
    assertThatThrownBy(
            () -> ConnectionProperties.build(spi, JdbcDatabaseProviderTest.settings(Map.of())))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("tlsMode");
    FakeProviderSpi nullSet = new FakeProviderSpi(new FakeDriver());
    nullSet.interpreted = null;
    assertThat(ConnectionProperties.build(nullSet, JdbcDatabaseProviderTest.settings(Map.of())))
        .containsOnlyKeys("connectTimeout", "allowLocalInfile");
  }

  @Test
  void theFieldRuleRunsBeforeTheOptionsAndNamesOnlyTheFieldWithAFixedMessage() {
    FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
    spi.fieldCheck = JdbcDatabaseProviderTest::refuseUnlessPlainIdentifier;
    // 필드와 옵션이 모두 틀리면 필드가 먼저 보고된다.
    ConnectionSettings both =
        JdbcDatabaseProviderTest.settingsFor("VALMARK x", Map.of("socketFactory", "y"));
    assertThatThrownBy(() -> ConnectionProperties.build(spi, both))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            JdbcDatabaseProviderTest::assertUsernameRefusal);
    // 필드가 맞으면 옵션 검사가 이어진다.
    assertThatThrownBy(
            () ->
                ConnectionProperties.build(
                    spi,
                    JdbcDatabaseProviderTest.settingsFor(
                        "qh_reader", Map.of("socketFactory", "y"))))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> assertThat(refused.rejectedOption()).isEqualTo("socketFactory"));
    assertThat(
            ConnectionProperties.build(
                spi, JdbcDatabaseProviderTest.settingsFor("qh_reader", Map.of())))
        .containsOnlyKeys("connectTimeout", "allowLocalInfile");
  }
}
