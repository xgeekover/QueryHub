package com.queryhub.application.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.application.secret.SecretContext;
import com.queryhub.domain.connection.ConnectionDraft;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionName;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** P1-08b F5, AC8 (알려진 답): 비밀번호 문맥의 binding 형식, 레코드 ID, 256 바이트 한도, 묶는 필드와 묶지 않는 필드. */
class ConnectionSecretContextsTest {

  private static final ConnectionId KAT_ID = new ConnectionId("kat-conn_01");

  private static final Map<String, String> KAT_OPTIONS =
      Map.of("sslmode", "verify-full", "sslMode", "require", "applicationName", "qh");

  /**
   * 알려진 답의 입력. 호스트의 대소문자, 한글 데이터베이스 이름과 사용자 이름(UTF-8 3 바이트), 대소문자만 다른 옵션 이름 두 개(String 순서로 sslMode
   * 가 sslmode 앞)를 담는다.
   */
  private static ConnectionSettings katSettings() {
    return new ConnectionSettings(
        DatabaseType.POSTGRESQL,
        "db-01.example.com",
        5432,
        "앱_db",
        "사용자 a",
        Duration.ofSeconds(5),
        3,
        KAT_OPTIONS);
  }

  /**
   * 형식 설명에서 따로(Python) 계산한 binding 바이트: str(type) str(host) u32(port) str(db) str(user) u32(3) 옵션 3
   * 쌍.
   */
  private static final String KAT_BINDING_HEX =
      "0000000a504f535447524553514c"
          + "0000001164622d30312e6578616d706c652e636f6d"
          + "00001538"
          + "00000006ec95b15f6462"
          + "0000000bec82acec9aa9ec9e902061"
          + "00000003"
          + "0000000f6170706c69636174696f6e4e616d65"
          + "000000027168"
          + "0000000773736c4d6f6465"
          + "0000000772657175697265"
          + "0000000773736c6d6f6465"
          + "0000000b7665726966792d66756c6c";

  private static final String KAT_RECORD_ID =
      "kat-conn_01:b1:5acfba864f506dee5b313a8f15862f945ab848145824248a79a1865b11c14b3a";

  private static ConnectionSettings settings(
      DatabaseType type,
      String host,
      int port,
      String databaseName,
      String username,
      Map<String, String> options) {
    return new ConnectionSettings(
        type, host, port, databaseName, username, Duration.ofSeconds(5), 3, options);
  }

  @Test
  void knownAnswerFixesTheBindingEncodingAndTheRecordId() {
    assertThat(HexFormat.of().formatHex(ConnectionSecretContexts.binding(katSettings())))
        .isEqualTo(KAT_BINDING_HEX);
    assertThat(ConnectionSecretContexts.recordId(KAT_ID, katSettings())).isEqualTo(KAT_RECORD_ID);

    SecretContext context = ConnectionSecretContexts.password(KAT_ID, katSettings());
    assertThat(context.purpose()).isEqualTo(SecretContext.DATABASE_CONNECTION_PASSWORD);
    assertThat(context.recordId()).isEqualTo(KAT_RECORD_ID);
  }

  /** 두 번째 알려진 답: 옵션 없음, 괄호를 붙여 준 IPv6 호스트는 괄호 없이 묶인다. */
  @Test
  void knownAnswerWithoutOptionsAndWithABracketedIpv6Host() {
    ConnectionSettings ipv6 =
        settings(DatabaseType.MARIADB, "[2001:db8::7]", 3306, "app", "u", Map.of());
    assertThat(HexFormat.of().formatHex(ConnectionSecretContexts.binding(ipv6)))
        .isEqualTo(
            "000000074d415249414442"
                + "0000000b323030313a6462383a3a37"
                + "00000cea"
                + "00000003617070"
                + "0000000175"
                + "00000000");
    assertThat(ConnectionSecretContexts.recordId(new ConnectionId("x"), ipv6))
        .isEqualTo("x:b1:bea5f42a83089cd9859401a31893209f22d384d88bb5a75edaaff85b8f7a7a7d");
    assertThat(
            ConnectionSecretContexts.recordId(
                new ConnectionId("x"),
                settings(DatabaseType.MARIADB, "2001:db8::7", 3306, "app", "u", Map.of())))
        .isEqualTo(ConnectionSecretContexts.recordId(new ConnectionId("x"), ipv6));
  }

