package com.queryhub.domain.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P1-08b F2, AC12: 입력 초안과 저장된 접속 정보에는 비밀번호도 암호문도 없고 toString 은 옵션 값을 보이지 않는다. */
class StoredConnectionTest {

  private static final String OPTION_VALUE = "verify-full-7c1e";

  private static final ConnectionSettings SETTINGS =
      new ConnectionSettings(
          DatabaseType.POSTGRESQL,
          "db.example.com",
          5432,
          "app",
          "app_user",
          Duration.ofSeconds(5),
          5,
          Map.of("sslmode", OPTION_VALUE));

  private static final Instant CREATED = Instant.parse("2026-11-28T01:02:03.004Z");

  private static final Instant UPDATED = Instant.parse("2026-11-28T05:06:07.008Z");

  private static StoredConnection stored(long version) {
    return new StoredConnection(
        new ConnectionId("6f1c2d3e-4a5b-4c6d-8e7f-001122334455"),
        new ConnectionName("Prod"),
        SETTINGS,
        true,
        version,
        CREATED,
        UPDATED);
  }

  @Test
  void storedViewHasExactlyTheseComponentsAndNoSecret() {
    assertThat(componentNames(StoredConnection.class))
        .containsExactly("id", "name", "settings", "enabled", "version", "createdAt", "updatedAt");
    assertNoSecretComponent(StoredConnection.class);
  }

  @Test
  void draftHasExactlyTheseComponentsAndNoSecret() {
    assertThat(componentNames(ConnectionDraft.class))
        .containsExactly("name", "settings", "enabled");
    assertNoSecretComponent(ConnectionDraft.class);
  }

  @Test
  void storedViewToStringShowsOptionNamesButNoOptionValues() {
    StoredConnection connection = stored(3);

    assertThat(connection.toString())
        .isEqualTo(
            "StoredConnection[id=6f1c2d3e-4a5b-4c6d-8e7f-001122334455, name=Prod, settings="
                + SETTINGS
                + ", enabled=true, version=3, createdAt=2026-11-28T01:02:03.004Z,"
                + " updatedAt=2026-11-28T05:06:07.008Z]")
        .contains("sslmode")
        .doesNotContain(OPTION_VALUE)
        .doesNotContain("verify-full");
  }

  @Test
  void draftToStringShowsOptionNamesButNoOptionValues() {
    ConnectionDraft draft = new ConnectionDraft(new ConnectionName("Prod"), SETTINGS, false);

    assertThat(draft.toString())
        .isEqualTo("ConnectionDraft[name=Prod, settings=" + SETTINGS + ", enabled=false]")
        .contains("sslmode")
        .doesNotContain(OPTION_VALUE);
    assertThat(List.of(draft).toString()).doesNotContain(OPTION_VALUE);
  }

  @Test
  void keepsTheValues() {
    StoredConnection connection = stored(1);

    assertThat(connection.id().value()).isEqualTo("6f1c2d3e-4a5b-4c6d-8e7f-001122334455");
    assertThat(connection.name().value()).isEqualTo("Prod");
    assertThat(connection.settings()).isEqualTo(SETTINGS);
    assertThat(connection.enabled()).isTrue();
    assertThat(connection.version()).isEqualTo(1);
    assertThat(connection.createdAt()).isEqualTo(CREATED);
    assertThat(connection.updatedAt()).isEqualTo(UPDATED);
    assertThat(connection).isEqualTo(stored(1)).isNotEqualTo(stored(2));
  }

  @Test
  void storedViewRefusesNullsAndAVersionBelowOne() {
    ConnectionId id = new ConnectionId("c1");
    ConnectionName name = new ConnectionName("n");

    assertThatThrownBy(() -> stored(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("접속 정보의 버전은 1 이상이어야 한다.");
    assertThatThrownBy(() -> stored(-1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new StoredConnection(null, name, SETTINGS, true, 1, CREATED, UPDATED))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new StoredConnection(id, null, SETTINGS, true, 1, CREATED, UPDATED))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new StoredConnection(id, name, null, true, 1, CREATED, UPDATED))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new StoredConnection(id, name, SETTINGS, true, 1, null, UPDATED))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new StoredConnection(id, name, SETTINGS, true, 1, CREATED, null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void draftRefusesNulls() {
    ConnectionName name = new ConnectionName("n");

    assertThatThrownBy(() -> new ConnectionDraft(null, SETTINGS, true))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new ConnectionDraft(name, null, true))
        .isInstanceOf(NullPointerException.class);
    assertThat(new ConnectionDraft(name, SETTINGS, true).enabled()).isTrue();
  }

  private static List<String> componentNames(Class<? extends Record> type) {
    return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList();
  }

  /** 비밀번호 타입, char[], 이름에 password, cipher, secret 이 들어간 구성 요소가 없다. */
  private static void assertNoSecretComponent(Class<? extends Record> type) {
    for (RecordComponent component : type.getRecordComponents()) {
      assertThat(component.getType())
          .isNotEqualTo(ConnectionPassword.class)
          .isNotEqualTo(char[].class)
          .isNotEqualTo(byte[].class);
      assertThat(component.getName().toLowerCase(Locale.ROOT))
          .doesNotContain("password")
          .doesNotContain("cipher")
          .doesNotContain("secret");
    }
  }
}
