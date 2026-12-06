package com.queryhub.domain.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** P1-08b F11, AC9 (d): TLS 모드 순서 값 타입. */
class TlsModeOrderTest {

  private static final List<String> PG =
      List.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full");

  private static final List<String> MARIADB =
      List.of("disable", "trust", "verify-ca", "verify-full");

  private static final TlsModeOrder PG_ORDER = new TlsModeOrder("sslmode", PG, "prefer");

  private static final TlsModeOrder MARIADB_ORDER = new TlsModeOrder("sslMode", MARIADB, "disable");

  @Test
  void keepsTheValuesWeakestFirst() {
    assertThat(PG_ORDER.optionName()).isEqualTo("sslmode");
    assertThat(PG_ORDER.values()).containsExactlyElementsOf(PG);
    assertThat(PG_ORDER.defaultValue()).isEqualTo("prefer");
    assertThat(MARIADB_ORDER.values()).containsExactlyElementsOf(MARIADB);
  }

  @Test
  void strengthIsTheListPosition() {
    for (int i = 0; i < PG.size(); i++) {
      assertThat(PG_ORDER.strengthOf(Map.of("sslmode", PG.get(i)))).isEqualTo(i);
    }
    for (int i = 0; i < MARIADB.size(); i++) {
      assertThat(MARIADB_ORDER.strengthOf(Map.of("sslMode", MARIADB.get(i)))).isEqualTo(i);
    }
  }

  @Test
  void anAbsentOptionHasTheStrengthOfTheDefault() {
    assertThat(PG_ORDER.strengthOf(Map.of())).isEqualTo(2).isEqualTo(PG.indexOf("prefer"));
    assertThat(MARIADB_ORDER.strengthOf(Map.of())).isEqualTo(0);
    // 다른 옵션만 있으면 옵션이 없는 것과 같다.
    assertThat(PG_ORDER.strengthOf(Map.of("connectTimeout", "10"))).isEqualTo(2);
    // 이름은 대소문자를 그대로 비교한다: MariaDB 의 sslMode 는 PostgreSQL 순서의 옵션이 아니다.
    assertThat(PG_ORDER.strengthOf(Map.of("sslMode", "verify-full"))).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"bogus", "PREFER", "Disable", " prefer", "prefer ", "allow-secret-77", ""})
  void anUnknownValueIsRefusedWithoutTheValue(String value) {
    assertThatThrownBy(() -> PG_ORDER.strengthOf(Map.of("sslmode", value)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("TLS 모드 옵션 값이 순서 목록에 없다.");
    assertThatThrownBy(() -> MARIADB_ORDER.strengthOf(Map.of("sslMode", "allow")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("allow");
  }

  @Test
  void refusesAnEmptyOrNullList() {
    assertThatThrownBy(() -> new TlsModeOrder("sslmode", List.of(), "prefer"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("TLS 모드 값 목록이 비어 있다.");
    assertThatThrownBy(() -> new TlsModeOrder("sslmode", null, "prefer"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void refusesDuplicates() {
    assertThatThrownBy(
            () -> new TlsModeOrder("sslmode", List.of("disable", "prefer", "disable"), "prefer"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("TLS 모드 값 목록에 같은 값이 두 번 있다.");
  }

  @Test
  void refusesNullOrEmptyValues() {
    assertThatThrownBy(
            () -> new TlsModeOrder("sslmode", Arrays.asList("disable", null, "prefer"), "prefer"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("TLS 모드 값 목록에 빈 값이 있다.");
    assertThatThrownBy(() -> new TlsModeOrder("sslmode", List.of("disable", ""), "disable"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("TLS 모드 값 목록에 빈 값이 있다.");
  }

  @Test
  void refusesADefaultOutsideTheList() {
    assertThatThrownBy(() -> new TlsModeOrder("sslMode", MARIADB, "allow"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("TLS 모드 기본값이 값 목록에 없다.");
    assertThatThrownBy(() -> new TlsModeOrder("sslmode", PG, "PREFER"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new TlsModeOrder("sslmode", PG, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "ssl mode", "1sslmode", "sslmode=disable"})
  void refusesAnOptionNameThatIsNotAnOptionName(String optionName) {
    assertThatThrownBy(() -> new TlsModeOrder(optionName, PG, "prefer"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("TLS 모드 옵션 이름 형식이 아니다.");
    assertThatThrownBy(() -> new TlsModeOrder(null, PG, "prefer"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theValueListIsAnUnmodifiableCopy() {
    List<String> source = new ArrayList<>(PG);
    TlsModeOrder order = new TlsModeOrder("sslmode", source, "prefer");
    source.set(0, "changed");

    assertThat(order.values()).containsExactlyElementsOf(PG);
    assertThatThrownBy(() -> order.values().add("x"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(order).isEqualTo(PG_ORDER);
  }

  @Test
  void strengthOfRefusesNullOptionsAndTreatsANullValueAsAbsent() {
    Map<String, String> withNullValue = new HashMap<>();
    withNullValue.put("sslmode", null);

    assertThatThrownBy(() -> PG_ORDER.strengthOf(null)).isInstanceOf(NullPointerException.class);
    // ConnectionSettings 는 null 값을 받지 않는다. 그래도 들어오면 옵션이 없는 것과 같다.
    assertThat(PG_ORDER.strengthOf(withNullValue)).isEqualTo(2);
  }
}