  @Test
  void theRecordIdHasTheIdTheVersionMarkerAndALowercaseSha256() {
    assertThat(ConnectionSecretContexts.BINDING_VERSION).isEqualTo("b1");
    assertThat(ConnectionSecretContexts.recordId(KAT_ID, katSettings()))
        .matches("kat-conn_01:b1:[0-9a-f]{64}");
  }

  /** AC8: 필드가 가장 길어도 레코드 ID 는 132 바이트다 (binding 은 수십 KB 라 그대로는 들어가지 않는다). */
  @Test
  void theRecordIdStaysWithinTheLimitAtTheMaximumFieldSizes() {
    String longestId = "A" + "z".repeat(62) + "9";
    String longestHost =
        "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61);
    String threeByteLetters = "가".repeat(ConnectionSettings.MAX_DATABASE_NAME_LENGTH);
    Map<String, String> options = new TreeMap<>();
    for (int i = 0; i < ConnectionSettings.MAX_OPTIONS; i++) {
      String name = String.format("o%02d", i) + "x".repeat(61);
      options.put(name, "가".repeat(ConnectionSettings.MAX_OPTION_VALUE_LENGTH));
    }
    ConnectionSettings largest =
        settings(
            DatabaseType.POSTGRESQL,
            longestHost,
            65535,
            threeByteLetters,
            "가".repeat(ConnectionSettings.MAX_USERNAME_LENGTH),
            options);
    assertThat(longestId).hasSize(64);
    assertThat(largest.host()).hasSize(253);
    assertThat(largest.options())
        .hasSize(32)
        .allSatisfy((name, value) -> assertThat(name).hasSize(64));

    String recordId = ConnectionSecretContexts.recordId(new ConnectionId(longestId), largest);
    int bytes = recordId.getBytes(StandardCharsets.UTF_8).length;

    assertThat(bytes).isEqualTo(64 + 4 + 64).isLessThanOrEqualTo(SecretContext.MAX_RECORD_ID_BYTES);
    assertThat(ConnectionSecretContexts.binding(largest).length).isGreaterThan(50_000);
    assertThat(ConnectionSecretContexts.password(new ConnectionId(longestId), largest).recordId())
        .isEqualTo(recordId);
  }

  /** AC8: 묶인 필드 하나만 바꾸어도, 접속 ID 만 바꾸어도 레코드 ID 가 다르다 (서로 모두 다르다). */
  @Test
  void everyBoundFieldAndTheIdChangeTheRecordId() {
    ConnectionSettings base = katSettings();
    Map<String, String> otherValue = new TreeMap<>(KAT_OPTIONS);
    otherValue.put("sslmode", "verify-ca");
    Map<String, String> added = new TreeMap<>(KAT_OPTIONS);
    added.put("tcpKeepAlive", "true");
    Map<String, String> removed = new TreeMap<>(KAT_OPTIONS);
    removed.remove("sslMode");
    Map<String, String> renamedCase = new TreeMap<>(Map.of("applicationName", "qh"));
    renamedCase.put("SSLMODE", "verify-full");
    renamedCase.put("sslMode", "require");
    Map<String, String> emptyValue = new TreeMap<>(KAT_OPTIONS);
    emptyValue.put("applicationName", "");

    List<String> ids =
        List.of(
            ConnectionSecretContexts.recordId(KAT_ID, base),
            ConnectionSecretContexts.recordId(new ConnectionId("kat-conn_02"), base),
            recordId(withType(base, DatabaseType.MARIADB)),
            recordId(
                settings(base.type(), "DB-01.example.com", 5432, "앱_db", "사용자 a", KAT_OPTIONS)),
            recordId(
                settings(base.type(), "db-02.example.com", 5432, "앱_db", "사용자 a", KAT_OPTIONS)),
            recordId(
                settings(base.type(), "db-01.example.com", 5433, "앱_db", "사용자 a", KAT_OPTIONS)),
            recordId(
                settings(base.type(), "db-01.example.com", 5432, "앱_DB", "사용자 a", KAT_OPTIONS)),
            recordId(
                settings(base.type(), "db-01.example.com", 5432, "앱_db", "사용자 b", KAT_OPTIONS)),
            recordId(settings(base.type(), "db-01.example.com", 5432, "앱_db", "사용자 a", otherValue)),
            recordId(settings(base.type(), "db-01.example.com", 5432, "앱_db", "사용자 a", added)),
            recordId(settings(base.type(), "db-01.example.com", 5432, "앱_db", "사용자 a", removed)),
            recordId(
                settings(base.type(), "db-01.example.com", 5432, "앱_db", "사용자 a", renamedCase)),
            recordId(settings(base.type(), "db-01.example.com", 5432, "앱_db", "사용자 a", emptyValue)),
            recordId(settings(base.type(), "db-01.example.com", 5432, "앱_db", "사용자 a", Map.of())));

    Set<String> distinct = new HashSet<>(ids);
    assertThat(distinct).hasSameSizeAs(ids);
  }

  /** 접속 제한 시간과 풀 크기는 묶지 않는다 (이름과 사용 여부는 설정에 없어 묶일 수 없다). */
  @Test
  void unboundFieldsLeaveTheRecordIdUnchanged() {
    ConnectionSettings base = katSettings();
    ConnectionSettings otherTimeoutAndPool =
        new ConnectionSettings(
            base.type(),
            base.host(),
            base.port(),
            base.databaseName(),
            base.username(),
            Duration.ofSeconds(119),
            20,
            base.options());
    assertThat(ConnectionSecretContexts.recordId(KAT_ID, otherTimeoutAndPool))
        .isEqualTo(KAT_RECORD_ID);
  }

  /** 길이 접두어 덕분에 이웃한 필드 사이에서 글자를 옮기면 다른 binding 이 된다. */
  @Test
  void lengthPrefixesKeepNeighbouringFieldsApart() {
    DatabaseType pg = DatabaseType.POSTGRESQL;
    assertThat(recordId(settings(pg, "h", 1, "ab", "c", Map.of())))
        .isNotEqualTo(recordId(settings(pg, "h", 1, "a", "bc", Map.of())));
    assertThat(recordId(settings(pg, "h", 1, "a", "b", Map.of("a", "bc"))))
        .isNotEqualTo(recordId(settings(pg, "h", 1, "a", "b", Map.of("ab", "c"))));
    assertThat(recordId(settings(pg, "h", 1, "a", "b", Map.of("a", "b", "c", "d"))))
        .isNotEqualTo(recordId(settings(pg, "h", 1, "a", "b", Map.of("a", "bcd"))));
    // 포트는 고정 폭이다: 포트 1 과 사용자 이름의 길이가 섞이지 않는다.
    assertThat(recordId(settings(pg, "h", 1, "a", "b", Map.of())))
        .isNotEqualTo(recordId(settings(pg, "h", 256, "a", "b", Map.of())));
  }

  @Test
  void optionInsertionOrderDoesNotMatter() {
    Map<String, String> forward = new LinkedHashMap<>();
    forward.put("applicationName", "qh");
    forward.put("sslMode", "require");
    forward.put("sslmode", "verify-full");
    Map<String, String> backward = new LinkedHashMap<>();
    backward.put("sslmode", "verify-full");
    backward.put("sslMode", "require");
    backward.put("applicationName", "qh");
    DatabaseType pg = DatabaseType.POSTGRESQL;
    assertThat(
            ConnectionSecretContexts.recordId(
                KAT_ID, settings(pg, "db-01.example.com", 5432, "앱_db", "사용자 a", backward)))
        .isEqualTo(KAT_RECORD_ID)
        .isEqualTo(
            ConnectionSecretContexts.recordId(
                KAT_ID, settings(pg, "db-01.example.com", 5432, "앱_db", "사용자 a", forward)));
  }

  /**
   * 짝이 맞지 않는 서로게이트는 UTF-8 로 바꾸면 '?' 가 되어 다른 값과 겹친다. 그런 설정은 문맥에 닿기 전에 도메인이 거부한다 (P1-08b T3:
   * ConnectionSettings 가 사용자와 옵션 값에서 거부하고, 호스트와 데이터베이스 이름은 글자 규칙이 이미 막는다). 그래서 문맥의 엄격한 UTF-8
   * 변환(IllegalArgumentException)은 이중 방어로만 남는다. 메시지에 값은 없다.
   */
  @Test
  void unpairedSurrogatesNeverReachTheContextAndAreRefusedWithoutEchoingTheValue() {
    DatabaseType pg = DatabaseType.POSTGRESQL;
    assertRefusedBeforeTheContext(
        "username", () -> settings(pg, "h", 1, "a", "user-MARK\uD800", Map.of()));
    assertRefusedBeforeTheContext(
        "username", () -> settings(pg, "h", 1, "a", "\uDC00user-MARK", Map.of()));
    assertRefusedBeforeTheContext(
        "options", () -> settings(pg, "h", 1, "a", "b", Map.of("opt", "value-MARK\uD83D")));
    assertRefusedBeforeTheContext(
        "host", () -> settings(pg, "h-MARK\uD800", 1, "a", "b", Map.of()));
    assertRefusedBeforeTheContext(
        "databaseName", () -> settings(pg, "h", 1, "a-MARK\uDC00", "b", Map.of()));
    // 짝이 맞는 서로게이트(보조 평면 문자)는 받는다.
    assertThat(recordId(settings(pg, "h", 1, "a", "user-😀", Map.of())))
        .matches("kat-conn_01:b1:[0-9a-f]{64}");
  }

  private static void assertRefusedBeforeTheContext(String field, ThrowingCallable build) {
    assertThatThrownBy(build)
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            failure -> assertThat(failure.field()).isEqualTo(field))
        .hasMessageNotContaining("MARK")
        .hasNoCause();
  }

  @Test
  void nullArgumentsAreRefused() {
    assertThatThrownBy(() -> ConnectionSecretContexts.recordId(null, katSettings()))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> ConnectionSecretContexts.recordId(KAT_ID, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> ConnectionSecretContexts.password(null, katSettings()))
        .isInstanceOf(NullPointerException.class);
  }

  /**
   * 저장소 포트의 값 (F3): {@link StoredConnectionRow} 와 {@link ConnectionStoreException}. plan.tasks[1] 의
   * 파일 목록에 따로 시험 파일이 없어 같은 포트 묶음인 이 파일에 둔다.
   */
  @Nested
  class RepositoryPortValues {

    private static final String CIPHERTEXT = "qh1.kid-MARK.CIPHER-MARK";

    private StoredConnectionRow.Values values(Map<String, String> options) {
      return new StoredConnectionRow.Values(
          "운영 DB",
          "운영 db",
          "POSTGRESQL",
          "db-01.example.com",
          5432,
          "app",
          "reader",
          5000,
          3,
          true,
          options,
          CIPHERTEXT);
    }

    @Test
    void valuesFromADraftCarryEveryColumnAndTheNameKey() {
      ConnectionDraft draft =
          new ConnectionDraft(new ConnectionName("Prod DB"), katSettings(), false);

      StoredConnectionRow.Values values = StoredConnectionRow.Values.of(draft, CIPHERTEXT);

      assertThat(values.name()).isEqualTo("Prod DB");
      assertThat(values.nameKey()).isEqualTo(draft.name().key()).isEqualTo("prod db");
      assertThat(values.databaseType()).isEqualTo("POSTGRESQL");
      assertThat(values.host()).isEqualTo("db-01.example.com");
      assertThat(values.port()).isEqualTo(5432);
      assertThat(values.databaseName()).isEqualTo("앱_db");
      assertThat(values.username()).isEqualTo("사용자 a");
      assertThat(values.connectTimeoutMillis()).isEqualTo(5000);
      assertThat(values.maxPoolSize()).isEqualTo(3);
      assertThat(values.enabled()).isFalse();
      assertThat(values.options()).containsExactlyEntriesOf(new TreeMap<>(KAT_OPTIONS));
      assertThat(values.encryptedPassword()).isEqualTo(CIPHERTEXT);
    }

    /** 옵션은 이름 순의 바꿀 수 없는 사본이다. toString 은 옵션 값과 암호문을 보이지 않는다. */
    @Test
    void optionsAreASortedImmutableCopyAndToStringHidesValuesAndCiphertext() {
      Map<String, String> source = new HashMap<>();
      source.put("sslmode", "value-MARK");
      source.put("applicationName", "other-MARK");
      StoredConnectionRow.Values values = values(source);
      source.put("late", "x");

      assertThat(values.options().keySet()).containsExactly("applicationName", "sslmode");
      assertThatThrownBy(() -> values.options().put("x", "y"))
          .isInstanceOf(UnsupportedOperationException.class);
      assertThat(values.toString())
          .contains("applicationName", "sslmode", "db-01.example.com")
          .doesNotContain("MARK")
          .doesNotContain("qh1");
      StoredConnectionRow row =
          new StoredConnectionRow(
              new ConnectionId("c1"), values, 1, Instant.EPOCH, Instant.EPOCH.plusSeconds(1));
      assertThat(row.toString()).doesNotContain("MARK").doesNotContain("qh1");
    }

    @Test
    void nullsAndVersionsBelowOneAreRefused() {
      Map<String, String> nullValue = new HashMap<>();
      nullValue.put("sslmode", null);
      assertThatThrownBy(() -> values(nullValue)).isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> values(null)).isInstanceOf(NullPointerException.class);
      assertThatThrownBy(
              () ->
                  new StoredConnectionRow.Values(
                      "n", "n", "MARIADB", "h", 1, "d", "u", 1000, 1, true, Map.of(), null))
          .isInstanceOf(NullPointerException.class);
      StoredConnectionRow.Values ok = values(Map.of());
      ConnectionId id = new ConnectionId("c1");
      assertThatThrownBy(() -> new StoredConnectionRow(id, ok, 0, Instant.EPOCH, Instant.EPOCH))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("접속 정보 행의 버전은 1 이상이어야 한다.");
      assertThatThrownBy(() -> new StoredConnectionRow(null, ok, 1, Instant.EPOCH, Instant.EPOCH))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> new StoredConnectionRow(id, ok, 1, null, Instant.EPOCH))
          .isInstanceOf(NullPointerException.class);
      assertThat(
              new StoredConnectionRow(id, ok, Long.MAX_VALUE, Instant.EPOCH, Instant.EPOCH)
                  .version())
          .isEqualTo(Long.MAX_VALUE);
    }

    /** 저장소 예외: 분류마다 고정 메시지, 원인 없음. */
    @Test
    void storeExceptionsHaveFixedMessagesAndNoCause() {
      assertThat(Arrays.stream(ConnectionStoreException.Kind.values()).map(Enum::name))
          .containsExactly(
              "NOT_FOUND", "NAME_TAKEN", "VERSION_CONFLICT", "IN_USE", "BUSY", "FAILED");
      Set<String> messages = new HashSet<>();
      for (ConnectionStoreException.Kind kind : ConnectionStoreException.Kind.values()) {
        ConnectionStoreException failure = new ConnectionStoreException(kind);
        assertThat(failure.kind()).isEqualTo(kind);
        assertThat(failure.getMessage()).isEqualTo(kind.message()).isNotBlank();
        assertThat(failure.getCause()).isNull();
        messages.add(kind.message());
      }
      assertThat(messages).hasSize(ConnectionStoreException.Kind.values().length);
      assertThatThrownBy(() -> new ConnectionStoreException(null))
          .isInstanceOf(NullPointerException.class);
    }
  }

  private static String recordId(ConnectionSettings settings) {
    return ConnectionSecretContexts.recordId(KAT_ID, settings);
  }

  private static ConnectionSettings withType(ConnectionSettings base, DatabaseType type) {
    return new ConnectionSettings(
        type,
        base.host(),
        base.port(),
        base.databaseName(),
        base.username(),
        base.connectTimeout(),
        base.maxPoolSize(),
        base.options());
  }
}
